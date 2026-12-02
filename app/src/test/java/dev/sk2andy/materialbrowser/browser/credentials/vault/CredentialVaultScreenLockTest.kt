package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.content.Intent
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
}
