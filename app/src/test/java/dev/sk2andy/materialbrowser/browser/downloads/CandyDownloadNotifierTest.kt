package dev.sk2andy.materialbrowser.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandyDownloadNotifierTest {
    @Test
    fun `progress percent clamps transfer bytes and rejects unknown totals`() {
        assertNull(CandyDownloadNotifier.progressPercent(received = 10L, total = -1L))
        assertNull(CandyDownloadNotifier.progressPercent(received = 10L, total = 0L))
        assertEquals(0, CandyDownloadNotifier.progressPercent(received = -10L, total = 200L))
        assertEquals(50, CandyDownloadNotifier.progressPercent(received = 100L, total = 200L))
        assertEquals(100, CandyDownloadNotifier.progressPercent(received = 300L, total = 200L))
    }

    @Test
    fun `progress throttle passes first update, suppresses within 400ms, and passes after window`() {
        var now = 1_000L
        val throttle = CandyDownloadNotifier.ProgressThrottle(
            throttleMillis = CandyDownloadNotifier.PROGRESS_THROTTLE_MILLIS,
            nowMillis = { now },
        )

        assertTrue(throttle.shouldNotify(transferId = 7, progressPercent = 10))
        now += 100L
        assertFalse(throttle.shouldNotify(transferId = 7, progressPercent = 20))
        now += 299L
        assertFalse(throttle.shouldNotify(transferId = 7, progressPercent = 30))
        now += 1L
        assertTrue(throttle.shouldNotify(transferId = 7, progressPercent = 40))
    }

    @Test
    fun `100 percent bypasses throttling and clear resets window`() {
        var now = 500L
        val throttle = CandyDownloadNotifier.ProgressThrottle(
            throttleMillis = CandyDownloadNotifier.PROGRESS_THROTTLE_MILLIS,
            nowMillis = { now },
        )

        assertTrue(throttle.shouldNotify(transferId = 11, progressPercent = 50))
        now += 50L
        assertFalse(throttle.shouldNotify(transferId = 11, progressPercent = 75))
        assertTrue(throttle.shouldNotify(transferId = 11, progressPercent = 100))

        throttle.clear(transferId = 11)
        now += 10L
        assertTrue(throttle.shouldNotify(transferId = 11, progressPercent = 15))
    }

    @Test
    fun `throttle tracks transfers independently`() {
        var now = 100L
        val throttle = CandyDownloadNotifier.ProgressThrottle(
            throttleMillis = CandyDownloadNotifier.PROGRESS_THROTTLE_MILLIS,
            nowMillis = { now },
        )

        assertTrue(throttle.shouldNotify(transferId = 1, progressPercent = 10))
        assertTrue(throttle.shouldNotify(transferId = 2, progressPercent = 10))
        now += 50L
        assertFalse(throttle.shouldNotify(transferId = 1, progressPercent = 20))
        assertFalse(throttle.shouldNotify(transferId = 2, progressPercent = 20))
    }

    @Test
    fun `transfer notification ids never collide with foreground service notification id`() {
        listOf(0, 1, 42, 0x43414E45, Int.MAX_VALUE).forEach { transferId ->
            assertNotEquals(
                DownloadForegroundService.FOREGROUND_NOTIFICATION_ID,
                CandyDownloadNotifier.notificationId(transferId),
            )
        }
    }

    @Test
    fun `abandoned permission requests expire after timeout window`() {
        assertTrue(CandyDownloadNotifier.isPermissionRequestExpired(startedAtMs = 0L, nowMs = 1_000L))
        assertFalse(
            CandyDownloadNotifier.isPermissionRequestExpired(
                startedAtMs = 1_000L,
                nowMs = 1_000L + CandyDownloadNotifier.PERMISSION_REQUEST_TIMEOUT_MILLIS - 1L,
            ),
        )
        assertTrue(
            CandyDownloadNotifier.isPermissionRequestExpired(
                startedAtMs = 1_000L,
                nowMs = 1_000L + CandyDownloadNotifier.PERMISSION_REQUEST_TIMEOUT_MILLIS,
            ),
        )
    }
}
