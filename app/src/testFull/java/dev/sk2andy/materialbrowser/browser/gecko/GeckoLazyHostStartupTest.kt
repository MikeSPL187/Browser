package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.BrowserViewportRect
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeMode
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeResult
import dev.sk2andy.materialbrowser.browser.engine.CandyPrivacyHostContract
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEventSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingHostState
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParseResult
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

class GeckoLazyHostStartupTest {
    @Test
    fun `topping host stays lazy with zero or disabled scripts`() {
        val edge = FakeToppingHostEdge()
        val host = GeckoViewToppingHostRuntime(edge)
        val states = mutableListOf<GeckoToppingHostState>()
        host.setStateListener(states::add)
        var callbackRan = false
        host.runAfterInitialization { callbackRan = true }

        assertEquals(GeckoToppingHostState.Ready, host.state)
        assertTrue(callbackRan)
        assertEquals(0, edge.ensureBuiltInCalls)
        assertEquals(0, edge.scheduledTimeouts.size)

        host.reconcile(emptyList())
        assertEquals(0, edge.ensureBuiltInCalls)
        assertEquals(GeckoToppingHostState.Ready, host.state)

        host.reconcile(listOf(sampleScript(enabled = false)))
        assertEquals(0, edge.ensureBuiltInCalls)
        assertEquals(GeckoToppingHostState.Ready, host.state)
        assertEquals(listOf(GeckoToppingHostState.Ready), states)
    }

    @Test
    fun `topping host installs only when at least one enabled script is reconciled`() {
        val edge = FakeToppingHostEdge()
        val host = GeckoViewToppingHostRuntime(edge)
        val states = mutableListOf<GeckoToppingHostState>()
        host.setStateListener(states::add)

        host.reconcile(listOf(sampleScript(enabled = true)))

        assertEquals(1, edge.ensureBuiltInCalls)
        assertEquals(
            CandyToppingHostContract.EXTENSION_LOCATION to CandyToppingHostContract.EXTENSION_ID,
            edge.lastEnsureBuiltInArgs,
        )
        assertEquals(GeckoToppingHostState.Initializing, host.state)
        assertEquals(
            listOf(GeckoToppingHostState.Ready, GeckoToppingHostState.Initializing),
            states,
        )
    }

    @Test
    fun `topping host avoids duplicate ensureBuiltIn while install is in flight and handles failure`() {
        val edge = FakeToppingHostEdge()
        val host = GeckoViewToppingHostRuntime(edge)
        var queuedReleased = false

        host.reconcile(listOf(sampleScript(id = "one", enabled = true)))
        host.runAfterInitialization { queuedReleased = true }
        host.reconcile(listOf(sampleScript(id = "two", enabled = true)))
        host.reconcile(emptyList())

        assertEquals(1, edge.ensureBuiltInCalls)
        assertFalse(queuedReleased)

        edge.failEnsureBuiltIn(IllegalStateException("install error"))

        assertEquals(GeckoToppingHostState.Unavailable, host.state)
        assertTrue(queuedReleased)
        assertTrue(edge.scheduledTimeouts.isEmpty())
    }

    @Test
    fun `privacy host starts immediately without waiting for topping host`() {
        val toppingEdge = FakeToppingHostEdge()
        val toppingHost = GeckoViewToppingHostRuntime(toppingEdge)
        val privacyEdge = FakePrivacyHostEdge()

        val privacyHost = GeckoViewPrivacyHostRuntime(
            edge = privacyEdge,
            initializationBarrier = null,
        )

        assertEquals(GeckoToppingHostState.Ready, toppingHost.state)
        assertEquals(0, toppingEdge.ensureBuiltInCalls)
        assertEquals(1, privacyEdge.ensureBuiltInCalls)
        assertEquals(
            CandyPrivacyHostContract.EXTENSION_LOCATION to CandyPrivacyHostContract.EXTENSION_ID,
            privacyEdge.lastEnsureBuiltInArgs,
        )

        var readyResult: Boolean? = null
        privacyHost.runAfterInitialization { initialized -> readyResult = initialized }
        assertEquals(null, readyResult)

        privacyEdge.failEnsureBuiltIn(IllegalStateException("failed"))
        assertEquals(false, readyResult)
    }

    @Test
    fun `privacy host fail does not recurse on reentrant update or inline video and drains pending callbacks without CME`() {
        val privacyEdge = FakePrivacyHostEdge()
        val privacyHost = GeckoViewPrivacyHostRuntime(
            edge = privacyEdge,
            initializationBarrier = null,
        )
        var failure1Calls = 0
        var failure2Calls = 0
        var readerCompleted = false
        var readerPayload: String? = "unset"
        var occlusionResult: TextInputOcclusionProbeResult? = null
        var pipRestoreResult: Boolean? = null
        var inlineVideoResult: Boolean? = null
        var reentrantInlineVideoResult: Boolean? = null
        var reentrantPolicyReadyCalls = 0

        lateinit var binding1: GeckoPrivacyBinding
        lateinit var binding2: GeckoPrivacyBinding

        binding1 = privacyHost.bindHandle(
            session = FakePrivacySessionHandle(),
            policy = GeckoPrivacyPolicy.Disabled,
            sink = GeckoPrivacyEventSink { },
            onScrollMetrics = {},
            onMainFrameResponse = {},
            onInlineVideoState = {},
            onInlineVideoOpenRequest = {},
            onInlineVideoGestureHaptic = {},
            onBound = {},
            onFailure = {
                failure1Calls++
                // Mirrors Nightly crash loop: onFailure synchronously re-enters runWhenReady via
                // setInlineVideoPresentation + update, and also closes a sibling binding during fail().
                binding1.setInlineVideoPresentation(identity = null, expected = false) { accepted ->
                    reentrantInlineVideoResult = accepted
                }
                binding1.update(GeckoPrivacyPolicy.Disabled) {
                    reentrantPolicyReadyCalls++
                }
                binding2.close()
            },
        )
        binding2 = privacyHost.bindHandle(
            session = FakePrivacySessionHandle(),
            policy = GeckoPrivacyPolicy.Disabled,
            sink = GeckoPrivacyEventSink { },
            onScrollMetrics = {},
            onMainFrameResponse = {},
            onInlineVideoState = {},
            onInlineVideoOpenRequest = {},
            onInlineVideoGestureHaptic = {},
            onBound = {},
            onFailure = { failure2Calls++ },
        )

        binding1.extractPageForReader { payload ->
            readerCompleted = true
            readerPayload = payload
        }
        binding1.probeTextInputOcclusion(
            viewportRect = BrowserViewportRect(0f, 0f, 100f, 200f),
            mode = TextInputOcclusionProbeMode.FocusedTextInput,
        ) { result ->
            occlusionResult = result
        }
        binding1.restorePictureInPicturePresentation { restored ->
            pipRestoreResult = restored
        }
        binding1.setInlineVideoPresentation(identity = null, expected = false) { accepted ->
            inlineVideoResult = accepted
        }

        privacyEdge.failEnsureBuiltIn(IllegalStateException("Candy Privacy host timed out"))

        assertEquals(1, failure1Calls)
        assertEquals(1, failure2Calls)
        assertTrue(readerCompleted)
        assertNull(readerPayload)
        assertEquals(TextInputOcclusionProbeResult.NoFocusedTextInput, occlusionResult)
        assertEquals(false, pipRestoreResult)
        assertEquals(false, inlineVideoResult)
        assertEquals(false, reentrantInlineVideoResult)
        assertEquals(1, reentrantPolicyReadyCalls)
    }

    @Test
    fun `defaultExtensionStartup starts asynchronously only after privacy host readiness`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var readinessCallback: ((Boolean) -> Unit)? = null
            var provisionCalled = CompletableDeferred<Unit>()
            val startup = GeckoDefaultExtensionStartup(
                scope = scope,
                runAfterInternalHostInitialization = { action -> readinessCallback = action },
                provisionerFactory = {
                    provisionCalled.complete(Unit)
                    GeckoDefaultExtensionProvisioner(
                        extensions = listOf(sampleDefaultExtension()),
                        stateStore = InMemoryDefaultExtensionStateStore(),
                        assetVerifier = GeckoDefaultExtensionAssetVerifier { true },
                        installer = FakeDefaultExtensionInstaller(),
                    )
                },
            )

            assertFalse(provisionCalled.isCompleted)
            requireNotNull(readinessCallback).invoke(true)
            provisionCalled.await()
            startup.await()
            assertEquals(
                GeckoDefaultExtensionProvisioningOutcome.Installed,
                startup.result?.outcomes?.get("addon@example.com"),
            )
        } finally {
            scope.cancel()
        }
    }

    private fun sampleScript(id: String = "script-1", enabled: Boolean): UserScript {
        val source = """
            // ==UserScript==
            // @name Test $id
            // @match https://example.com/*
            // ==/UserScript==
            console.log('hi');
        """.trimIndent()
        val parsed = (UserScriptParser.parse(id = id, source = source)
            as UserScriptParseResult.Accepted).script
        return parsed.copy(enabled = enabled)
    }

    private fun sampleDefaultExtension() = GeckoDefaultExtension(
        id = "addon@example.com",
        name = "Sample Addon",
        version = "1.0",
        installUri = "resource://android/assets/gecko_default_extensions/sample.xpi",
        sha256 = "a".repeat(64),
        size = 1024L,
        delivery = GeckoDefaultExtensionDelivery.Bundled,
        assetPath = "gecko_default_extensions/sample.xpi",
    )

    private class FakeToppingHostEdge : GeckoToppingHostEdge {
        var ensureBuiltInCalls = 0
        var lastEnsureBuiltInArgs: Pair<String, String>? = null
        val scheduledTimeouts = mutableListOf<Runnable>()
        private var onError: ((Throwable?) -> Unit)? = null

        override fun ensureBuiltIn(
            location: String,
            id: String,
            onInstalled: (WebExtension?) -> Unit,
            onError: (Throwable?) -> Unit,
        ) {
            ensureBuiltInCalls++
            lastEnsureBuiltInArgs = location to id
            this.onError = onError
        }

        fun failEnsureBuiltIn(error: Throwable) {
            onError?.invoke(error)
        }

        override fun denyPrivateBrowsing(
            extension: WebExtension,
            onSuccess: (WebExtension?) -> Unit,
            onError: (Throwable?) -> Unit,
        ) = Unit

        override fun grantUserScriptsPermission(
            extensionId: String,
            permission: String,
            onSuccess: (WebExtension?) -> Unit,
            onError: (Throwable?) -> Unit,
        ) = Unit

        override fun post(action: Runnable) = action.run()

        override fun postDelayed(action: Runnable, delayMillis: Long) {
            scheduledTimeouts += action
        }

        override fun removeCallbacks(action: Runnable) {
            scheduledTimeouts.remove(action)
        }

        override fun clearValues(scriptId: String) = Unit

        override fun clearPrivateScope(storageScope: String) = Unit

        override fun setValue(
            scriptId: String,
            key: String,
            encodedValue: String,
            scope: String,
            isPrivate: Boolean,
        ): Boolean = false

        override fun deleteValue(
            scriptId: String,
            key: String,
            scope: String,
            isPrivate: Boolean,
        ): Boolean = false

        override fun encodedSnapshot(
            scriptId: String,
            scope: String,
            isPrivate: Boolean,
        ): String = "{}"

        override fun logError(tag: String, message: String, error: Throwable) = Unit
    }

    private class FakePrivacyHostEdge : GeckoPrivacyHostEdge {
        var ensureBuiltInCalls = 0
        var lastEnsureBuiltInArgs: Pair<String, String>? = null
        private val scheduledTimeouts = mutableListOf<Runnable>()
        private var onError: ((Throwable?) -> Unit)? = null

        override fun ensureBuiltIn(
            location: String,
            id: String,
            onInstalled: (WebExtension?) -> Unit,
            onError: (Throwable?) -> Unit,
        ) {
            ensureBuiltInCalls++
            lastEnsureBuiltInArgs = location to id
            this.onError = onError
        }

        fun failEnsureBuiltIn(error: Throwable) {
            onError?.invoke(error)
        }

        override fun allowInPrivateBrowsing(
            extension: WebExtension,
            onSuccess: () -> Unit,
            onError: (Throwable?) -> Unit,
        ) = Unit

        override fun post(action: Runnable) = action.run()

        override fun postDelayed(action: Runnable, delayMillis: Long) {
            scheduledTimeouts += action
        }

        override fun removeCallbacks(action: Runnable) {
            scheduledTimeouts.remove(action)
        }

        override fun nowUptimeMillis(): Long = 0L

        override fun createDomProbe(): GeckoDomProbeRequest? = null

        override fun createTextInputOcclusionProbe(): GeckoTextInputOcclusionRequest? = null

        override fun logError(tag: String, message: String, error: Throwable) = Unit
    }

    private class FakePrivacySessionHandle(
        override val isPrivate: Boolean = false,
    ) : GeckoPrivacySessionHandle {
        override fun loadUri(uri: String) = Unit
        override fun setMessageDelegate(
            extension: WebExtension,
            delegate: WebExtension.MessageDelegate?,
            nativeApp: String,
        ) = Unit
        override fun matches(session: GeckoSession?): Boolean = false
    }

    private class InMemoryDefaultExtensionStateStore : GeckoDefaultExtensionStateStore {
        private val states = mutableMapOf<String, GeckoDefaultExtensionState>()

        override suspend fun read(extensionId: String): GeckoDefaultExtensionState? =
            states[extensionId]

        override suspend fun write(
            extensionId: String,
            state: GeckoDefaultExtensionState,
        ): Boolean {
            states[extensionId] = state
            return true
        }
    }

    private class FakeDefaultExtensionInstaller : GeckoDefaultExtensionInstaller {
        private val installed = linkedMapOf<String, dev.sk2andy.materialbrowser.browser.engine.GeckoExtension>()

        override suspend fun listInstalled() = installed.values.toList()

        override suspend fun install(extension: GeckoDefaultExtension) =
            dev.sk2andy.materialbrowser.browser.engine.GeckoExtension(
                id = extension.id,
                name = extension.name,
                version = extension.version,
                enabled = true,
                allowedInPrivateBrowsing = false,
                isBuiltIn = false,
                temporary = false,
                signedState = 2,
            ).also { installed[extension.id] = it }

        override suspend fun uninstall(extensionId: String) {
            installed.remove(extensionId)
        }
    }
}
