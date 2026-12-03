package dev.sk2andy.materialbrowser.browser.downloads

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.sk2andy.materialbrowser.DownloadsActivity
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry

/** Pure-Kotlin lifecycle decision rules for [DownloadForegroundService]. */
internal object DownloadForegroundServiceRules {
    enum class SyncAction {
        StartOrUpdate,
        Stop,
        None,
    }

    fun decideAction(
        runningCount: Int,
        isServiceRunning: Boolean,
        isForegroundPromotionPending: Boolean = false,
    ): SyncAction = when {
        runningCount > 0 -> SyncAction.StartOrUpdate
        isServiceRunning && !isForegroundPromotionPending -> SyncAction.Stop
        else -> SyncAction.None
    }

    fun shouldStopInStartCommand(runningCount: Int): Boolean = runningCount <= 0

    fun requiresStartForegroundBeforeStop(startedAsForegroundIntent: Boolean): Boolean =
        startedAsForegroundIntent

    fun clampActiveCount(runningCount: Int): Int = runningCount.coerceAtLeast(0)
}

/** Coordinates starting and stopping [DownloadForegroundService] from transfer state changes. */
internal object DownloadForegroundServiceSync {
    @Volatile
    var isServiceActive: Boolean = false
        private set

    private var foregroundPromotionPending: Boolean = false
    private var activeServiceInstance: Any? = null

    @Synchronized
    internal fun onServiceCreated(instance: Any) {
        activeServiceInstance = instance
        isServiceActive = true
    }

    @Synchronized
    internal fun onForegroundPromoted(
        instance: Any,
        runningCountProvider: () -> Int = DownloadRuntimeRegistry::activeRunningTransferCount,
    ): Int {
        if (activeServiceInstance === instance) {
            foregroundPromotionPending = false
        }
        return DownloadForegroundServiceRules.clampActiveCount(runningCountProvider())
    }

    @Synchronized
    internal fun onServiceDestroyed(instance: Any) {
        if (activeServiceInstance === instance) {
            activeServiceInstance = null
            isServiceActive = false
            foregroundPromotionPending = false
        }
    }

    @Synchronized
    internal fun resetForTesting() {
        activeServiceInstance = null
        isServiceActive = false
        foregroundPromotionPending = false
    }

    @Synchronized
    fun sync(
        context: Context,
        runningCount: Int? = null,
        startForegroundService: (Context, Int) -> Unit = { appContext, count ->
            val intent = Intent(appContext, DownloadForegroundService::class.java)
                .putExtra(DownloadForegroundService.EXTRA_RUNNING_COUNT, count)
            ContextCompat.startForegroundService(appContext, intent)
        },
        stopService: (Context) -> Unit = { appContext ->
            appContext.stopService(Intent(appContext, DownloadForegroundService::class.java))
        },
    ) {
        val appContext = context.applicationContext
        val resolvedCount = runningCount ?: DownloadRuntimeRegistry.activeRunningTransferCount()
        val clampedCount = DownloadForegroundServiceRules.clampActiveCount(resolvedCount)
        when (
            DownloadForegroundServiceRules.decideAction(
                runningCount = clampedCount,
                isServiceRunning = isServiceActive,
                isForegroundPromotionPending = foregroundPromotionPending,
            )
        ) {
            DownloadForegroundServiceRules.SyncAction.StartOrUpdate -> {
                val wasActive = isServiceActive
                if (runCatching { startForegroundService(appContext, clampedCount) }.isSuccess) {
                    isServiceActive = true
                    if (!wasActive) foregroundPromotionPending = true
                }
            }
            DownloadForegroundServiceRules.SyncAction.Stop -> {
                if (isServiceActive && runCatching { stopService(appContext) }.isSuccess) {
                    isServiceActive = false
                    foregroundPromotionPending = false
                }
            }
            DownloadForegroundServiceRules.SyncAction.None -> Unit
        }
    }
}

/** Foreground service (`dataSync`) keeping active in-app downloads alive in the background. */
class DownloadForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadForegroundServiceSync.onServiceCreated(this)
        CandyDownloadNotifier(this).ensureChannel()
        promoteToForeground(
            DownloadForegroundServiceRules.clampActiveCount(
                DownloadRuntimeRegistry.activeRunningTransferCount(),
            ).coerceAtLeast(1),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initialRunningCount = DownloadForegroundServiceRules.clampActiveCount(
            DownloadRuntimeRegistry.activeRunningTransferCount(),
        )
        // Always satisfy startForeground() before stopping when started via startForegroundService().
        if (DownloadForegroundServiceRules.requiresStartForegroundBeforeStop(true)) {
            promoteToForeground(initialRunningCount)
        }
        val runningCount = DownloadForegroundServiceSync.onForegroundPromoted(this)
        if (DownloadForegroundServiceRules.shouldStopInStartCommand(runningCount)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (runningCount != initialRunningCount) {
            promoteToForeground(runningCount)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleSystemTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleSystemTimeout(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val runningCount = DownloadRuntimeRegistry.activeRunningTransferCount()
        if (DownloadForegroundServiceRules.shouldStopInStartCommand(runningCount)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            sync(this)
        }
    }

    override fun onDestroy() {
        DownloadForegroundServiceSync.onServiceDestroyed(this)
        super.onDestroy()
    }

    private fun handleSystemTimeout(startId: Int) {
        DownloadRuntimeRegistry.pausableRunningTransferIds().forEach { transferId ->
            DownloadRuntimeRegistry.pauseTransfer(transferId)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun promoteToForeground(runningCount: Int) {
        val title = if (runningCount > 0) {
            resources.getQuantityString(
                R.plurals.download_service_active_title,
                runningCount,
                runningCount,
            )
        } else {
            getString(R.string.download_service_fallback_title)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            FOREGROUND_NOTIFICATION_ID,
            Intent(this, DownloadsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CandyDownloadNotifier.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_reader_download)
            .setContentTitle(title)
            .setContentText(getString(R.string.download_service_active_summary))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(contentIntent)
            .build()
        ServiceCompat.startForeground(
            this,
            FOREGROUND_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    internal companion object {
        const val FOREGROUND_NOTIFICATION_ID = 0x33414E45
        const val EXTRA_RUNNING_COUNT = "running_count"

        fun sync(context: Context) = DownloadForegroundServiceSync.sync(context)
    }
}
