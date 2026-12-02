/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.browser

import androidx.compose.runtime.mutableStateListOf

/** A non-private tab recently closed during the current browser session. */
data class ClosedTabRecord(
    val id: String,
    val url: String,
    val title: String,
    val profileId: String,
    val closedAtMillis: Long,
)

/**
 * In-memory recently closed tabs list (max [MAX_ENTRIES] entries, non-private tabs only).
 * Never persists private tabs and deduplicates repeated closures of the same URL in a profile.
 */
internal class ClosedTabsHistory(
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val records = mutableStateListOf<ClosedTabRecord>()

    val entries: List<ClosedTabRecord>
        get() = records

    fun record(tab: BrowserTab, closedAtMillis: Long): Boolean = record(
        id = tab.id,
        url = tab.url,
        title = tab.title,
        profileId = tab.profileId,
        isPrivate = tab.isIncognito,
        closedAtMillis = closedAtMillis,
    )

    fun record(
        id: String,
        url: String,
        title: String,
        profileId: String,
        isPrivate: Boolean,
        closedAtMillis: Long,
    ): Boolean {
        val cleanUrl = url.trim()
        if (isPrivate || cleanUrl.isEmpty() || cleanUrl == BLANK_URL) return false
        records.removeAll { existing ->
            existing.profileId == profileId && existing.url == cleanUrl
        }
        records.add(
            0,
            ClosedTabRecord(
                id = id,
                url = cleanUrl,
                title = title.trim(),
                profileId = profileId,
                closedAtMillis = closedAtMillis,
            ),
        )
        val cap = maxEntries.coerceAtLeast(1)
        while (records.size > cap) {
            records.removeAt(records.lastIndex)
        }
        return true
    }

    fun entriesForProfile(profileId: String): List<ClosedTabRecord> =
        records.filter { it.profileId == profileId }

    fun remove(recordId: String): ClosedTabRecord? {
        val index = records.indexOfFirst { it.id == recordId }
        if (index < 0) return null
        return records.removeAt(index)
    }

    fun clearProfile(profileId: String) {
        records.removeAll { it.profileId == profileId }
    }

    fun clearAll() {
        records.clear()
    }

    companion object {
        const val MAX_ENTRIES = 20
    }
}
