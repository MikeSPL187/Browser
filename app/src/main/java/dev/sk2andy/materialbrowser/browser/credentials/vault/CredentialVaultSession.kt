package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sk2andy.materialbrowser.shared.credentials.CredentialVault
import dev.sk2andy.materialbrowser.ui.passwords.VaultAutoLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure process-lifecycle observer that locks the vault whenever the app process leaves the
 * foreground and re-checks expiration on return. Keeping callbacks injectable lets plain JVM
 * tests verify cold-process background locking without Robolectric.
 */
internal class CredentialVaultProcessObserver(
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit,
) : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) {
        onForeground()
    }

    override fun onStop(owner: LifecycleOwner) {
        onBackground()
    }
}

/**
 * Keeps the open vault open only while it is in use: every use restarts a five-minute timer, and
 * the vault locks when it runs out. The timer cannot run in deep sleep, so every read of the open
 * state ([isOpen]) and the Passwords screen on resume ([lockIfExpired]) check the elapsed clock too.
 * Also registers a process-level lifecycle observer so cold autofill processes lock the vault as
 * soon as the process leaves the foreground, even when `MainActivity` was never created.
 */
internal object CredentialVaultSession {
    private val handler = Handler(Looper.getMainLooper())
    private val autoLock = VaultAutoLock()
    private val processObserverRegistered = AtomicBoolean(false)
    private val processObserver = CredentialVaultProcessObserver(
        onForeground = { lockIfExpired() },
        onBackground = { lockNow() },
    )
    private var vault: CredentialVault? = null
    private val lockTask = Runnable { lockNow() }

    /** Changes every time the vault locks, so open screens fall back to the lock screen. */
    var lockGeneration by mutableIntStateOf(0)
        private set

    fun ensureProcessObserverRegistered() {
        if (!processObserverRegistered.compareAndSet(false, true)) return
        val register = Runnable {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.addObserver(processObserver)
            }.onFailure {
                processObserverRegistered.set(false)
            }
        }
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() == mainLooper) {
            register.run()
        } else {
            handler.post(register)
        }
    }

    @MainThread
    fun touch(vault: CredentialVault) {
        ensureProcessObserverRegistered()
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
        vault?.lock()
        autoLock.reset()
        lockGeneration++
    }
}
