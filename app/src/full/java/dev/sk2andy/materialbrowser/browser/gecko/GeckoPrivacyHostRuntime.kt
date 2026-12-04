package dev.sk2andy.materialbrowser.browser.gecko

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollMetrics
import dev.sk2andy.materialbrowser.browser.BrowserViewportRect
import dev.sk2andy.materialbrowser.browser.DistractionAction
import dev.sk2andy.materialbrowser.browser.PageDistractionsListener
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeMode
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeResult
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionMode
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionRules
import dev.sk2andy.materialbrowser.data.HiddenDistractionsRules
import java.util.UUID
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHaptic
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoOpenRequest
import dev.sk2andy.materialbrowser.browser.engine.CandyPrivacyHostContract
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoState
import dev.sk2andy.materialbrowser.browser.engine.GeckoPictureInPicturePlaybackResultRoute
import dev.sk2andy.materialbrowser.browser.engine.GeckoPictureInPicturePreparation
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEventSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.geckoInlineVideoGestureHapticFromMessage
import dev.sk2andy.materialbrowser.browser.engine.geckoInlineVideoOpenRequestFromMessage
import dev.sk2andy.materialbrowser.browser.engine.geckoInlineVideoStateFromMessage
import dev.sk2andy.materialbrowser.browser.engine.geckoPictureInPicturePlaybackResultRoute
import dev.sk2andy.materialbrowser.browser.engine.geckoPictureInPicturePreparationFromMessage
import dev.sk2andy.materialbrowser.browser.engine.geckoPictureInPictureRestorationResultFromMessage
import dev.sk2andy.materialbrowser.browser.engine.geckoScrollMetricsFromMessage
import dev.sk2andy.materialbrowser.browser.engine.inlineVideoPresentationMessage
import dev.sk2andy.materialbrowser.browser.engine.pictureInPicturePlaybackMessage
import dev.sk2andy.materialbrowser.browser.engine.pictureInPicturePreparationMessage
import dev.sk2andy.materialbrowser.browser.engine.pictureInPictureRestorationMessage
import dev.sk2andy.materialbrowser.browser.engine.shouldClearInlineVideoPresentationDesire
import dev.sk2andy.materialbrowser.browser.engine.toMessage

internal interface GeckoPrivacyBinding {
    fun update(policy: GeckoPrivacyPolicy, onReady: () -> Unit = {})

    fun extractPageForReader(onResult: (String?) -> Unit)

    fun probeTextInputOcclusion(
        viewportRect: BrowserViewportRect,
        mode: TextInputOcclusionProbeMode,
        onResult: (TextInputOcclusionProbeResult) -> Unit,
    )

    fun probeDom(onResult: (String?) -> Unit)

    fun cancelDomProbe()

    fun scrollMetrics(): BrowserEngineScrollMetrics?

    fun setPictureInPicturePlaybackExpected(expected: Boolean)

    fun preparePictureInPicturePlayback(
        identity: GeckoInlineVideoIdentity,
        onResult: (GeckoPictureInPicturePreparation?) -> Unit,
    )

    fun restorePictureInPicturePresentation(onResult: (Boolean) -> Unit)

    fun setInlineVideoPresentation(
        identity: GeckoInlineVideoIdentity?,
        expected: Boolean,
        onResult: (Boolean) -> Unit,
    )

    /**
     * Starts choosing distracting items on the page (v5 V20) until [stopDistractionPicking] or the
     * next navigation; false when the binding is gone.
     */
    fun startDistractionPicking(highlightArgb: Int, listener: PageDistractionsListener): Boolean = false

    fun stopDistractionPicking() = Unit

    /** Passes the choice card's answer for the outlined block to the page, while it chooses. */
    fun actOnDistraction(action: DistractionAction) = Unit

    fun close()

    companion object {
        val None: GeckoPrivacyBinding = closedBinding()
    }
}

internal interface GeckoPrivacySessionHandle {
    val isPrivate: Boolean
    fun loadUri(uri: String)
    fun setMessageDelegate(
        extension: WebExtension,
        delegate: WebExtension.MessageDelegate?,
        nativeApp: String,
    )
    fun matches(session: GeckoSession?): Boolean
}

private class AndroidGeckoPrivacySessionHandle(
    private val session: GeckoSession,
) : GeckoPrivacySessionHandle {
    override val isPrivate: Boolean
        get() = session.settings.usePrivateMode

    override fun loadUri(uri: String) {
        session.loadUri(uri)
    }

    override fun setMessageDelegate(
        extension: WebExtension,
        delegate: WebExtension.MessageDelegate?,
        nativeApp: String,
    ) {
        session.webExtensionController.setMessageDelegate(extension, delegate, nativeApp)
    }

    override fun matches(session: GeckoSession?): Boolean = this.session === session
}

internal interface GeckoPrivacyHostEdge {
    fun ensureBuiltIn(
        location: String,
        id: String,
        onInstalled: (WebExtension?) -> Unit,
        onError: (Throwable?) -> Unit,
    )

    fun allowInPrivateBrowsing(
        extension: WebExtension,
        onSuccess: () -> Unit,
        onError: (Throwable?) -> Unit,
    )

    fun post(action: Runnable)

    fun postDelayed(action: Runnable, delayMillis: Long)

    fun removeCallbacks(action: Runnable)

    fun nowUptimeMillis(): Long = SystemClock.uptimeMillis()

    fun createDomProbe(): GeckoDomProbeRequest?

    fun createTextInputOcclusionProbe(): GeckoTextInputOcclusionRequest?

    fun logError(tag: String, message: String, error: Throwable)
}

private class AndroidGeckoPrivacyHostEdge(
    private val controller: WebExtensionController,
    private val mainHandler: Handler,
) : GeckoPrivacyHostEdge {
    override fun ensureBuiltIn(
        location: String,
        id: String,
        onInstalled: (WebExtension?) -> Unit,
        onError: (Throwable?) -> Unit,
    ) {
        controller.ensureBuiltIn(location, id)
            .withHandler(mainHandler)
            .accept(
                { installed -> onInstalled(installed) },
                { error -> onError(error) },
            )
    }

    override fun allowInPrivateBrowsing(
        extension: WebExtension,
        onSuccess: () -> Unit,
        onError: (Throwable?) -> Unit,
    ) {
        controller.setAllowedInPrivateBrowsing(extension, true)
            .withHandler(mainHandler)
            .accept(
                { _ -> onSuccess() },
                { error -> onError(error) },
            )
    }

    override fun post(action: Runnable) {
        mainHandler.post(action)
    }

    override fun postDelayed(action: Runnable, delayMillis: Long) {
        mainHandler.postDelayed(action, delayMillis)
    }

    override fun removeCallbacks(action: Runnable) {
        mainHandler.removeCallbacks(action)
    }

    override fun createDomProbe(): GeckoDomProbeRequest = GeckoDomProbeRequest(mainHandler)

    override fun createTextInputOcclusionProbe(): GeckoTextInputOcclusionRequest =
        GeckoTextInputOcclusionRequest(mainHandler)

    override fun logError(tag: String, message: String, error: Throwable) {
        Log.e(tag, message, error)
    }
}

internal class GeckoViewPrivacyHostRuntime internal constructor(
    private val edge: GeckoPrivacyHostEdge,
    initializationBarrier: GeckoToppingHostRuntime? = null,
) {
    constructor(
        controller: WebExtensionController,
        mainHandler: Handler = Handler(Looper.getMainLooper()),
        initializationBarrier: GeckoToppingHostRuntime? = null,
    ) : this(AndroidGeckoPrivacyHostEdge(controller, mainHandler), initializationBarrier)
    private data class Binding(
        val token: String,
        val session: GeckoPrivacySessionHandle,
        val sink: GeckoPrivacyEventSink,
        var handshake: GeckoPrivacyBindingHandshake = GeckoPrivacyBindingHandshake(),
        var tabId: Int? = null,
        var policy: GeckoPrivacyPolicy = GeckoPrivacyPolicy.Disabled,
        val policyReadyCallbacks: MutableList<() -> Unit> = mutableListOf(),
        val sessionReadyCallbacks: MutableList<() -> Unit> = mutableListOf(),
        var bound: (() -> Unit)? = null,
        var failed: ((String) -> Unit)? = null,
        var timeout: Runnable? = null,
        var readerRequestId: Long? = null,
        var readerResult: ((String?) -> Unit)? = null,
        var readerTimeout: Runnable? = null,
        val domProbe: GeckoDomProbeRequest?,
        val textInputOcclusionProbe: GeckoTextInputOcclusionRequest?,
        var pictureInPicturePlaybackExpected: Boolean = false,
        var pictureInPicturePlaybackRequestGeneration: Long = 0,
        var pictureInPicturePreparationRequestId: Long? = null,
        var pictureInPicturePreparationIdentity: GeckoInlineVideoIdentity? = null,
        var pictureInPicturePreparationResult: ((GeckoPictureInPicturePreparation?) -> Unit)? = null,
        var pictureInPicturePreparationTimeout: Runnable? = null,
        var pictureInPictureRestorationRequestId: Long? = null,
        var pictureInPictureRestorationResult: ((Boolean) -> Unit)? = null,
        var pictureInPictureRestorationTimeout: Runnable? = null,
        var inlineVideoPresentationRequestId: Long? = null,
        var inlineVideoPresentationResult: ((Boolean) -> Unit)? = null,
        var inlineVideoPresentationTimeout: Runnable? = null,
        var inlineVideoPresentationDesiredIdentity: GeckoInlineVideoIdentity? = null,
        var inlineVideoPresentationDesiredExpected: Boolean = false,
        var inlineVideoPresentationDesiredSet: Boolean = false,
        var inlineVideoPresentationDeferredResult: ((Boolean) -> Unit)? = null,
        var inlineVideoPresented: Boolean = false,
        val inlineVideoOpenGate: GeckoInlineVideoOpenRequestGate,
        var inlineVideoOpenTimeout: Runnable? = null,
        var scrollMetrics: BrowserEngineScrollMetrics? = null,
        val onScrollMetrics: (BrowserEngineScrollMetrics) -> Unit,
        val onMainFrameResponse: (GeckoMainFrameResponse) -> Unit,
        val onInlineVideoState: (GeckoInlineVideoState) -> Unit,
        val onInlineVideoOpenRequest: (GeckoInlineVideoOpenRequest) -> Unit,
        val onInlineVideoGestureHaptic: (GeckoInlineVideoGestureHaptic) -> Unit,
        val onLoginFieldFocus: () -> Unit,
        var distractionListener: PageDistractionsListener? = null,
    )

    private val bindings = linkedMapOf<String, Binding>()
    private val performanceDiagnosticsStateListener: () -> Unit = {
        edge.post {
            bindings.values.toList().forEach { binding ->
                if (!binding.session.isPrivate) {
                    runWhenReady(binding) { publishPerformanceDiagnosticsState(binding) }
                }
            }
        }
    }
    private val performanceDiagnosticsGapListener: () -> Unit = {
        edge.post {
            if (GeckoPerformanceDiagnostics.isRecording) {
                bindings.values.toList().forEach { binding ->
                    if (!binding.session.isPrivate &&
                        binding.handshake.publishedRevision >= 1
                    ) {
                        port?.postMessage(
                            JSONObject()
                                .put("type", "performance-diagnostics-gap")
                                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                                .put("token", binding.token)
                                .put("revision", binding.handshake.publishedRevision),
                        )
                    }
                }
            }
        }
    }
    private data class PendingReadyAction(
        val binding: Binding,
        val action: () -> Unit,
        val onUnavailable: () -> Unit = {},
    )

    private val pendingUntilReady = mutableListOf<PendingReadyAction>()
    private val initializationCallbacks = mutableListOf<(Boolean) -> Unit>()
    private var extension: WebExtension? = null
    private var port: WebExtension.Port? = null
    private var extensionRulesReady = false
    private var hostPermissionsReady = false
    private var webRtcPolicyReady = false
    private var webRtcProtectionMode = WebRtcProtectionMode.Default
    private var webRtcPolicyRevision = 1L
    private val webRtcPolicyReadyCallbacks = mutableListOf<() -> Unit>()
    private var initializationComplete = false
    private var failureDescription: String? = null
    private var nextReaderRequestId = 0L
    private var nextPictureInPicturePreparationRequestId = 0L
    private var nextInlineVideoPresentationRequestId = 0L
    private val initializationTimeout = Runnable {
        fail(IllegalStateException("Candy Privacy host initialization timed out"))
    }
    private val reconnectTimeout = Runnable {
        fail(IllegalStateException("Candy Privacy host disconnected"))
    }

    init {
        val start = { beginInitialization() }
        if (initializationBarrier == null) {
            start()
        } else {
            // Gecko applies private-browsing extension permissions asynchronously. Serialize the
            // two internal hosts so the Privacy host cannot race the Topping host's explicit
            // private denial and accidentally expose registered user scripts to private tabs.
            initializationBarrier.runAfterInitialization(start)
        }
    }

    val isAvailable: Boolean
        get() = failureDescription == null

    fun runAfterInitialization(action: (Boolean) -> Unit) {
        when {
            initializationComplete -> action(true)
            failureDescription != null -> action(false)
            else -> initializationCallbacks += action
        }
    }

    fun setWebRtcProtectionMode(mode: WebRtcProtectionMode, onReady: () -> Unit = {}) {
        if (webRtcProtectionMode == mode && webRtcPolicyReady) {
            onReady()
            return
        }
        webRtcPolicyReadyCallbacks += onReady
        if (webRtcProtectionMode == mode) return
        webRtcProtectionMode = mode
        webRtcPolicyRevision++
        webRtcPolicyReady = false
        publishWebRtcPolicy()
    }

    private fun beginInitialization() {
        edge.postDelayed(initializationTimeout, INITIALIZATION_TIMEOUT_MILLIS)
        edge.ensureBuiltIn(
            location = CandyPrivacyHostContract.EXTENSION_LOCATION,
            id = CandyPrivacyHostContract.EXTENSION_ID,
            onInstalled = ::acceptExtension,
            onError = { error -> fail(error ?: IllegalStateException("Privacy host installation failed")) },
        )
    }

    fun bind(
        session: GeckoSession,
        policy: GeckoPrivacyPolicy,
        sink: GeckoPrivacyEventSink,
        onScrollMetrics: (BrowserEngineScrollMetrics) -> Unit,
        onMainFrameResponse: (GeckoMainFrameResponse) -> Unit,
        onInlineVideoState: (GeckoInlineVideoState) -> Unit,
        onInlineVideoOpenRequest: (GeckoInlineVideoOpenRequest) -> Unit,
        onInlineVideoGestureHaptic: (GeckoInlineVideoGestureHaptic) -> Unit,
        onLoginFieldFocus: () -> Unit = {},
        onBound: () -> Unit,
        onFailure: (String) -> Unit,
        skipBootstrapNavigation: Boolean = false,
    ): GeckoPrivacyBinding = bindHandle(
        session = AndroidGeckoPrivacySessionHandle(session),
        policy = policy,
        sink = sink,
        onScrollMetrics = onScrollMetrics,
        onMainFrameResponse = onMainFrameResponse,
        onInlineVideoState = onInlineVideoState,
        onInlineVideoOpenRequest = onInlineVideoOpenRequest,
        onInlineVideoGestureHaptic = onInlineVideoGestureHaptic,
        onLoginFieldFocus = onLoginFieldFocus,
        onBound = onBound,
        onFailure = onFailure,
        skipBootstrapNavigation = skipBootstrapNavigation,
    )

    internal fun bindHandle(
        session: GeckoPrivacySessionHandle,
        policy: GeckoPrivacyPolicy,
        sink: GeckoPrivacyEventSink,
        onScrollMetrics: (BrowserEngineScrollMetrics) -> Unit,
        onMainFrameResponse: (GeckoMainFrameResponse) -> Unit,
        onInlineVideoState: (GeckoInlineVideoState) -> Unit,
        onInlineVideoOpenRequest: (GeckoInlineVideoOpenRequest) -> Unit,
        onInlineVideoGestureHaptic: (GeckoInlineVideoGestureHaptic) -> Unit,
        onLoginFieldFocus: () -> Unit = {},
        onBound: () -> Unit,
        onFailure: (String) -> Unit,
        skipBootstrapNavigation: Boolean = false,
    ): GeckoPrivacyBinding {
        val token = UUID.randomUUID().toString()
        val binding = Binding(
            token = token,
            session = session,
            handshake = GeckoPrivacyBindingHandshake(
                requiresSessionBootstrap = !skipBootstrapNavigation,
            ),
            domProbe = edge.createDomProbe(),
            textInputOcclusionProbe = edge.createTextInputOcclusionProbe(),
            inlineVideoOpenGate = GeckoInlineVideoOpenRequestGate(edge::nowUptimeMillis),
            sink = sink,
            onScrollMetrics = onScrollMetrics,
            onMainFrameResponse = onMainFrameResponse,
            onInlineVideoState = onInlineVideoState,
            onInlineVideoOpenRequest = onInlineVideoOpenRequest,
            onInlineVideoGestureHaptic = onInlineVideoGestureHaptic,
            onLoginFieldFocus = onLoginFieldFocus,
            bound = onBound,
            failed = onFailure,
        )
        bindings[token] = binding
        failureDescription?.let { description ->
            bindings.remove(token)
            val onFailure = binding.failed
            binding.failed = null
            onFailure?.invoke(description)
            return closedBinding()
        }
        if (BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS && bindings.size == 1) {
            GeckoPerformanceDiagnostics.addStateListener(performanceDiagnosticsStateListener)
            GeckoPerformanceDiagnostics.addGapListener(performanceDiagnosticsGapListener)
        }
        runWhenReady(binding) {
            if (bindings[token] !== binding) return@runWhenReady
            val delegateFailure = extension?.let { installed ->
                runCatching {
                    session.setMessageDelegate(
                        installed,
                        SessionMessageDelegate(binding),
                        CandyPrivacyHostContract.NATIVE_APP,
                    )
                }.exceptionOrNull()
            }
            if (delegateFailure != null) {
                failBinding(binding, delegateFailure)
                return@runWhenReady
            }
            publish(binding, policy)
        }
        return object : GeckoPrivacyBinding {
            override fun update(policy: GeckoPrivacyPolicy, onReady: () -> Unit) {
                binding.inlineVideoOpenGate.invalidatePolicy(policy, session.isPrivate)
                refreshInlineVideoOpenTimeout(binding)
                val navigated = policy.navigationGeneration != binding.policy.navigationGeneration
                binding.policy = policy
                // The next page starts without choosing; the one that chose is gone.
                if (navigated) endDistractionPicking(binding)
                runWhenReady(binding, onUnavailable = onReady) { publish(binding, policy, onReady) }
            }

            override fun startDistractionPicking(
                highlightArgb: Int,
                listener: PageDistractionsListener,
            ): Boolean {
                if (bindings[token] !== binding || failureDescription != null) return false
                binding.distractionListener?.takeIf { it !== listener }?.onPickingEnded()
                binding.distractionListener = listener
                runWhenReady(binding) { publishDistractionPicking(binding, highlightArgb) }
                return true
            }

            override fun stopDistractionPicking() {
                if (binding.distractionListener == null) return
                binding.distractionListener = null
                runWhenReady(binding) { publishDistractionPicking(binding, highlightArgb = null) }
            }

            override fun actOnDistraction(action: DistractionAction) {
                if (binding.distractionListener == null) return
                runWhenReady(binding) { publishDistractionAction(binding, action) }
            }

            override fun extractPageForReader(onResult: (String?) -> Unit) {
                if (bindings[token] !== binding) {
                    onResult(null)
                    return
                }
                failureDescription?.let {
                    onResult(null)
                    return
                }
                runWhenReady(binding, onUnavailable = { onResult(null) }) {
                    requestReaderExtraction(binding, onResult)
                }
            }

            override fun scrollMetrics(): BrowserEngineScrollMetrics? = binding.scrollMetrics

            override fun probeTextInputOcclusion(
                viewportRect: BrowserViewportRect,
                mode: TextInputOcclusionProbeMode,
                onResult: (TextInputOcclusionProbeResult) -> Unit,
            ) {
                if (
                    bindings[token] !== binding ||
                    failureDescription != null
                ) {
                    onResult(TextInputOcclusionProbeResult.NoFocusedTextInput)
                    return
                }
                runWhenReady(
                    binding = binding,
                    onUnavailable = { onResult(TextInputOcclusionProbeResult.NoFocusedTextInput) },
                ) {
                    if (binding.handshake.isReady) {
                        requestTextInputOcclusion(binding, viewportRect, mode, onResult)
                    } else {
                        binding.sessionReadyCallbacks += {
                            requestTextInputOcclusion(binding, viewportRect, mode, onResult)
                        }
                    }
                }
            }

            override fun probeDom(onResult: (String?) -> Unit) {
                val currentPort = port
                val domProbe = binding.domProbe
                if (!BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS || session.isPrivate ||
                    bindings[token] !== binding || currentPort == null || domProbe == null ||
                    failureDescription != null || !binding.handshake.isReady
                ) {
                    onResult(null)
                    return
                }
                domProbe.start(
                    token = token,
                    revision = binding.handshake.publishedRevision,
                    navigationGeneration = binding.policy.navigationGeneration.toLong(),
                    post = currentPort::postMessage,
                    onResult = onResult,
                )
            }

            override fun cancelDomProbe() {
                binding.domProbe?.cancel()
            }

            override fun setPictureInPicturePlaybackExpected(expected: Boolean) {
                binding.pictureInPicturePlaybackExpected = expected
                if (expected) {
                    binding.pictureInPicturePlaybackRequestGeneration++
                    clearPictureInPictureRestorationRequest(binding)?.invoke(false)
                } else {
                    clearPictureInPicturePreparationRequest(binding)?.invoke(null)
                }
                runWhenReady(binding) {
                    if (
                        bindings[token] === binding &&
                        binding.pictureInPicturePlaybackExpected == expected
                    ) {
                        publishDesiredPictureInPicturePlayback(binding)
                    }
                }
            }

            override fun preparePictureInPicturePlayback(
                identity: GeckoInlineVideoIdentity,
                onResult: (GeckoPictureInPicturePreparation?) -> Unit,
            ) {
                binding.pictureInPicturePlaybackRequestGeneration++
                clearPictureInPictureRestorationRequest(binding)?.invoke(false)
                requestPictureInPicturePreparation(
                    binding = binding,
                    identity = identity,
                    onResult = onResult,
                )
            }

            override fun restorePictureInPicturePresentation(onResult: (Boolean) -> Unit) {
                binding.pictureInPicturePlaybackExpected = false
                clearPictureInPicturePreparationRequest(binding)?.invoke(null)
                val requestGeneration = ++binding.pictureInPicturePlaybackRequestGeneration
                runWhenReady(binding, onUnavailable = { onResult(false) }) {
                    if (
                        binding.pictureInPicturePlaybackRequestGeneration == requestGeneration &&
                        !binding.pictureInPicturePlaybackExpected
                    ) {
                        requestPictureInPictureRestoration(binding, onResult)
                    } else {
                        onResult(false)
                    }
                }
            }

            override fun setInlineVideoPresentation(
                identity: GeckoInlineVideoIdentity?,
                expected: Boolean,
                onResult: (Boolean) -> Unit,
            ) {
                if (!expected) cancelPendingInlineVideoOpen(binding)
                if (bindings[token] !== binding || binding.session.isPrivate) {
                    onResult(false)
                    return
                }
                clearInlineVideoPresentationRequest(binding)?.invoke(false)
                clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
                binding.inlineVideoPresentationDesiredIdentity = identity
                binding.inlineVideoPresentationDesiredExpected = expected
                binding.inlineVideoPresentationDesiredSet = true
                binding.inlineVideoPresentationDeferredResult = onResult
                runWhenReady(
                    binding = binding,
                    onUnavailable = {
                        clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
                    },
                ) {
                    dispatchDesiredInlineVideoPresentation(binding)
                }
            }

            override fun close() {
                cancelPendingInlineVideoOpen(binding)
                bindings.remove(token)
                val pendingForBinding = mutableListOf<PendingReadyAction>()
                val pendingIterator = pendingUntilReady.iterator()
                while (pendingIterator.hasNext()) {
                    val pending = pendingIterator.next()
                    if (pending.binding === binding) {
                        pendingIterator.remove()
                        pendingForBinding += pending
                    }
                }
                endDistractionPicking(binding)
                binding.domProbe?.cancel()
                binding.textInputOcclusionProbe?.cancel()
                clearPictureInPicturePreparationRequest(binding)?.invoke(null)
                clearPictureInPictureRestorationRequest(binding)?.invoke(false)
                clearInlineVideoPresentationRequest(binding)?.invoke(false)
                clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
                if (BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS && bindings.isEmpty()) {
                    GeckoPerformanceDiagnostics.removeStateListener(performanceDiagnosticsStateListener)
                    GeckoPerformanceDiagnostics.removeGapListener(performanceDiagnosticsGapListener)
                }
                cancelTimeout(binding)
                val readerResult = clearReaderRequest(binding)
                val policyCallbacks = binding.policyReadyCallbacks.toList()
                binding.policyReadyCallbacks.clear()
                val sessionCallbacks = binding.sessionReadyCallbacks.toList()
                binding.sessionReadyCallbacks.clear()
                binding.bound = null
                binding.failed = null
                extension?.let { installed ->
                    runCatching {
                        session.setMessageDelegate(
                            installed,
                            null,
                            CandyPrivacyHostContract.NATIVE_APP,
                        )
                    }
                }
                port?.postMessage(
                    JSONObject()
                        .put("type", "remove")
                        .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                        .put("token", token),
                )
                policyCallbacks.forEach { callback -> callback() }
                readerResult?.invoke(null)
                sessionCallbacks.forEach { callback -> callback() }
                pendingForBinding.forEach { pending -> pending.onUnavailable() }
            }
        }
    }

    fun isTrustedBootstrapNavigation(
        session: GeckoSession,
        url: String,
        isDirectNavigation: Boolean,
        hasUserGesture: Boolean,
        isRedirect: Boolean,
    ): Boolean {
        val binding = bindings.values.firstOrNull { candidate -> candidate.session.matches(session) }
            ?: return false
        val extensionBaseUrl = extension?.metaData?.baseUrl ?: return false
        return CandyPrivacyHostContract.isTrustedBootstrapNavigation(
            url = url,
            extensionBaseUrl = extensionBaseUrl,
            token = binding.token,
            isDirectNavigation = isDirectNavigation,
            hasUserGesture = hasUserGesture,
            isRedirect = isRedirect,
        )
    }

    fun isBootstrapNavigation(session: GeckoSession, url: String?): Boolean {
        val binding = bindings.values.firstOrNull { candidate -> candidate.session.matches(session) }
            ?: return false
        val extensionBaseUrl = extension?.metaData?.baseUrl ?: return false
        return url == "${extensionBaseUrl}bootstrap.html?token=${binding.token}"
    }

    private fun acceptExtension(installed: WebExtension?) {
        if (installed == null || installed.id != CandyPrivacyHostContract.EXTENSION_ID) {
            fail(IllegalStateException("Unexpected Privacy host identity"))
            return
        }
        extension = installed
        installed.setMessageDelegate(GlobalMessageDelegate(), CandyPrivacyHostContract.NATIVE_APP)
        edge.allowInPrivateBrowsing(
            extension = installed,
            onSuccess = {
                hostPermissionsReady = true
                releaseIfReady()
            },
            onError = { error -> fail(error ?: IllegalStateException("Privacy private policy failed")) },
        )
    }

    private fun publish(
        binding: Binding,
        policy: GeckoPrivacyPolicy,
        onReady: (() -> Unit)? = null,
    ) {
        if (bindings[binding.token] !== binding) return
        binding.domProbe?.cancel()
        binding.textInputOcclusionProbe?.cancel()
        val readerResult = clearReaderRequest(binding)
        val pictureInPicturePreparationResult =
            clearPictureInPicturePreparationRequest(binding)
        val pictureInPictureRestorationResult =
            clearPictureInPictureRestorationRequest(binding)
        val inlineVideoPresentationResult = clearInlineVideoPresentationRequest(binding)
        if (inlineVideoPresentationResult != null) {
            clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
            binding.inlineVideoPresentationDeferredResult = inlineVideoPresentationResult
        }
        binding.policy = policy
        binding.scrollMetrics = null
        binding.handshake = GeckoPrivacyBindingHandshakeRules.publish(binding.handshake)
        binding.inlineVideoOpenGate.publish(
            next = policy,
            revision = binding.handshake.publishedRevision,
            isPrivate = binding.session.isPrivate,
        )
        refreshInlineVideoOpenTimeout(binding)
        onReady?.let(binding.policyReadyCallbacks::add)
        refreshTimeout(binding)
        port?.postMessage(
            policy.toMessage(binding.token, binding.handshake.publishedRevision)
                .apply {
                    binding.tabId?.let { put("tabId", it) }
                    if (!binding.handshake.requiresSessionBootstrap) {
                        put("skipBootstrap", true)
                    }
                }
                .put("domDiagnosticsEnabled", BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS && !binding.session.isPrivate)
                .put(
                    "performanceDiagnosticsEnabled",
                    BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS &&
                        GeckoPerformanceDiagnostics.isRecording &&
                        !binding.session.isPrivate,
                ),
        )
        readerResult?.invoke(null)
        pictureInPicturePreparationResult?.invoke(null)
        pictureInPictureRestorationResult?.invoke(false)
    }

    private fun onPortMessage(message: Any, sourcePort: WebExtension.Port) {
        if (sourcePort !== port) return
        val value = message as? JSONObject ?: return
        if (value.optInt("protocolVersion", -1) != CandyPrivacyHostContract.PROTOCOL_VERSION) return
        when (value.optString("type")) {
            "ready" -> {
                extensionRulesReady = true
                publishWebRtcPolicy()
            }
            "webrtc-policy-ready" -> {
                if (value.optLong("revision", -1) != webRtcPolicyRevision) return
                webRtcPolicyReady = true
                edge.removeCallbacks(reconnectTimeout)
                republishActiveBindings()
                releaseIfReady()
                val callbacks = webRtcPolicyReadyCallbacks.toList()
                webRtcPolicyReadyCallbacks.clear()
                callbacks.forEach { callback -> callback() }
            }
            "policy-ready" -> {
                val binding = bindings[value.optString("token")] ?: return
                val transition = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(
                    state = binding.handshake,
                    revision = value.optLong("revision", -1),
                )
                if (!transition.accepted) return
                binding.handshake = transition.state
                binding.inlineVideoOpenGate.acknowledge(value.optLong("revision", -1))
                if (transition.startBootstrap) startBootstrap(binding)
                if (binding.handshake.isCurrentPolicyAcknowledged) {
                    publishPerformanceDiagnosticsState(binding)
                    val callbacks = binding.policyReadyCallbacks.toList()
                    binding.policyReadyCallbacks.clear()
                    callbacks.forEach { callback -> callback() }
                    publishDesiredPictureInPicturePlayback(binding)
                    dispatchDesiredInlineVideoPresentation(binding)
                    dispatchPendingInlineVideoOpen(binding)
                }
                refreshTimeout(binding)
                completeBindingIfReady(binding)
            }
            "session-bound" -> {
                val binding = bindings[value.optString("token")] ?: return
                val transition = GeckoPrivacyBindingHandshakeRules.bindSession(
                    state = binding.handshake,
                    revision = value.optLong("revision", -1),
                )
                if (!transition.accepted) return
                value.optInt("tabId", -1).takeIf { it >= 0 }?.let { binding.tabId = it }
                binding.handshake = transition.state
                refreshTimeout(binding)
                completeBindingIfReady(binding)
            }
            "events" -> acceptEvents(value)
            "main-frame-response" -> acceptMainFrameResponse(value)
            "safe-area-fallback" -> acceptSafeAreaFallback(value)
            "status-bar-backdrop" -> acceptPageSignal(value) { generation, color ->
                copy(statusBarBackdropNavigationGeneration = generation, statusBarBackdropThemeColor = color)
            }
            "site-color" -> acceptPageSignal(value) { generation, color ->
                copy(siteThemeColorNavigationGeneration = generation, siteThemeColor = color)
            }
            "reader-available" -> acceptPageSignal(value) { generation, _ ->
                copy(
                    readerAvailableNavigationGeneration = generation,
                    readerAvailable = value.optBoolean("readerAvailable"),
                )
            }
            "scroll-metrics" -> acceptScrollMetrics(value)
            "inline-video-state" -> acceptInlineVideoState(value)
            "inline-video-open-request" -> acceptInlineVideoOpenRequest(value)
            "inline-video-gesture-haptic" -> acceptInlineVideoGestureHaptic(value)
            "inline-video-presentation-result" -> acceptInlineVideoPresentationResult(value)
            "picture-in-picture-playback-result" ->
                acceptPictureInPicturePlaybackResult(value)
            "reader-result" -> acceptReaderResult(value)
            "distraction-hidden" -> acceptDistractionHidden(value)
            "distraction-outlined" -> acceptDistractionOutlined(value)
            "login-field-focus" -> {
                val binding = bindings[value.optString("token")] ?: return
                // Private tabs never offer the vault; a message from an older page is stale.
                if (
                    binding.session.isPrivate ||
                    binding.handshake.publishedRevision != value.optLong("revision", -1) ||
                    binding.policy.navigationGeneration != value.optInt("navigationGeneration", -1)
                ) {
                    return
                }
                binding.onLoginFieldFocus()
            }
            "text-input-occlusion-result" -> {
                val binding = bindings[value.optString("token")] ?: return
                if (
                    binding.handshake.publishedRevision != value.optLong("revision", -1) ||
                    binding.policy.navigationGeneration !=
                    value.optInt("navigationGeneration", -1)
                ) {
                    return
                }
                binding.textInputOcclusionProbe?.accept(value)
            }
            "dom-probe-result" -> {
                if (!BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS) return
                val binding = bindings[value.optString("token")] ?: return
                if (binding.session.isPrivate ||
                    binding.handshake.publishedRevision != value.optLong("revision", -1) ||
                    binding.policy.navigationGeneration != value.optInt("navigationGeneration", -1)
                ) return
                binding.domProbe?.accept(value)
            }
            "failed" -> fail(IllegalStateException(value.optString("reason", "Privacy host failed")))
        }
    }

    private fun publishPerformanceDiagnosticsState(binding: Binding) {
        if (!BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS) return
        if (bindings[binding.token] !== binding || binding.handshake.publishedRevision < 1) return
        port?.postMessage(
            JSONObject()
                .put("type", "performance-diagnostics-state")
                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                .put("token", binding.token)
                .put("revision", binding.handshake.publishedRevision)
                .put(
                    "performanceDiagnosticsEnabled",
                    GeckoPerformanceDiagnostics.isRecording &&
                        !binding.session.isPrivate,
                ),
        )
    }

    private fun requestReaderExtraction(
        binding: Binding,
        onResult: (String?) -> Unit,
    ) {
        if (bindings[binding.token] !== binding || port == null) {
            onResult(null)
            return
        }
        val previousResult = clearReaderRequest(binding)
        nextReaderRequestId = if (nextReaderRequestId >= MAX_SAFE_JAVASCRIPT_INTEGER) {
            1L
        } else {
            nextReaderRequestId + 1L
        }
        val requestId = nextReaderRequestId
        binding.readerRequestId = requestId
        binding.readerResult = onResult
        binding.readerTimeout = Runnable {
            if (binding.readerRequestId == requestId) completeReaderRequest(binding, null)
        }.also { timeout ->
            edge.postDelayed(timeout, READER_EXTRACTION_TIMEOUT_MILLIS)
        }
        val failedResult = runCatching {
            port?.postMessage(
                JSONObject()
                    .put("type", "reader-extract")
                    .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                    .put("token", binding.token)
                    .put("revision", binding.handshake.publishedRevision)
                    .put("requestId", requestId),
            )
        }.exceptionOrNull()?.let { clearReaderRequest(binding) }
        previousResult?.invoke(null)
        failedResult?.invoke(null)
    }

    private fun requestTextInputOcclusion(
        binding: Binding,
        viewportRect: BrowserViewportRect,
        mode: TextInputOcclusionProbeMode,
        onResult: (TextInputOcclusionProbeResult) -> Unit,
    ) {
        val connectedPort = port
        val probe = binding.textInputOcclusionProbe
        if (
            bindings[binding.token] !== binding ||
            failureDescription != null ||
            connectedPort == null ||
            probe == null ||
            !binding.handshake.isReady
        ) {
            onResult(TextInputOcclusionProbeResult.NoFocusedTextInput)
            return
        }
        probe.start(
            token = binding.token,
            revision = binding.handshake.publishedRevision,
            navigationGeneration = binding.policy.navigationGeneration,
            viewportRect = viewportRect,
            mode = mode,
            post = connectedPort::postMessage,
            onResult = onResult,
        )
    }

    private fun publishDistractionPicking(binding: Binding, highlightArgb: Int?) {
        if (bindings[binding.token] !== binding) return
        // Still choosing is a precondition of starting; a stop that arrived since wins.
        if (highlightArgb != null && binding.distractionListener == null) return
        port?.postMessage(
            JSONObject()
                .put("type", "distractions-pick")
                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                .put("token", binding.token)
                .put("active", highlightArgb != null)
                .put("highlightColor", highlightArgb?.let { "#%06x".format(it and 0xFFFFFF) }),
        )
    }

    private fun publishDistractionAction(binding: Binding, action: DistractionAction) {
        if (bindings[binding.token] !== binding || binding.distractionListener == null) return
        port?.postMessage(
            JSONObject()
                .put("type", "distractions-act")
                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                .put("token", binding.token)
                .put(
                    "action",
                    when (action) {
                        DistractionAction.Hide -> "hide"
                        DistractionAction.Larger -> "larger"
                        DistractionAction.Cancel -> "cancel"
                    },
                ),
        )
    }

    private fun acceptDistractionHidden(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        val listener = binding.distractionListener ?: return
        val pageHost = binding.policy.pageHost ?: return
        val selector = value.optString("selector")
        if (
            binding.policy.navigationGeneration != value.optInt("navigationGeneration", -1) ||
            !HiddenDistractionsRules.isValidSelector(selector)
        ) {
            return
        }
        listener.onHidden(pageHost, selector)
    }

    private fun acceptDistractionOutlined(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        val listener = binding.distractionListener ?: return
        if (binding.policy.navigationGeneration != value.optInt("navigationGeneration", -1)) return
        listener.onOutlined(value.optBoolean("outlined"), larger = value.optBoolean("larger"))
    }

    private fun endDistractionPicking(binding: Binding) {
        binding.distractionListener?.also { binding.distractionListener = null }?.onPickingEnded()
    }

    private fun acceptReaderResult(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (binding.handshake.publishedRevision != value.optLong("revision", -1)) return
        if (binding.readerRequestId != value.optLong("requestId", -1)) return
        val result = value.optJSONObject("payload")?.toString()
        clearReaderRequest(binding)?.invoke(result)
    }

    private fun completeReaderRequest(binding: Binding, result: String?) {
        clearReaderRequest(binding)?.invoke(result)
    }

    private fun clearReaderRequest(binding: Binding): ((String?) -> Unit)? {
        binding.readerTimeout?.let(edge::removeCallbacks)
        binding.readerTimeout = null
        binding.readerRequestId = null
        return binding.readerResult.also { binding.readerResult = null }
    }

    private fun acceptEvents(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        val batchRevision = value.optLong("revision", -1)
        val isCurrentRevision = binding.handshake.publishedRevision == batchRevision
        // A candidate request can beat the navigation policy update. Only this non-blocking signal
        // may cross that race; BrowserController still requires its recorded page host to match.
        val isPastRevision = batchRevision in 1L until binding.handshake.publishedRevision
        if (!isCurrentRevision && !isPastRevision) return
        val events = value.optJSONArray("events") ?: return
        repeat(minOf(events.length(), MAX_EVENTS_PER_BATCH)) { index ->
            val event = events.optJSONObject(index) ?: return@repeat
            val isCompatibilityObservation = event.optBoolean(
                "compatibilityObservation",
                false,
            )
            if (!isCurrentRevision && !isCompatibilityObservation) return@repeat
            val requestUrl = event.optString("requestUrl").take(MAX_URL_CHARS)
            if (!requestUrl.startsWith("http://") && !requestUrl.startsWith("https://")) return@repeat
            binding.sink.onEvent(
                GeckoPrivacyEvent(
                    requestUrl = requestUrl,
                    pageUrl = event.optString("pageUrl").takeIf(String::isNotBlank)
                        ?.take(MAX_URL_CHARS),
                    ruleId = event.optString("ruleId").takeIf(String::isNotBlank)?.take(128),
                    wasBlocked = event.optString("action") == "B",
                    isBuiltIn = event.optBoolean("builtIn", false),
                    isCompatibilityObservation = isCompatibilityObservation,
                    source = event.optString("source").takeIf(String::isNotBlank)?.take(64),
                ),
            )
        }
    }

    private fun acceptMainFrameResponse(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (binding.handshake.publishedRevision != value.optLong("revision", -1)) return
        val response = GeckoMainFrameResponseRules.resolve(
            url = value.optString("url"),
            statusCode = value.optInt("statusCode", -1),
            navigationGeneration = value.optInt("navigationGeneration", -1),
            isCloudflareChallenge = value.optBoolean("cloudflareChallenge", false),
        ) ?: return
        if (response.navigationGeneration != binding.policy.navigationGeneration) return
        if (response.isCloudflareChallenge) {
            binding.sink.onEvent(
                GeckoPrivacyEvent(
                    requestUrl = response.url,
                    pageUrl = response.url,
                    ruleId = null,
                    wasBlocked = false,
                    isBuiltIn = false,
                    isCompatibilityObservation = false,
                    isCloudflareChallengeResponse = true,
                ),
            )
        }
        binding.onMainFrameResponse(response)
    }

    private fun acceptSafeAreaFallback(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (binding.handshake.publishedRevision != value.optLong("revision", -1)) return
        val navigationGeneration = value.optInt("navigationGeneration", -1)
        if (
            navigationGeneration < 0 ||
            navigationGeneration != binding.policy.navigationGeneration
        ) {
            return
        }
        binding.sink.onEvent(
            GeckoPrivacyEvent(
                requestUrl = "",
                pageUrl = binding.policy.pageHost?.let { host -> "https://$host/" },
                ruleId = null,
                wasBlocked = false,
                isBuiltIn = false,
                isCompatibilityObservation = false,
                safeAreaFallbackNavigationGeneration = navigationGeneration,
                safeAreaFallbackThemeColor = value.optString("themeColor")
                    .takeIf { color ->
                        color.isNotBlank() && color.length <= MAX_THEME_COLOR_LENGTH
                    },
                safeAreaFallbackIsTopHeader = value.optBoolean("topHeader", false),
            ),
        )
    }

    /** What the page reports for the chrome: a color, or whether it reads as an article. */
    private fun acceptPageSignal(
        value: JSONObject,
        report: GeckoPrivacyEvent.(navigationGeneration: Int, themeColor: String?) -> GeckoPrivacyEvent,
    ) {
        val binding = bindings[value.optString("token")] ?: return
        if (binding.handshake.publishedRevision != value.optLong("revision", -1)) return
        val navigationGeneration = value.optInt("navigationGeneration", -1)
        if (navigationGeneration < 0 || navigationGeneration != binding.policy.navigationGeneration) return
        val themeColor = value.optString("themeColor")
            .takeIf { color -> color.isNotBlank() && color.length <= MAX_THEME_COLOR_LENGTH }
        binding.sink.onEvent(
            GeckoPrivacyEvent(
                requestUrl = "",
                pageUrl = binding.policy.pageHost?.let { host -> "https://$host/" },
                ruleId = null,
                wasBlocked = false,
                isBuiltIn = false,
                isCompatibilityObservation = false,
            ).report(navigationGeneration, themeColor),
        )
    }

    private fun acceptScrollMetrics(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        val metrics = geckoScrollMetricsFromMessage(
            message = value,
            currentRevision = binding.handshake.publishedRevision,
        ) ?: return
        binding.scrollMetrics = metrics
        binding.onScrollMetrics(metrics)
    }

    private fun acceptInlineVideoState(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (binding.session.isPrivate) return
        val state = geckoInlineVideoStateFromMessage(
            message = value,
            currentRevision = binding.handshake.publishedRevision,
            currentNavigationGeneration = binding.policy.navigationGeneration,
        ) ?: return
        if (!binding.policy.inlineMediaPlayerEnabled && state.isActive) return
        if (
            shouldClearInlineVideoPresentationDesire(
                wasPresented = binding.inlineVideoPresented,
                isPresented = state.isPresented,
                presentationDesired = binding.inlineVideoPresentationDesiredExpected,
            )
        ) {
            binding.inlineVideoPresentationDesiredIdentity = null
            binding.inlineVideoPresentationDesiredExpected = false
            binding.inlineVideoPresentationDesiredSet = true
        }
        binding.inlineVideoPresented = state.isPresented
        binding.inlineVideoOpenGate.updateCandidate(value.optLong("revision", -1), state)
        binding.onInlineVideoState(state)
        dispatchPendingInlineVideoOpen(binding)
    }

    private fun acceptInlineVideoOpenRequest(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (
            binding.session.isPrivate ||
            !binding.policy.inlineMediaPlayerEnabled
        ) {
            cancelPendingInlineVideoOpen(binding)
            return
        }
        val revision = value.optLong("revision", -1)
        val request = geckoInlineVideoOpenRequestFromMessage(
            message = value,
            currentRevision = if (revision == binding.handshake.publishedRevision) {
                binding.handshake.publishedRevision
            } else {
                binding.handshake.acknowledgedRevision
            },
            currentNavigationGeneration = binding.policy.navigationGeneration,
        ) ?: return
        val accepted = binding.inlineVideoOpenGate.accept(
            request = request,
            revision = revision,
            mode = value.optString("mode").takeIf(String::isNotEmpty),
        )
        refreshInlineVideoOpenTimeout(binding)
        accepted?.let(binding.onInlineVideoOpenRequest)
    }

    private fun dispatchPendingInlineVideoOpen(binding: Binding) {
        val request = binding.inlineVideoOpenGate.takeReady()
        refreshInlineVideoOpenTimeout(binding)
        if (bindings[binding.token] === binding) request?.let(binding.onInlineVideoOpenRequest)
    }

    private fun cancelPendingInlineVideoOpen(binding: Binding) {
        binding.inlineVideoOpenGate.cancel()
        refreshInlineVideoOpenTimeout(binding)
    }

    private fun refreshInlineVideoOpenTimeout(binding: Binding) {
        binding.inlineVideoOpenTimeout?.let(edge::removeCallbacks)
        binding.inlineVideoOpenTimeout = null
        val deadline = binding.inlineVideoOpenGate.pendingDeadlineMillis ?: return
        binding.inlineVideoOpenTimeout = Runnable {
            if (bindings[binding.token] === binding &&
                binding.inlineVideoOpenGate.pendingDeadlineMillis == deadline
            ) {
                cancelPendingInlineVideoOpen(binding)
            }
        }.also { timeout ->
            edge.postDelayed(timeout, (deadline - edge.nowUptimeMillis()).coerceAtLeast(0))
        }
    }

    private fun acceptInlineVideoGestureHaptic(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (
            binding.session.isPrivate ||
            !binding.policy.inlineMediaPlayerEnabled ||
            !binding.handshake.isCurrentPolicyAcknowledged ||
            !binding.inlineVideoPresented
        ) {
            return
        }
        val haptic = geckoInlineVideoGestureHapticFromMessage(
            message = value,
            currentRevision = binding.handshake.publishedRevision,
            currentNavigationGeneration = binding.policy.navigationGeneration,
        ) ?: return
        binding.onInlineVideoGestureHaptic(haptic)
    }

    private fun publishDesiredPictureInPicturePlayback(binding: Binding) {
        if (
            bindings[binding.token] !== binding ||
            !binding.handshake.isCurrentPolicyAcknowledged ||
            // A policy-ready callback may already own a request-bound restoration. Sending
            // another expected=false would invalidate its content-side frame acknowledgement.
            binding.pictureInPictureRestorationRequestId != null
        ) {
            return
        }
        port?.postMessage(
            pictureInPicturePlaybackMessage(
                token = binding.token,
                revision = binding.handshake.publishedRevision,
                expected = binding.pictureInPicturePlaybackExpected,
            ),
        )
    }

    private fun requestPictureInPicturePreparation(
        binding: Binding,
        identity: GeckoInlineVideoIdentity,
        onResult: (GeckoPictureInPicturePreparation?) -> Unit,
    ) {
        val connectedPort = port
        if (
            bindings[binding.token] !== binding ||
            binding.session.isPrivate ||
            connectedPort == null ||
            !binding.handshake.isCurrentPolicyAcknowledged ||
            !binding.pictureInPicturePlaybackExpected
        ) {
            onResult(null)
            return
        }
        clearPictureInPictureRestorationRequest(binding)?.invoke(false)
        clearPictureInPicturePreparationRequest(binding)?.invoke(null)
        nextPictureInPicturePreparationRequestId =
            if (nextPictureInPicturePreparationRequestId >= MAX_SAFE_JAVASCRIPT_INTEGER) {
                1L
            } else {
                nextPictureInPicturePreparationRequestId + 1L
            }
        val requestId = nextPictureInPicturePreparationRequestId
        binding.pictureInPicturePreparationRequestId = requestId
        binding.pictureInPicturePreparationIdentity = identity
        binding.pictureInPicturePreparationResult = onResult
        binding.pictureInPicturePreparationTimeout = Runnable {
            if (binding.pictureInPicturePreparationRequestId == requestId) {
                clearPictureInPicturePreparationRequest(binding)?.invoke(null)
            }
        }.also { timeout ->
            edge.postDelayed(timeout, PICTURE_IN_PICTURE_PREPARATION_TIMEOUT_MILLIS)
        }
        connectedPort.postMessage(
            pictureInPicturePreparationMessage(
                token = binding.token,
                revision = binding.handshake.publishedRevision,
                navigationGeneration = binding.policy.navigationGeneration,
                requestId = requestId,
                identity = identity,
            ),
        )
    }

    private fun requestPictureInPictureRestoration(
        binding: Binding,
        onResult: (Boolean) -> Unit,
    ) {
        val connectedPort = port
        if (
            bindings[binding.token] !== binding ||
            binding.session.isPrivate ||
            connectedPort == null ||
            !binding.handshake.isCurrentPolicyAcknowledged
        ) {
            onResult(false)
            return
        }
        clearPictureInPictureRestorationRequest(binding)?.invoke(false)
        nextPictureInPicturePreparationRequestId =
            if (nextPictureInPicturePreparationRequestId >= MAX_SAFE_JAVASCRIPT_INTEGER) {
                1L
            } else {
                nextPictureInPicturePreparationRequestId + 1L
            }
        val requestId = nextPictureInPicturePreparationRequestId
        binding.pictureInPictureRestorationRequestId = requestId
        binding.pictureInPictureRestorationResult = onResult
        binding.pictureInPictureRestorationTimeout = Runnable {
            if (binding.pictureInPictureRestorationRequestId == requestId) {
                clearPictureInPictureRestorationRequest(binding)?.invoke(false)
            }
        }.also { timeout ->
            edge.postDelayed(timeout, PICTURE_IN_PICTURE_PREPARATION_TIMEOUT_MILLIS)
        }
        connectedPort.postMessage(
            pictureInPictureRestorationMessage(
                token = binding.token,
                revision = binding.handshake.publishedRevision,
                navigationGeneration = binding.policy.navigationGeneration,
                requestId = requestId,
            ),
        )
    }

    private fun acceptPictureInPicturePlaybackResult(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        when (
            geckoPictureInPicturePlaybackResultRoute(
                message = value,
                preparationRequestId = binding.pictureInPicturePreparationRequestId,
                restorationRequestId = binding.pictureInPictureRestorationRequestId,
            )
        ) {
            GeckoPictureInPicturePlaybackResultRoute.Restoration -> {
                val requestId = binding.pictureInPictureRestorationRequestId ?: return
                val restored = geckoPictureInPictureRestorationResultFromMessage(
                    message = value,
                    currentRevision = binding.handshake.publishedRevision,
                    currentNavigationGeneration = binding.policy.navigationGeneration,
                    expectedRequestId = requestId,
                ) ?: return
                clearPictureInPictureRestorationRequest(binding)?.invoke(restored)
            }
            GeckoPictureInPicturePlaybackResultRoute.Preparation -> {
                val requestId = binding.pictureInPicturePreparationRequestId ?: return
                val identity = binding.pictureInPicturePreparationIdentity ?: return
                val preparation = geckoPictureInPicturePreparationFromMessage(
                    message = value,
                    currentRevision = binding.handshake.publishedRevision,
                    currentNavigationGeneration = binding.policy.navigationGeneration,
                    expectedRequestId = requestId,
                    expectedIdentity = identity,
                )
                clearPictureInPicturePreparationRequest(binding)?.invoke(preparation)
            }
            GeckoPictureInPicturePlaybackResultRoute.Stale -> Unit
        }
    }

    private fun clearPictureInPictureRestorationRequest(
        binding: Binding,
    ): ((Boolean) -> Unit)? {
        binding.pictureInPictureRestorationTimeout?.let(edge::removeCallbacks)
        binding.pictureInPictureRestorationTimeout = null
        binding.pictureInPictureRestorationRequestId = null
        return binding.pictureInPictureRestorationResult.also {
            binding.pictureInPictureRestorationResult = null
        }
    }

    private fun clearPictureInPicturePreparationRequest(
        binding: Binding,
    ): ((GeckoPictureInPicturePreparation?) -> Unit)? {
        binding.pictureInPicturePreparationTimeout?.let(edge::removeCallbacks)
        binding.pictureInPicturePreparationTimeout = null
        binding.pictureInPicturePreparationRequestId = null
        binding.pictureInPicturePreparationIdentity = null
        return binding.pictureInPicturePreparationResult.also {
            binding.pictureInPicturePreparationResult = null
        }
    }

    private fun dispatchDesiredInlineVideoPresentation(binding: Binding) {
        if (
            bindings[binding.token] !== binding ||
            !binding.handshake.isCurrentPolicyAcknowledged ||
            !binding.inlineVideoPresentationDesiredSet ||
            binding.inlineVideoPresentationRequestId != null
        ) {
            return
        }
        val onResult = clearDeferredInlineVideoPresentationResult(binding) ?: {}
        requestInlineVideoPresentation(
            binding = binding,
            identity = binding.inlineVideoPresentationDesiredIdentity,
            expected = binding.inlineVideoPresentationDesiredExpected,
            onResult = onResult,
        )
    }

    private fun requestInlineVideoPresentation(
        binding: Binding,
        identity: GeckoInlineVideoIdentity?,
        expected: Boolean,
        onResult: (Boolean) -> Unit,
    ) {
        val connectedPort = port
        if (
            bindings[binding.token] !== binding ||
            connectedPort == null ||
            !binding.handshake.isCurrentPolicyAcknowledged ||
            (expected && identity == null)
        ) {
            onResult(false)
            return
        }
        clearInlineVideoPresentationRequest(binding)?.invoke(false)
        nextInlineVideoPresentationRequestId =
            if (nextInlineVideoPresentationRequestId >= MAX_SAFE_JAVASCRIPT_INTEGER) {
                1L
            } else {
                nextInlineVideoPresentationRequestId + 1L
            }
        val requestId = nextInlineVideoPresentationRequestId
        binding.inlineVideoPresentationRequestId = requestId
        binding.inlineVideoPresentationResult = onResult
        binding.inlineVideoPresentationTimeout = Runnable {
            if (binding.inlineVideoPresentationRequestId == requestId) {
                clearInlineVideoPresentationRequest(binding)?.invoke(false)
            }
        }.also { timeout ->
            edge.postDelayed(timeout, INLINE_VIDEO_PRESENTATION_TIMEOUT_MILLIS)
        }
        connectedPort.postMessage(
            inlineVideoPresentationMessage(
                token = binding.token,
                revision = binding.handshake.publishedRevision,
                navigationGeneration = binding.policy.navigationGeneration,
                requestId = requestId,
                identity = identity,
                expected = expected,
            ),
        )
    }

    private fun acceptInlineVideoPresentationResult(value: JSONObject) {
        val binding = bindings[value.optString("token")] ?: return
        if (
            binding.handshake.publishedRevision != value.optLong("revision", -1) ||
            binding.policy.navigationGeneration != value.optInt("navigationGeneration", -1) ||
            binding.inlineVideoPresentationRequestId != value.optLong("requestId", -1)
        ) {
            return
        }
        clearInlineVideoPresentationRequest(binding)?.invoke(value.optBoolean("accepted", false))
    }

    private fun clearInlineVideoPresentationRequest(binding: Binding): ((Boolean) -> Unit)? {
        binding.inlineVideoPresentationTimeout?.let(edge::removeCallbacks)
        binding.inlineVideoPresentationTimeout = null
        binding.inlineVideoPresentationRequestId = null
        return binding.inlineVideoPresentationResult.also {
            binding.inlineVideoPresentationResult = null
        }
    }

    private fun clearDeferredInlineVideoPresentationResult(
        binding: Binding,
    ): ((Boolean) -> Unit)? = binding.inlineVideoPresentationDeferredResult.also {
        binding.inlineVideoPresentationDeferredResult = null
    }

    private fun runWhenReady(
        binding: Binding,
        onUnavailable: () -> Unit = {},
        action: () -> Unit,
    ) {
        if (bindings[binding.token] !== binding) {
            onUnavailable()
            return
        }
        failureDescription?.let { description ->
            val onFailure = binding.failed
            binding.failed = null
            onFailure?.invoke(description)
            onUnavailable()
            return
        }
        if (extensionRulesReady && hostPermissionsReady && webRtcPolicyReady) {
            action()
        } else {
            pendingUntilReady += PendingReadyAction(
                binding = binding,
                action = action,
                onUnavailable = onUnavailable,
            )
        }
    }

    private fun armTimeout(binding: Binding, phase: String) {
        cancelTimeout(binding)
        val timeout = Runnable {
            if (bindings[binding.token] === binding) {
                failBinding(
                    binding,
                    IllegalStateException(
                        "Candy Privacy host timed out during $phase",
                    ),
                )
            }
        }
        binding.timeout = timeout
        edge.postDelayed(timeout, BINDING_TIMEOUT_MILLIS)
    }

    private fun failBinding(binding: Binding, error: Throwable) {
        if (bindings.remove(binding.token) !== binding) return
        cancelPendingInlineVideoOpen(binding)
        val pendingForBinding = mutableListOf<PendingReadyAction>()
        val pendingIterator = pendingUntilReady.iterator()
        while (pendingIterator.hasNext()) {
            val pending = pendingIterator.next()
            if (pending.binding === binding) {
                pendingIterator.remove()
                pendingForBinding += pending
            }
        }
        endDistractionPicking(binding)
        binding.domProbe?.cancel()
        binding.textInputOcclusionProbe?.cancel()
        cancelTimeout(binding)
        clearPictureInPicturePreparationRequest(binding)?.invoke(null)
        clearPictureInPictureRestorationRequest(binding)?.invoke(false)
        clearInlineVideoPresentationRequest(binding)?.invoke(false)
        clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
        if (BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS && bindings.isEmpty()) {
            GeckoPerformanceDiagnostics.removeStateListener(performanceDiagnosticsStateListener)
            GeckoPerformanceDiagnostics.removeGapListener(performanceDiagnosticsGapListener)
        }
        val readerResult = clearReaderRequest(binding)
        val policyCallbacks = binding.policyReadyCallbacks.toList()
        binding.policyReadyCallbacks.clear()
        val sessionCallbacks = binding.sessionReadyCallbacks.toList()
        binding.sessionReadyCallbacks.clear()
        binding.bound = null
        val onFailure = binding.failed
        binding.failed = null
        extension?.let { installed ->
            runCatching {
                binding.session.setMessageDelegate(
                    installed,
                    null,
                    CandyPrivacyHostContract.NATIVE_APP,
                )
            }
        }
        port?.postMessage(
            JSONObject()
                .put("type", "remove")
                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                .put("token", binding.token),
        )
        val description = error.message
            ?.takeIf(String::isNotBlank)
            ?.take(MAX_FAILURE_DESCRIPTION_CHARS)
            ?: PRIVACY_FAILURE_DESCRIPTION
        onFailure?.invoke(description)
        policyCallbacks.forEach { callback -> callback() }
        readerResult?.invoke(null)
        sessionCallbacks.forEach { callback -> callback() }
        pendingForBinding.forEach { pending -> pending.onUnavailable() }
        edge.logError(TAG, "Candy Privacy binding timed out", error)
    }

    internal fun markReadyForTesting() {
        extensionRulesReady = true
        hostPermissionsReady = true
        webRtcPolicyReady = true
        releaseIfReady()
    }

    internal fun activeBindingCountForTesting(): Int = bindings.size

    private fun refreshTimeout(binding: Binding) {
        val phase = when {
            !binding.handshake.isCurrentPolicyAcknowledged ->
                "policy revision ${binding.handshake.publishedRevision}"
            binding.bound != null &&
                binding.handshake.requiresSessionBootstrap &&
                !binding.handshake.sessionBound ->
                "session bootstrap binding"
            else -> null
        }
        if (phase == null) {
            cancelTimeout(binding)
        } else {
            armTimeout(binding, phase)
        }
    }

    private fun startBootstrap(binding: Binding) {
        if (bindings[binding.token] !== binding) return
        val installed = extension ?: return
        binding.session.loadUri(
            "${installed.metaData.baseUrl}bootstrap.html?token=${binding.token}",
        )
    }

    private fun completeBindingIfReady(binding: Binding) {
        if (!binding.handshake.isReady || bindings[binding.token] !== binding) return
        binding.bound?.also { binding.bound = null }?.invoke()
        val callbacks = binding.sessionReadyCallbacks.toList()
        binding.sessionReadyCallbacks.clear()
        callbacks.forEach { callback -> callback() }
    }

    private fun scheduleReconnectTimeout() {
        edge.removeCallbacks(reconnectTimeout)
        edge.postDelayed(reconnectTimeout, INITIALIZATION_TIMEOUT_MILLIS)
    }

    private fun republishActiveBindings() {
        bindings.values.toList().forEach { binding ->
            if (bindings[binding.token] !== binding || binding.handshake.publishedRevision == 0L) {
                return@forEach
            }
            if (!binding.handshake.sessionBound) {
                binding.handshake = GeckoPrivacyBindingHandshakeRules.resetForReconnect(
                    binding.handshake,
                )
            }
            publish(binding, binding.policy)
        }
    }

    private fun cancelTimeout(binding: Binding) {
        binding.timeout?.let(edge::removeCallbacks)
        binding.timeout = null
    }

    private fun releaseIfReady() {
        if (
            !extensionRulesReady ||
            !hostPermissionsReady ||
            !webRtcPolicyReady ||
            failureDescription != null
        ) return
        initializationComplete = true
        edge.removeCallbacks(initializationTimeout)
        val actions = pendingUntilReady.toList()
        pendingUntilReady.clear()
        actions.forEach { pending ->
            if (bindings[pending.binding.token] === pending.binding && failureDescription == null) {
                pending.action()
            } else {
                pending.onUnavailable()
            }
        }
        val callbacks = initializationCallbacks.toList()
        initializationCallbacks.clear()
        callbacks.forEach { callback -> callback(true) }
    }

    private fun publishWebRtcPolicy() {
        val connectedPort = port ?: return
        if (!extensionRulesReady || failureDescription != null) return
        val policy = WebRtcProtectionRules.geckoPolicy(webRtcProtectionMode)
        connectedPort.postMessage(
            JSONObject()
                .put("type", "webrtc-policy")
                .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
                .put("revision", webRtcPolicyRevision)
                .put("peerConnectionsEnabled", policy.peerConnectionsEnabled)
                .put("ipHandlingPolicy", policy.ipHandlingPolicy ?: JSONObject.NULL),
        )
    }

    private fun fail(error: Throwable) {
        if (failureDescription != null) return
        edge.removeCallbacks(initializationTimeout)
        edge.removeCallbacks(reconnectTimeout)
        val pendingActions = pendingUntilReady.toList()
        pendingUntilReady.clear()
        val webRtcCallbacks = webRtcPolicyReadyCallbacks.toList()
        webRtcPolicyReadyCallbacks.clear()
        val description = error.message
            ?.takeIf(String::isNotBlank)
            ?.take(MAX_FAILURE_DESCRIPTION_CHARS)
            ?: PRIVACY_FAILURE_DESCRIPTION
        failureDescription = description
        if (BuildConfig.ENABLE_PERFORMANCE_DIAGNOSTICS) {
            GeckoPerformanceDiagnostics.removeStateListener(performanceDiagnosticsStateListener)
            GeckoPerformanceDiagnostics.removeGapListener(performanceDiagnosticsGapListener)
        }
        val callbacks = initializationCallbacks.toList()
        initializationCallbacks.clear()
        callbacks.forEach { callback -> callback(false) }
        val policyCallbacks = mutableListOf<() -> Unit>()
        val sessionCallbacks = mutableListOf<() -> Unit>()
        val failureCallbacks = mutableListOf<(String) -> Unit>()
        val readerResults = bindings.values.toList().mapNotNull { binding ->
            cancelPendingInlineVideoOpen(binding)
            binding.domProbe?.cancel()
            binding.textInputOcclusionProbe?.cancel()
            cancelTimeout(binding)
            clearPictureInPicturePreparationRequest(binding)?.invoke(null)
            clearPictureInPictureRestorationRequest(binding)?.invoke(false)
            clearInlineVideoPresentationRequest(binding)?.invoke(false)
            clearDeferredInlineVideoPresentationResult(binding)?.invoke(false)
            val readerResult = clearReaderRequest(binding)
            policyCallbacks += binding.policyReadyCallbacks
            binding.policyReadyCallbacks.clear()
            sessionCallbacks += binding.sessionReadyCallbacks
            binding.sessionReadyCallbacks.clear()
            binding.bound = null
            binding.failed?.let { onFailure ->
                binding.failed = null
                failureCallbacks += onFailure
            }
            readerResult
        }
        failureCallbacks.forEach { callback -> callback(description) }
        webRtcCallbacks.forEach { callback -> callback() }
        policyCallbacks.forEach { callback -> callback() }
        readerResults.forEach { result -> result(null) }
        sessionCallbacks.forEach { callback -> callback() }
        pendingActions.forEach { pending -> pending.onUnavailable() }
        edge.logError(TAG, "Candy Privacy host unavailable", error)
    }

    private inner class GlobalMessageDelegate : WebExtension.MessageDelegate {
        override fun onConnect(connectedPort: WebExtension.Port) {
            val sender = connectedPort.sender
            if (connectedPort.name != CandyPrivacyHostContract.NATIVE_APP ||
                sender.webExtension.id != CandyPrivacyHostContract.EXTENSION_ID ||
                sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION ||
                sender.session != null
            ) {
                connectedPort.disconnect()
                return
            }
            if (failureDescription != null) {
                connectedPort.disconnect()
                return
            }
            val reconnecting = initializationComplete || port != null
            // A new port means the background page started again. The old port is left to Gecko,
            // which disconnects it with the old page. Disconnecting it here as well crashes when
            // Gecko's own disconnect is already queued: GeckoView then shuts the port's dispatcher
            // down twice (NullHandle in EventDispatcher.shutdownNative). Its messages are ignored.
            port = connectedPort
            extensionRulesReady = false
            webRtcPolicyReady = false
            if (reconnecting) {
                webRtcPolicyRevision++
                bindings.values.forEach(::cancelTimeout)
                scheduleReconnectTimeout()
            }
            connectedPort.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, sourcePort: WebExtension.Port) {
                    this@GeckoViewPrivacyHostRuntime.onPortMessage(message, sourcePort)
                }

                override fun onDisconnect(sourcePort: WebExtension.Port) {
                    if (port === sourcePort) {
                        port = null
                        extensionRulesReady = false
                        webRtcPolicyReady = false
                        bindings.values.forEach(::cancelTimeout)
                        if (initializationComplete && failureDescription == null) {
                            scheduleReconnectTimeout()
                        }
                    }
                }
            })
        }
    }

    private inner class SessionMessageDelegate(
        private val binding: Binding,
    ) : WebExtension.MessageDelegate {
        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender,
        ): GeckoResult<Any> {
            val value = message as? JSONObject
            val accepted = if (value?.optString("type") == "bind-popup") {
                CandyPrivacyHostContract.isTrustedPopupBindingMessage(
                    nativeApp = nativeApp,
                    extensionId = sender.webExtension.id,
                    environmentType = sender.environmentType,
                    expectedEnvironmentType = WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT,
                    hasExpectedSession = binding.session.matches(sender.session),
                    isTopLevel = sender.isTopLevel,
                    messageType = value.optString("type"),
                    messageToken = value.optString("token"),
                    expectedToken = binding.token,
                    messageRevision = value.optLong("revision", -1),
                    currentRevision = binding.handshake.publishedRevision,
                    allowWithoutBootstrap = !binding.handshake.requiresSessionBootstrap,
                )
            } else {
                CandyPrivacyHostContract.isTrustedSessionBindingMessage(
                    nativeApp = nativeApp,
                    extensionId = sender.webExtension.id,
                    environmentType = sender.environmentType,
                    expectedEnvironmentType = WebExtension.MessageSender.ENV_TYPE_EXTENSION,
                    hasExpectedSession = binding.session.matches(sender.session),
                    messageType = value?.optString("type"),
                    messageToken = value?.optString("token"),
                    expectedToken = binding.token,
                    messageRevision = value?.optLong("revision", -1) ?: -1,
                    currentRevision = binding.handshake.publishedRevision,
                    bootstrapStarted = binding.handshake.bootstrapStarted,
                )
            }
            if (accepted) {
                val transition = GeckoPrivacyBindingHandshakeRules.authenticateSession(
                    state = binding.handshake,
                    revision = value?.optLong("revision", -1) ?: -1,
                )
                if (transition.accepted) binding.handshake = transition.state
            }
            return GeckoResult.fromValue(accepted)
        }
    }

    private companion object {
        const val TAG = "CandyPrivacyHost"
        const val MAX_EVENTS_PER_BATCH = 512
        const val MAX_URL_CHARS = 8 * 1_024
        const val MAX_THEME_COLOR_LENGTH = 32
        const val MAX_FAILURE_DESCRIPTION_CHARS = 256
        const val INITIALIZATION_TIMEOUT_MILLIS = 15_000L
        const val BINDING_TIMEOUT_MILLIS = 15_000L
        const val READER_EXTRACTION_TIMEOUT_MILLIS = 15_000L
        const val INLINE_VIDEO_PRESENTATION_TIMEOUT_MILLIS = 2_000L
        const val PICTURE_IN_PICTURE_PREPARATION_TIMEOUT_MILLIS = 2_000L
        const val MAX_SAFE_JAVASCRIPT_INTEGER = 9_007_199_254_740_991L
        const val PRIVACY_FAILURE_DESCRIPTION = "Vola privacy protection failed to initialize"
    }
}

private fun closedBinding(): GeckoPrivacyBinding = object : GeckoPrivacyBinding {
    override fun update(policy: GeckoPrivacyPolicy, onReady: () -> Unit) = onReady()

    override fun extractPageForReader(onResult: (String?) -> Unit) = onResult(null)

    override fun probeTextInputOcclusion(
        viewportRect: BrowserViewportRect,
        mode: TextInputOcclusionProbeMode,
        onResult: (TextInputOcclusionProbeResult) -> Unit,
    ) = onResult(TextInputOcclusionProbeResult.NoFocusedTextInput)

    override fun probeDom(onResult: (String?) -> Unit) = onResult(null)

    override fun cancelDomProbe() = Unit

    override fun scrollMetrics(): BrowserEngineScrollMetrics? = null

    override fun setPictureInPicturePlaybackExpected(expected: Boolean) = Unit

    override fun preparePictureInPicturePlayback(
        identity: GeckoInlineVideoIdentity,
        onResult: (GeckoPictureInPicturePreparation?) -> Unit,
    ) = onResult(null)

    override fun restorePictureInPicturePresentation(onResult: (Boolean) -> Unit) =
        onResult(false)

    override fun setInlineVideoPresentation(
        identity: GeckoInlineVideoIdentity?,
        expected: Boolean,
        onResult: (Boolean) -> Unit,
    ) = onResult(false)

    override fun close() = Unit
}

internal object GeckoBootstrapNavigationRules {
    fun isInternalBootstrapUrl(url: String?): Boolean {
        val candidate = url?.trim() ?: return false
        val schemeEnd = candidate.indexOf("://")
        if (schemeEnd <= 0) return false
        if (!candidate.substring(0, schemeEnd).equals("moz-extension", ignoreCase = true)) {
            return false
        }
        val path = candidate.substring(schemeEnd + 3)
            .substringAfter('/', missingDelimiterValue = "")
            .substringBefore('?')
            .substringBefore('#')
        return path.equals("bootstrap.html", ignoreCase = true) ||
            path.endsWith("/bootstrap.html", ignoreCase = true)
    }

    fun filterHistory(urls: List<String>, currentIndex: Int): Pair<List<String>, Int>? {
        if (urls.isEmpty()) return null
        if (currentIndex in urls.indices && isInternalBootstrapUrl(urls[currentIndex])) return null
        val kept = mutableListOf<String>()
        var mappedIndex = -1
        urls.forEachIndexed { index, url ->
            if (!isInternalBootstrapUrl(url)) {
                if (index <= currentIndex) mappedIndex = kept.size
                kept += url
            }
        }
        if (kept.isEmpty()) return null
        return kept to mappedIndex.coerceAtLeast(0)
    }
}

internal class GeckoExtensionListGate {
    private var generation = 0L

    fun nextGeneration(): Long = ++generation

    fun isCurrent(candidate: Long): Boolean = candidate == generation
}
