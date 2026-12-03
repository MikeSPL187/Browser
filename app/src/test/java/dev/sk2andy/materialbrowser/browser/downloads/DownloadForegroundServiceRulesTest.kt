package dev.sk2andy.materialbrowser.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadForegroundServiceRulesTest {
    @Test
    fun `decideAction starts when active downloads appear, updates while running, and stops when none remain`() {
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.StartOrUpdate,
            DownloadForegroundServiceRules.decideAction(runningCount = 1, isServiceRunning = false),
        )
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.StartOrUpdate,
            DownloadForegroundServiceRules.decideAction(runningCount = 2, isServiceRunning = true),
        )
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.Stop,
            DownloadForegroundServiceRules.decideAction(runningCount = 0, isServiceRunning = true),
        )
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.None,
            DownloadForegroundServiceRules.decideAction(runningCount = 0, isServiceRunning = false),
        )
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.None,
            DownloadForegroundServiceRules.decideAction(runningCount = -1, isServiceRunning = false),
        )
    }

    @Test
    fun `onStartCommand with zero running downloads requires startForeground before stopSelf`() {
        assertTrue(DownloadForegroundServiceRules.shouldStopInStartCommand(runningCount = 0))
        assertTrue(DownloadForegroundServiceRules.shouldStopInStartCommand(runningCount = -3))
        assertFalse(DownloadForegroundServiceRules.shouldStopInStartCommand(runningCount = 1))

        assertTrue(
            DownloadForegroundServiceRules.requiresStartForegroundBeforeStop(
                startedAsForegroundIntent = true,
            ),
        )
        assertFalse(
            DownloadForegroundServiceRules.requiresStartForegroundBeforeStop(
                startedAsForegroundIntent = false,
            ),
        )

        assertEquals(0, DownloadForegroundServiceRules.clampActiveCount(-5))
        assertEquals(0, DownloadForegroundServiceRules.clampActiveCount(0))
        assertEquals(3, DownloadForegroundServiceRules.clampActiveCount(3))
    }

    @Test
    fun `decideAction defers stop while initial foreground promotion is pending and tracks service instance`() {
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.None,
            DownloadForegroundServiceRules.decideAction(
                runningCount = 0,
                isServiceRunning = true,
                isForegroundPromotionPending = true,
            ),
        )
        assertEquals(
            DownloadForegroundServiceRules.SyncAction.Stop,
            DownloadForegroundServiceRules.decideAction(
                runningCount = 0,
                isServiceRunning = true,
                isForegroundPromotionPending = false,
            ),
        )

        DownloadForegroundServiceSync.resetForTesting()
        val firstInstance = Any()
        val secondInstance = Any()
        DownloadForegroundServiceSync.onServiceCreated(firstInstance)
        assertTrue(DownloadForegroundServiceSync.isServiceActive)
        DownloadForegroundServiceSync.onServiceCreated(secondInstance)
        // Delayed onDestroy from the prior service instance must NOT clear isServiceActive for the new instance.
        DownloadForegroundServiceSync.onServiceDestroyed(firstInstance)
        assertTrue(DownloadForegroundServiceSync.isServiceActive)
        DownloadForegroundServiceSync.onServiceDestroyed(secondInstance)
        assertFalse(DownloadForegroundServiceSync.isServiceActive)
    }

    @Test
    fun `onForegroundPromoted clears pending flag and returns clamped post-promotion running count`() {
        DownloadForegroundServiceSync.resetForTesting()
        val instance = Any()
        DownloadForegroundServiceSync.onServiceCreated(instance)

        assertEquals(
            0,
            DownloadForegroundServiceSync.onForegroundPromoted(instance) { 0 },
        )
        assertEquals(
            0,
            DownloadForegroundServiceSync.onForegroundPromoted(instance) { -2 },
        )
        assertEquals(
            2,
            DownloadForegroundServiceSync.onForegroundPromoted(instance) { 2 },
        )
        DownloadForegroundServiceSync.onServiceDestroyed(instance)
    }
}
