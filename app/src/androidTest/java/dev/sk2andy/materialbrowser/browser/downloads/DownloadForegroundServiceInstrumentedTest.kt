package dev.sk2andy.materialbrowser.browser.downloads

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadForegroundServiceInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val createdTransferIds = mutableListOf<Int>()

    @After
    fun tearDown() {
        createdTransferIds.forEach(DownloadRuntimeRegistry::completed)
        createdTransferIds.clear()
        instrumentation.runOnMainSync {
            DownloadForegroundService.sync(context)
        }
        context.stopService(Intent(context, DownloadForegroundService::class.java))
        awaitServiceRunning(expected = false)
    }

    @Test
    fun syncStartsForegroundServiceAndNotificationWhileRunningThenStopsWhenPausedOrCompleted() {
        runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        val transferId = DownloadRuntimeRegistry.nextTransferId().also(createdTransferIds::add)
        DownloadRuntimeRegistry.started(
            id = transferId,
            name = "fgs-fixture.bin",
            source = "https://example.com/fgs-fixture.bin",
            mime = "application/octet-stream",
            total = 1024L,
            startedAt = 10L,
            mediaStoreId = 92_001L,
            cancel = {},
            pause = { true },
            resume = { true },
        )

        instrumentation.runOnMainSync {
            DownloadForegroundService.sync(context)
        }
        awaitServiceRunning(expected = true)
        assertTrue(DownloadForegroundServiceSync.isServiceActive)

        val notificationManager = context.getSystemService(NotificationManager::class.java)
        if (
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        ) {
            awaitCondition {
                notificationManager.activeNotifications.any { active ->
                    active.id == DownloadForegroundService.FOREGROUND_NOTIFICATION_ID &&
                        active.notification.channelId == CandyDownloadNotifier.CHANNEL_ID &&
                        active.notification.flags and Notification.FLAG_ONGOING_EVENT != 0
                }
            }
        }

        // Pausing the only active download drops running count to 0 and stops the FGS.
        DownloadRuntimeRegistry.paused(transferId, paused = true, updatedAt = 20L)
        instrumentation.runOnMainSync {
            DownloadForegroundService.sync(context)
        }
        awaitServiceRunning(expected = false)
        assertFalse(DownloadForegroundServiceSync.isServiceActive)

        // Resuming starts the FGS again, and completion stops it cleanly.
        DownloadRuntimeRegistry.paused(transferId, paused = false, updatedAt = 30L)
        instrumentation.runOnMainSync {
            DownloadForegroundService.sync(context)
        }
        awaitServiceRunning(expected = true)

        DownloadRuntimeRegistry.completed(transferId)
        instrumentation.runOnMainSync {
            DownloadForegroundService.sync(context)
        }
        awaitServiceRunning(expected = false)
        assertFalse(DownloadForegroundServiceSync.isServiceActive)
    }

    @Test
    fun onStartCommandWithZeroRunningDownloadsSatisfiesStartForegroundAndStopsCleanly() {
        assertEquals(0, DownloadRuntimeRegistry.activeRunningTransferCount())
        instrumentation.runOnMainSync {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadForegroundService::class.java),
            )
        }
        awaitServiceRunning(expected = false)
        assertFalse(DownloadForegroundServiceSync.isServiceActive)
    }

    private fun awaitServiceRunning(expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (isServiceRunning() == expected) return
            SystemClock.sleep(50L)
        }
        assertEquals(expected, isServiceRunning())
    }

    private fun awaitCondition(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        while (!predicate() && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50L)
        }
        assertTrue(predicate())
    }

    @Suppress("DEPRECATION")
    private fun isServiceRunning(): Boolean =
        context.getSystemService(ActivityManager::class.java)
            .getRunningServices(Int.MAX_VALUE)
            .any { service ->
                service.service.className == DownloadForegroundService::class.java.name
            }
}
