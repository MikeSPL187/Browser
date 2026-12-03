package dev.sk2andy.materialbrowser.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.sk2andy.materialbrowser.AppDataTransferContract
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.MAX_TABS

class SnoozeScheduler(context: Context) {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)

    fun schedule(tabs: List<SnoozedTab>, nowMillis: Long = System.currentTimeMillis()) {
        synchronized(ALARM_LOCK) {
            val operation = wakeOperation(appContext)
            alarmManager.cancel(operation)
            val nextWakeAt = SnoozeScheduleRules.nextTriggerAt(tabs, nowMillis)
            if (nextWakeAt == null) {
                Log.i(LOG_TAG, "Alarm cleared; pending=0")
                return
            }
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextWakeAt, operation)
            Log.i(LOG_TAG, "Inexact alarm scheduled; pending=${tabs.size}; triggerAt=$nextWakeAt")
        }
    }

    /**
     * Comes back later without reading the stores: during a data transfer or browsing-data clear
     * the stores/in-memory tabs are in flux and the fired alarm is spent, so without this a due
     * tab would wait for the next start (M-06).
     */
    fun retryLater(nowMillis: Long = System.currentTimeMillis()) {
        synchronized(ALARM_LOCK) {
            val triggerAt = SnoozeScheduleRules.retryAt(nowMillis)
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, wakeOperation(appContext))
            Log.i(LOG_TAG, "Retry scheduled while deferred; triggerAt=$triggerAt")
        }
    }

    companion object {
        internal const val ACTION_WAKE = "dev.sk2andy.materialbrowser.action.WAKE_SNOOZED_TABS"
        private const val REQUEST_CODE = 50_071
        internal const val LOG_TAG = "CandySnooze"
        private val ALARM_LOCK = Any()

        private fun wakeOperation(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, SnoozeAlarmReceiver::class.java).setAction(ACTION_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

internal object SnoozeScheduleRules {
    private const val OVERDUE_RETRY_DELAY_MILLIS = 15 * 60 * 1_000L

    fun nextTriggerAt(tabs: List<SnoozedTab>, nowMillis: Long): Long? {
        val earliest = tabs.filterNot(SnoozedTab::isArchived)
            .minOfOrNull(SnoozedTab::wakeAtMillis) ?: return null
        return if (earliest > nowMillis) earliest else retryAt(nowMillis)
    }

    fun retryAt(nowMillis: Long): Long = nowMillis + OVERDUE_RETRY_DELAY_MILLIS
}

class SnoozeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val supportedAction = intent.action == SnoozeScheduler.ACTION_WAKE ||
            intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED
        if (!supportedAction) return
        val nowMillis = System.currentTimeMillis()
        if (
            AppDataTransferLock.isActive(context) ||
            AppDataArchiveRestore.hasInterruptedRestore(
                AppDataTransferContract.restoreRecoveryMarker(context),
            )
        ) {
            SnoozeScheduler(context).retryLater(nowMillis)
            return
        }
        Log.i(SnoozeScheduler.LOG_TAG, "Receiver action=${intent.action}; now=$nowMillis")
        // Reading and writing the session (tens of kilobytes) stays off the main thread (M-07).
        val appContext = context.applicationContext
        val result = goAsync()
        val finishBackground: (Boolean) -> Unit = { handledByApp ->
            receiverExecutor.execute {
                try {
                    if (!handledByApp) {
                        SnoozeRestoreCoordinator.restoreDue(appContext, nowMillis)
                        SnoozeScheduler(appContext).schedule(SnoozedTabStore(appContext).load(), nowMillis)
                    }
                } finally {
                    result.finish()
                }
            }
        }
        // A running browser restores and reschedules on its own thread; fall back if destroyed.
        if (!SnoozeRuntimeRegistry.restoreDue(nowMillis, finishBackground)) {
            finishBackground(false)
        }
    }

    private companion object {
        val receiverExecutor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
    }
}

internal object SnoozeRuntimeRegistry {
    @Volatile
    private var callback: ((Long, (Boolean) -> Unit) -> Unit)? = null

    fun register(callback: (Long, (Boolean) -> Unit) -> Unit) {
        this.callback = callback
    }

    fun unregister(callback: (Long, (Boolean) -> Unit) -> Unit) {
        if (this.callback === callback) this.callback = null
    }

    fun restoreDue(nowMillis: Long, onHandled: (Boolean) -> Unit): Boolean {
        val activeCallback = callback ?: return false
        activeCallback(nowMillis, onHandled)
        return true
    }
}

internal object SnoozeRestoreCoordinator {
    @Synchronized
    fun restoreDue(context: Context, nowMillis: Long) {
        val snoozedStore = SnoozedTabStore(context)
        val snoozed = snoozedStore.load()
        if (snoozed.none { it.wakeAtMillis <= nowMillis }) return
        val sessionStore = BrowserSessionStore.getInstance(context)
        val storedProfiles = sessionStore.loadStoredProfiles()
        val profiles = storedProfiles.profiles
        val activeProfileId = storedProfiles.activeProfileId
        val (tabs, selectedTabId) = sessionStore.loadTabs(nowMillis)
        val result = SnoozeRestoreRules.restoreDue(
            tabs = tabs,
            snoozedTabs = snoozed,
            profiles = profiles,
            activeProfileId = activeProfileId,
            nowMillis = nowMillis,
            maxTabs = MAX_TABS,
            storedProfilesUnreadable = storedProfiles.hasUnreadableEntries,
        )
        if (result.completedTabIds.isEmpty()) return
        val selection = selectedTabId?.takeIf { selected -> result.tabs.any { it.id == selected } }
            ?: result.tabs.firstOrNull { it.profileId == activeProfileId }?.id
            ?: result.tabs.firstOrNull()?.id
            ?: return
        val remaining = snoozed.filterNot { it.tab.id in result.completedTabIds }
        if (sessionStore.saveTabsAndSnoozedImmediately(result.tabs, selection, remaining)) {
            val notificationTabs = restoredNotificationTabs(
                tabs = result.tabs,
                restoredTabIds = result.restoredTabIds,
                profiles = profiles,
                profilesEnabled = sessionStore.loadProfilesEnabled(),
            )
            if (notificationTabs.isNotEmpty()) {
                SnoozeWakeNotifier(context).notifyRestored(notificationTabs)
            }
            Log.i(
                SnoozeScheduler.LOG_TAG,
                "Background restore completed=${result.completedTabIds.size}",
            )
        }
    }

    /**
     * The restored tabs whose title and URL may appear in a wake notification: never a tab of a
     * protected workspace (it shows on the lock screen), and with workspaces turned off only the
     * tabs of the first one, the only workspace the person can see.
     */
    internal fun restoredNotificationTabs(
        tabs: List<BrowserTab>,
        restoredTabIds: Set<String>,
        profiles: List<BrowserProfile>,
        profilesEnabled: Boolean = true,
    ): List<BrowserTab> {
        val protectedProfileIds = profiles.asSequence()
            .filter { profile -> profile.protection != null }
            .mapTo(hashSetOf(), BrowserProfile::id)
        val firstProfileId = profiles.firstOrNull()?.id
        return tabs.filter { tab ->
            tab.id in restoredTabIds && tab.profileId !in protectedProfileIds &&
                (profilesEnabled || tab.profileId == firstProfileId)
        }
    }
}
