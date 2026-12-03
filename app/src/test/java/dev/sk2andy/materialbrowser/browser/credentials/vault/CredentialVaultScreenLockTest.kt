package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Test

class CredentialVaultScreenLockTest {
    @Test
    fun `screen off action invokes lock callback and ignores other actions`() {
        val locks = AtomicInteger(0)

        CredentialVaultScreenLock.handleAction(Intent.ACTION_SCREEN_OFF) { locks.incrementAndGet() }
        assertEquals(1, locks.get())

        CredentialVaultScreenLock.handleAction("android.intent.action.SCREEN_OFF") { locks.incrementAndGet() }
        assertEquals(2, locks.get())

        listOf(
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_USER_PRESENT,
            "android.intent.action.SCREEN_ON",
            "",
            null,
        ).forEach { action ->
            CredentialVaultScreenLock.handleAction(action) { locks.incrementAndGet() }
        }
        assertEquals(2, locks.get())
    }

    @Test
    fun `process lifecycle observer locks on background stop and checks expiry on foreground start`() {
        val foregroundChecks = AtomicInteger(0)
        val backgroundLocks = AtomicInteger(0)
        val observer = CredentialVaultProcessObserver(
            onForeground = { foregroundChecks.incrementAndGet() },
            onBackground = { backgroundLocks.incrementAndGet() },
        )
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle
                get() = throw UnsupportedOperationException("unused in unit test")
        }

        observer.onStart(owner)
        assertEquals(1, foregroundChecks.get())
        assertEquals(0, backgroundLocks.get())

        observer.onStop(owner)
        assertEquals(1, foregroundChecks.get())
        assertEquals(1, backgroundLocks.get())
    }
}
