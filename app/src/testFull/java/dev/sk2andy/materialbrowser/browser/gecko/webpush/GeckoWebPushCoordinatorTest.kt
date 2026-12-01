package dev.sk2andy.materialbrowser.browser.gecko.webpush

import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoWebPushCoordinatorTest {
    @Test
    fun `reconnectOnce skips reconnect while app data transfer or recovery is active`() = runBlocking {
        var loadedEngine = false
        var reconnected = false

        val result = GeckoWebPushCoordinator.reconnectOnce(
            isTransferBlocked = { true },
            loadEngineKind = {
                loadedEngine = true
                AndroidBrowserEngineKind.GeckoView
            },
            runReconnect = {
                reconnected = true
                true
            },
        )

        assertFalse(result)
        assertFalse(loadedEngine)
        assertFalse(reconnected)
    }

    @Test
    fun `reconnectOnce skips reconnect when engine is not GeckoView`() = runBlocking {
        var reconnected = false

        val result = GeckoWebPushCoordinator.reconnectOnce(
            isTransferBlocked = { false },
            loadEngineKind = { AndroidBrowserEngineKind.SystemWebView },
            runReconnect = {
                reconnected = true
                true
            },
        )

        assertTrue(result)
        assertFalse(reconnected)
    }

    @Test
    fun `reconnectOnce reconnects directly without starting runtime`() = runBlocking {
        var reconnected = false

        val result = GeckoWebPushCoordinator.reconnectOnce(
            isTransferBlocked = { false },
            loadEngineKind = { AndroidBrowserEngineKind.GeckoView },
            runReconnect = {
                reconnected = true
                true
            },
        )

        assertTrue(result)
        assertTrue(reconnected)
    }

    @Test
    fun `onMessage discards undecryptable payload without dispatching to runtime`() = runBlocking {
        var dispatched = false
        val subscription = FossPushSubscription(
            scope = "https://example.com/",
            endpoint = "https://updates.push.services.mozilla.com/wpush/v2/test",
            channelId = "channel-1",
            appServerKey = null,
            keys = WebPushCrypto.generateKeyMaterial(),
        )
        val message = FossPushMessage(
            subscription = subscription,
            encryptedPayload = byteArrayOf(1, 2, 3),
            headers = emptyMap(),
        )

        val handled = GeckoWebPushCoordinator.onMessage(
            message = message,
            deliverOnMain = { _, _ ->
                dispatched = true
                true
            },
        )

        assertTrue(handled)
        assertFalse(dispatched)
    }

    @Test
    fun `deliverToController lazily starts runtime when controller is null`() {
        var controllerAttached = false
        var startedRuntime = false
        var flagDuringStart = false
        var deliveredScope: String? = null
        var deliveredPayload: ByteArray? = null

        val delivered = GeckoWebPushCoordinator.deliverToController(
            scope = "https://example.com/",
            plaintext = byteArrayOf(4, 5, 6),
            hasController = { controllerAttached },
            ensureRuntime = {
                startedRuntime = true
                flagDuringStart = GeckoWebPushCoordinator.isWorkerStartingRuntimeForTesting()
                controllerAttached = true
            },
            dispatchPushEvent = { scope, payload ->
                assertTrue(controllerAttached)
                deliveredScope = scope
                deliveredPayload = payload
            },
        )

        assertTrue(delivered)
        assertTrue(startedRuntime)
        assertTrue(flagDuringStart)
        assertFalse(GeckoWebPushCoordinator.isWorkerStartingRuntimeForTesting())
        assertEquals("https://example.com/", deliveredScope)
        assertArrayEquals(byteArrayOf(4, 5, 6), deliveredPayload)
    }

    @Test
    fun `deliverToController reuses existing controller without restarting runtime`() {
        var startedRuntime = false
        var deliveredScope: String? = null

        val delivered = GeckoWebPushCoordinator.deliverToController(
            scope = "https://example.com/",
            plaintext = null,
            hasController = { true },
            ensureRuntime = { startedRuntime = true },
            dispatchPushEvent = { scope, payload ->
                assertEquals(null, payload)
                deliveredScope = scope
            },
        )

        assertTrue(delivered)
        assertFalse(startedRuntime)
        assertFalse(GeckoWebPushCoordinator.isWorkerStartingRuntimeForTesting())
        assertEquals("https://example.com/", deliveredScope)
    }
}
