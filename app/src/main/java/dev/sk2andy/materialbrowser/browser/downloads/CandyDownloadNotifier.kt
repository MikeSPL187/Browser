package dev.sk2andy.materialbrowser.browser.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import dev.sk2andy.materialbrowser.DownloadsActivity
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.data.DownloadEntry
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.DownloadStatus
import dev.sk2andy.materialbrowser.hasPostNotificationsPermission
import java.util.concurrent.ConcurrentHashMap

/** Material Expressive progress notifications for Candy-owned download transfers. */
internal class CandyDownloadNotifier(
    context: Context,
    private val canNotifyOverride: (() -> Boolean)? = null,
    private val onForegroundSync: (() -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(NotificationManager::class.java)
    private val accentColor = ContextCompat.getColor(appContext, R.color.candy_notification_accent)

    fun ensureChannel() {
        if (channelEnsured) return
        synchronized(channelLock) {
            if (channelEnsured) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    appContext.getString(R.string.download_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = appContext.getString(R.string.download_notification_channel_description)
                },
            )
            channelEnsured = true
        }
    }

    fun started(transferId: Int) {
        DownloadRuntimeRegistry.entryForTransfer(transferId)?.let { entry ->
            active(transferId, entry)
        }
        syncForeground()
    }

    fun progress(transferId: Int) {
        val entry = DownloadRuntimeRegistry.entryForTransfer(transferId) ?: return
        if (!entry.status.isActive) return
        val progress = progressPercent(entry.bytes, entry.total)
        if (!progressThrottle.shouldNotify(transferId, progress)) return
        active(transferId, entry)
    }

    fun paused(transferId: Int) {
        progressThrottle.clear(transferId)
        DownloadRuntimeRegistry.entryForTransfer(transferId)?.let { entry ->
            active(transferId, entry)
        }
        syncForeground()
    }

    fun complete(
        transferId: Int,
        fileName: String,
        mimeType: String,
        uri: Uri,
    ) {
        progressThrottle.clear(transferId)
        val openIntent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val contentIntent = PendingIntent.getActivity(
            appContext,
            notificationId(transferId),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        post(
            transferId = transferId,
            notification = baseBuilder(fileName)
                .setContentText(appContext.getString(R.string.download_notification_complete))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setOngoing(false)
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .setProgress(0, 0, false)
                .build(),
        )
        syncForeground()
    }

    fun cancel(transferId: Int) {
        progressThrottle.clear(transferId)
        synchronized(notificationLock) {
            pendingNotifications.remove(notificationId(transferId))
            manager.cancel(notificationId(transferId))
        }
        syncForeground()
    }

    fun beginPermissionRequest(): Boolean = synchronized(notificationLock) {
        val now = permissionClock()
        if (permissionRequestPending && !isPermissionRequestExpired(permissionRequestStartedAtMs, now)) {
            false
        } else {
            if (permissionRequestPending) {
                pendingNotifications.clear()
            }
            permissionRequestPending = true
            permissionRequestStartedAtMs = now
            true
        }
    }

    fun onPermissionResult(granted: Boolean) {
        synchronized(notificationLock) {
            permissionRequestPending = false
            permissionRequestStartedAtMs = 0L
            if (!granted || !canNotify()) {
                pendingNotifications.clear()
                return
            }
            pendingNotifications.entries.toList().forEach { (id, notification) ->
                if (runCatching { manager.notify(id, notification) }.isSuccess) {
                    pendingNotifications.remove(id, notification)
                }
            }
        }
    }

    fun reconcileOrphanedActiveNotifications() {
        synchronized(notificationLock) {
            val expectedIds = DownloadRuntimeRegistry.activeTransferIds()
                .mapTo(mutableSetOf(), ::notificationId)
            if (DownloadRuntimeRegistry.hasRunningTransfers()) {
                expectedIds.add(DownloadForegroundService.FOREGROUND_NOTIFICATION_ID)
            }
            pendingNotifications.entries.removeAll { (id, notification) ->
                notification.flags and Notification.FLAG_ONGOING_EVENT != 0 && id !in expectedIds
            }
            manager.activeNotifications
                .filter { active ->
                    active.notification.channelId == CHANNEL_ID &&
                        active.notification.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                        active.id !in expectedIds
                }
                .forEach { active -> manager.cancel(active.id) }
        }
    }

    internal fun active(transferId: Int, entry: DownloadEntry) {
        if (!entry.status.isActive) return
        val progress = progressPercent(entry.bytes, entry.total)
        val progressStyle = NotificationCompat.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressIndeterminate(progress == null)
            .addProgressSegment(
                NotificationCompat.ProgressStyle.Segment(PROGRESS_MAX).setColor(accentColor),
            )
        if (progress != null) {
            progressStyle
                .setProgress(progress)
                .setProgressTrackerIcon(
                    IconCompat.createWithResource(appContext, R.drawable.ic_reader_download),
                )
        }
        val builder = baseBuilder(entry.name)
            .setContentText(statusText(entry, progress))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openDownloadsIntent(transferId))
            .setOngoing(true)
            .setAutoCancel(false)
            .setColorized(true)
            .setStyle(progressStyle)
        if (progress == null) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(PROGRESS_MAX, progress, false)
        }
        if (entry.supportsPause) {
            val paused = entry.status == DownloadStatus.Paused
            builder.addAction(
                if (paused) R.drawable.ic_media_playback else R.drawable.ic_reader_pause,
                appContext.getString(if (paused) R.string.downloads_resume else R.string.downloads_pause),
                controlIntent(transferId, ACTION_TOGGLE_PAUSE),
            )
        }
        if (entry.supportsCancel) {
            builder.addAction(
                R.drawable.ic_reader_stop,
                appContext.getString(R.string.action_cancel),
                controlIntent(transferId, ACTION_CANCEL),
            )
        }
        post(transferId, builder.build())
    }

    private fun baseBuilder(fileName: String): NotificationCompat.Builder {
        ensureChannel()
        return NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_reader_download)
            .setContentTitle(fileName)
            .setColor(accentColor)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
    }

    private fun statusText(entry: DownloadEntry, progress: Int?): String {
        val received = Formatter.formatShortFileSize(appContext, entry.bytes.coerceAtLeast(0L))
        val total = entry.total.takeIf { it > 0L }?.let { Formatter.formatShortFileSize(appContext, it) }
        return when {
            entry.status == DownloadStatus.Paused && total != null -> appContext.getString(
                R.string.download_notification_paused,
                received,
                total,
            )
            entry.status == DownloadStatus.Paused -> appContext.getString(
                R.string.download_notification_paused_unknown,
                received,
            )
            total != null && progress != null -> appContext.getString(
                R.string.download_notification_running,
                received,
                total,
                progress,
            )
            else -> appContext.getString(R.string.download_notification_running_unknown, received)
        }
    }

    private fun openDownloadsIntent(transferId: Int): PendingIntent = PendingIntent.getActivity(
        appContext,
        notificationId(transferId),
        Intent(appContext, DownloadsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun controlIntent(transferId: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
        appContext,
        notificationId(transferId) xor action.hashCode(),
        Intent(appContext, CandyDownloadNotificationReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_TRANSFER_ID, transferId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun post(transferId: Int, notification: Notification) {
        val id = notificationId(transferId)
        synchronized(notificationLock) {
            expireAbandonedPermissionRequestLocked(permissionClock())
            if (!canNotify()) {
                if (permissionRequestPending) {
                    enqueuePendingNotificationLocked(id, notification)
                } else {
                    pendingNotifications.remove(id)
                }
                return
            }
            if (runCatching { manager.notify(id, notification) }.isSuccess) {
                pendingNotifications.remove(id)
            } else if (permissionRequestPending) {
                enqueuePendingNotificationLocked(id, notification)
            }
        }
    }

    private fun syncForeground() {
        onForegroundSync?.invoke() ?: DownloadForegroundServiceSync.sync(appContext)
    }

    private fun canNotify(): Boolean {
        canNotifyOverride?.let { return it() }
        return appContext.hasPostNotificationsPermission() && manager.areNotificationsEnabled()
    }

    internal class ProgressThrottle(
        private val throttleMillis: Long = PROGRESS_THROTTLE_MILLIS,
        private val nowMillis: () -> Long,
    ) {
        private val lastNotifiedAtMs = ConcurrentHashMap<Int, Long>()

        fun shouldNotify(transferId: Int, progressPercent: Int?): Boolean {
            val now = nowMillis()
            if (progressPercent == PROGRESS_MAX) {
                lastNotifiedAtMs[transferId] = now
                return true
            }
            var allowed = false
            lastNotifiedAtMs.compute(transferId) { _, previous ->
                if (previous == null || now - previous >= throttleMillis) {
                    allowed = true
                    now
                } else {
                    previous
                }
            }
            return allowed
        }

        fun clear(transferId: Int) {
            lastNotifiedAtMs.remove(transferId)
        }
    }

    internal companion object {
        const val CHANNEL_ID = "candy_downloads"
        const val ACTION_CANCEL = "dev.sk2andy.materialbrowser.action.CANCEL_DOWNLOAD"
        const val ACTION_TOGGLE_PAUSE = "dev.sk2andy.materialbrowser.action.TOGGLE_DOWNLOAD_PAUSE"
        const val EXTRA_TRANSFER_ID = "download_transfer_id"
        internal const val PROGRESS_THROTTLE_MILLIS = 400L
        internal const val PERMISSION_REQUEST_TIMEOUT_MILLIS = 60_000L
        internal const val MAX_PENDING_NOTIFICATIONS = 32
        private const val PROGRESS_MAX = 100
        private const val NOTIFICATION_ID_NAMESPACE = 0x40000000
        private val channelLock = Any()
        @Volatile
        private var channelEnsured = false
        private val progressThrottle = ProgressThrottle(
            throttleMillis = PROGRESS_THROTTLE_MILLIS,
            nowMillis = SystemClock::elapsedRealtime,
        )
        private val notificationLock = Any()
        private val pendingNotifications = LinkedHashMap<Int, Notification>()
        private var permissionRequestPending = false
        private var permissionRequestStartedAtMs = 0L
        internal var permissionClock: () -> Long = SystemClock::elapsedRealtime

        internal fun isPermissionRequestExpired(startedAtMs: Long, nowMs: Long): Boolean =
            startedAtMs <= 0L || nowMs - startedAtMs >= PERMISSION_REQUEST_TIMEOUT_MILLIS

        private fun expireAbandonedPermissionRequestLocked(nowMs: Long) {
            if (permissionRequestPending && isPermissionRequestExpired(permissionRequestStartedAtMs, nowMs)) {
                permissionRequestPending = false
                permissionRequestStartedAtMs = 0L
                pendingNotifications.clear()
            }
        }

        private fun enqueuePendingNotificationLocked(id: Int, notification: Notification) {
            pendingNotifications.remove(id)
            while (pendingNotifications.size >= MAX_PENDING_NOTIFICATIONS) {
                val oldestKey = pendingNotifications.keys.firstOrNull() ?: break
                pendingNotifications.remove(oldestKey)
            }
            pendingNotifications[id] = notification
        }

        internal fun notificationId(transferId: Int): Int =
            NOTIFICATION_ID_NAMESPACE or (transferId and 0x3fffffff)

        internal fun progressPercent(received: Long, total: Long): Int? {
            if (total <= 0L) return null
            return ((received.coerceIn(0L, total).toDouble() / total.toDouble()) * PROGRESS_MAX)
                .toInt()
                .coerceIn(0, PROGRESS_MAX)
        }
    }
}

internal class CandyDownloadNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val transferId = intent.getIntExtra(CandyDownloadNotifier.EXTRA_TRANSFER_ID, 0)
            .takeIf { it > 0 }
            ?: return
        when (intent.action) {
            CandyDownloadNotifier.ACTION_CANCEL -> {
                if (!DownloadRuntimeRegistry.cancelTransfer(transferId)) {
                    val notifier = CandyDownloadNotifier(context)
                    notifier.cancel(transferId)
                    notifier.reconcileOrphanedActiveNotifications()
                }
            }
            CandyDownloadNotifier.ACTION_TOGGLE_PAUSE -> {
                if (!DownloadRuntimeRegistry.togglePauseTransfer(transferId)) {
                    CandyDownloadNotifier(context).reconcileOrphanedActiveNotifications()
                }
            }
        }
    }
}
