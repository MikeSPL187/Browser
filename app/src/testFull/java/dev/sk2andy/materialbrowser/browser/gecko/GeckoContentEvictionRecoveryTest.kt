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
    fun `active kills spaced past recovery window reset escalation budget while stable loads inside window do not`() {
        val recovery = GeckoContentEvictionRecovery(
            maxImmediateActiveRecoveries = 2,
            activeRecoveryWindowMillis = 10_000L,
        )

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 1_000L))
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 2_000L))

        // Past the 10s window from t=1_000L -> oldest entry expires, keeping [2_000L, 11_500L].
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 11_500L))

        // Stable load inside the active recovery window clears isEvicted without wiping OOM-loop timestamps.
        recovery.onRecoveredStableLoad(nowElapsedMillis = 11_600L)
        assertFalse(recovery.isEvicted)
        // Next kill within 10s of t=2_000L (11_800 - 2_000 = 9_800 <= 10_000) is the 3rd active kill -> EscalateToCrash!
        assertEquals(EvictionKillAction.EscalateToCrash, recovery.onKilled(active = true, nowElapsedMillis = 11_800L))
        assertFalse(recovery.isEvicted)

        // Fresh kills followed by a stable load past the window clear the escalation budget.
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 20_000L))
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 21_000L))
        recovery.onRecoveredStableLoad(nowElapsedMillis = 32_000L)
        assertFalse(recovery.isEvicted)
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 32_100L))
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 32_200L))

        // Manual load/restore clears isEvicted while preserving OOM-loop timestamps.
        recovery.onManualLoadOrRestoreStarted()
        assertFalse(recovery.isEvicted)
        assertEquals(EvictionKillAction.EscalateToCrash, recovery.onKilled(active = true, nowElapsedMillis = 32_300L))

        recovery.reset()
        assertFalse(recovery.isEvicted)
        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 32_400L))
    }

    @Test
    fun `repeated load then OOM kill loop within window escalates to crash`() {
        val recovery = GeckoContentEvictionRecovery(
            maxImmediateActiveRecoveries = 2,
            activeRecoveryWindowMillis = 10_000L,
        )

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 1_000L))
        assertTrue(recovery.onActivated())
        recovery.onRecoveredStableLoad(nowElapsedMillis = 2_000L)

        assertEquals(EvictionKillAction.RecoverImmediately, recovery.onKilled(active = true, nowElapsedMillis = 4_000L))
        assertTrue(recovery.onActivated())
        recovery.onRecoveredStableLoad(nowElapsedMillis = 5_000L)

        assertEquals(EvictionKillAction.EscalateToCrash, recovery.onKilled(active = true, nowElapsedMillis = 7_000L))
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
