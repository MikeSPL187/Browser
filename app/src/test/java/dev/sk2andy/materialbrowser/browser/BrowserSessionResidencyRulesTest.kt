package dev.sk2andy.materialbrowser.browser

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionResidencyRulesTest {
    @Test
    fun `oldest unprotected residents are evicted first`() {
        val evictions = BrowserSessionResidencyRules.evictionOrder(
            residentTabIds = setOf("first", "second", "third", "selected"),
            accessOrder = mapOf(
                "first" to 1L,
                "second" to 2L,
                "third" to 3L,
                "selected" to 4L,
            ),
            protectedTabIds = setOf("selected"),
            limit = 2,
        )

        assertEquals(listOf("first", "second"), evictions)
    }

    @Test
    fun `protected residents may temporarily exceed limit`() {
        val evictions = BrowserSessionResidencyRules.evictionOrder(
            residentTabIds = setOf("selected", "audio", "preview"),
            accessOrder = mapOf("selected" to 1L, "audio" to 2L, "preview" to 3L),
            protectedTabIds = setOf("selected", "audio", "preview"),
            limit = 1,
        )

        assertEquals(emptyList<String>(), evictions)
    }

    @Test
    fun `missing access order is oldest with deterministic tie break`() {
        val evictions = BrowserSessionResidencyRules.evictionOrder(
            residentTabIds = setOf("z", "a", "recent"),
            accessOrder = mapOf("recent" to 1L),
            protectedTabIds = emptySet(),
            limit = 1,
        )

        assertEquals(listOf("a", "z"), evictions)
    }

    @Test
    fun `limit is normalized to supported bounds`() {
        assertEquals(BrowserSessionResidencyRules.MIN_LIMIT, BrowserSessionResidencyRules.normalizedLimit(-1))
        assertEquals(
            BrowserSessionResidencyRules.MAX_LIMIT,
            BrowserSessionResidencyRules.normalizedLimit(Int.MAX_VALUE),
        )
    }

    @Test
    fun `memory warnings ask for fewer live sessions without changing the setting`() {
        assertEquals(3, BrowserSessionResidencyRules.pressureLimit(level = 10, limit = 10))
        assertEquals(1, BrowserSessionResidencyRules.pressureLimit(level = 15, limit = 10))
        assertEquals(1, BrowserSessionResidencyRules.pressureLimit(level = 40, limit = 10))
        assertEquals(1, BrowserSessionResidencyRules.pressureLimit(level = 40, limit = 4))
        assertEquals(1, BrowserSessionResidencyRules.pressureLimit(level = 60, limit = 10))
        assertEquals(1, BrowserSessionResidencyRules.pressureLimit(level = 80, limit = 10))
    }

    @Test
    fun `hiding the interface or a mild warning trims nothing`() {
        assertEquals(null, BrowserSessionResidencyRules.pressureLimit(level = 5, limit = 10))
        assertEquals(null, BrowserSessionResidencyRules.pressureLimit(level = 20, limit = 10))
    }

    @Test
    fun `a setting already at or below the pressure limit is left alone`() {
        assertEquals(null, BrowserSessionResidencyRules.pressureLimit(level = 10, limit = 2))
        assertEquals(null, BrowserSessionResidencyRules.pressureLimit(level = 80, limit = 1))
    }

    @Test
    fun `a critical warning keeps only protected sessions`() {
        val limit = requireNotNull(BrowserSessionResidencyRules.pressureLimit(level = 15, limit = 10))
        val evictions = BrowserSessionResidencyRules.evictionOrder(
            residentTabIds = setOf("selected", "audio", "old", "older"),
            accessOrder = mapOf("older" to 1L, "old" to 2L, "audio" to 3L, "selected" to 4L),
            protectedTabIds = setOf("selected", "audio"),
            limit = limit,
        )

        assertEquals(listOf("older", "old"), evictions)
    }

    @Test
    fun `a session idle for exactly the interval is unloaded and a millisecond less is kept`() {
        val idle = BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS
        val now = 10 * idle

        fun unloads(accessedAt: Long) = BrowserSessionResidencyRules.idleUnloadOrder(
            residentTabIds = setOf("tab"),
            lastAccessMillis = mapOf("tab" to accessedAt),
            protectedTabIds = emptySet(),
            nowMillis = now,
        )

        assertEquals(listOf("tab"), unloads(accessedAt = now - idle))
        assertEquals(emptyList<String>(), unloads(accessedAt = now - idle + 1))
        assertEquals(listOf("tab"), unloads(accessedAt = now - idle - 1))
    }

    @Test
    fun `idle interval is thirty minutes`() {
        assertEquals(30 * 60 * 1000L, BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS)
    }

    @Test
    fun `protected idle sessions are never unloaded`() {
        val unloads = BrowserSessionResidencyRules.idleUnloadOrder(
            residentTabIds = setOf("selected", "audio", "permission", "pip", "idle"),
            lastAccessMillis = mapOf(
                "selected" to 0L,
                "audio" to 0L,
                "permission" to 0L,
                "pip" to 0L,
                "idle" to 0L,
            ),
            protectedTabIds = setOf("selected", "audio", "permission", "pip"),
            nowMillis = BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS * 3,
        )

        assertEquals(listOf("idle"), unloads)
    }

    @Test
    fun `no live sessions means nothing to unload`() {
        val unloads = BrowserSessionResidencyRules.idleUnloadOrder(
            residentTabIds = emptySet(),
            lastAccessMillis = mapOf("closed" to 0L),
            protectedTabIds = emptySet(),
            nowMillis = BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS * 3,
        )

        assertEquals(emptyList<String>(), unloads)
    }

    @Test
    fun `access in the future or unknown access is not idle`() {
        val now = BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS * 3
        val unloads = BrowserSessionResidencyRules.idleUnloadOrder(
            residentTabIds = setOf("future", "unknown"),
            lastAccessMillis = mapOf("future" to now + BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS),
            protectedTabIds = emptySet(),
            nowMillis = now,
        )

        assertEquals(emptyList<String>(), unloads)
    }

    @Test
    fun `idle sessions unload oldest first with deterministic tie break`() {
        val now = BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS * 3
        val unloads = BrowserSessionResidencyRules.idleUnloadOrder(
            residentTabIds = setOf("recent", "middle", "b", "a", "fresh"),
            lastAccessMillis = mapOf(
                "recent" to now - BrowserSessionResidencyRules.IDLE_UNLOAD_MILLIS,
                "middle" to 5L,
                "b" to 1L,
                "a" to 1L,
                "fresh" to now,
            ),
            protectedTabIds = emptySet(),
            nowMillis = now,
        )

        assertEquals(listOf("a", "b", "middle", "recent"), unloads)
    }

    @Test
    fun `visual caches trim on low memory and when UI hides but not on mild warnings`() {
        assertFalse(BrowserSessionResidencyRules.shouldTrimVisualCaches(level = 5))
        assertTrue(BrowserSessionResidencyRules.shouldTrimVisualCaches(level = 10))
        assertTrue(BrowserSessionResidencyRules.shouldTrimVisualCaches(level = 15))
        assertTrue(BrowserSessionResidencyRules.shouldTrimVisualCaches(level = 20))
        assertTrue(BrowserSessionResidencyRules.shouldTrimVisualCaches(level = 80))
    }

    @Test
    fun `default limit is four and adaptive limits scale by memory class and low ram flag`() {
        assertEquals(4, BrowserSessionResidencyRules.DEFAULT_LIMIT)
        assertEquals(2, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 512, isLowRamDevice = true))
        assertEquals(2, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 128, isLowRamDevice = true))
        assertEquals(4, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 128, isLowRamDevice = false))
        assertEquals(4, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 255, isLowRamDevice = false))
        assertEquals(5, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 256, isLowRamDevice = false))
        assertEquals(5, BrowserSessionResidencyRules.adaptiveLimit(memoryClassMb = 512, isLowRamDevice = false))
    }

    @Test
    fun `delayed ui hidden trim schedules down to low memory limit and cancels on foreground start`() {
        val scheduled = mutableListOf<Pair<Runnable, Long>>()
        val removed = mutableListOf<Runnable>()
        val trimmedLimits = mutableListOf<Int>()
        var currentLimit = BrowserSessionResidencyRules.DEFAULT_LIMIT
        val delayedTrim = DelayedUiHiddenTrim(
            postDelayed = { task, delay -> scheduled += task to delay },
            removeCallbacks = { task -> removed += task },
            limit = { currentLimit },
            trim = { target -> trimmedLimits += target },
        )

        // TRIM_MEMORY_UI_HIDDEN (20) does not trim immediately, schedules once at 30s.
        delayedTrim.onTrimMemory(level = 20)
        delayedTrim.onTrimMemory(level = 20)
        assertEquals(emptyList<Int>(), trimmedLimits)
        assertEquals(1, scheduled.size)
        assertEquals(BrowserSessionResidencyRules.UI_HIDDEN_TRIM_DELAY_MILLIS, scheduled.single().second)

        // Returning to foreground (ON_START) cancels the pending trim.
        val task = scheduled.single().first
        delayedTrim.onLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertTrue(removed.isEmpty())
        delayedTrim.onLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(listOf(task), removed)
        task.run()
        assertEquals(emptyList<Int>(), trimmedLimits)

        // Re-hiding and letting the delay expire trims to LOW_MEMORY_LIMIT (3).
        scheduled.clear()
        delayedTrim.onTrimMemory(level = 20)
        assertEquals(1, scheduled.size)
        scheduled.single().first.run()
        assertEquals(listOf(BrowserSessionResidencyRules.LOW_MEMORY_LIMIT), trimmedLimits)

        // Stronger background trim (TRIM_MEMORY_BACKGROUND = 40) cancels any pending delayed trim.
        scheduled.clear()
        removed.clear()
        delayedTrim.onTrimMemory(level = 20)
        assertEquals(1, scheduled.size)
        delayedTrim.onTrimMemory(level = 40)
        assertEquals(listOf(scheduled.single().first), removed)

        // When user limit is already <= LOW_MEMORY_LIMIT, UI_HIDDEN schedules nothing.
        scheduled.clear()
        currentLimit = BrowserSessionResidencyRules.LOW_MEMORY_LIMIT
        assertNull(BrowserSessionResidencyRules.delayedUiHiddenLimit(currentLimit))
        delayedTrim.onTrimMemory(level = 20)
        assertTrue(scheduled.isEmpty())
    }
}
