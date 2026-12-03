package dev.sk2andy.materialbrowser

import android.app.Activity
import android.os.Process
import dev.sk2andy.materialbrowser.browser.BrowserMediaPlaybackService
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestore
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import java.io.File

/** Tracks an in-flight handover from MainActivity so destroy before startActivity releases the lock. */
internal class AppDataTransferHandoverState {
    var active: Boolean = false
        private set
    private var pendingLockToken: String? = null
    private var handedOff: Boolean = false

    fun beginHandover(lockToken: String) {
        active = true
        pendingLockToken = lockToken
        handedOff = false
    }

    fun markYieldedHandover() {
        active = true
        pendingLockToken = null
        handedOff = true
    }

    fun markHandedOff() {
        pendingLockToken = null
        handedOff = true
    }

    fun cancelHandover(release: (String) -> Unit) {
        val token = pendingLockToken
        active = false
        pendingLockToken = null
        handedOff = false
        if (token != null) release(token)
    }

    /**
     * Returns true only when ownership was handed off to :dataTransfer (skipping normal teardown).
     * If destroyed while still preparing, releases the pending lock and returns false.
     */
    fun onHostDestroy(release: (String) -> Unit): Boolean {
        if (active && handedOff) return true
        if (active) cancelHandover(release)
        return false
    }
}

/** What the browser does at start when an app data transfer owns the data (#500, item 5). */
internal object AppDataTransferHandover {
    /**
     * A restore the last run left half done, or a data transfer running in its own process, owns
     * the app data: the browser hands over (resuming the restore) instead of opening on top of it.
     * [onTransferStarted] runs once the browser took the transfer lock for the resumed restore.
     */
    fun yieldsTo(activity: Activity, restoreRecoveryMarker: File, onTransferStarted: () -> Unit): Boolean {
        if (AppDataArchiveRestore.hasInterruptedRestore(restoreRecoveryMarker)) {
            val lockToken = AppDataTransferLock.activate(activity, Process.myPid())
            if (lockToken != null) {
                BrowserMediaPlaybackService.clearForAppDataTransfer(activity.applicationContext)
                val started = runCatching {
                    activity.startActivity(
                        AppDataTransferContract.recoveryIntent(
                            context = activity,
                            mainProcessId = Process.myPid(),
                            lockToken = lockToken,
                        ),
                    )
                }.isSuccess
                if (started) {
                    onTransferStarted()
                } else {
                    AppDataTransferLock.release(activity, lockToken)
                }
            }
            return true
        }
        return AppDataTransferLock.isActive(activity)
    }
}
