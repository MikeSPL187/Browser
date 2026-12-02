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
}
