package dev.sk2andy.materialbrowser.browser.safety.ota

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.sk2andy.materialbrowser.browser.safety.ThreatHostList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

public class SignedListOtaWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = SignedListOtaStore.defaultFor(applicationContext)
        val updater = SignedListOtaUpdater(
            store = store,
            onListUpdated = { listId ->
                if (listId == ThreatHostList.LIST_ID) {
                    ThreatHostList.reloadFromOtaIfInitialized(applicationContext)
                }
            },
        )
        val outcomes = updater.updateAll()
        val hasTransientError = outcomes.any { it is OtaUpdateOutcome.NetworkError }
        if (hasTransientError && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private companion object {
        const val MAX_RETRY_ATTEMPTS = 3
    }
}

internal object SignedListOtaScheduler {
    const val UNIQUE_WORK_NAME = "vola_signed_list_ota"
    private val scheduled = AtomicBoolean(false)

    fun scheduleIfNeeded(context: Context) {
        if (!scheduled.compareAndSet(false, true)) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<SignedListOtaWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        runCatching {
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
