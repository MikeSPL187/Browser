package dev.sk2andy.materialbrowser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.sk2andy.materialbrowser.browser.systemwebview.currentSystemWebViewIdentity
import dev.sk2andy.materialbrowser.data.AppDataArchiveCodec
import dev.sk2andy.materialbrowser.data.AppDataArchiveManifest
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestore
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestoreException
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestoreFailure
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestoreResult
import dev.sk2andy.materialbrowser.data.AppDataArchiveRules
import dev.sk2andy.materialbrowser.data.AppDataArchiveStaging
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.AppDataTransferProcessInspector
import dev.sk2andy.materialbrowser.data.RecallRepository
import dev.sk2andy.materialbrowser.ui.AppDataTransferStatus
import dev.sk2andy.materialbrowser.ui.AppDataTransferStatusState
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import dev.sk2andy.materialbrowser.browser.engine.engineFlavor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal object AppDataTransferContract {
    const val RESULT_EXTRA = "app_data_transfer_result"
    const val RESULT_EXPORTED = "exported"
    const val RESULT_IMPORTED = "imported"
    const val RESULT_EXPORT_FAILED = "export_failed"
    const val RESULT_IMPORT_FAILED = "import_failed"
    const val RESULT_IMPORT_RECOVERED = "import_recovered"
    const val STAGING_DIRECTORY_NAME = "app_data_archive_staging"
    const val RESTORE_MARKER_FILE_NAME = "app_data_restore_pending.json"
    const val LOCK_TOKEN_EXTRA = "app_data_transfer_lock_token"

    fun exportIntent(
        context: Context,
        destination: Uri,
        mainProcessId: Int,
        lockToken: String,
    ): Intent =
        Intent(context, AppDataTransferActivity::class.java)
            .setAction(ACTION_EXPORT)
            .setData(destination)
            .putExtra(EXTRA_MAIN_PROCESS_ID, mainProcessId)
            .putExtra(LOCK_TOKEN_EXTRA, lockToken)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    fun importIntent(
        context: Context,
        stagedFileName: String,
        mainProcessId: Int,
        lockToken: String,
    ): Intent =
        Intent(context, AppDataTransferActivity::class.java)
            .setAction(ACTION_IMPORT)
            .putExtra(EXTRA_STAGED_FILE_NAME, stagedFileName)
            .putExtra(EXTRA_MAIN_PROCESS_ID, mainProcessId)
            .putExtra(LOCK_TOKEN_EXTRA, lockToken)

    fun recoveryIntent(context: Context, mainProcessId: Int, lockToken: String): Intent =
        Intent(context, AppDataTransferActivity::class.java)
            .setAction(ACTION_RECOVER)
            .putExtra(EXTRA_MAIN_PROCESS_ID, mainProcessId)
            .putExtra(LOCK_TOKEN_EXTRA, lockToken)

    fun transferStateDirectory(context: Context): File =
        File(context.applicationInfo.dataDir, AppDataArchiveRules.TRANSFER_STATE_DIRECTORY_NAME)

    fun restoreRecoveryMarker(context: Context): File =
        File(transferStateDirectory(context), RESTORE_MARKER_FILE_NAME)

    internal const val ACTION_EXPORT =
        "dev.sk2andy.materialbrowser.action.EXPORT_APP_DATA"
    internal const val ACTION_IMPORT =
        "dev.sk2andy.materialbrowser.action.IMPORT_APP_DATA"
    internal const val ACTION_RECOVER =
        "dev.sk2andy.materialbrowser.action.RECOVER_APP_DATA_IMPORT"
    internal const val EXTRA_MAIN_PROCESS_ID = "main_process_id"
    internal const val EXTRA_STAGED_FILE_NAME = "staged_file_name"
}

/** Engine identity recorded with an archive so restore can reject incompatible Gecko state. */
internal fun currentBrowserEngineIdentity(): String =
    if (BuildConfig.SYSTEM_WEBVIEW_ONLY) {
        currentSystemWebViewIdentity()
    } else {
        engineFlavor.runtimeIdentity() ?: currentSystemWebViewIdentity()
    }

class AppDataTransferActivity : ComponentActivity() {
    private var status by mutableStateOf(transferState.value.status)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Back must not interrupt a running transfer, but unlocks once recovery fails.
        val backCallback = object : OnBackPressedCallback(!transferState.value.status.failed) {
            override fun handleOnBackPressed() = Unit
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        setContent { AppDataTransferStatus(status) }

        lifecycleScope.launch {
            transferState.collect { current ->
                status = current.status
                backCallback.isEnabled = !current.status.failed
                val restartResult = current.restartResult
                if (restartResult != null && !isFinishing && !isDestroyed) {
                    transferState.value = TransferSessionState()
                    restartMain(restartResult)
                }
            }
        }

        // Recreated while the transfer runs or shows a terminal recovery error: reconnect to the
        // live companion state without starting a duplicate worker or claiming a released lock.
        val initialState = transferState.value
        if (savedInstanceState == null &&
            initialState.terminalFailed &&
            !initialState.running &&
            initialState.restartResult == null
        ) {
            transferState.value = TransferSessionState()
        }
        val currentState = transferState.value
        if (currentState.running || currentState.terminalFailed || currentState.restartResult != null) {
            return
        }
        var request = requestFrom(intent)
        if (request == null) {
            finishAndRemoveTask()
            return
        }
        val lockToken = intent.getStringExtra(AppDataTransferContract.LOCK_TOKEN_EXTRA)
        if (lockToken == null || !AppDataTransferLock.claim(
                context = this,
                token = lockToken,
                expectedProcessId = request.mainProcessId,
                processId = Process.myPid(),
            )
        ) {
            finishAndRemoveTask()
            return
        }
        if (AppDataArchiveRestore.hasInterruptedRestore(restoreRecoveryMarker(this))) {
            request = TransferRequest.Recover(request.mainProcessId)
        }
        val initialStatus = AppDataTransferStatusState(
            message = when (request) {
                is TransferRequest.Export -> R.string.data_archive_export_progress
                is TransferRequest.Import,
                is TransferRequest.Recover,
                -> R.string.data_archive_restore_progress
            },
            export = request is TransferRequest.Export,
        )
        transferState.value = TransferSessionState(
            status = initialStatus,
            running = true,
        )
        val appContext = applicationContext
        val activeRequest = request
        Thread {
            runTransfer(appContext, activeRequest, lockToken, initialStatus)
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !isChangingConfigurations && !transferState.value.running) {
            transferState.value = TransferSessionState()
        }
    }

    private fun requestFrom(intent: Intent): TransferRequest? {
        val processId = intent.getIntExtra(AppDataTransferContract.EXTRA_MAIN_PROCESS_ID, -1)
        return when (intent.action) {
            AppDataTransferContract.ACTION_EXPORT -> intent.data?.let { destination ->
                TransferRequest.Export(destination, processId)
            }

            AppDataTransferContract.ACTION_IMPORT ->
                intent.getStringExtra(AppDataTransferContract.EXTRA_STAGED_FILE_NAME)
                    ?.let { fileName -> TransferRequest.Import(fileName, processId) }

            AppDataTransferContract.ACTION_RECOVER -> TransferRequest.Recover(processId)

            else -> null
        }
    }

    private fun restartMain(result: String) {
        startActivity(
            Intent.makeRestartActivityTask(componentNameForMain()).putExtra(
                AppDataTransferContract.RESULT_EXTRA,
                result,
            ),
        )
        finishAndRemoveTask()
    }

    private fun componentNameForMain() = android.content.ComponentName(this, MainActivity::class.java)

    internal sealed interface TransferRequest {
        val mainProcessId: Int

        data class Export(
            val destination: Uri,
            override val mainProcessId: Int,
        ) : TransferRequest

        data class Import(
            val stagedFileName: String,
            override val mainProcessId: Int,
        ) : TransferRequest

        data class Recover(
            override val mainProcessId: Int,
        ) : TransferRequest
    }

    private data class TransferSessionState(
        val status: AppDataTransferStatusState = AppDataTransferStatusState(
            R.string.data_archive_restore_progress,
            export = false,
        ),
        val running: Boolean = false,
        val terminalFailed: Boolean = false,
        val restartResult: String? = null,
    )

    internal companion object {
        private val transferState = MutableStateFlow(TransferSessionState())

        private fun runTransfer(
            appContext: Context,
            request: TransferRequest,
            lockToken: String,
            initialStatus: AppDataTransferStatusState,
        ) {
            waitForMainActivityToStop()
            val attempt = runCatching {
                stopMainProcess(
                    processId = request.mainProcessId,
                    packageName = appContext.packageName,
                )
                when (request) {
                    is TransferRequest.Export -> export(appContext, request.destination)
                    is TransferRequest.Import -> restore(appContext, request.stagedFileName)
                    is TransferRequest.Recover -> recoverInterruptedRestore(appContext)
                }
            }
            AppDataTransferLock.release(appContext, lockToken)
            if (attempt.isFailure && request is TransferRequest.Recover) {
                transferState.value = TransferSessionState(
                    status = initialStatus.copy(
                        message = R.string.data_archive_recovery_failed,
                        failed = true,
                    ),
                    running = false,
                    terminalFailed = true,
                )
                return
            }
            val result = attempt.fold(
                onSuccess = {
                    when (request) {
                        is TransferRequest.Export -> AppDataTransferContract.RESULT_EXPORTED
                        is TransferRequest.Import -> AppDataTransferContract.RESULT_IMPORTED
                        is TransferRequest.Recover ->
                            AppDataTransferContract.RESULT_IMPORT_RECOVERED
                    }
                },
                onFailure = {
                    when (request) {
                        is TransferRequest.Export ->
                            AppDataTransferContract.RESULT_EXPORT_FAILED
                        is TransferRequest.Import ->
                            AppDataTransferContract.RESULT_IMPORT_FAILED
                        is TransferRequest.Recover ->
                            AppDataTransferContract.RESULT_IMPORT_FAILED
                    }
                },
            )
            transferState.value = TransferSessionState(
                status = initialStatus,
                running = false,
                restartResult = result,
            )
        }

        /**
         * Writes the archive to [destination]. A document the picker just made is written in place and
         * deleted if the export fails, so no broken archive is left. A document that already held
         * something (a provider may hand back an existing file) is only replaced once the whole archive
         * is ready in the cache, and never deleted for a failure before that (M-04).
         */
        private fun export(appContext: Context, destination: Uri) {
            val contentResolver = appContext.contentResolver
            val replacesContent = documentSize(contentResolver, destination) > 0L
            if (!replacesContent) {
                try {
                    write(contentResolver, destination) { stream -> exportArchive(appContext, stream) }
                } catch (failure: Throwable) {
                    runCatching { DocumentsContract.deleteDocument(contentResolver, destination) }
                    throw failure
                }
                return
            }
            val staged = File.createTempFile("export", ".zip", appContext.cacheDir)
            try {
                staged.outputStream().use { stream -> exportArchive(appContext, stream) }
                write(contentResolver, destination) { stream ->
                    staged.inputStream().use { input -> input.copyTo(stream) }
                }
            } finally {
                staged.delete()
            }
        }

        private fun exportArchive(appContext: Context, output: java.io.OutputStream) {
            AppDataArchiveCodec.export(
                dataDirectory = appContext.applicationInfo.dataDir.let(::File).toPath(),
                manifest = currentManifest(appContext),
                output = output,
            )
        }

        private fun write(
            contentResolver: android.content.ContentResolver,
            destination: Uri,
            body: (java.io.OutputStream) -> Unit,
        ) {
            checkNotNull(contentResolver.openOutputStream(destination, "wt")).use(body)
        }

        /** The document's size in bytes; 0 when the provider does not say. */
        private fun documentSize(
            contentResolver: android.content.ContentResolver,
            document: Uri,
        ): Long = runCatching {
            contentResolver.query(document, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)

        private fun restore(appContext: Context, stagedFileName: String) {
            val stagingDirectory = File(appContext.cacheDir, AppDataTransferContract.STAGING_DIRECTORY_NAME)
            val stagedFile = checkNotNull(
                AppDataArchiveStaging.resolve(stagingDirectory, stagedFileName),
            )
            val workDirectory = File(transferStateDirectory(appContext), "restore_${UUID.randomUUID()}")
            val extractedDirectory = File(workDirectory, "extracted")
            val backupDirectory = File(workDirectory, "backup")
            var restoreApplied = false
            var preserveWorkDirectory = false
            try {
                FileInputStream(stagedFile).use { input ->
                    AppDataArchiveCodec.extract(input, extractedDirectory.toPath())
                }
                try {
                    val restoreResult = AppDataArchiveRestore.replacePersistentData(
                        dataDirectory = File(appContext.applicationInfo.dataDir),
                        extractedDataDirectory = extractedDirectory,
                        emptyBackupDirectory = backupDirectory,
                        recoveryMarker = restoreRecoveryMarker(appContext),
                    )
                    preserveWorkDirectory =
                        restoreResult == AppDataArchiveRestoreResult.CompletedKeepRecoveryData
                } catch (failure: AppDataArchiveRestoreException) {
                    preserveWorkDirectory =
                        failure.failure == AppDataArchiveRestoreFailure.RollbackFailed
                    throw failure
                }
                check(RecallRepository.deleteStorage(appContext)) {
                    "Imported data but could not clear excluded Recall storage"
                }
                restoreApplied = true
            } finally {
                runCatching { stagedFile.delete() }
                if (!preserveWorkDirectory &&
                    (restoreApplied || !restoreRecoveryMarker(appContext).exists())
                ) {
                    workDirectory.deleteRecursively()
                }
            }
        }

        private fun recoverInterruptedRestore(appContext: Context) {
            check(
                AppDataArchiveRestore.recoverInterruptedRestore(
                    dataDirectory = File(appContext.applicationInfo.dataDir),
                    recoveryMarker = restoreRecoveryMarker(appContext),
                ),
            )
            check(RecallRepository.deleteStorage(appContext)) {
                "Could not clear excluded Recall storage after import recovery"
            }
        }

        private fun restoreRecoveryMarker(appContext: Context) =
            File(transferStateDirectory(appContext), AppDataTransferContract.RESTORE_MARKER_FILE_NAME)

        private fun transferStateDirectory(appContext: Context) =
            File(appContext.applicationInfo.dataDir, AppDataArchiveRules.TRANSFER_STATE_DIRECTORY_NAME)
                .also { directory -> directory.mkdirs() }

        private fun currentManifest(appContext: Context): AppDataArchiveManifest = AppDataArchiveManifest(
            packageName = appContext.packageName,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE.toLong(),
            webViewVersion = currentBrowserEngineIdentity(),
            sdkInt = Build.VERSION.SDK_INT,
            exportedAtEpochMillis = System.currentTimeMillis(),
        )

        private fun waitForMainActivityToStop() {
            try {
                Thread.sleep(MAIN_ACTIVITY_STOP_GRACE_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        internal fun stopMainProcess(
            processId: Int,
            packageName: String,
            currentProcessId: Int = Process.myPid(),
            inspector: AppDataTransferProcessInspector = AppDataTransferLock.processInspector,
            killProcess: (Int) -> Unit = Process::killProcess,
            nanoTime: () -> Long = System::nanoTime,
            sleepMillis: (Long) -> Unit = Thread::sleep,
        ) {
            if (processId <= 0 || processId == currentProcessId) return
            if (inspector.processCommand(processId) != packageName) return
            val initialTicks = inspector.processStartTicks(processId)
            killProcess(processId)
            val deadlineNanos = nanoTime() + MAIN_PROCESS_EXIT_TIMEOUT_NANOS
            while (
                inspector.processCommand(processId) == packageName &&
                (initialTicks == null || inspector.processStartTicks(processId) == initialTicks)
            ) {
                check(nanoTime() < deadlineNanos) { "Main process did not stop" }
                try {
                    sleepMillis(MAIN_PROCESS_EXIT_POLL_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    error("Interrupted while stopping main process")
                }
            }
        }

        const val MAIN_ACTIVITY_STOP_GRACE_MILLIS = 500L
        const val MAIN_PROCESS_EXIT_POLL_MILLIS = 25L
        const val MAIN_PROCESS_EXIT_TIMEOUT_NANOS = 5_000_000_000L
    }
}
