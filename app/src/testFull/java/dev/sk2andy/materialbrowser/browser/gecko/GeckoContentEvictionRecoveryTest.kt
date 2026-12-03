package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.engine.EvictionKillAction
import dev.sk2andy.materialbrowser.browser.engine.EvictionRestorePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoContentEvictionRecoveryTest {
    @Test
    fun `background kill marks evicted and recovers on activation`() {
        val recovery = GeckoContentEvictionRecovery()

        assertFalse(recovery.isEvicted)
        assertFalse(recovery.onActivated())

        assertEquals(EvictionKillAction.MarkEvicted, recovery.onKilled(active = false, nowElapsedMillis = 1_000L))
        assertTrue(recovery.isEvicted)

        assertTrue(recovery.onActivated())
        assertFalse(recovery.isEvicted)
        assertFalse(recovery.onActivated())
    }

    @Test
    fun `active kills recover immediately until OOM loop threshold escalates to crash`() {
        val recovery = GeckoContentEvictionRecovery()

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 1_000L))
        assertTrue(recovery.isEvicted)
        assertTrue(recovery.onActivated())

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 4_000L))
        assertTrue(recovery.isEvicted)
        assertTrue(recovery.onActivated())

        assertEquals(EvictionKillAction.EscalateToCrash, recovery.onKilled(active = true, nowElapsedMillis = 9_000L))
        assertFalse(recovery.isEvicted)
    }

    @Test
    fun `active kills spaced past recovery window and stable loads reset escalation budget`() {
        val recovery = GeckoContentEvictionRecovery(
            maxImmediateActiveRecoveries = 2,
            activeRecoveryWindowMillis = 10_000L,
        )

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 1_000L))
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 2_000L))

        // Past the 10s window from t=1_000L -> oldest entry expires, so t=12_000L still recovers.
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 12_000L))

        // Stable load clears history and eviction state.
        recovery.onRecoveredStableLoad()
        assertFalse(recovery.isEvicted)
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 12_100L))
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 12_200L))

        recovery.onManualLoadOrRestoreStarted()
        assertFalse(recovery.isEvicted)

        recovery.reset()
        assertFalse(recovery.isEvicted)
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 12_300L))
    }

    @Test
    fun `chooseRestorePlan respects strict priority order`() {
        assertEquals(
            EvictionRestorePlan.RestorePendingState,
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = true,
                hasLatestSessionState = true,
                hasPendingFailedRetry = true,
                hasPendingInitialUrl = true,
                fallbackUrl = "https://example.com",
            ),
        )
        assertEquals(
            EvictionRestorePlan.RestoreLatestState,
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = false,
                hasLatestSessionState = true,
                hasPendingFailedRetry = true,
                hasPendingInitialUrl = true,
                fallbackUrl = "https://example.com",
            ),
        )
        assertEquals(
            EvictionRestorePlan.RetryFailedPage,
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = false,
                hasLatestSessionState = false,
                hasPendingFailedRetry = true,
                hasPendingInitialUrl = true,
                fallbackUrl = "https://example.com",
            ),
        )
        assertEquals(
            EvictionRestorePlan.LoadPendingInitialUrl,
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = false,
                hasLatestSessionState = false,
                hasPendingFailedRetry = false,
                hasPendingInitialUrl = true,
                fallbackUrl = "https://example.com",
            ),
        )
        assertEquals(
            EvictionRestorePlan.LoadFallbackUrl("https://example.com"),
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = false,
                hasLatestSessionState = false,
                hasPendingFailedRetry = false,
                hasPendingInitialUrl = false,
                fallbackUrl = "https://example.com",
            ),
        )
        assertEquals(
            EvictionRestorePlan.None,
            GeckoContentEvictionRecovery.chooseRestorePlan(
                hasPendingRestoredState = false,
                hasLatestSessionState = false,
                hasPendingFailedRetry = false,
                hasPendingInitialUrl = false,
                fallbackUrl = "   ",
            ),
        )
    }
}
