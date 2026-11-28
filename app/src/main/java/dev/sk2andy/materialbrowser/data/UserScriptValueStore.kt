package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptBridgeContract
import java.io.StringReader
import org.json.JSONObject

internal class UserScriptValueStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val cache = mutableMapOf<String, Map<String, String>>()
    private val privateCache = mutableMapOf<String, Map<String, String>>()

    @Synchronized
    fun snapshot(
        scriptId: String,
        scope: String = DEFAULT_SCOPE,
        isPrivate: Boolean = false,
    ): Map<String, String> {
        val storageKey = storageKey(scriptId, scope) ?: return emptyMap()
        if (isPrivate) {
            return privateCache[storageKey] ?: emptyMap()
        }
        cache[storageKey]?.let { values -> return values }
        var encoded = preferences.getString(storageKey, null)
        if (encoded == null && scope == DEFAULT_SCOPE) {
            val legacy = preferences.getString(scriptId, null)
            if (legacy != null) {
                val migrated = validateStored(legacy)?.also { values ->
                    preferences.edit().putString(storageKey, JSONObject(values).toString()).remove(scriptId).apply()
                    cache[storageKey] = values
                } ?: run {
                    preferences.edit().remove(scriptId).apply()
                    emptyMap<String, String>().also { cache[storageKey] = it }
                }
                return migrated
            }
        }
        if (encoded == null) {
            return emptyMap<String, String>().also { cache[storageKey] = it }
        }
        val parsed = validateStored(encoded)
        if (parsed == null) {
            preferences.edit().remove(storageKey).apply()
            return emptyMap<String, String>().also { cache[storageKey] = it }
        }
        return parsed.also { values -> cache[storageKey] = values }
    }

    @Synchronized
    fun set(
        scriptId: String,
        key: String,
        encodedValue: String,
        scope: String = DEFAULT_SCOPE,
        isPrivate: Boolean = false,
    ): Boolean {
        val storageKey = storageKey(scriptId, scope) ?: return false
        if (
            !UserScriptBridgeContract.isValidKey(key) ||
            !isCompleteJsonValue(encodedValue) ||
            encodedValue.toByteArray(Charsets.UTF_8).size >
            UserScriptBridgeContract.MAX_ENCODED_VALUE_BYTES
        ) return false
        val values = snapshot(scriptId, scope, isPrivate).toMutableMap()
        if (
            !values.containsKey(key) &&
            values.size >= UserScriptBridgeContract.MAX_VALUES_PER_SCRIPT
        ) return false
        values[key] = encodedValue
        return persist(storageKey, values, isPrivate)
    }

    @Synchronized
    fun delete(
        scriptId: String,
        key: String,
        scope: String = DEFAULT_SCOPE,
        isPrivate: Boolean = false,
    ): Boolean {
        val storageKey = storageKey(scriptId, scope) ?: return false
        if (!UserScriptBridgeContract.isValidKey(key)) return false
        val values = snapshot(scriptId, scope, isPrivate).toMutableMap()
        if (values.remove(key) == null) return true
        return persist(storageKey, values, isPrivate)
    }

    @Synchronized
    fun clear(scriptId: String) {
        if (!isValidScriptId(scriptId)) return
        val suffix = "$SCOPE_SEPARATOR$scriptId"
        cache.keys.removeAll { key -> key == scriptId || key.endsWith(suffix) }
        privateCache.keys.removeAll { key -> key == scriptId || key.endsWith(suffix) }
        val matchingPrefKeys = preferences.all.keys.filter { key ->
            key == scriptId || key.endsWith(suffix)
        }
        if (matchingPrefKeys.isNotEmpty()) {
            preferences.edit().apply {
                matchingPrefKeys.forEach(::remove)
            }.apply()
        }
    }

    @Synchronized
    fun clearPrivateScope(scope: String) {
        if (!isValidScope(scope)) return
        val prefix = "$scope$SCOPE_SEPARATOR"
        privateCache.keys.removeAll { key -> key.startsWith(prefix) }
    }

    @Synchronized
    fun encodedSnapshot(
        scriptId: String,
        scope: String = DEFAULT_SCOPE,
        isPrivate: Boolean = false,
    ): String = JSONObject(snapshot(scriptId, scope, isPrivate)).toString()

    private fun validateStored(encoded: String): Map<String, String>? {
        if (encoded.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_BYTES) return null
        return decode(encoded).getOrNull()
    }

    private fun persist(
        storageKey: String,
        values: Map<String, String>,
        isPrivate: Boolean,
    ): Boolean {
        if (values.isEmpty()) {
            if (isPrivate) {
                privateCache.remove(storageKey)
            } else {
                cache[storageKey] = emptyMap()
                preferences.edit().remove(storageKey).apply()
            }
            return true
        }
        val encoded = JSONObject(values).toString()
        if (encoded.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_BYTES) return false
        if (isPrivate) {
            privateCache[storageKey] = values.toMap()
        } else {
            cache[storageKey] = values.toMap()
            preferences.edit().putString(storageKey, encoded).apply()
        }
        return true
    }

    private fun storageKey(scriptId: String, scope: String): String? {
        if (!isValidScriptId(scriptId) || !isValidScope(scope)) return null
        return "$scope$SCOPE_SEPARATOR$scriptId"
    }

    private fun isValidScriptId(value: String): Boolean =
        value.length in 1..MAX_SCRIPT_ID_CHARS &&
            !value.contains(SCOPE_SEPARATOR) &&
            value.none { char -> char.isWhitespace() || char.isISOControl() }

    private fun isValidScope(value: String): Boolean =
        value.isNotBlank() &&
            !value.contains(SCOPE_SEPARATOR) &&
            value.none { char -> char.isWhitespace() || char.isISOControl() }

    private fun decode(encoded: String): Result<Map<String, String>> = runCatching {
        val values = JSONObject(encoded)
        check(values.length() <= UserScriptBridgeContract.MAX_VALUES_PER_SCRIPT)
        buildMap {
            values.keys().forEach { key ->
                check(UserScriptBridgeContract.isValidKey(key))
                val value = values.opt(key) as? String
                    ?: error("Userscript values must use encoded JSON strings")
                check(isCompleteJsonValue(value))
                check(
                    value.toByteArray(Charsets.UTF_8).size <=
                        UserScriptBridgeContract.MAX_ENCODED_VALUE_BYTES,
                )
                put(key, value)
            }
        }
    }

    private fun isCompleteJsonValue(encoded: String): Boolean = runCatching {
        JsonReader(StringReader("[$encoded]")).use { input ->
            input.isLenient = false
            input.beginArray()
            check(input.hasNext())
            input.skipValue()
            check(!input.hasNext())
            input.endArray()
            input.peek() == JsonToken.END_DOCUMENT
        }
    }.getOrDefault(false)

    internal companion object {
        const val PREFERENCES_NAME = "userscript_values"
        const val MAX_SCRIPT_BYTES = UserScriptBridgeContract.MAX_SCRIPT_VALUE_BYTES
        const val DEFAULT_SCOPE = "default"
        private const val PROFILE_SCOPE_PREFIX = "profile:"
        private const val SCOPE_SEPARATOR = "::"
        private const val MAX_SCRIPT_ID_CHARS = 128

        fun storageScope(profileId: String, isolationEnabled: Boolean): String {
            if (!isolationEnabled) return DEFAULT_SCOPE
            val sanitized = profileId.trim()
            if (sanitized.isEmpty() || sanitized.contains(SCOPE_SEPARATOR)) return DEFAULT_SCOPE
            return "$PROFILE_SCOPE_PREFIX$sanitized"
        }
    }
}
