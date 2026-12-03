package dev.sk2andy.materialbrowser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateRevisionCacheTest {
    @Test
    fun `delete and clear invalidate stale tokens and cached snapshots`() {
        val cache = SessionStateRevisionCache<String>(maxEntries = 4)
        val saveToken = cache.recordSave("tab-1", "state-1")
        assertTrue(cache.isCurrent("tab-1", saveToken))
        assertEquals("state-1", cache.peek("tab-1"))

        val deleteToken = cache.recordDelete("tab-1")
        assertFalse(cache.isCurrent("tab-1", saveToken))
        assertTrue(cache.isCurrent("tab-1", deleteToken))
        assertNull(cache.peek("tab-1"))

        val loadToken = cache.currentToken("tab-2")
        cache.recordClear()
        assertFalse(cache.recordLoaded("tab-2", loadToken, "stale-state"))
        assertNull(cache.peek("tab-2"))
    }

    @Test
    fun `lru cache evicts oldest unused entry and prune removes invalid ids`() {
        val cache = SessionStateRevisionCache<String>(maxEntries = 2)
        cache.recordSave("tab-1", "s1")
        cache.recordSave("tab-2", "s2")
        // Access tab-1 so tab-2 becomes least recently used.
        assertEquals("s1", cache.peek("tab-1"))

        cache.recordSave("tab-3", "s3")
        assertEquals("s1", cache.peek("tab-1"))
        assertNull(cache.peek("tab-2"))
        assertEquals("s3", cache.peek("tab-3"))

        cache.recordPrune(setOf("tab-3"))
        assertNull(cache.peek("tab-1"))
        assertEquals("s3", cache.peek("tab-3"))
    }

    @Test
    fun `async load result populates cache only when revision is still current`() {
        val cache = SessionStateRevisionCache<String>(maxEntries = 4)
        val token = cache.currentToken("tab-a")
        assertTrue(cache.recordLoaded("tab-a", token, "loaded-state"))
        assertEquals("loaded-state", cache.peek("tab-a"))

        val staleToken = cache.currentToken("tab-b")
        cache.recordSave("tab-b", "newer-state")
        assertFalse(cache.recordLoaded("tab-b", staleToken, "older-state"))
        assertEquals("newer-state", cache.peek("tab-b"))
    }

    @Test
    fun `recordPrune invalidates in-flight load tokens for removed tabs while keeping valid ones`() {
        val cache = SessionStateRevisionCache<String>(maxEntries = 4)
        val validToken = cache.currentToken("tab-valid")
        val prunedColdToken = cache.currentToken("tab-pruned-cold")
        val savedPrunedToken = cache.recordSave("tab-pruned-saved", "saved")

        cache.recordPrune(setOf("tab-valid"))

        assertTrue(cache.recordLoaded("tab-valid", validToken, "valid-loaded"))
        assertEquals("valid-loaded", cache.peek("tab-valid"))

        assertFalse(cache.isCurrent("tab-pruned-saved", savedPrunedToken))
        assertFalse(cache.recordLoaded("tab-pruned-cold", prunedColdToken, "stale-cold"))
        assertNull(cache.peek("tab-pruned-cold"))
        assertNull(cache.peek("tab-pruned-saved"))
    }
}
