package dev.sk2andy.materialbrowser.browser.gecko.webpush

import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoWebPushCoordinatorTest {
    @Test
    fun `reconnectOnce skips runtime startup while app data transfer or recovery is active`() = runBlocking {
        var loadedEngine = false
        var startedRuntime = false
        var reconnected = false

        val result = GeckoWebPushCoordinator.reconnectOnce(
            isTransferBlocked = { true },
            loadEngineKind = {
                loadedEngine = true
                AndroidBrowserEngineKind.GeckoView
            },
            ensureRuntime = { startedRuntime = true },
            runReconnect = {
                reconnected = true
                true
            },
        )

        assertFalse(result)
        assertFalse(loadedEngine)
        assertFalse(startedRuntime)
        assertFalse(reconnected)
    }

    @Test
    fun `reconnectOnce starts runtime and reconnects when transfer is inactive`() = runBlocking {
        var startedRuntime = false
        var reconnected = false

        val result = GeckoWebPushCoordinator.reconnectOnce(
            isTransferBlocked = { false },
            loadEngineKind = { AndroidBrowserEngineKind.GeckoView },
            ensureRuntime = { startedRuntime = true },
            runReconnect = {
                reconnected = true
                true
            },
        )

        assertTrue(result)
        assertTrue(startedRuntime)
        assertTrue(reconnected)
    }
}
