/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Persists per-install 256-bit secret tokens in app-private `noBackupFilesDir` so internal
 * `PendingIntent`s (snooze notifications, home-screen widgets, dynamic launcher shortcuts)
 * survive LMK / process restarts while remaining unforgeable by external apps.
 */
internal object InternalActionTokenStore {
    private const val TOKEN_BYTES = 32
    internal const val TOKEN_HEX_LENGTH = TOKEN_BYTES * 2
    private val HEX_TOKEN_REGEX = Regex("^[0-9a-f]{$TOKEN_HEX_LENGTH}$")

    private val cache = ConcurrentHashMap<String, String>()
    private val lock = Any()
    private val random = SecureRandom()

    fun getOrCreate(context: Context, fileName: String): String =
        getOrCreate(context.applicationContext.noBackupFilesDir, fileName)

    internal fun getOrCreate(directory: File, fileName: String): String {
        val target = File(directory, fileName)
        val key = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
        cache[key]?.let { return it }

        synchronized(lock) {
            cache[key]?.let { return it }
            readValidToken(target)?.let { existing ->
                cache[key] = existing
                return existing
            }
            val generated = generateHexToken()
            val persisted = writeTokenAtomically(directory, target, generated)
            val resolved = if (persisted) {
                generated
            } else {
                // If another process/thread raced and wrote a valid token first, prefer the on-disk token.
                readValidToken(target) ?: generated
            }
            cache[key] = resolved
            return resolved
        }
    }

    fun isAuthorized(providedToken: String?, expectedToken: String): Boolean {
        if (providedToken.isNullOrEmpty() || expectedToken.isEmpty()) return false
        return MessageDigest.isEqual(
            providedToken.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8),
        )
    }

    internal fun clearCacheForTesting() {
        synchronized(lock) {
            cache.clear()
        }
    }

    private fun readValidToken(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        val candidate = file.readText(StandardCharsets.UTF_8).trim()
        candidate.takeIf { HEX_TOKEN_REGEX.matches(it) }
    }.getOrNull()

    private fun writeTokenAtomically(directory: File, target: File, token: String): Boolean = runCatching {
        directory.mkdirs()
        val temp = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(token.toByteArray(StandardCharsets.UTF_8))
                output.flush()
                output.channel.force(true)
            }
            temp.setReadable(false, false)
            temp.setReadable(true, true)
            temp.setWritable(false, false)
            temp.setWritable(true, true)
            if (!temp.renameTo(target)) {
                temp.delete()
                return@runCatching false
            }
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
            true
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }.getOrDefault(false)

    private fun generateHexToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte) }
    }
}
