/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedTabsHistoryTest {
    @Test
    fun `excludes private and blank tabs`() {
        val history = ClosedTabsHistory()
        assertFalse(history.record("1", "https://secret.example", "Secret", "p1", isPrivate = true, closedAtMillis = 1L))
        assertFalse(history.record("2", BLANK_URL, "New Tab", "p1", isPrivate = false, closedAtMillis = 2L))
        assertFalse(history.record("3", "   ", "Blank", "p1", isPrivate = false, closedAtMillis = 3L))
        assertTrue(history.entries.isEmpty())
    }

    @Test
    fun `caps entries at 20 and evicts oldest first`() {
        val history = ClosedTabsHistory()
        repeat(25) { index ->
            assertTrue(
                history.record(
                    id = "tab-$index",
                    url = "https://site-$index.example",
                    title = "Site $index",
                    profileId = "p1",
                    isPrivate = false,
                    closedAtMillis = index.toLong(),
                ),
            )
        }
        assertEquals(ClosedTabsHistory.MAX_ENTRIES, history.entries.size)
        assertEquals("tab-24", history.entries.first().id)
        assertEquals("tab-5", history.entries.last().id)
    }

    @Test
    fun `deduplicates same url per profile and scopes entries by profile`() {
        val history = ClosedTabsHistory()
        history.record("1", "https://a.example", "A old", "p1", isPrivate = false, closedAtMillis = 1L)
        history.record("2", "https://b.example", "B", "p2", isPrivate = false, closedAtMillis = 2L)
        history.record("3", "https://a.example", "A new", "p1", isPrivate = false, closedAtMillis = 3L)

        assertEquals(listOf("3"), history.entriesForProfile("p1").map { it.id })
        assertEquals(listOf("2"), history.entriesForProfile("p2").map { it.id })

        val removed = history.remove("3")
        assertEquals("A new", removed?.title)
        assertNull(history.remove("3"))

        history.clearProfile("p2")
        assertTrue(history.entries.isEmpty())
    }

    @Test
    fun `clearProfile keeps other profiles and clearAll wipes everything`() {
        val history = ClosedTabsHistory()
        history.record("1", "https://a.example", "A", "p1", isPrivate = false, closedAtMillis = 1L)
        history.record("2", "https://b.example", "B", "p2", isPrivate = false, closedAtMillis = 2L)
        history.record("3", "https://c.example", "C", "p3", isPrivate = false, closedAtMillis = 3L)

        history.clearProfile("p2")
        assertEquals(listOf("3", "1"), history.entries.map { it.id })
        assertTrue(history.entriesForProfile("p2").isEmpty())

        history.clearAll()
        assertTrue(history.entries.isEmpty())
    }
}
