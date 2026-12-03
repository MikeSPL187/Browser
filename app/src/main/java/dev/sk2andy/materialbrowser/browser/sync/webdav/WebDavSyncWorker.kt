package dev.sk2andy.materialbrowser.browser.sync.webdav

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncFailure
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Guaranteed background push fallback triggered when Vola moves to the background, ensuring
 * pending WebDAV sync state is flushed even if the process is frozen or killed before the
 * in-process push finishes.
 */
public class WebDavSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (AppDataTransferLock.isActive(applicationContext)) {
            return Result.retry()
        }
        val outcome = withTimeoutOrNull(SYNC_TIMEOUT_MILLIS) {
            VolaRemoteSync.syncHeadlessAndAwait(applicationContext)
        }
        if (outcome == null) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
        return when (outcome.failure) {
            null -> Result.success()
            RemoteSyncFailure.Unreachable,
            RemoteSyncFailure.ServerBusy,
            RemoteSyncFailure.ServerError,
            -> if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            RemoteSyncFailure.LoginRejected,
            RemoteSyncFailure.NotHttps,
            RemoteSyncFailure.NotWebDav,
            RemoteSyncFailure.PhraseMismatch,
            RemoteSyncFailure.NewerFormat,
            RemoteSyncFailure.FolderNotFound,
            RemoteSyncFailure.ServerFull,
            RemoteSyncFailure.RemoteDataDeleted,
            RemoteSyncFailure.LocalStorageError,
            RemoteSyncFailure.LocalStorageCorrupted,
            -> Result.failure()
        }
    }

    internal companion object {
        const val UNIQUE_WORK_NAME = "vola_webdav_bg_push"
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val SYNC_TIMEOUT_MILLIS = 90_000L
    }
}
