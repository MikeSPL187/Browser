package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.DEFAULT_PROFILE_ID
import org.json.JSONArray
import org.json.JSONObject

class SnoozedTabStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        BrowserSessionStore.PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun load(): List<SnoozedTab> = synchronized(BrowserSessionStore.STORE_LOCK) {
        preferences.getString(KEY_TABS, null)?.let(::decodeTabs).orEmpty()
    }

    fun save(tabs: List<SnoozedTab>): Boolean = synchronized(BrowserSessionStore.COMMIT_LOCK) {
        synchronized(BrowserSessionStore.STORE_LOCK) {
            save(preferences, tabs)
        }
    }

    internal companion object {
        const val KEY_TABS = "snoozed_tabs"

        /** The saved list; an entry that is not a JSON object is skipped, not the whole list. */
        fun decodeTabs(raw: String): List<SnoozedTab> {
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return buildList<SnoozedTab> {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").takeIf(String::isNotBlank) ?: continue
                    val wakeAtMillis = item.optLong("wakeAtMillis")
                    if (
                        wakeAtMillis <= 0L ||
                        item.optBoolean("isIncognito", false) ||
                        any { it.tab.id == id }
                    ) continue
                    add(
                        SnoozedTab(
                            tab = BrowserTab(
                                id = id,
                                lastAccessedAt = item.optLong("lastAccessedAt").coerceAtLeast(0L),
                                openerTabId = item.optString("openerTabId")
                                    .takeIf(String::isNotBlank),
                                profileId = item.optString("profileId", DEFAULT_PROFILE_ID)
                                    .takeIf(String::isNotBlank)
                                    ?: DEFAULT_PROFILE_ID,
                                isIncognito = false,
                                isPinned = item.optBoolean("isPinned", false),
                                title = item.optString("title", ""),
                                url = item.optString("url", BLANK_URL),
                            ),
                            wakeAtMillis = wakeAtMillis,
                            createdAtMillis = item.optLong("createdAtMillis").coerceAtLeast(0L),
                        ),
                    )
                }
            }.sortedWith(compareBy<SnoozedTab>({ it.wakeAtMillis }, { it.tab.id }))
        }

        /**
         * Writes [tabs] to disk. A failed commit has already changed the in-memory preferences, so
         * the previous list is put back there: the app keeps reading what is really saved.
         */
        fun save(preferences: SharedPreferences, tabs: List<SnoozedTab>): Boolean {
            val encoded = encodeTabs(tabs)
            val original = preferences.getString(KEY_TABS, null)
            if (encoded == original) return true
            if (preferences.edit().putString(KEY_TABS, encoded).commit()) return true
            preferences.edit().apply {
                if (original == null) remove(KEY_TABS) else putString(KEY_TABS, original)
            }.commit()
            return false
        }

        fun putTabs(
            editor: SharedPreferences.Editor,
            tabs: List<SnoozedTab>,
        ): SharedPreferences.Editor = editor.putString(KEY_TABS, encodeTabs(tabs))

        internal fun encodeTabs(tabs: List<SnoozedTab>): String {
            val safeTabs = tabs.asSequence()
                .filterNot { it.tab.isIncognito }
                .distinctBy { it.tab.id }
                .sortedWith(compareBy<SnoozedTab>({ it.wakeAtMillis }, { it.tab.id }))
                .toList()
            val array = JSONArray()
            safeTabs.forEach { snoozed ->
                val tab = snoozed.tab
                array.put(
                    JSONObject()
                        .put("id", tab.id)
                        .put("lastAccessedAt", tab.lastAccessedAt)
                        .put("openerTabId", tab.openerTabId)
                        .put("profileId", tab.profileId)
                        .put("isPinned", tab.isPinned)
                        .put("title", tab.title)
                        .put("url", tab.url)
                        .put("wakeAtMillis", snoozed.wakeAtMillis)
                        .put("createdAtMillis", snoozed.createdAtMillis),
                )
            }
            return array.toString()
        }
    }
}
