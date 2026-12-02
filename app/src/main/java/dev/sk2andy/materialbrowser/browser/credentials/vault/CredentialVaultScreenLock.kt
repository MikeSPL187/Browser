package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Locks the open credential vault session immediately when the device screen turns off,
 * complementing the 5-minute idle timer and lifecycle locks.
 */
internal object CredentialVaultScreenLock {
    private val registered = AtomicBoolean(false)

    fun ensureRegistered(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                handleAction(intent?.action) {
                    val mainLooper = Looper.getMainLooper()
                    if (Looper.myLooper() == mainLooper) {
                        CredentialVaultSession.lockNow()
                    } else {
                        Handler(mainLooper).post { CredentialVaultSession.lockNow() }
                    }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure {
            registered.set(false)
        }
    }

    internal fun handleAction(action: String?, lockNow: () -> Unit) {
        if (action == Intent.ACTION_SCREEN_OFF) {
            lockNow()
        }
    }
}
