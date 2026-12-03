package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sk2andy.materialbrowser.shared.credentials.CredentialVault
import dev.sk2andy.materialbrowser.ui.passwords.VaultAutoLock
import java.util.concurrent.atomic.AtomicBoolean

/** Tracks active in-app system pickers/prompts so ProcessLifecycleOwner.onStop defers vault lock. */
internal class VaultExternalFlowGate {
    private var activeExternalFlows = 0
    private var deferredBackgroundLock = false

    fun beginExternalFlow(onDeferredLock: () -> Unit): () -> Unit {
        activeExternalFlows += 1
        val ended = AtomicBoolean(false)
        return {
            if (ended.compareAndSet(false, true)) {
                activeExternalFlows = (activeExternalFlows - 1).coerceAtLeast(0)
                if (activeExternalFlows == 0 && deferredBackgroundLock) {
                    onDeferredLock()
                }
            }
        }
    }

    /** Returns true if caller should lock immediately; false if deferred during an external flow. */
    fun onAppBackgrounded(): Boolean {
        if (activeExternalFlows > 0) {
            deferredBackgroundLock = true
            return false
        }
        deferredBackgroundLock = false
        return true
    }

    fun onAppForegrounded() {
        deferredBackgroundLock = false
    }

    /**
     * Evaluates a posted deferred-lock check after the current activity-result/lifecycle turn settles.
     * Returns true iff no external flow is active and no foreground transition cleared the deferral.
     */
    fun consumeDeferredLockIfStillBackgrounded(): Boolean {
        if (activeExternalFlows == 0 && deferredBackgroundLock) {
            deferredBackgroundLock = false
            return true
        }
        return false
    }
}

/**
 * Keeps the open vault open only while it is in use: every use restarts a five-minute timer, and
 * the vault locks when it runs out. The timer cannot run in deep sleep, so every read of the open
 * state ([isOpen]) and the Passwords screen on resume ([lockIfExpired]) check the elapsed clock too.
 */
internal object CredentialVaultSession {
    private val handler = Handler(Looper.getMainLooper())
    private val autoLock = VaultAutoLock()
    private val externalFlowGate = VaultExternalFlowGate()
    private var vault: CredentialVault? = null
    private val lockTask = Runnable { lockNow() }
    private val deferredLockTask = Runnable {
        val isForeground = ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(Lifecycle.State.STARTED)
        if (isForeground) {
            externalFlowGate.onAppForegrounded()
        } else if (externalFlowGate.consumeDeferredLockIfStillBackgrounded()) {
            lockNow()
        }
    }

    /** Changes every time the vault locks, so open screens fall back to the lock screen. */
    var lockGeneration by mutableIntStateOf(0)
        private set

    @MainThread
    fun beginExternalFlow(): () -> Unit = externalFlowGate.beginExternalFlow(::scheduleDeferredBackgroundLock)

    @MainThread
    private fun scheduleDeferredBackgroundLock() {
        handler.removeCallbacks(deferredLockTask)
        handler.post(deferredLockTask)
    }

    @MainThread
    fun onAppBackgrounded() {
        if (externalFlowGate.onAppBackgrounded()) {
            lockNow()
        }
    }

    @MainThread
    fun onAppForegrounded() {
        handler.removeCallbacks(deferredLockTask)
        externalFlowGate.onAppForegrounded()
        lockIfExpired()
    }

    @MainThread
    fun touch(vault: CredentialVault) {
        this.vault = vault
        autoLock.touch(SystemClock.elapsedRealtime())
        handler.removeCallbacks(lockTask)
        handler.postDelayed(lockTask, VaultAutoLock.DEFAULT_TIMEOUT_MILLIS)
    }

    /**
     * Whether [vault] is open now. A vault whose five minutes ran out while the timer could not run
     * (the phone slept) locks here first, so the browser never fills from an expired session.
     */
    @MainThread
    fun isOpen(vault: CredentialVault): Boolean {
        lockIfExpired(vault)
        return vault.isUnlocked
    }

    @MainThread
    fun lockIfExpired(target: CredentialVault? = null) {
        val active = target ?: vault ?: return
        if (target != null && vault == null && target.isUnlocked) vault = target
        if (active.isUnlocked && autoLock.isExpired(SystemClock.elapsedRealtime())) {
            if (active !== vault) active.lock()
            lockNow()
        }
    }

    @MainThread
    fun lockNow() {
        handler.removeCallbacks(lockTask)
        handler.removeCallbacks(deferredLockTask)
        vault?.lock()
        autoLock.reset()
        lockGeneration++
    }
}
