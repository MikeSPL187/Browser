package dev.sk2andy.materialbrowser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserEngineRestartRulesTest {
    @Test
    fun `only positive foreign main process ids are killed`() {
        assertTrue(BrowserEngineRestartRules.shouldKillMainProcess(mainProcessId = 1001, currentProcessId = 1002))
        assertFalse(BrowserEngineRestartRules.shouldKillMainProcess(mainProcessId = 1002, currentProcessId = 1002))
        assertFalse(BrowserEngineRestartRules.shouldKillMainProcess(mainProcessId = 0, currentProcessId = 1002))
        assertFalse(BrowserEngineRestartRules.shouldKillMainProcess(mainProcessId = -1, currentProcessId = 1002))
    }

    @Test
    fun `polling stops once main process exits or deadline expires`() {
        assertTrue(
            BrowserEngineRestartRules.shouldContinueWaiting(
                mainProcessRunning = true,
                nowUptimeMillis = 500L,
                deadlineUptimeMillis = 1_000L,
            ),
        )
        assertFalse(
            BrowserEngineRestartRules.shouldContinueWaiting(
                mainProcessRunning = false,
                nowUptimeMillis = 500L,
                deadlineUptimeMillis = 1_000L,
            ),
        )
        assertFalse(
            BrowserEngineRestartRules.shouldContinueWaiting(
                mainProcessRunning = true,
                nowUptimeMillis = 1_000L,
                deadlineUptimeMillis = 1_000L,
            ),
        )
    }
}
