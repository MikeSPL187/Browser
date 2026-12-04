package dev.sk2andy.materialbrowser.browser.systemwebview

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.UiThread
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.sk2andy.materialbrowser.blocking.ContentBlocker
import dev.sk2andy.materialbrowser.blocking.ConsentRequestRules
import dev.sk2andy.materialbrowser.blocking.CandyDecisionAction
import dev.sk2andy.materialbrowser.blocking.CandyMatcherSnapshot
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineCapabilities
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineRules
import dev.sk2andy.materialbrowser.browser.AntiFingerprintingRules
import dev.sk2andy.materialbrowser.browser.AntiFingerprintingScript
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.UserAgentBrandVersion
import dev.sk2andy.materialbrowser.browser.credentials.PasskeySupport
import dev.sk2andy.materialbrowser.browser.BrowserEngineAuthPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineAuthPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineBooleanResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineContentPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineFileCapture
import dev.sk2andy.materialbrowser.browser.BrowserEngineFilePromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineFilePromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineMediaPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineNavigationTarget
import dev.sk2andy.materialbrowser.browser.BrowserEnginePermissionCancellation
import dev.sk2andy.materialbrowser.browser.BrowserEnginePermissionSetResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollMetrics
import dev.sk2andy.materialbrowser.browser.BrowserViewportRect
import dev.sk2andy.materialbrowser.browser.PrivacySignalDocumentScript
import dev.sk2andy.materialbrowser.browser.PrivacySignalSettings
import dev.sk2andy.materialbrowser.browser.SiteCertificate
import dev.sk2andy.materialbrowser.browser.SiteCertificateRules
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeMode
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionProbeResult
import dev.sk2andy.materialbrowser.browser.TextInputOcclusionScript
import dev.sk2andy.materialbrowser.browser.TlsErrorRules
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.DesktopSiteRules
import dev.sk2andy.materialbrowser.browser.DesktopViewportScript
import dev.sk2andy.materialbrowser.browser.VideoAutoplayBlockerScript
import dev.sk2andy.materialbrowser.browser.WebRtcBlockerScript
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionMode
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionRules
import dev.sk2andy.materialbrowser.browser.WebContentAnimationPolicyScript
import dev.sk2andy.materialbrowser.browser.WebContentTopInsetMode
import dev.sk2andy.materialbrowser.browser.WebContentTopInsetRules
import dev.sk2andy.materialbrowser.browser.WebContentTopInsetScript
import dev.sk2andy.materialbrowser.browser.WebContentTopInsetTransitionRules
import dev.sk2andy.materialbrowser.browser.smoothWebContentTopInsetChange
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineContentKind
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreparedSession
import dev.sk2andy.materialbrowser.browser.engine.GeckoCloseRequestListener
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.integration.ExternalAuthNavigationRules
import dev.sk2andy.materialbrowser.browser.systemwebview.credentials.SystemWebViewCredentials
import dev.sk2andy.materialbrowser.browser.systemwebview.commands.WebViewProfileCookies
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineEventSink
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.ContentEvictionRecovery
import dev.sk2andy.materialbrowser.browser.engine.EngineSessionState
import dev.sk2andy.materialbrowser.browser.engine.EvictionKillAction
import dev.sk2andy.materialbrowser.browser.engine.GeckoAndroidPermissionRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoAuthPromptListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowsingData
import dev.sk2andy.materialbrowser.browser.engine.GeckoContentPermissionRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoContextDownloadRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadCancellation
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadFailure
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadResponseListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadResponseRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoExternalDownloadResponse
import dev.sk2andy.materialbrowser.browser.engine.GeckoFilePromptListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoFullscreenStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoMainFrameNavigationRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaPermissionRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNewSessionListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNewSessionRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEventSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingHostState
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingInteractionDelegate
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsetHost
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsetLayout
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsets
import dev.sk2andy.materialbrowser.browser.engine.GeckoWebPromptListener
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptMenuCommand
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptRuntime
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequestFactory
import dev.sk2andy.materialbrowser.data.SafeDownloadValues
import dev.sk2andy.materialbrowser.data.UserScriptValueStore
import dev.sk2andy.materialbrowser.reader.ReaderExtractionParser
import dev.sk2andy.materialbrowser.reader.ReaderExtractionScript
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommandType
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEvent
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEventType
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineFailureKind
import java.io.ByteArrayInputStream
import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Android System WebView runtime. No Gecko type is instantiated by this adapter. */
private data class SystemWebViewRequestPrivacyState(
    val policy: GeckoPrivacyPolicy,
    val candyMatcher: CandyMatcherSnapshot,
)

internal class SystemWebViewBrowserEngineFactory(
    private val context: Context,
) : AndroidBrowserEngineFactory {
    override val kind = AndroidBrowserEngineKind.SystemWebView
    override val capabilities = AndroidBrowserEngineRules.capabilities(
        kind = AndroidBrowserEngineKind.SystemWebView,
        systemWebViewToppingsSupported = isToppingsSupported(),
    )
    override val runtimeVersionName: String?
        get() = WebView.getCurrentWebViewPackage()?.versionName

    private var scripts = emptyList<UserScript>()
    private var toppingDelegate = GeckoToppingInteractionDelegate.None
    private var toppingStateListener: (GeckoToppingHostState) -> Unit = {}
    private var blockThirdPartyCookies = true
    private var passkeysEnabled = PasskeySupport.DEFAULT_ENABLED
    private var webRtcProtectionMode = WebRtcProtectionMode.Default
    private var fontSizeFactor = 1f
    private var forceDarkWebsites = false
    private val appContext = context.applicationContext
    private val shutDown = AtomicBoolean(false)
    private val sessions = mutableSetOf<SystemWebViewBrowserEngineSession>()
    private val preparedSessions = mutableMapOf<String, SystemWebViewPreparedSession>()
    private val activePrivateProfileCounts = ConcurrentHashMap<String, Int>()
    private val knownCookieManagers = mutableListOf<CookieManager>()
    private var privateGeneration = WebViewProfileRules.newPrivateGeneration()
    private val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vola-webview-profile-cleanup").apply { isDaemon = true }
    }
    private val regularDownloadTransfer = SystemWebViewPrivateDownloadTransfer(
        appContext,
        forgetRetriesOnClose = false,
    )
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            onAppStopped()
        }
    }
    private val toppingRuntime = UserScriptRuntime(
        valueStore = UserScriptValueStore(appContext),
        onMenuCommandsChanged = { tabId, commands ->
            toppingDelegate.onMenuCommandsChanged(tabId, commands)
        },
        onOpenTab = { request -> toppingDelegate.onOpenTab(request) },
    )
    private val contentBlocker = ContentBlocker(appContext)

    init {
        cleanupStalePrivateProfiles()
        registerProcessLifecycleObserver()
        contentBlocker.prepareConsentScript()
        contentBlocker.prepareCosmeticRules()
    }

    override fun reconcileToppings(scripts: List<UserScript>) {
        this.scripts = scripts.toList()
        sessions.forEach { it.installToppings(this.scripts) }
        toppingStateListener(GeckoToppingHostState.Ready)
    }

    override fun setToppingHostStateListener(listener: (GeckoToppingHostState) -> Unit) {
        toppingStateListener = listener
        listener(GeckoToppingHostState.Ready)
    }

    override fun setToppingInteractionDelegate(delegate: GeckoToppingInteractionDelegate) {
        toppingDelegate = delegate
    }

    override fun invokeToppingMenuCommand(command: UserScriptMenuCommand) {
        toppingRuntime.invokeMenuCommand(command)
    }

    override fun clearToppingValues(scriptId: String) {
        toppingRuntime.clearValues(scriptId)
    }

    override fun clearBrowsingData(data: GeckoBrowsingData, onComplete: (Boolean) -> Unit) {
        when (data) {
            GeckoBrowsingData.AllCaches -> {
                sessions.forEach { it.clearCache() }
                onComplete(true)
            }
            GeckoBrowsingData.Cookies -> clearCookies(onComplete)
            GeckoBrowsingData.All -> {
                sessions.forEach { it.clearAllData() }
                android.webkit.WebStorage.getInstance().deleteAllData()
                WebViewProfileCookies.deleteStoredProfileWebStorage()
                clearCookies(onComplete)
            }
        }
    }

    override fun clearAllData(onComplete: (Boolean) -> Unit) =
        clearBrowsingData(GeckoBrowsingData.All, onComplete)

    override fun requestProfileDataDeletion(profileId: String): Boolean {
        if (!supportsMultiProfile() || profileId.isBlank()) return false
        return runCatching {
            val name = WebViewProfileRules.isolatedProfileName(profileId)
            val store = ProfileStore.getInstance()
            name !in store.allProfileNames || store.deleteProfile(name)
        }.getOrDefault(false)
    }

    override fun prepareSession(tabId: String, session: BrowserEnginePreparedSession): Boolean {
        if (shutDown.get()) return false
        val prepared = session as? SystemWebViewPreparedSession ?: return false
        if (tabId.isBlank() || preparedSessions.containsKey(tabId)) return false
        preparedSessions[tabId] = prepared
        return true
    }

    override fun setBlockThirdPartyCookies(blocked: Boolean) {
        blockThirdPartyCookies = blocked
        sessions.forEach { it.setGlobalThirdPartyCookieBlocking(blocked) }
    }

    override fun setPasskeysEnabled(enabled: Boolean) {
        passkeysEnabled = PasskeySupport.isEffectiveEnabled(appContext, enabled)
        sessions.forEach { it.setPasskeysEnabled(passkeysEnabled) }
    }

    override fun setWebRtcProtectionMode(mode: WebRtcProtectionMode) {
        webRtcProtectionMode = mode
        sessions.forEach { it.setWebRtcProtectionMode(mode) }
    }

    override fun setWebContentFontSizeFactor(factor: Float) {
        fontSizeFactor = factor.coerceIn(0.5f, 2f)
        sessions.forEach { it.setFontSizeFactor(fontSizeFactor) }
    }

    override fun setForceDarkWebsites(enabled: Boolean) {
        forceDarkWebsites = enabled
        sessions.forEach { it.setForceDarkWebsites(enabled) }
    }

    override fun clearPrivateData() {
        if (!supportsMultiProfile()) return
        deletePrivateProfiles(excludeActive = true)
        // Whether or not WebView let the old profiles go, the next private session starts in a new
        // generation; a profile left behind is retried on the next clear and on the next start.
        privateGeneration = WebViewProfileRules.newPrivateGeneration()
    }

    override fun shutdown() {
        if (!shutDown.compareAndSet(false, true)) return
        unregisterProcessLifecycleObserver()
        activePrivateProfileCounts.clear()
        preparedSessions.values.forEach { prepared -> runCatching { prepared.webView.destroy() } }
        preparedSessions.clear()
        if (supportsMultiProfile()) deletePrivateProfiles(excludeActive = false)
        regularDownloadTransfer.close()
        knownCookieManagers.clear()
        cleanupExecutor.shutdown()
    }

    override fun create(
        tabId: String,
        profileId: String,
        isolationEnabled: Boolean,
        isPrivate: Boolean,
        contentKind: BrowserEngineContentKind,
        privacyPolicy: GeckoPrivacyPolicy,
        privacyEventSink: GeckoPrivacyEventSink,
        eventSink: BrowserEngineEventSink,
    ): AndroidBrowserEngineSessionPort {
        val multiProfileSupported = supportsMultiProfile()
        val preparedSession = preparedSessions.remove(tabId)
        val incognitoProfileName = if (isPrivate && multiProfileSupported) {
            preparedSession?.profileName
                ?: WebViewProfileRules.privateProfileName(privateGeneration, profileId)
        } else {
            WebViewProfileRules.privateProfileName(privateGeneration, profileId)
        }
        if (isPrivate && multiProfileSupported) {
            registerActivePrivateProfile(incognitoProfileName)
        }
        return runCatching {
            SystemWebViewBrowserEngineSession(
                context = context,
                tabId = tabId,
                profileId = profileId,
                isolationEnabled = isolationEnabled,
                isPrivate = isPrivate,
                allowsToppings = contentKind != BrowserEngineContentKind.LinkPeek,
                incognitoProfileName = incognitoProfileName,
                multiProfileSupported = multiProfileSupported,
                contentBlocker = contentBlocker,
                toppingRuntime = toppingRuntime,
                regularDownloadTransfer = regularDownloadTransfer,
                initialScripts = scripts,
                initialPrivacyPolicy = privacyPolicy,
                privacyEventSink = privacyEventSink,
                eventSink = eventSink,
                blockThirdPartyCookies = blockThirdPartyCookies,
                initialPasskeysEnabled = passkeysEnabled,
                initialWebRtcProtectionMode = webRtcProtectionMode,
                fontSizeFactor = fontSizeFactor,
                forceDarkWebsites = forceDarkWebsites,
                preparedSession = preparedSession,
                onClosed = sessions::remove,
                onPrivateSessionClosed = ::onPrivateSessionClosed,
            )
        }.onFailure {
            preparedSession?.webView?.let { popup -> runCatching { popup.destroy() } }
            if (isPrivate && multiProfileSupported) {
                unregisterActivePrivateProfile(incognitoProfileName)
            }
        }.getOrThrow().also { session ->
            sessions += session
            session.cookieManager()?.let(::rememberCookieManager)
        }
    }

    private fun clearCookies(onComplete: (Boolean) -> Unit) {
        val managers = (knownCookieManagers +
            sessions.mapNotNull(SystemWebViewBrowserEngineSession::cookieManager) +
            WebViewProfileCookies.storedProfileManagers())
            .distinctBy { manager -> System.identityHashCode(manager) }
            .ifEmpty { listOf(CookieManager.getInstance()) }
        val remaining = AtomicInteger(managers.size)
        managers.forEach { manager ->
            manager.removeAllCookies {
                manager.flush()
                if (remaining.decrementAndGet() == 0) onComplete(true)
            }
        }
    }

    private fun registerProcessLifecycleObserver() {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
        val register = Runnable {
            if (!shutDown.get()) {
                runCatching {
                    ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
                }
            }
        }
        val onMain = runCatching { Looper.myLooper() == mainLooper }.getOrDefault(false)
        if (onMain) {
            register.run()
        } else {
            runCatching { Handler(mainLooper).post(register) }
        }
    }

    private fun unregisterProcessLifecycleObserver() {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
        val unregister = Runnable {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.removeObserver(lifecycleObserver)
            }
        }
        val onMain = runCatching { Looper.myLooper() == mainLooper }.getOrDefault(false)
        if (onMain) {
            unregister.run()
        } else {
            runCatching { Handler(mainLooper).post(unregister) }
        }
    }

    private fun onAppStopped() {
        if (shutDown.get() || !supportsMultiProfile()) return
        sessions.toList().forEach { session -> session.clearPrivateProfileStorageAndCache() }
        deletePrivateProfiles(excludeActive = true)
    }

    private fun onPrivateSessionClosed(
        profileName: String?,
        profile: Profile?,
        cookieManager: CookieManager?,
    ) {
        if (profileName == null || !supportsMultiProfile()) return
        if (!unregisterActivePrivateProfile(profileName)) return
        val resolvedProfile = profile ?: runCatching {
            ProfileStore.getInstance().getProfile(profileName)
        }.getOrNull()
        if (resolvedProfile != null) {
            WebViewProfileCookies.clearProfileData(resolvedProfile)
        } else {
            cookieManager?.let { manager ->
                runCatching {
                    manager.removeAllCookies { runCatching { manager.flush() } }
                    runCatching { manager.flush() }
                }
            }
        }
        val deleted = deleteProfileIfPresent(profileName)
        val stillPresent = runCatching {
            profileName in ProfileStore.getInstance().allProfileNames
        }.getOrDefault(false)
        if (!deleted || stillPresent) {
            privateGeneration = WebViewProfileRules.newPrivateGeneration()
        }
        if (!shutDown.get()) {
            scheduleOrphanedProfileDirectoryCleanup()
        }
    }

    private fun registerActivePrivateProfile(profileName: String) {
        synchronized(activePrivateProfileCounts) {
            activePrivateProfileCounts[profileName] = (activePrivateProfileCounts[profileName] ?: 0) + 1
        }
    }

    private fun unregisterActivePrivateProfile(profileName: String): Boolean =
        synchronized(activePrivateProfileCounts) {
            val remaining = (activePrivateProfileCounts[profileName] ?: 0) - 1
            if (remaining <= 0) {
                activePrivateProfileCounts.remove(profileName)
                true
            } else {
                activePrivateProfileCounts[profileName] = remaining
                false
            }
        }

    private fun activePrivateProfileNamesSnapshot(): Set<String> =
        synchronized(activePrivateProfileCounts) {
            activePrivateProfileCounts.keys.toSet()
        }

    private fun cleanupStalePrivateProfiles() {
        if (!supportsMultiProfile()) return
        deletePrivateProfiles(excludeActive = false)
    }

    private fun deletePrivateProfiles(excludeActive: Boolean) {
        val active = if (excludeActive) activePrivateProfileNamesSnapshot() else emptySet()
        runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames
                .filter { name -> WebViewProfileRules.isPrivateProfileName(name) && name !in active }
                .forEach { name ->
                    runCatching { store.getProfile(name) }
                        .getOrNull()
                        ?.let(WebViewProfileCookies::clearProfileData)
                    deleteProfileIfPresent(name)
                }
        }.onFailure { error -> Log.w(LOG_TAG, "Listing private WebView profiles failed", error) }
        scheduleOrphanedProfileDirectoryCleanup()
    }

    private fun scheduleOrphanedProfileDirectoryCleanup() {
        if (cleanupExecutor.isShutdown) return
        runCatching {
            cleanupExecutor.execute {
                WebViewProfileRules.cleanupOrphanedPrivateProfileDirectories(
                    dataDir = appContext.dataDir,
                    activeProfileNames = activePrivateProfileNamesSnapshot(),
                )
            }
        }
    }

    companion object {
        private const val LOG_TAG = "VolaWebViewProfiles"

        fun supportsMultiProfile(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        fun isToppingsSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)

        private fun deleteProfileIfPresent(profileName: String): Boolean = runCatching {
            val profileStore = ProfileStore.getInstance()
            val deleted = profileName !in profileStore.allProfileNames || profileStore.deleteProfile(profileName)
            val stillPresent = profileName in profileStore.allProfileNames
            if (!deleted || stillPresent) {
                Log.w(LOG_TAG, "A private WebView profile was not deleted")
            }
            deleted && !stillPresent
        }.onFailure { error ->
            Log.w(LOG_TAG, "Deleting a private WebView profile failed", error)
        }.getOrDefault(false)
    }

    private fun rememberCookieManager(manager: CookieManager) {
        if (knownCookieManagers.none { it === manager }) knownCookieManagers += manager
    }
}

private class SystemWebViewPreparedSession(
    val webView: SystemWebViewHost,
    val profileName: String?,
) : BrowserEnginePreparedSession

@SuppressLint("SetJavaScriptEnabled")
private class SystemWebViewBrowserEngineSession(
    context: Context,
    override val tabId: String,
    profileId: String,
    isolationEnabled: Boolean,
    private val isPrivate: Boolean,
    private val allowsToppings: Boolean,
    incognitoProfileName: String,
    private val multiProfileSupported: Boolean,
    private val contentBlocker: ContentBlocker,
    private val toppingRuntime: UserScriptRuntime,
    private val regularDownloadTransfer: SystemWebViewPrivateDownloadTransfer,
    initialScripts: List<UserScript>,
    initialPrivacyPolicy: GeckoPrivacyPolicy,
    private val privacyEventSink: GeckoPrivacyEventSink,
    private val eventSink: BrowserEngineEventSink,
    blockThirdPartyCookies: Boolean,
    initialPasskeysEnabled: Boolean,
    initialWebRtcProtectionMode: WebRtcProtectionMode,
    fontSizeFactor: Float,
    forceDarkWebsites: Boolean,
    preparedSession: SystemWebViewPreparedSession? = null,
    private val onClosed: (SystemWebViewBrowserEngineSession) -> Unit,
    private val onPrivateSessionClosed: (String?, Profile?, CookieManager?) -> Unit,
) : AndroidBrowserEngineSessionPort {
    private val sessionContext = context
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val profileId = profileId
    private val isolationEnabled = isolationEnabled
    private var currentFontSizeFactor = fontSizeFactor
    private var currentForceDarkWebsites = forceDarkWebsites
    private var currentBlockThirdPartyCookies = blockThirdPartyCookies
    private var currentPasskeysEnabled = initialPasskeysEnabled
    private var currentScripts: List<UserScript> = initialScripts
    private var webView = preparedSession?.webView ?: SystemWebViewHost(
        context,
        ::onSafeAreaFallback,
        ::onReaderAvailable,
    )
    private val host: SystemWebViewHost
        get() = webView
    private var webViewDestroyed = false
    private val isWebViewUnavailable: Boolean
        get() = closed || webViewDestroyed
    private var nativeVerticalScrollBarEnabled = webView.isVerticalScrollBarEnabled
    private var audioMuted = false
    private val container = SystemWebViewContainer(context) {
        webView.takeUnless { isWebViewUnavailable }
    }
    private var blobDownloadTransfer = SystemWebViewBlobDownloadTransfer(appContext, webView)
    private val privateDownloadTransfer = SystemWebViewPrivateDownloadTransfer(appContext)
    private val evictionRecovery = ContentEvictionRecovery()
    private var pendingEvictionRecoveryRunnable: Runnable? = null
    private var evictedStateBundle: Bundle? = null
    private var evictedFallbackUrl: String? = null
    private var closed = false
    private var active = true
    private var desktopMode = false
    private var desktopViewportDomain: String? = null
    private var autoplayBlocked = true
    private var webRtcProtectionMode = initialWebRtcProtectionMode
    private var privacyPolicy = initialPrivacyPolicy
    @Volatile
    private var requestPrivacyState = SystemWebViewRequestPrivacyState(
        policy = initialPrivacyPolicy,
        candyMatcher = CandyMatcherSnapshot.compile(initialPrivacyPolicy.candyRules),
    )
    private var policyRevision = 0L
    private var navigationRequestListener: GeckoNavigationRequestListener? = null
    private var newSessionListener: GeckoNewSessionListener? = null
    private var closeRequestListener: GeckoCloseRequestListener? = null
    private var downloadResponseListener: GeckoDownloadResponseListener? = null
    private var filePromptListener: GeckoFilePromptListener? = null
    private var androidPermissionListener: GeckoAndroidPermissionRequestListener? = null
    private var contentPermissionListener: GeckoContentPermissionRequestListener? = null
    private var mediaPermissionListener: GeckoMediaPermissionRequestListener? = null
    // Unanswered requests, so WebView's cancel callbacks can withdraw Vola's prompt for them.
    private val mediaPermissionCancellations =
        IdentityHashMap<PermissionRequest, BrowserEnginePermissionCancellation>()
    private val geolocationCancellations = mutableListOf<BrowserEnginePermissionCancellation>()
    private var authPromptListener: GeckoAuthPromptListener? = null
    private var webPromptListener: GeckoWebPromptListener? = null
    private var mediaStateListener: GeckoMediaSessionStateListener? = null
    private var faviconListener: ((String?, Bitmap) -> Unit)? = null
    private var fullscreenStateListener: GeckoFullscreenStateListener? = null
    private var scrollListener: BrowserEngineScrollListener? = null
    private var contentTargetListener: dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener? = null
    private var antiFingerprintingScriptHandler: ScriptHandler? = null
    private var appliedAntiFingerprintingKey: String? = null
    private var animationPolicyScriptHandler: ScriptHandler? = null
    private var privacySignalScriptHandler: ScriptHandler? = null
    private var privacySignalHeaderRefreshPending = false
    private var autoplayScriptHandler: ScriptHandler? = null
    private var webRtcScriptHandler: ScriptHandler? = null
    private var appliedWebRtcKey: String? = null
    private var proceduralCosmeticScriptHandler: ScriptHandler? = null
    private var mediaScriptHandler: ScriptHandler? = null
    private var desktopViewportScriptHandler: ScriptHandler? = null
    private val antiFingerprintingSeed = UUID.randomUUID().toString().replace("-", "")
    private val mediaBridgeToken = UUID.randomUUID().toString().replace("-", "")
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var lastFullscreenState = false
    private var latestMediaState = GeckoMediaSessionState()
    private var consentReadyCallbackRegistered = false
    private var cosmeticsReadyCallbackRegistered = false
    private var lastFindQuery: String? = null
    private var lastLoadFailed = false
    private var lastLoadFailureKind: BrowserEngineFailureKind? = null
    private var lastSafeBrowsingBlockedUrl: String? = null
    private var suppressSafeBrowsingRollbackNavigation = false
    /**
     * The main frame's HTTP error, kept from its response to the page's end. WebView reports it
     * when the response arrives, before onPageStarted; a new main-frame request clears it.
     */
    @Volatile
    private var lastMainFrameHttpResponse: Pair<String, Int>? = null
    @Volatile
    private var currentPageUrl: String? = initialPrivacyPolicy.pageHost
    private val mainFrameUrlSnapshot = AtomicReference(
        SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(initialPrivacyPolicy.pageHost),
    )
    private val paymentRequestSupported =
        WebViewFeature.isFeatureSupported(WebViewFeature.PAYMENT_REQUEST)
    private val defaultUserAgent: String
    private val assignedProfileName: String?

    private companion object {
        const val PLATFORM_STATE_URL = "candy.system_webview.state_url"
        const val POPUP_CAPTURE_TIMEOUT_MILLIS = 5_000L
    }

    init {
        require(tabId.isNotBlank()) { "A System WebView engine session needs a tab ID" }
        container.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        assignedProfileName = if (multiProfileSupported) {
            when {
                isPrivate -> incognitoProfileName
                isolationEnabled -> WebViewProfileRules.isolatedProfileName(profileId)
                else -> null
            }
        } else {
            null
        }
        webView.onFallback = ::onSafeAreaFallback
        webView.onReaderAvailable = ::onReaderAvailable
        defaultUserAgent = AntiFingerprintingRules.reduceUserAgent(webView.settings.userAgentString)
        initializeWebView(
            skipProfileAssignment = preparedSession?.profileName != null,
        )
    }

    private fun initializeWebView(skipProfileAssignment: Boolean = false) {
        if (multiProfileSupported && assignedProfileName != null && !skipProfileAssignment) {
            WebViewCompat.setProfile(webView, assignedProfileName)
        }
        appliedAntiFingerprintingKey = null
        appliedWebRtcKey = null
        configureWebView(
            fontSizeFactor = currentFontSizeFactor,
            forceDarkWebsites = currentForceDarkWebsites,
        )
        webView.isVerticalScrollBarEnabled = nativeVerticalScrollBarEnabled
        if (desktopMode) {
            webView.settings.userAgentString = DesktopSiteRules.desktopUserAgent(defaultUserAgent)
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            installDesktopViewportPolicy()
        }
        if (audioMuted) {
            applyAudioMuted(true)
        }
        installAntiFingerprintingPolicy()
        installAnimationPolicy()
        installPrivacySignalPolicy()
        installWebRtcPolicy()
        host.installTopInsetBridge()
        installToppings(currentScripts)
        setGlobalThirdPartyCookieBlocking(currentBlockThirdPartyCookies)
        applyPrivacyPolicy()
    }

    @UiThread
    override fun execute(command: BrowserEngineCommand) {
        if (closed) return
        when (command.type) {
            BrowserEngineCommandType.Load -> {
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = false, preserveHistoryBundle = true)
                }
                clearSafeBrowsingRollbackState()
                loadDirectUrl(requireNotNull(command.address))
            }
            BrowserEngineCommandType.ReplaceHistory -> {
                val safeUrl = BrowserUriPolicy.normalizeHttpUrl(
                    requireNotNull(command.address),
                ) ?: return
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = false, preserveHistoryBundle = true)
                    clearSafeBrowsingRollbackState()
                    loadDirectUrl(safeUrl)
                    return
                }
                clearSafeBrowsingRollbackState()
                webView.evaluateJavascript(
                    "window.location.replace(${org.json.JSONObject.quote(safeUrl)});",
                    null,
                )
            }
            BrowserEngineCommandType.RetryFailedPage -> {
                val safeUrl = BrowserUriPolicy.normalizeHttpUrl(
                    requireNotNull(command.address),
                ) ?: return
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = false, preserveHistoryBundle = true)
                    clearSafeBrowsingRollbackState()
                    loadDirectUrl(safeUrl)
                    return
                }
                clearSafeBrowsingRollbackState()
                if (BrowserUriPolicy.normalizeHttpUrl(historyUrlAtOffset(0)) == safeUrl) {
                    reloadWithPrivacySignals()
                } else {
                    loadDirectUrl(safeUrl)
                }
            }
            BrowserEngineCommandType.Back -> {
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = true)
                }
                clearSafeBrowsingRollbackState()
                if (!webViewDestroyed && webView.canGoBack()) webView.goBack()
            }
            BrowserEngineCommandType.Forward -> {
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = true)
                }
                clearSafeBrowsingRollbackState()
                if (!webViewDestroyed && webView.canGoForward()) webView.goForward()
            }
            BrowserEngineCommandType.Reload -> {
                if (evictionRecovery.isEvicted || webViewDestroyed) {
                    evictionRecovery.onManualLoadOrRestoreStarted()
                    recoverFromEviction(restorePreviousPage = true)
                    return
                }
                clearSafeBrowsingRollbackState()
                reloadWithPrivacySignals()
            }
            BrowserEngineCommandType.Stop -> if (!webViewDestroyed) webView.stopLoading()
            BrowserEngineCommandType.Close -> close()
        }
    }

    override fun createView(context: Context): View {
        check(!closed) { "Cannot bind a closed browser engine session" }
        if (!isPrivate && !webViewDestroyed) SystemWebViewCredentials.onAttached(webView)
        return container
    }

    override fun awaitContentPresented(listener: () -> Unit) {
        if (!closed) container.post(listener)
    }

    override fun releaseView(view: View) {
        if (view === container) (container.parent as? ViewGroup)?.removeView(container)
    }

    override fun setActive(active: Boolean) {
        if (closed) return
        if (this.active == active && !(active && (evictionRecovery.isEvicted || webViewDestroyed))) return
        this.active = active
        val recoveredFromEviction = active && (evictionRecovery.onActivated() || webViewDestroyed)
        if (recoveredFromEviction) {
            recoverFromEviction()
        } else if (!evictionRecovery.isEvicted && !webViewDestroyed) {
            if (active) webView.onResume() else webView.onPause()
        }
    }

    override fun setFaviconListener(listener: ((String?, Bitmap) -> Unit)?) {
        faviconListener = listener
    }

    override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) {
        mediaStateListener = listener
        listener?.onStateChanged(latestMediaState)
    }

    override fun setFullscreenStateListener(listener: GeckoFullscreenStateListener?) {
        fullscreenStateListener = listener
    }

    override fun setScrollListener(listener: BrowserEngineScrollListener?) {
        scrollListener = listener
    }

    override fun setNativeVerticalScrollBarEnabled(enabled: Boolean) {
        nativeVerticalScrollBarEnabled = enabled
        if (!isWebViewUnavailable) webView.isVerticalScrollBarEnabled = enabled
    }

    override fun setContentTargetListener(
        listener: dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener?,
    ) {
        contentTargetListener = listener
    }

    override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) {
        navigationRequestListener = listener
    }

    override fun setNewSessionListener(listener: GeckoNewSessionListener?) {
        newSessionListener = listener
    }

    override fun setCloseRequestListener(listener: GeckoCloseRequestListener?) {
        closeRequestListener = listener
    }

    fun setPasskeysEnabled(enabled: Boolean) {
        currentPasskeysEnabled = enabled
        if (!isPrivate && !isWebViewUnavailable) {
            SystemWebViewCredentials.updateWebAuthentication(webView, enabled)
        }
    }

    override fun setDownloadResponseListener(listener: GeckoDownloadResponseListener?) {
        downloadResponseListener = listener
    }

    override fun startContextDownload(
        request: GeckoContextDownloadRequest,
        listener: GeckoDownloadTransferListener,
    ): GeckoDownloadCancellation? = startDownload(
        url = request.url,
        contentDisposition = GeckoDownloadResponseRules.syntheticContentDisposition(
            request.suggestedFileName,
        ),
        mimeType = null,
        listener = listener,
        referrer = request.referrer ?: currentPageUrl,
    )

    override fun setFilePromptListener(listener: GeckoFilePromptListener?) {
        filePromptListener = listener
    }

    override fun setAndroidPermissionRequestListener(
        listener: GeckoAndroidPermissionRequestListener?,
    ) {
        androidPermissionListener = listener
    }

    override fun setContentPermissionRequestListener(
        listener: GeckoContentPermissionRequestListener?,
    ) {
        contentPermissionListener = listener
    }

    override fun setMediaPermissionRequestListener(
        listener: GeckoMediaPermissionRequestListener?,
    ) {
        mediaPermissionListener = listener
    }

    override fun setAuthPromptListener(listener: GeckoAuthPromptListener?) {
        authPromptListener = listener
    }

    override fun setWebPromptListener(listener: GeckoWebPromptListener?) {
        webPromptListener = listener
    }

    override fun siteCertificate(): SiteCertificate? {
        if (isWebViewUnavailable) return null
        val certificate = webView.certificate ?: return null
        return SiteCertificateRules.fromX509(
            host = webView.url?.let { url -> Uri.parse(url).host },
            certificate = certificate.x509Certificate,
        )
    }

    override fun setVideoAutoplayBlocked(blocked: Boolean) {
        if (closed || autoplayBlocked == blocked) return
        autoplayBlocked = blocked
        if (webViewDestroyed) return
        webView.settings.mediaPlaybackRequiresUserGesture = blocked
        installAutoplayPolicy()
        webView.reload()
    }

    fun setWebRtcProtectionMode(mode: WebRtcProtectionMode) {
        if (closed || webRtcProtectionMode == mode) return
        webRtcProtectionMode = mode
        if (webViewDestroyed) return
        installWebRtcPolicy()
        webView.reload()
    }

    override fun setAudioMuted(muted: Boolean) {
        if (closed) return
        audioMuted = muted
        if (webViewDestroyed) return
        applyAudioMuted(muted)
    }

    private fun applyAudioMuted(muted: Boolean) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            WebViewCompat.setAudioMuted(webView, muted)
        } else {
            webView.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(m=>m.muted=${muted});",
                null,
            )
        }
    }

    override fun executeMediaCommand(command: GeckoMediaCommand) {
        if (isWebViewUnavailable) return
        val action = when (command) {
            GeckoMediaCommand.Play -> "m.play()"
            GeckoMediaCommand.Pause -> "m.pause()"
            GeckoMediaCommand.Stop -> "m.pause();m.currentTime=0"
        }
        webView.evaluateJavascript(
            "(()=>{const m=[...document.querySelectorAll('video,audio')]" +
                ".find(m=>!m.paused&&!m.ended)||document.querySelector('video,audio');" +
                "if(m){$action;}})()",
            null,
        )
    }

    override fun seekMedia(positionMillis: Long) {
        if (!isWebViewUnavailable) {
            val seconds = positionMillis.coerceAtLeast(0) / 1000.0
            webView.evaluateJavascript(
                "(()=>{const m=[...document.querySelectorAll('video,audio')]" +
                    ".find(m=>!m.paused&&!m.ended)||document.querySelector('video,audio');" +
                    "if(m){m.currentTime=$seconds;}})()",
                null,
            )
        }
    }

    override fun goToHistoryIndex(index: Int) {
        if (closed) return
        if (evictionRecovery.isEvicted || webViewDestroyed) {
            evictionRecovery.onManualLoadOrRestoreStarted()
            recoverFromEviction(restorePreviousPage = true)
        }
        if (webViewDestroyed) return
        val history = webView.copyBackForwardList()
        val offset = index - history.currentIndex
        if (offset != 0 && webView.canGoBackOrForward(offset)) {
            clearSafeBrowsingRollbackState()
            webView.goBackOrForward(offset)
        }
    }

    override fun historyUrlAtOffset(offset: Int): String? {
        if (isWebViewUnavailable) {
            return if (offset == 0) evictedFallbackUrl ?: currentPageUrl else null
        }
        val history = webView.copyBackForwardList()
        return history.getItemAtIndex(history.currentIndex + offset)?.url
    }

    override fun capturePreview(
        targetWidthPx: Int,
        visibleViewHeightPx: Int,
        maximumTargetHeightPx: Int,
        onComplete: (Bitmap?) -> Unit,
    ): BrowserEnginePreviewCapture? {
        if (isWebViewUnavailable || targetWidthPx <= 0 || visibleViewHeightPx <= 0) return null
        val cancelled = AtomicBoolean(false)
        val targetWebView = webView
        targetWebView.post {
            if (
                closed ||
                webViewDestroyed ||
                targetWebView !== webView ||
                cancelled.get() ||
                targetWebView.width <= 0 ||
                targetWebView.height <= 0
            ) {
                onComplete(null)
                return@post
            }
            val targetHeight = minOf(
                maximumTargetHeightPx.coerceAtLeast(1),
                (visibleViewHeightPx.toLong() * targetWidthPx / targetWebView.width.coerceAtLeast(1))
                    .toInt()
                    .coerceAtLeast(1),
            )
            val bitmap = runCatching {
                Bitmap.createBitmap(targetWidthPx, targetHeight, Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    canvas.scale(
                        targetWidthPx.toFloat() / targetWebView.width,
                        targetHeight.toFloat() / visibleViewHeightPx,
                    )
                    targetWebView.draw(canvas)
                }
            }.getOrNull()
            if (!cancelled.get()) onComplete(bitmap) else bitmap?.recycle()
        }
        return BrowserEnginePreviewCapture { cancelled.set(true) }
    }

    override fun findInPage(
        query: String,
        forward: Boolean,
        onComplete: (GeckoFindResult?) -> Unit,
    ) {
        if (isWebViewUnavailable) return onComplete(null)
        if (query.isBlank()) {
            // Nothing to search for: clearMatches() reports nothing, so answer "no matches" here.
            lastFindQuery = null
            webView.setFindListener(null)
            webView.clearMatches()
            return onComplete(GeckoFindResult(activeMatchOrdinal = 0, matchCount = 0, isDoneCounting = true))
        }
        webView.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            onComplete(
                GeckoFindResult(
                    activeMatchOrdinal = activeMatchOrdinal,
                    matchCount = numberOfMatches,
                    isDoneCounting = isDoneCounting,
                ),
            )
        }
        if (query != lastFindQuery) {
            lastFindQuery = query
            webView.findAllAsync(query)
        } else {
            webView.findNext(forward)
        }
    }

    override fun clearFindInPage() {
        lastFindQuery = null
        if (isWebViewUnavailable) return
        webView.setFindListener(null)
        webView.clearMatches()
    }

    override fun printPage(): Boolean {
        if (isWebViewUnavailable) return false
        val printManager = webView.context.getSystemService(PrintManager::class.java) ?: return false
        printManager.print(
            webView.title?.takeIf(String::isNotBlank) ?: "Vola page",
            webView.createPrintDocumentAdapter(webView.title ?: "Vola page"),
            PrintAttributes.Builder().build(),
        )
        return true
    }

    override fun setDesktopMode(enabled: Boolean) {
        if (closed) return
        val nextDomain = DesktopSiteRules.domainForUrl(currentPageUrl)
            ?: DesktopSiteRules.normalizedDomain(privacyPolicy.pageHost)
        if (desktopMode == enabled && (!enabled || desktopViewportDomain == nextDomain)) return
        desktopMode = enabled
        desktopViewportDomain = nextDomain.takeIf { enabled }
        if (webViewDestroyed) return
        webView.settings.userAgentString = if (enabled) {
            DesktopSiteRules.desktopUserAgent(defaultUserAgent)
        } else {
            defaultUserAgent
        }
        configureUserAgentMetadata(desktop = enabled)
        webView.settings.useWideViewPort = enabled
        webView.settings.loadWithOverviewMode = enabled
        installDesktopViewportPolicy()
    }

    override fun scrollMetrics(): BrowserEngineScrollMetrics {
        if (isWebViewUnavailable) {
            return BrowserEngineScrollMetrics(offsetPx = 0, extentPx = 0, rangePx = 0)
        }
        return BrowserEngineScrollMetrics(
            offsetPx = webView.scrollY,
            extentPx = webView.height,
            rangePx = host.contentScrollRangePx().coerceAtLeast(webView.height),
        )
    }

    override fun scrollToVerticalOffset(offsetPx: Int) {
        if (!isWebViewUnavailable) webView.scrollTo(webView.scrollX, offsetPx.coerceAtLeast(0))
    }

    override fun scrollByVerticalOffset(deltaPx: Int) {
        if (!isWebViewUnavailable) webView.scrollBy(0, deltaPx)
    }

    override fun captureSessionState(transient: Boolean): EngineSessionState? {
        val snapshot = if (transient) transientPlatformViewStateSnapshot() else platformViewStateSnapshot()
        return snapshot?.let { state ->
            EngineSessionState.PlatformBundle(
                bundle = state,
                expectedUrl = state.getString(PLATFORM_STATE_URL).orEmpty(),
                transient = transient,
            )
        }
    }

    override fun restoreEngineSessionState(state: EngineSessionState): Boolean =
        when (state) {
            is EngineSessionState.Encoded -> false
            is EngineSessionState.PlatformBundle -> if (state.transient) {
                restoreTransientPlatformViewState(state.bundle, state.expectedUrl)
            } else {
                restorePlatformViewState(state.bundle, state.expectedUrl)
            }
        }

    override fun platformViewStateSnapshot(): Bundle? = platformViewStateSnapshot(
        allowPrivate = false,
    )

    override fun transientPlatformViewStateSnapshot(): Bundle? = platformViewStateSnapshot(
        allowPrivate = true,
    )

    private fun platformViewStateSnapshot(allowPrivate: Boolean): Bundle? {
        if (closed || isPrivate && !allowPrivate) return null
        if (webViewDestroyed) {
            val saved = evictedStateBundle ?: return null
            val fallbackUrl = evictedFallbackUrl ?: currentPageUrl
            if (fallbackUrl.isNullOrBlank()) return null
            return Bundle(saved).apply { putString(PLATFORM_STATE_URL, fallbackUrl) }
        }
        val state = Bundle()
        val history = runCatching { webView.saveState(state) }.getOrNull()
        val currentUrl = history?.currentItem?.url
        if (history == null || history.size == 0 || currentUrl.isNullOrBlank()) return null
        state.putString(PLATFORM_STATE_URL, currentUrl)
        return state
    }

    override fun restorePlatformViewState(state: Bundle, expectedUrl: String): Boolean =
        restorePlatformViewState(state, expectedUrl, allowPrivate = false)

    override fun restoreTransientPlatformViewState(state: Bundle, expectedUrl: String): Boolean =
        restorePlatformViewState(state, expectedUrl, allowPrivate = true)

    private fun restorePlatformViewState(
        state: Bundle,
        expectedUrl: String,
        allowPrivate: Boolean,
    ): Boolean {
        if (closed || isPrivate && !allowPrivate) return false
        if (state.getString(PLATFORM_STATE_URL) != expectedUrl) return false
        if (evictionRecovery.isEvicted || webViewDestroyed) {
            evictionRecovery.onManualLoadOrRestoreStarted()
            recoverFromEviction(restorePreviousPage = false)
        }
        if (webViewDestroyed) return false
        val history = runCatching { webView.restoreState(state) }.getOrNull() ?: return false
        val restoredUrl = history.currentItem?.url ?: return false
        if (history.size == 0 || restoredUrl != expectedUrl) return false
        currentPageUrl = restoredUrl
        mainFrameUrlSnapshot.set(SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(restoredUrl))
        return true
    }

    override fun exitFullscreen() {
        if (closed) return
        if (!webViewDestroyed) {
            webView.evaluateJavascript(
                "document.fullscreenElement ? document.exitFullscreen() : undefined",
                null,
            )
        }
        dismissCustomFullscreenView(notify = true)
    }

    override fun extractPageForReader(onComplete: (String?) -> Unit) {
        if (isWebViewUnavailable) {
            onComplete(null)
            return
        }
        // evaluateJavascript returns the script's string JSON-encoded; the port hands back
        // the raw JSON object text, the same as Gecko.
        webView.evaluateJavascript(ReaderExtractionScript.javascript) { result ->
            onComplete(ReaderExtractionParser.decodeJavascriptString(result))
        }
    }

    override fun probeTextInputOcclusion(
        viewportRect: BrowserViewportRect,
        mode: TextInputOcclusionProbeMode,
        onComplete: (TextInputOcclusionProbeResult) -> Unit,
    ) {
        if (isWebViewUnavailable || currentPageUrl == null) {
            onComplete(TextInputOcclusionProbeResult.NoFocusedTextInput)
            return
        }
        webView.evaluateJavascript(TextInputOcclusionScript.javascript(viewportRect, mode)) { result ->
            onComplete(TextInputOcclusionProbeResult.fromWireValue(result.toIntOrNull() ?: 0))
        }
    }

    override fun updatePrivacyPolicy(
        policy: GeckoPrivacyPolicy,
        reloadOnCookiePermissionChange: Boolean,
        onReady: () -> Unit,
    ) {
        if (closed) return
        val cookiePolicyChanged = privacyPolicy.blockThirdPartyCookies != policy.blockThirdPartyCookies ||
            privacyPolicy.allowThirdPartyCookiesForSite != policy.allowThirdPartyCookiesForSite
        val privacySignalsChanged =
            privacyPolicy.doNotTrackEnabled != policy.doNotTrackEnabled ||
                privacyPolicy.globalPrivacyControlEnabled != policy.globalPrivacyControlEnabled
        val animationPolicyChanged = privacyPolicy.animationsEnabled != policy.animationsEnabled
        val matcher = if (privacyPolicy.candyRules == policy.candyRules) {
            requestPrivacyState.candyMatcher
        } else {
            CandyMatcherSnapshot.compile(policy.candyRules)
        }
        privacyPolicy = policy
        requestPrivacyState = SystemWebViewRequestPrivacyState(policy, matcher)
        policyRevision++
        if (privacySignalsChanged) {
            privacySignalHeaderRefreshPending = true
        }
        if (webViewDestroyed) {
            onReady()
            return
        }
        if (privacySignalsChanged) {
            installPrivacySignalPolicy()
            webView.evaluateJavascript(
                PrivacySignalDocumentScript.installScript(privacySignalSettings()),
                null,
            )
        }
        if (animationPolicyChanged) {
            installAnimationPolicy()
            webView.evaluateJavascript(
                WebContentAnimationPolicyScript.script(policy.animationsEnabled),
                null,
            )
        }
        applyPrivacyPolicy()
        if (
            reloadOnCookiePermissionChange &&
            cookiePolicyChanged &&
            !ExternalAuthNavigationRules.isOAuthCallbackOrAuthUrl(webView.url ?: currentPageUrl)
        ) {
            reloadWithPrivacySignals()
        }
        onReady()
    }

    fun installToppings(scripts: List<UserScript>) {
        currentScripts = scripts
        if (!isWebViewUnavailable) {
            toppingRuntime.install(
                tabId = tabId,
                webView = webView,
                scripts = scripts,
                isPrivate = isPrivate || !allowsToppings,
                profileId = profileId,
                isolationEnabled = isolationEnabled,
            )
        }
    }

    fun setGlobalThirdPartyCookieBlocking(blocked: Boolean) {
        currentBlockThirdPartyCookies = blocked
        if (isWebViewUnavailable) return
        cookieManager()?.setAcceptThirdPartyCookies(
            webView,
            !blocked || privacyPolicy.allowThirdPartyCookiesForSite,
        )
    }

    fun setFontSizeFactor(factor: Float) {
        currentFontSizeFactor = factor
        if (!isWebViewUnavailable) webView.settings.textZoom = (factor.coerceIn(0.5f, 2f) * 100).toInt()
    }

    fun setForceDarkWebsites(enabled: Boolean) {
        currentForceDarkWebsites = enabled
        if (!isWebViewUnavailable) webView.settings.applyWebsiteDarkeningPolicy(enabled)
    }

    fun clearCache() {
        if (!isWebViewUnavailable) webView.clearCache(true)
    }

    fun cookieManager(): CookieManager? =
        if (isWebViewUnavailable) null else WebViewProfileCookies.managerFor(webView)

    fun clearAllData() {
        if (isWebViewUnavailable) return
        webView.clearCache(true)
        webView.clearFormData()
        webView.clearHistory()
    }

    fun clearPrivateProfileStorageAndCache() {
        if (isWebViewUnavailable || !isPrivate || !multiProfileSupported || assignedProfileName == null) return
        webView.clearCache(true)
        webView.clearFormData()
        val profile = runCatching { WebViewCompat.getProfile(webView) }.getOrNull()
        if (profile != null) {
            WebViewProfileCookies.clearProfileData(profile)
        } else {
            cookieManager()?.let { manager ->
                runCatching {
                    manager.removeAllCookies { runCatching { manager.flush() } }
                    runCatching { manager.flush() }
                }
            }
        }
    }

    private fun close(publishClosedEvent: Boolean = true) {
        if (closed) return
        val closedEvent = if (publishClosedEvent) {
            BrowserEngineEvent(
                tabId = tabId,
                type = BrowserEngineEventType.Closed,
                address = currentPageUrl,
                title = if (webViewDestroyed) null else runCatching { webView.title }.getOrNull(),
                canGoBack = if (webViewDestroyed) false else runCatching { webView.canGoBack() }.getOrDefault(false),
                canGoForward = if (webViewDestroyed) false else runCatching { webView.canGoForward() }.getOrDefault(false),
                failureDescription = null,
                isLoading = false,
            )
        } else {
            null
        }
        val profileToClear = if (!webViewDestroyed && isPrivate && multiProfileSupported && assignedProfileName != null) {
            runCatching { WebViewCompat.getProfile(webView) }.getOrNull()
        } else {
            null
        }
        val cookieManagerToClear = if (!webViewDestroyed && isPrivate && multiProfileSupported && assignedProfileName != null) {
            cookieManager()
        } else {
            null
        }
        if (isPrivate && !webViewDestroyed) {
            runCatching {
                webView.clearCache(true)
                webView.clearFormData()
                webView.clearHistory()
            }
        }
        closed = true
        newSessionListener = null
        closeRequestListener = null
        cancelPendingEvictionRecovery()
        evictionRecovery.reset()
        evictedStateBundle = null
        evictedFallbackUrl = null
        teardownWebView(webView)
        privateDownloadTransfer.close()
        (container.parent as? ViewGroup)?.removeView(container)
        onClosed(this)
        if (isPrivate) {
            onPrivateSessionClosed(assignedProfileName, profileToClear, cookieManagerToClear)
        }
        closedEvent?.let(eventSink::onEngineEvent)
    }

    private fun teardownWebView(target: SystemWebViewHost) {
        if (target === webView && webViewDestroyed) return
        if (target === webView) webViewDestroyed = true
        runCatching { toppingRuntime.remove(target) }
        runCatching { antiFingerprintingScriptHandler?.remove() }
        antiFingerprintingScriptHandler = null
        runCatching { animationPolicyScriptHandler?.remove() }
        animationPolicyScriptHandler = null
        runCatching { privacySignalScriptHandler?.remove() }
        privacySignalScriptHandler = null
        runCatching { autoplayScriptHandler?.remove() }
        autoplayScriptHandler = null
        runCatching { webRtcScriptHandler?.remove() }
        webRtcScriptHandler = null
        runCatching { proceduralCosmeticScriptHandler?.remove() }
        proceduralCosmeticScriptHandler = null
        runCatching { desktopViewportScriptHandler?.remove() }
        desktopViewportScriptHandler = null
        runCatching { target.removeTopInsetBridge() }
        removeMediaBridge(target)
        blobDownloadTransfer.close()
        dismissCustomFullscreenView(notify = false)
        runCatching {
            target.stopLoading()
            target.webChromeClient = null
            target.webViewClient = WebViewClient()
        }
        (target.parent as? ViewGroup)?.removeView(target)
        runCatching { target.destroy() }
    }

    private fun cancelPendingEvictionRecovery() {
        pendingEvictionRecoveryRunnable?.let(mainHandler::removeCallbacks)
        pendingEvictionRecoveryRunnable = null
    }

    private fun recoverFromEviction(
        restorePreviousPage: Boolean = true,
        preserveHistoryBundle: Boolean = restorePreviousPage,
    ) {
        cancelPendingEvictionRecovery()
        if (closed) return
        if (!webViewDestroyed) {
            teardownWebView(webView)
        }
        val replacement = SystemWebViewHost(sessionContext, ::onSafeAreaFallback, ::onReaderAvailable)
        webView = replacement
        webViewDestroyed = false
        blobDownloadTransfer = SystemWebViewBlobDownloadTransfer(appContext, replacement)
        container.removeAllViews()
        container.addView(
            replacement,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        initializeWebView()
        container.replayInsets(replacement)
        if (!isPrivate) SystemWebViewCredentials.onAttached(replacement)
        if (active) replacement.onResume() else replacement.onPause()
        val savedBundle = evictedStateBundle
        val fallbackUrl = evictedFallbackUrl
        evictedStateBundle = null
        evictedFallbackUrl = null
        if (!restorePreviousPage && !preserveHistoryBundle) return
        val restoredFromBundle = savedBundle?.let { bundle ->
            runCatching { replacement.restoreState(bundle) != null }.getOrDefault(false)
        } == true
        if (!restorePreviousPage) return
        if (!restoredFromBundle) {
            fallbackUrl?.let(BrowserUriPolicy::normalizeHttpUrl)?.let(::loadDirectUrl)
        }
    }

    private fun onReaderAvailable(
        navigationGeneration: Int,
        revision: Long,
        available: Boolean,
    ) {
        if (
            isWebViewUnavailable ||
            navigationGeneration != privacyPolicy.navigationGeneration ||
            revision != policyRevision
        ) {
            return
        }
        privacyEventSink.onEvent(
            GeckoPrivacyEvent(
                requestUrl = "",
                pageUrl = currentPageUrl,
                ruleId = null,
                wasBlocked = false,
                isBuiltIn = false,
                isCompatibilityObservation = false,
                readerAvailableNavigationGeneration = navigationGeneration,
                readerAvailable = available,
            ),
        )
    }

    private fun configureWebView(
        fontSizeFactor: Float,
        forceDarkWebsites: Boolean,
    ) {
        webView.settings.apply {
            javaScriptEnabled = true
            if (paymentRequestSupported) {
                WebSettingsCompat.setPaymentRequestEnabled(this, true)
            }
            userAgentString = defaultUserAgent
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setGeolocationEnabled(true)
            safeBrowsingEnabled = true
            mediaPlaybackRequiresUserGesture = autoplayBlocked
            textZoom = (fontSizeFactor.coerceIn(0.5f, 2f) * 100).toInt()
            enablePinchZoom()
            applyWebsiteDarkeningPolicy(forceDarkWebsites)
        }
        webView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        configureUserAgentMetadata(desktop = desktopMode)
        if (isPrivate) {
            webView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION")
            webView.settings.saveFormData = false
            SystemWebViewCredentials.updateWebAuthentication(webView, passkeysEnabled = false)
        } else {
            SystemWebViewCredentials.configure(
                webView,
                passkeysEnabled = currentPasskeysEnabled,
            )
        }
        webView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            scrollListener?.onScrollChanged(
                dev.sk2andy.materialbrowser.browser.BrowserEngineScrollEvent(
                    scrollYPx = scrollY,
                ),
            )
        }
        webView.setOnLongClickListener { dispatchContentTargetFromHitTest() }
        webView.setOnContextClickListener { dispatchContentTargetFromHitTest() }
        webView.webViewClient = browserClient()
        webView.webChromeClient = chromeClient()
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            dispatchDownloadResponse(url, userAgent, contentDisposition, mimeType)
        }
        installMediaBridge()
        installAutoplayPolicy()
    }

    private fun dispatchDownloadResponse(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
    ) {
        if (isWebViewUnavailable) return
        val pageUrl = webView.url
        val cookies = if (isPrivate) {
            null
        } else {
            runCatching { WebViewProfileCookies.managerFor(webView)?.getCookie(url) }.getOrNull()
        }
        val metadata = dev.sk2andy.materialbrowser.browser.BrowserEngineDownloadResponse(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            userAgent = userAgent?.takeUnless { isPrivate },
            cookies = cookies,
        )
        downloadResponseListener?.onDownloadResponse(
            GeckoExternalDownloadResponse(
                metadata = metadata,
                startTransfer = { listener ->
                    if (
                        SystemWebViewBlobDownloadRules.isSameOriginBlob(
                            url,
                            pageUrl.orEmpty(),
                        )
                    ) {
                        blobDownloadTransfer.start(
                            blobUrl = url,
                            pageUrl = pageUrl,
                            contentDisposition = contentDisposition,
                            mimeType = mimeType,
                            referrer = pageUrl,
                            listener = listener,
                        )
                    } else {
                        startDownload(
                            url = url,
                            contentDisposition = contentDisposition,
                            mimeType = mimeType,
                            listener = listener,
                            referrer = pageUrl,
                        )
                    }
                },
                discard = {},
            ),
        )
    }

    private fun dispatchContentTargetFromHitTest(): Boolean {
        if (isWebViewUnavailable) return false
        val hit = webView.hitTestResult
        if (WebViewHitTestResolver.needsFocusNodeHref(hit.type, hit.extra)) {
            val callbackHandler = Handler(Looper.getMainLooper()) { result ->
                if (!isWebViewUnavailable) {
                    val focusedLink = result.data?.getString("url")
                    val focusedImage = result.data?.getString("src")
                    WebViewHitTestResolver.resolve(
                        hitType = hit.type,
                        extra = hit.extra,
                        focusedLinkUrl = focusedLink,
                        focusedImageUrl = focusedImage,
                    )?.let { contentTargetListener?.onLongPress(it) }
                }
                true
            }
            webView.requestFocusNodeHref(Message.obtain(callbackHandler))
            return true
        }
        val target = WebViewHitTestResolver.resolve(hit.type, hit.extra)
        target?.let { contentTargetListener?.onLongPress(it) }
        return target != null
    }

    private fun browserClient() = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (closed) return true
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            if (
                suppressSafeBrowsingRollbackNavigation &&
                !url.equals("about:blank", ignoreCase = true) &&
                (request.hasGesture() || (url != currentPageUrl && url != view.url && url != lastSafeBrowsingBlockedUrl))
            ) {
                clearSafeBrowsingRollbackState()
            }
            val decision = navigationRequestListener?.onNavigationRequest(
                GeckoMainFrameNavigationRequest(
                    url = url,
                    isRedirect = request.isRedirect,
                    hasUserGesture = request.hasGesture(),
                    isDirectNavigation = !request.isRedirect,
                    target = BrowserEngineNavigationTarget.Current,
                ),
            ) ?: GeckoNavigationRequestDecision.Allow
            return decision == GeckoNavigationRequestDecision.Deny ||
                dispatchDirectPackageDownload(url)
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val requestState = requestPrivacyState
            val policy = requestState.policy
            val url = request.url.toString()
            if (request.isForMainFrame) {
                mainFrameUrlSnapshot.set(
                    SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
                )
                lastMainFrameHttpResponse = null
                return null
            }
            val pageContextUrl = SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = mainFrameUrlSnapshot.get(),
                requestHeaders = request.requestHeaders,
                policyPageHost = policy.pageHost,
            )
            val sitePaused = policy.isPausedFor(pageContextUrl)
            val candyDecision = if (policy.blockAdsAndTrackers && !sitePaused) {
                requestState.candyMatcher.decide(
                    requestUrl = url,
                    pageUrl = pageContextUrl,
                    profileId = profileId,
                    isForMainFrame = false,
                )
            } else {
                null
            }
            var blockedSource: String? = null
            val blocked = when (candyDecision?.action) {
                CandyDecisionAction.Allow -> false
                CandyDecisionAction.Block -> {
                    blockedSource = dev.sk2andy.materialbrowser.blocking.BlockingRequestSource.USER_RULE
                    true
                }
                null -> if (
                    ConsentRequestRules.shouldBlock(
                        isForMainFrame = false,
                        cookieBannerRemovalEnabled = policy.hideCookieConsent &&
                            !policy.cookieBannerRemovalDisabled,
                        sitePaused = sitePaused,
                        requestHost = request.url.host,
                    )
                ) {
                    blockedSource = dev.sk2andy.materialbrowser.blocking.BlockingRequestSource.CONSENT_RULES
                    true
                } else {
                    val decision = contentBlocker.decideRequest(
                        requestUrl = url,
                        pageUrl = pageContextUrl,
                        sitePaused = sitePaused,
                        blockerEnabled = policy.blockAdsAndTrackers,
                        strictBlocking = policy.strictBlocking,
                    )
                    blockedSource = decision.source
                    decision.blocked
                }
            }
            val observesCompatibility = SystemWebViewRequestContextRules.observesCompatibilityHost(
                requestHost = request.url.host,
                compatibilityRequestHosts = policy.compatibilityRequestHosts,
            )
            if (candyDecision?.action == CandyDecisionAction.Allow) {
                privacyEventSink.onEvent(
                    GeckoPrivacyEvent(
                        requestUrl = url,
                        pageUrl = pageContextUrl,
                        ruleId = candyDecision.ruleId,
                        wasBlocked = false,
                        isBuiltIn = false,
                        isCompatibilityObservation = observesCompatibility,
                        source = dev.sk2andy.materialbrowser.blocking.BlockingRequestSource.USER_RULE,
                    ),
                )
                return null
            }
            if (!blocked) {
                if (observesCompatibility) {
                    privacyEventSink.onEvent(
                        GeckoPrivacyEvent(
                            requestUrl = url,
                            pageUrl = pageContextUrl,
                            ruleId = null,
                            wasBlocked = false,
                            isBuiltIn = false,
                            isCompatibilityObservation = true,
                        ),
                    )
                }
                return null
            }
            privacyEventSink.onEvent(
                GeckoPrivacyEvent(
                    requestUrl = url,
                    pageUrl = pageContextUrl,
                    ruleId = candyDecision?.ruleId,
                    wasBlocked = true,
                    isBuiltIn = candyDecision == null,
                    isCompatibilityObservation = false,
                    source = blockedSource,
                ),
            )
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                204,
                "Blocked",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0)),
            )
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (suppressSafeBrowsingRollbackNavigation) {
                if (url != lastSafeBrowsingBlockedUrl) {
                    currentPageUrl = url
                    mainFrameUrlSnapshot.set(
                        SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
                    )
                }
                return
            }
            blobDownloadTransfer.cancelAll()
            lastLoadFailed = false
            lastLoadFailureKind = null
            lastSafeBrowsingBlockedUrl = null
            currentPageUrl = url
            mainFrameUrlSnapshot.set(
                SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
            )
            installAntiFingerprintingPolicy()
            installWebRtcPolicy()
            toppingRuntime.clearMenuCommands(webView, startingUrl = url)
            latestMediaState = GeckoMediaSessionState()
            mediaStateListener?.onStateChanged(latestMediaState)
            updateFullscreenState(false)
            publish(BrowserEngineEventType.NavigationStarted, address = url, isLoading = true)
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            if (suppressSafeBrowsingRollbackNavigation) {
                if (url != lastSafeBrowsingBlockedUrl) {
                    currentPageUrl = url
                    mainFrameUrlSnapshot.set(
                        SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
                    )
                }
                return
            }
            if (privacySignalScriptHandler == null) {
                view.evaluateJavascript(
                    PrivacySignalDocumentScript.installScript(privacySignalSettings()),
                    null,
                )
            }
            if (animationPolicyScriptHandler == null) {
                view.evaluateJavascript(
                    WebContentAnimationPolicyScript.script(privacyPolicy.animationsEnabled),
                    null,
                )
            }
            val effectivePageUrl = url ?: privacyPolicy.pageHost
            if (
                webRtcScriptHandler == null &&
                !privacyPolicy.isPausedFor(effectivePageUrl) &&
                WebRtcProtectionRules.blocksSystemWebViewPeerConnections(webRtcProtectionMode)
            ) {
                view.evaluateJavascript(
                    WebRtcBlockerScript.create(
                        compatibilityMode = webRtcProtectionMode != WebRtcProtectionMode.Block ||
                            ExternalAuthNavigationRules.isAuthOrCaptchaCompatHost(effectivePageUrl),
                        exemptHosts = privacyPolicy.pausedHosts +
                            ExternalAuthNavigationRules.authAndCaptchaCompatHosts,
                    ),
                    null,
                )
            }
            host.onPageCommitVisibleTopInset()
            applyDocumentCosmetics(url)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (suppressSafeBrowsingRollbackNavigation) {
                if (url != lastSafeBrowsingBlockedUrl) {
                    currentPageUrl = url
                    mainFrameUrlSnapshot.set(
                        SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
                    )
                    suppressSafeBrowsingRollbackNavigation = false
                }
                return
            }
            currentPageUrl = url
            SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url)
                ?.let(mainFrameUrlSnapshot::set)
            applyDocumentCosmetics(url)
            val httpStatusCode = lastMainFrameHttpResponse
                ?.takeIf { (responseUrl) -> responseUrl == url }
                ?.second
            val failureKind = lastLoadFailureKind.takeIf { lastLoadFailed }
            val failureDescription = if (lastLoadFailed) {
                SystemWebViewNavigationFailureRules.failureDescription(
                    kind = failureKind ?: BrowserEngineFailureKind.Other,
                    safeBrowsingBlockedUrl = lastSafeBrowsingBlockedUrl,
                    pageUrl = url,
                )
            } else {
                null
            }
            if (!lastLoadFailed) {
                evictionRecovery.onRecoveredStableLoad(SystemClock.elapsedRealtime())
            }
            publish(
                if (lastLoadFailed) {
                    BrowserEngineEventType.NavigationFailed
                } else {
                    BrowserEngineEventType.NavigationCommitted
                },
                address = url,
                isLoading = false,
                failureDescription = failureDescription,
                httpStatusCode = httpStatusCode,
                failureKind = failureKind,
            )
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: android.webkit.WebResourceError,
        ) {
            if (!request.isForMainFrame) return
            lastLoadFailed = true
            val kind = SystemWebViewNavigationFailureRules.kindForErrorCode(error.errorCode)
            lastLoadFailureKind = kind
            if (kind == BrowserEngineFailureKind.DangerousSite && lastSafeBrowsingBlockedUrl == null) {
                lastSafeBrowsingBlockedUrl = request.url.toString()
            }
        }

        override fun onSafeBrowsingHit(
            view: WebView,
            request: WebResourceRequest,
            threatType: Int,
            callback: SafeBrowsingResponse,
        ) {
            callback.backToSafety(false)
            if (request.isForMainFrame) {
                val blockedUrl = request.url.toString()
                lastLoadFailed = true
                lastLoadFailureKind = BrowserEngineFailureKind.DangerousSite
                lastSafeBrowsingBlockedUrl = blockedUrl
                suppressSafeBrowsingRollbackNavigation = true
                publish(
                    BrowserEngineEventType.NavigationFailed,
                    address = view.url ?: currentPageUrl,
                    isLoading = false,
                    failureDescription = blockedUrl,
                    failureKind = BrowserEngineFailureKind.DangerousSite,
                )
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            // Never proceed past a bad certificate. Only the page itself gets «Insecure
            // connection»; a bad image or script on it is simply not loaded.
            handler.cancel()
            if (TlsErrorRules.isForMainFrame(error.url, listOf(currentPageUrl, view.url))) {
                lastLoadFailed = true
                lastLoadFailureKind = BrowserEngineFailureKind.InsecureConnection
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (request.isForMainFrame) {
                lastMainFrameHttpResponse = request.url.toString() to errorResponse.statusCode
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            publish(BrowserEngineEventType.StateChanged, address = url)
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail,
        ): Boolean {
            if (closed || view !== webView) return true
            if (detail.didCrash()) {
                publish(
                    type = BrowserEngineEventType.Crashed,
                    address = currentPageUrl,
                    title = null,
                    isLoading = false,
                    failureDescription = "System WebView renderer crashed",
                )
                close(publishClosedEvent = false)
                return true
            }
            cancelPendingEvictionRecovery()
            evictedFallbackUrl = currentPageUrl ?: runCatching { webView.url }.getOrNull()
            evictedStateBundle = Bundle().takeIf { bundle ->
                runCatching { webView.saveState(bundle) != null }.getOrDefault(false)
            }
            lastLoadFailed = false
            lastLoadFailureKind = null
            latestMediaState = GeckoMediaSessionState()
            mediaStateListener?.onStateChanged(latestMediaState)
            teardownWebView(webView)
            when (evictionRecovery.onKilled(active = active, nowElapsedMillis = SystemClock.elapsedRealtime())) {
                EvictionKillAction.MarkEvicted -> Unit
                EvictionKillAction.RecoverImmediately -> {
                    val runnable = Runnable {
                        pendingEvictionRecoveryRunnable = null
                        if (!closed && active && evictionRecovery.isEvicted) {
                            evictionRecovery.onActivated()
                            recoverFromEviction()
                        }
                    }
                    pendingEvictionRecoveryRunnable = runnable
                    mainHandler.post(runnable)
                }
                EvictionKillAction.EscalateToCrash -> {
                    publish(
                        type = BrowserEngineEventType.Crashed,
                        address = evictedFallbackUrl ?: currentPageUrl,
                        title = null,
                        isLoading = false,
                        failureDescription = "System WebView renderer exited",
                    )
                    close(publishClosedEvent = false)
                }
            }
            return true
        }

        override fun onReceivedHttpAuthRequest(
            view: WebView,
            handler: HttpAuthHandler,
            host: String,
            realm: String,
        ) {
            val listener = authPromptListener ?: return handler.cancel()
            listener.onAuthPrompt(
                BrowserEngineAuthPromptRequest(
                    uri = "https://$host",
                    realm = realm,
                    onlyPassword = false,
                    isProxy = false,
                    isCrossOriginSubresource = false,
                    response = object : BrowserEngineAuthPromptResponse {
                        override fun confirm(username: String, password: String) {
                            handler.proceed(username, password)
                        }

                        override fun dismiss() = handler.cancel()
                    },
                ),
            )
        }
    }

    private fun chromeClient() = object : WebChromeClient() {
        override fun onReceivedTitle(view: WebView, title: String?) {
            publish(BrowserEngineEventType.StateChanged, title = title)
        }

        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            if (!closed && icon != null && !icon.isRecycled) {
                faviconListener?.invoke(view.url, icon)
            }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customFullscreenView != null) {
                callback.onCustomViewHidden()
                return
            }
            val activity = webView.context as? Activity ?: return callback.onCustomViewHidden()
            customFullscreenView = view
            customFullscreenCallback = callback
            (activity.window.decorView as? ViewGroup)?.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            updateCustomFullscreenMediaState(true)
            updateFullscreenState(true)
        }

        override fun onHideCustomView() {
            dismissCustomFullscreenView(notify = true)
        }

        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message,
        ): Boolean {
            if (isWebViewUnavailable) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val listener = newSessionListener
            if (listener != null) {
                val openerUrl = runCatching { webView.url }.getOrNull() ?: currentPageUrl
                val sitePaused = privacyPolicy.isPausedFor(openerUrl ?: privacyPolicy.pageHost)
                val popupBlocked = !isUserGesture && contentBlocker.shouldBlockPopup(
                    targetUrl = BLANK_URL,
                    openerUrl = openerUrl,
                    sitePaused = sitePaused,
                    blockerEnabled = privacyPolicy.blockAdsAndTrackers,
                )
                if (popupBlocked) return false
                val popup = SystemWebViewHost(
                    sessionContext,
                    ::onSafeAreaFallback,
                    ::onReaderAvailable,
                )
                var accepted = false
                try {
                    assignedProfileName?.let { profileName ->
                        WebViewCompat.setProfile(popup, profileName)
                    }
                    popup.settings.javaScriptEnabled = true
                    if (isPrivate) {
                        popup.importantForAutofill =
                            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        popup.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    }
                    val prepared = SystemWebViewPreparedSession(
                        webView = popup,
                        profileName = assignedProfileName?.takeIf { multiProfileSupported },
                    )
                    accepted = listener.onNewSession(
                        GeckoNewSessionRequest(url = BLANK_URL, session = prepared),
                    )
                    if (accepted) {
                        transport.webView = popup
                        resultMsg.sendToTarget()
                    }
                    return accepted
                } finally {
                    if (!accepted) {
                        runCatching { popup.destroy() }
                    }
                }
            }
            val popup = WebView(view.context)
            popup.settings.javaScriptEnabled = false
            assignedProfileName?.let { profileName -> WebViewCompat.setProfile(popup, profileName) }
            if (isPrivate) {
                popup.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                popup.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            }
            val popupHandled = AtomicBoolean(false)
            val popupDestroyed = AtomicBoolean(false)
            val destroyPopup = Runnable {
                popupHandled.set(true)
                if (!popupDestroyed.compareAndSet(false, true)) return@Runnable
                runCatching { popup.stopLoading() }
                runCatching { popup.destroy() }
            }
            popup.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    popupView: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    if (!popupHandled.compareAndSet(false, true)) return true
                    val targetUrl = request.url.toString()
                    val sitePaused = privacyPolicy.isPausedFor(currentPageUrl ?: privacyPolicy.pageHost)
                    if (!contentBlocker.shouldBlockPopup(
                            targetUrl = targetUrl,
                            openerUrl = currentPageUrl,
                            sitePaused = sitePaused,
                            blockerEnabled = privacyPolicy.blockAdsAndTrackers,
                        )
                    ) {
                        if (SystemWebViewBlobDownloadRules.isPopupBlobDownload(
                                blobUrl = targetUrl,
                                pageUrl = if (webViewDestroyed) {
                                    currentPageUrl.orEmpty()
                                } else {
                                    runCatching { webView.url }.getOrNull().orEmpty()
                                },
                                hasUserGesture = isUserGesture || request.hasGesture(),
                            )
                        ) {
                            dispatchDownloadResponse(targetUrl, null, null, null)
                        } else {
                            navigationRequestListener?.onNavigationRequest(
                                GeckoMainFrameNavigationRequest(
                                    url = targetUrl,
                                    isRedirect = request.isRedirect,
                                    hasUserGesture = isUserGesture || request.hasGesture(),
                                    isDirectNavigation = !request.isRedirect,
                                    target = BrowserEngineNavigationTarget.New,
                                ),
                            )
                        }
                    } else {
                        privacyEventSink.onEvent(
                            GeckoPrivacyEvent(
                                requestUrl = targetUrl,
                                pageUrl = currentPageUrl,
                                ruleId = null,
                                wasBlocked = true,
                                isBuiltIn = true,
                                isCompatibilityObservation = false,
                            ),
                        )
                    }
                    popupView.removeCallbacks(destroyPopup)
                    destroyPopup.run()
                    return true
                }

                override fun onRenderProcessGone(
                    popupView: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    popupView.removeCallbacks(destroyPopup)
                    destroyPopup.run()
                    return true
                }
            }
            popup.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                val sitePaused = privacyPolicy.isPausedFor(currentPageUrl ?: privacyPolicy.pageHost)
                if (
                    popupHandled.compareAndSet(false, true) &&
                    isUserGesture &&
                    !contentBlocker.shouldBlockPopup(
                        targetUrl = url,
                        openerUrl = currentPageUrl,
                        sitePaused = sitePaused,
                        blockerEnabled = privacyPolicy.blockAdsAndTrackers,
                    )
                ) {
                    dispatchDownloadResponse(url, userAgent, contentDisposition, mimeType)
                }
                popup.removeCallbacks(destroyPopup)
                destroyPopup.run()
            }
            popup.postDelayed(destroyPopup, POPUP_CAPTURE_TIMEOUT_MILLIS)
            transport.webView = popup
            resultMsg.sendToTarget()
            return true
        }

        override fun onShowFileChooser(
            view: WebView,
            filePathCallback: android.webkit.ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams,
        ): Boolean {
            val listener = filePromptListener ?: return false
            listener.onFilePrompt(
                BrowserEngineFilePromptRequest(
                    mimeTypes = fileChooserParams.acceptTypes.filter(String::isNotBlank),
                    allowMultiple = fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE,
                    capture = if (fileChooserParams.isCaptureEnabled) {
                        BrowserEngineFileCapture.Any
                    } else {
                        BrowserEngineFileCapture.None
                    },
                    response = BrowserEngineFilePromptResponse { values ->
                        filePathCallback.onReceiveValue(
                            values?.map(Uri::parse)?.toTypedArray(),
                        )
                    },
                ),
            )
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (isWebViewUnavailable) return
            closeRequestListener?.onCloseRequest()
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val requested = SystemWebViewPermissionRules.mediaPermissionsFor(request.resources)
            if (requested.isEmpty()) {
                request.deny()
                return
            }
            val listener = mediaPermissionListener ?: return request.deny()
            val cancellation = BrowserEnginePermissionCancellation()
            mediaPermissionCancellations[request] = cancellation
            listener.onMediaPermissionRequest(
                BrowserEngineMediaPermissionRequest(
                    origin = request.origin.toString(),
                    permissions = requested,
                    cancellation = cancellation,
                    response = BrowserEnginePermissionSetResponse { allowed ->
                        mediaPermissionCancellations.remove(request)
                        val resources = SystemWebViewPermissionRules.androidResourcesFor(allowed)
                        if (resources.isEmpty()) request.deny()
                        else request.grant(resources)
                    },
                ),
            )
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            mediaPermissionCancellations.remove(request)?.cancel()
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String,
            callback: GeolocationPermissions.Callback,
        ) {
            val listener = contentPermissionListener
                ?: return callback.invoke(origin, false, false)
            val cancellation = BrowserEnginePermissionCancellation()
            geolocationCancellations += cancellation
            listener.onContentPermissionRequest(
                BrowserEngineContentPermissionRequest(
                    origin = origin,
                    permission = SitePermission.Location,
                    response = BrowserEngineBooleanResponse { allowed ->
                        geolocationCancellations -= cancellation
                        callback.invoke(origin, allowed, false)
                    },
                    cancellation = cancellation,
                ),
            )
        }

        // WebView names no request here: every geolocation prompt it opened is withdrawn.
        override fun onGeolocationPermissionsHidePrompt() {
            val canceled = geolocationCancellations.toList()
            geolocationCancellations.clear()
            canceled.forEach(BrowserEnginePermissionCancellation::cancel)
        }

        override fun onJsAlert(
            view: WebView,
            url: String,
            message: String,
            result: JsResult,
        ): Boolean = dispatchPrompt(
            BrowserWebPromptKind.Alert,
            message,
            null,
            onConfirm = { result.confirm() },
            onDismiss = { result.cancel() },
        )

        override fun onJsConfirm(
            view: WebView,
            url: String,
            message: String,
            result: JsResult,
        ): Boolean = dispatchPrompt(
            BrowserWebPromptKind.Confirm,
            message,
            null,
            onConfirm = { result.confirm() },
            onDismiss = { result.cancel() },
        )

        override fun onJsPrompt(
            view: WebView,
            url: String,
            message: String,
            defaultValue: String?,
            result: JsPromptResult,
        ): Boolean = dispatchPrompt(
            BrowserWebPromptKind.Text,
            message,
            defaultValue,
            onConfirm = { value -> result.confirm(value) },
            onDismiss = { result.cancel() },
        )

        override fun onJsBeforeUnload(
            view: WebView,
            url: String,
            message: String,
            result: JsResult,
        ): Boolean = dispatchPrompt(
            BrowserWebPromptKind.BeforeUnload,
            message,
            null,
            onConfirm = { result.confirm() },
            onDismiss = { result.cancel() },
        )
    }

    private fun dispatchPrompt(
        kind: BrowserWebPromptKind,
        message: String,
        defaultValue: String?,
        onConfirm: (String?) -> Unit,
        onDismiss: () -> Unit,
    ): Boolean {
        val listener = webPromptListener ?: return false
        listener.onWebPrompt(
            BrowserEngineWebPromptRequest(
                kind = kind,
                title = webView.title,
                message = message,
                defaultValue = defaultValue,
                response = object : BrowserEngineWebPromptResponse {
                    override fun confirm(value: String?) = onConfirm(value)

                    override fun dismiss() = onDismiss()
                },
            ),
        )
        return true
    }

    private fun applyPrivacyPolicy() {
        setGlobalThirdPartyCookieBlocking(privacyPolicy.blockThirdPartyCookies)
        if (!isWebViewUnavailable) {
            installAntiFingerprintingPolicy()
            installWebRtcPolicy()
        }
        host.updatePolicy(
            topInsetEnabled = privacyPolicy.topInsetPx > 0,
            animationsEnabled = privacyPolicy.animationsEnabled,
            navigationGeneration = privacyPolicy.navigationGeneration,
            policyRevision = policyRevision,
            safeAreaLayoutQuietPeriodMillis = privacyPolicy.safeAreaLayoutQuietPeriodMillis,
            safeAreaRequiredFailureCount = privacyPolicy.safeAreaRequiredFailureCount,
        )
    }

    private fun applyDocumentCosmetics(url: String?) {
        if (isWebViewUnavailable) return
        val policy = privacyPolicy
        if (policy.hideCookieConsent && !policy.cookieBannerRemovalDisabled) {
            val consentScript = contentBlocker.consentScriptIfReady()
            if (consentScript != null) {
                webView.evaluateJavascript(consentScript, null)
            } else if (!consentReadyCallbackRegistered) {
                consentReadyCallbackRegistered = true
                contentBlocker.onConsentScriptReady { readyScript ->
                    mainHandler.post {
                        if (
                            !isWebViewUnavailable &&
                            privacyPolicy.hideCookieConsent &&
                            !privacyPolicy.cookieBannerRemovalDisabled
                        ) {
                            webView.evaluateJavascript(readyScript, null)
                        }
                    }
                }
            }
        } else {
            webView.evaluateJavascript(contentBlocker.consentRemovalScript, null)
        }
        proceduralCosmeticScriptHandler?.remove()
        proceduralCosmeticScriptHandler = null
        val sitePaused = policy.isPausedFor(url ?: policy.pageHost)
        if (policy.blockAdsAndTrackers && !sitePaused) {
            val proceduralScript = contentBlocker.adProceduralDocumentStartScript(
                pageUrl = url,
                sitePaused = sitePaused,
                blockerEnabled = policy.blockAdsAndTrackers,
            )
            val isolatedWorld = isolatedCosmeticWorld()
            if (proceduralScript.isNotBlank() && isolatedWorld != null) {
                proceduralCosmeticScriptHandler = runCatching {
                    WebViewCompat.addJavaScriptOnEvent(
                        webView,
                        proceduralScript,
                        WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                        setOf("*"),
                        isolatedWorld,
                    )
                }.getOrNull()
            }
            val script = listOfNotNull(
                contentBlocker.adCosmeticDocumentStartScript(
                    pageUrl = url,
                    pausedHosts = policy.pausedHosts,
                    sitePaused = sitePaused,
                    blockerEnabled = policy.blockAdsAndTrackers,
                ),
                proceduralScript.takeIf { isolatedWorld == null },
                contentBlocker.windowOpenDefuserScript(
                    pageUrl = url,
                    sitePaused = sitePaused,
                    blockerEnabled = policy.blockAdsAndTrackers,
                ),
                candyCosmeticScript(url),
            ).filter(String::isNotBlank).joinToString("\n")
            if (script.isNotBlank()) webView.evaluateJavascript(script, null)
            if (!cosmeticsReadyCallbackRegistered) {
                cosmeticsReadyCallbackRegistered = true
                contentBlocker.onCosmeticRulesReady {
                    mainHandler.post { if (!isWebViewUnavailable) applyDocumentCosmetics(currentPageUrl) }
                }
            }
        }
    }

    private fun candyCosmeticScript(url: String?): String {
        val pageUrl = url ?: return ""
        val selectors = requestPrivacyState.candyMatcher.cosmeticRules(pageUrl, profileId)
            .mapNotNull { it.cosmeticSelector }
        if (selectors.isEmpty()) return ""
        val css = selectors.joinToString("\n") { selector ->
            "$selector { display: none !important; }"
        }
        return "(()=>{const s=document.createElement('style');" +
            "s.dataset.candyUserCosmetic='1';s.textContent=${org.json.JSONObject.quote(css)};" +
            "(document.head||document.documentElement).appendChild(s);})()"
    }

    private fun clearSafeBrowsingRollbackState() {
        suppressSafeBrowsingRollbackNavigation = false
        lastSafeBrowsingBlockedUrl = null
    }

    private fun configureUserAgentMetadata(desktop: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        runCatching {
            val existing = WebSettingsCompat.getUserAgentMetadata(webView.settings)
            val reduced = AntiFingerprintingRules.reducedUserAgentMetadata(
                brands = existing.brandVersionList.map { entry ->
                    UserAgentBrandVersion(
                        brand = entry.brand,
                        majorVersion = entry.majorVersion,
                        fullVersion = entry.fullVersion,
                    )
                },
                userAgent = defaultUserAgent,
                desktop = desktop,
            )
            val builder = UserAgentMetadata.Builder()
                .setBrandVersionList(
                    reduced.brands.map { entry ->
                        UserAgentMetadata.BrandVersion.Builder()
                            .setBrand(entry.brand)
                            .setMajorVersion(entry.majorVersion)
                            .setFullVersion(entry.fullVersion)
                            .build()
                    },
                )
                .setFullVersion(reduced.fullVersion)
                .setPlatform(reduced.platform)
                .setPlatformVersion(reduced.platformVersion)
                .setModel(reduced.model)
                .setArchitecture(reduced.architecture)
                .setBitness(reduced.bitness)
                .setWow64(reduced.wow64)
                .setMobile(reduced.mobile)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)) {
                builder.setFormFactors(
                    listOf(
                        if (desktop) {
                            UserAgentMetadata.FORM_FACTOR_DESKTOP
                        } else {
                            UserAgentMetadata.FORM_FACTOR_MOBILE
                        },
                    ),
                )
            }
            WebSettingsCompat.setUserAgentMetadata(webView.settings, builder.build())
        }
    }

    private fun installAntiFingerprintingPolicy() {
        val effectivePageUrl = currentPageUrl ?: privacyPolicy.pageHost
        val sitePaused = privacyPolicy.isPausedFor(effectivePageUrl)
        val compatSite = ExternalAuthNavigationRules.isAuthOrCaptchaCompatHost(effectivePageUrl)
        val enabled = privacyPolicy.fingerprintingProtection && !sitePaused && !compatSite
        val exemptHosts = privacyPolicy.pausedHosts + ExternalAuthNavigationRules.authAndCaptchaCompatHosts
        val key = if (enabled) exemptHosts.sorted().joinToString(",") else "disabled"
        if (appliedAntiFingerprintingKey == key && (antiFingerprintingScriptHandler != null || !enabled)) {
            return
        }
        appliedAntiFingerprintingKey = key
        antiFingerprintingScriptHandler?.remove()
        antiFingerprintingScriptHandler = null
        if (!enabled) return
        antiFingerprintingScriptHandler = addDocumentStartScript(
            AntiFingerprintingScript.create(antiFingerprintingSeed, exemptHosts),
        )
    }

    private fun installAnimationPolicy() {
        animationPolicyScriptHandler?.remove()
        animationPolicyScriptHandler = addDocumentStartScript(
            WebContentAnimationPolicyScript.script(privacyPolicy.animationsEnabled),
        )
    }

    private fun installPrivacySignalPolicy() {
        privacySignalScriptHandler?.remove()
        privacySignalScriptHandler = addDocumentStartScript(
            PrivacySignalDocumentScript.installScript(privacySignalSettings()),
        )
    }

    private fun privacySignalSettings() = PrivacySignalSettings(
        doNotTrackEnabled = privacyPolicy.doNotTrackEnabled,
        globalPrivacyControlEnabled = privacyPolicy.globalPrivacyControlEnabled,
    )

    private fun loadDirectUrl(rawUrl: String) {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(rawUrl) ?: return
        val decision = navigationRequestListener?.onNavigationRequest(
            GeckoMainFrameNavigationRequest(
                url = safeUrl,
                isRedirect = false,
                hasUserGesture = false,
                isDirectNavigation = true,
                target = BrowserEngineNavigationTarget.Current,
            ),
        ) ?: GeckoNavigationRequestDecision.Allow
        if (decision == GeckoNavigationRequestDecision.Allow) {
            loadUrlWithPrivacySignals(safeUrl)
        }
    }

    private fun loadUrlWithPrivacySignals(url: String) {
        privacySignalHeaderRefreshPending = false
        mainFrameUrlSnapshot.set(
            SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(url),
        )
        webView.loadUrl(url, privacySignalSettings().requestHeaders())
    }

    private fun reloadWithPrivacySignals() {
        clearSafeBrowsingRollbackState()
        if (!privacySignalHeaderRefreshPending) {
            webView.reload()
            return
        }
        privacySignalHeaderRefreshPending = false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(webView.url ?: currentPageUrl)
        if (safeUrl == null) {
            webView.reload()
        } else {
            loadUrlWithPrivacySignals(safeUrl)
        }
    }

    private fun installAutoplayPolicy() {
        autoplayScriptHandler?.remove()
        autoplayScriptHandler = null
        if (
            !autoplayBlocked ||
            !supportsDocumentStartInjection()
        ) return
        autoplayScriptHandler = addDocumentStartScript(VideoAutoplayBlockerScript.installScript)
    }

    private fun installWebRtcPolicy() {
        webView.settings.javaScriptEnabled = true
        val effectivePageUrl = currentPageUrl ?: privacyPolicy.pageHost
        val sitePaused = privacyPolicy.isPausedFor(effectivePageUrl)
        val blocks = !sitePaused &&
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(webRtcProtectionMode)
        val compatMode = webRtcProtectionMode != WebRtcProtectionMode.Block ||
            ExternalAuthNavigationRules.isAuthOrCaptchaCompatHost(effectivePageUrl)
        val exemptHosts = privacyPolicy.pausedHosts + ExternalAuthNavigationRules.authAndCaptchaCompatHosts
        val key = if (blocks) "$compatMode|${exemptHosts.sorted().joinToString(",")}" else "disabled"
        if (appliedWebRtcKey == key && (webRtcScriptHandler != null || !blocks)) {
            return
        }
        appliedWebRtcKey = key
        webRtcScriptHandler?.remove()
        webRtcScriptHandler = null
        if (!blocks) {
            return
        }
        webRtcScriptHandler = addDocumentStartScript(
            WebRtcBlockerScript.create(
                compatibilityMode = compatMode,
                exemptHosts = exemptHosts,
            ),
        )
        if (webRtcScriptHandler == null) {
            Log.w(
                "VolaSystemWebView",
                "WebRTC document-start blocker failed; falling back to onPageCommitVisible",
            )
        }
    }

    private fun installDesktopViewportPolicy() {
        desktopViewportScriptHandler?.remove()
        desktopViewportScriptHandler = null
        if (!desktopMode) return
        val domain = desktopViewportDomain ?: return
        desktopViewportScriptHandler = addDocumentStartScript(
            DesktopViewportScript.create(listOf(domain)),
        )
    }

    private fun installMediaBridge() {
        if (
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !supportsDocumentStartInjection()
        ) return
        runCatching {
            WebViewCompat.addWebMessageListener(
                webView,
                SystemWebViewMediaBridge.NAME,
                setOf("*"),
            ) { _, message, sourceOrigin, _, _ ->
                if (sourceOrigin.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) {
                    return@addWebMessageListener
                }
                val state = SystemWebViewMediaBridge.parse(message.data, mediaBridgeToken)
                    ?: return@addWebMessageListener
                latestMediaState = GeckoMediaSessionState(
                        isActive = state.isActive,
                        isPlaying = state.isPlaying,
                        isFullscreen = state.isFullscreen || customFullscreenView != null,
                        title = state.title,
                        currentPositionMillis = state.currentPositionMillis,
                        durationMillis = state.durationMillis,
                        playbackRate = state.playbackRate,
                        sourceUrl = state.sourceUrl,
                        videoWidth = state.videoWidth,
                        videoHeight = state.videoHeight,
                        audioTrackCount = 1,
                        videoTrackCount = if (state.isVideo) 1 else 0,
                    )
                mediaStateListener?.onStateChanged(latestMediaState)
                updateFullscreenState(state.isFullscreen || customFullscreenView != null)
            }
            mediaScriptHandler = addDocumentStartScript(
                SystemWebViewMediaBridge.script(mediaBridgeToken),
            ) ?: error("Document-start injection unavailable")
        }.onFailure { removeMediaBridge() }
    }

    private fun removeMediaBridge(target: SystemWebViewHost = webView) {
        runCatching { mediaScriptHandler?.remove() }
        mediaScriptHandler = null
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching {
                WebViewCompat.removeWebMessageListener(target, SystemWebViewMediaBridge.NAME)
            }
        }
    }

    private fun dismissCustomFullscreenView(notify: Boolean) {
        customFullscreenView?.let { view -> (view.parent as? ViewGroup)?.removeView(view) }
        customFullscreenView = null
        customFullscreenCallback?.onCustomViewHidden()
        customFullscreenCallback = null
        if (notify) {
            updateCustomFullscreenMediaState(false)
            updateFullscreenState(false)
        }
    }

    private fun updateCustomFullscreenMediaState(fullscreen: Boolean) {
        val state = latestMediaState
        if (!state.isActive || state.isFullscreen == fullscreen) return
        latestMediaState = state.copy(isFullscreen = fullscreen)
        mediaStateListener?.onStateChanged(latestMediaState)
    }

    private fun updateFullscreenState(fullscreen: Boolean) {
        if (lastFullscreenState == fullscreen) return
        lastFullscreenState = fullscreen
        fullscreenStateListener?.onStateChanged(fullscreen)
    }

    private fun pageExecutionWorld(): JavaScriptExecutionWorld? = runCatching {
        WebViewCompat.getExecutionWorld(webView, JavaScriptExecutionWorld.PAGE_WORLD_NAME)
    }.getOrNull()

    private fun isolatedCosmeticWorld(): JavaScriptExecutionWorld? =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)) {
            runCatching {
                WebViewCompat.getExecutionWorld(webView, "candy.content.cosmetics")
            }.getOrNull()
        } else {
            null
        }

    private fun supportsDocumentStartInjection(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD) ||
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    private fun addDocumentStartScript(script: String): ScriptHandler? = runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)) {
            val pageWorld = pageExecutionWorld() ?: return null
            WebViewCompat.addJavaScriptOnEvent(
                webView,
                script,
                WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                setOf("*"),
                pageWorld,
            )
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("*"))
        } else {
            return null
        }
    }.getOrNull()

    private fun onSafeAreaFallback(
        navigationGeneration: Int,
        revision: Long,
        themeColor: String?,
        isTopHeader: Boolean,
    ) {
        if (isWebViewUnavailable) return
        val policy = privacyPolicy
        if (
            navigationGeneration != policy.navigationGeneration ||
            revision != policyRevision
        ) {
            return
        }
        privacyEventSink.onEvent(
            GeckoPrivacyEvent(
                requestUrl = webView.url.orEmpty(),
                pageUrl = webView.url,
                ruleId = null,
                wasBlocked = false,
                isBuiltIn = true,
                isCompatibilityObservation = false,
                safeAreaFallbackNavigationGeneration = navigationGeneration,
                safeAreaFallbackThemeColor = themeColor,
                safeAreaFallbackIsTopHeader = isTopHeader,
            ),
        )
    }

    private fun startDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        listener: GeckoDownloadTransferListener,
        referrer: String? = currentPageUrl,
    ): GeckoDownloadCancellation? {
        val safeUrl = SystemWebViewPrivateDownloadRules.normalizeInitialUrl(url)
            ?: run {
                listener.onFailed(GeckoDownloadFailure.InvalidRequest)
                return null
            }
        val downloadRequest = BrowserDownloadRequestFactory.create(
            url = safeUrl,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
        )
        val fileName = downloadRequest?.fileName ?: "download"
        val effectiveMimeType = downloadRequest?.mimeType
            ?: mimeType?.let { type -> SafeDownloadValues.finalMimeType(fileName, type) }
        val pageUrl = currentPageUrl ?: if (webViewDestroyed) null else runCatching { webView.url }.getOrNull()
        val userAgent = if (webViewDestroyed) {
            if (desktopMode) DesktopSiteRules.desktopUserAgent(defaultUserAgent) else defaultUserAgent
        } else {
            runCatching { webView.settings.userAgentString }.getOrNull() ?: defaultUserAgent
        }
        val cookies = if (webViewDestroyed) null else WebViewProfileCookies.managerFor(webView)
        val transfer = if (isPrivate) privateDownloadTransfer else regularDownloadTransfer
        return transfer.start(
            SystemWebViewPrivateDownloadRequest(
                url = safeUrl,
                fileName = fileName,
                mimeType = effectiveMimeType ?: "application/octet-stream",
                pageUrl = pageUrl,
                userAgent = userAgent,
                cookiesFor = { hop -> runCatching { cookies?.getCookie(hop) }.getOrNull() },
                referrer = referrer ?: pageUrl,
                isPrivate = isPrivate,
                contentDisposition = contentDisposition,
                reportedMimeType = mimeType,
            ),
            listener,
        )
    }

    private fun dispatchDirectPackageDownload(url: String): Boolean {
        if (isWebViewUnavailable) return false
        val fileName = runCatching { Uri.parse(url).lastPathSegment }
            .getOrNull()
            ?.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: return false
        val listener = downloadResponseListener ?: return false
        val mimeType = "application/vnd.android.package-archive"
        val userAgent = if (isPrivate) null else runCatching { webView.settings.userAgentString }.getOrNull()
        val cookies = if (isPrivate) {
            null
        } else {
            runCatching { WebViewProfileCookies.managerFor(webView)?.getCookie(url) }.getOrNull()
        }
        listener.onDownloadResponse(
            GeckoExternalDownloadResponse(
                metadata = dev.sk2andy.materialbrowser.browser.BrowserEngineDownloadResponse(
                    url = url,
                    contentDisposition = "attachment; filename=\"$fileName\"",
                    mimeType = mimeType,
                    userAgent = userAgent,
                    cookies = cookies,
                ),
                startTransfer = { transferListener ->
                    startDownload(
                        url = url,
                        contentDisposition = "attachment; filename=\"$fileName\"",
                        mimeType = mimeType,
                        listener = transferListener,
                        referrer = currentPageUrl ?: if (webViewDestroyed) null else runCatching { webView.url }.getOrNull(),
                    )
                },
                discard = {},
            ),
        )
        return true
    }

    private fun publish(
        type: BrowserEngineEventType,
        address: String? = if (webViewDestroyed) currentPageUrl else runCatching { webView.url }.getOrNull(),
        title: String? = if (webViewDestroyed) null else runCatching { webView.title }.getOrNull(),
        isLoading: Boolean? = null,
        failureDescription: String? = null,
        httpStatusCode: Int? = null,
        failureKind: BrowserEngineFailureKind? = null,
    ) {
        eventSink.onEngineEvent(
            BrowserEngineEvent(
                tabId = tabId,
                type = type,
                address = address,
                title = title,
                canGoBack = if (webViewDestroyed) false else runCatching { webView.canGoBack() }.getOrDefault(false),
                canGoForward = if (webViewDestroyed) false else runCatching { webView.canGoForward() }.getOrDefault(false),
                failureDescription = failureDescription,
                isLoading = isLoading,
                httpStatusCode = httpStatusCode,
                failureKind = failureKind,
            ),
        )
    }

}

private class SystemWebViewHost(
    context: Context,
    var onFallback: (Int, Long, String?, Boolean) -> Unit,
    var onReaderAvailable: (Int, Long, Boolean) -> Unit = { _, _, _ -> },
) : WebView(context), GeckoViewInsetHost {
    private var topInsetPx = 0
    private var layoutTopInsetPx = 0
    private var navigationGeneration = 0
    private var policyRevision = 0L
    private var topInsetEnabled = false
    private var animationsEnabled = true
    private var safeAreaLayoutQuietPeriodMillis = 400
    private var safeAreaRequiredFailureCount = 3
    private val viewportCoverAllowed = SystemWebViewSafeAreaRules.supportsCssSafeAreaInsets(
        WebView.getCurrentWebViewPackage()?.versionName,
    )
    private var currentLayout = GeckoViewInsetLayout(
        margins = GeckoViewInsets.Zero,
        rendererSafeAreaOverride = null,
        scrollableTopInsetPx = 0,
    )
    private val topInsetBridgeToken = UUID.randomUUID().toString().replace("-", "")
    private var topInsetWorld: JavaScriptExecutionWorld? = null
    private var topInsetBridgeScriptHandler: ScriptHandler? = null
    private var topInsetScriptHandler: ScriptHandler? = null
    private var readerProbeScriptHandler: ScriptHandler? = null
    private var topInsetBridgeListenerInstalled = false
    private var topInsetBridgePageWorldFallback = false
    private var topInsetBridgeEnabled = false
    private var activeTopInsetReplyProxy: JavaScriptReplyProxy? = null

    fun installTopInsetBridge() {
        removeTopInsetBridge()
        val hasWebMessageListener =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        if (!hasWebMessageListener) {
            topInsetBridgeEnabled = false
            applyCurrentLayout()
            return
        }
        val hasWorldInjection =
            WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)
        val hasDocumentStartScript =
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (hasWorldInjection) {
            val world = runCatching {
                WebViewCompat.getExecutionWorld(this, SystemWebViewTopInsetBridge.WORLD_NAME)
            }.getOrNull()
            if (world == null) {
                topInsetBridgeEnabled = false
                applyCurrentLayout()
                return
            }
            val added = runCatching {
                WebViewCompat.addWebMessageListener(
                    this,
                    SystemWebViewTopInsetBridge.NAME,
                    setOf("*"),
                    world,
                ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                    handleTopInsetMessage(message.data, sourceOrigin, isMainFrame, replyProxy)
                }
            }.isSuccess
            if (!added) {
                topInsetBridgeEnabled = false
                applyCurrentLayout()
                return
            }
            topInsetWorld = world
            topInsetBridgeListenerInstalled = true
            topInsetBridgeScriptHandler = runCatching {
                WebViewCompat.addJavaScriptOnEvent(
                    this,
                    SystemWebViewTopInsetBridge.script(topInsetBridgeToken, currentTopInsetState()),
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    setOf("*"),
                    world,
                )
            }.getOrNull()
            topInsetScriptHandler = runCatching {
                WebViewCompat.addJavaScriptOnEvent(
                    this,
                    WebContentTopInsetScript.installScript,
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    setOf("*"),
                    world,
                )
            }.getOrNull()
            readerProbeScriptHandler = runCatching {
                WebViewCompat.addJavaScriptOnEvent(
                    this,
                    SystemWebViewTopInsetBridge.readerProbeScript,
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    setOf("*"),
                    world,
                )
            }.getOrNull()
            if (topInsetBridgeScriptHandler == null || topInsetScriptHandler == null) {
                removeTopInsetBridge()
            } else {
                topInsetBridgeEnabled = true
            }
        } else if (hasDocumentStartScript) {
            val added = runCatching {
                WebViewCompat.addWebMessageListener(
                    this,
                    SystemWebViewTopInsetBridge.NAME,
                    setOf("*"),
                ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                    handleTopInsetMessage(message.data, sourceOrigin, isMainFrame, replyProxy)
                }
            }.isSuccess
            if (!added) {
                topInsetBridgeEnabled = false
                applyCurrentLayout()
                return
            }
            topInsetBridgePageWorldFallback = true
            topInsetBridgeListenerInstalled = true
            topInsetBridgeScriptHandler = runCatching {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    SystemWebViewTopInsetBridge.script(topInsetBridgeToken, currentTopInsetState()),
                    setOf("*"),
                )
            }.getOrNull()
            topInsetScriptHandler = runCatching {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    WebContentTopInsetScript.installScript,
                    setOf("*"),
                )
            }.getOrNull()
            readerProbeScriptHandler = runCatching {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    SystemWebViewTopInsetBridge.readerProbeScript,
                    setOf("*"),
                )
            }.getOrNull()
            if (topInsetBridgeScriptHandler == null || topInsetScriptHandler == null) {
                removeTopInsetBridge()
            } else {
                topInsetBridgeEnabled = true
            }
        } else {
            topInsetBridgeEnabled = false
        }
        applyCurrentLayout()
    }

    fun removeTopInsetBridge() {
        readerProbeScriptHandler?.remove()
        readerProbeScriptHandler = null
        topInsetScriptHandler?.remove()
        topInsetScriptHandler = null
        topInsetBridgeScriptHandler?.remove()
        topInsetBridgeScriptHandler = null
        activeTopInsetReplyProxy = null
        if (
            topInsetBridgeListenerInstalled &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        ) {
            val world = topInsetWorld
            runCatching {
                if (world != null) {
                    WebViewCompat.removeWebMessageListener(
                        this,
                        world,
                        SystemWebViewTopInsetBridge.NAME,
                    )
                } else {
                    WebViewCompat.removeWebMessageListener(this, SystemWebViewTopInsetBridge.NAME)
                }
            }
        }
        topInsetBridgeListenerInstalled = false
        topInsetBridgePageWorldFallback = false
        topInsetWorld = null
        topInsetBridgeEnabled = false
    }

    fun onPageCommitVisibleTopInset() {
        if (topInsetWorld == null && topInsetBridgeEnabled && topInsetScriptHandler == null) {
            evaluateJavascript(
                "if (!globalThis.__candyReconcileContentTopInset) { ${WebContentTopInsetScript.installScript} }",
                null,
            )
        }
    }

    private fun handleTopInsetMessage(
        raw: String?,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (!isMainFrame) return
        if (sourceOrigin.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return
        when (val parsed = SystemWebViewTopInsetBridge.parseClientMessage(raw, topInsetBridgeToken)) {
            null -> return
            SystemWebViewTopInsetBridge.ClientMessage.Ready -> {
                activeTopInsetReplyProxy = replyProxy
                runCatching {
                    replyProxy.postMessage(
                        SystemWebViewTopInsetBridge.stateMessageJson(
                            currentTopInsetState(),
                            reconfigure = false,
                        ),
                    )
                }
            }
            is SystemWebViewTopInsetBridge.ClientMessage.Fallback -> {
                post {
                    onFallback(
                        parsed.navigationGeneration,
                        parsed.policyRevision,
                        parsed.themeColor,
                        parsed.isTopHeader,
                    )
                }
            }
            is SystemWebViewTopInsetBridge.ClientMessage.ReaderAvailable -> {
                post {
                    onReaderAvailable(
                        parsed.navigationGeneration,
                        parsed.policyRevision,
                        parsed.available,
                    )
                }
            }
        }
    }

    private fun currentTopInsetState() = SystemWebViewTopInsetBridge.State(
        topInsetPx = topInsetPx,
        viewportCoverAllowed = viewportCoverAllowed,
        navigationGeneration = navigationGeneration,
        policyRevision = policyRevision,
        safeAreaLayoutQuietPeriodMillis = safeAreaLayoutQuietPeriodMillis,
        safeAreaRequiredFailureCount = safeAreaRequiredFailureCount,
        nativeTopHeaderEnabled = true,
    )

    private fun notifyTopInsetStateChanged(reconfigure: Boolean) {
        if (!topInsetBridgeEnabled) return
        val proxy = activeTopInsetReplyProxy
        if (proxy != null) {
            runCatching {
                proxy.postMessage(
                    SystemWebViewTopInsetBridge.stateMessageJson(
                        currentTopInsetState(),
                        reconfigure = reconfigure,
                    ),
                )
            }
        } else if (topInsetWorld == null && topInsetBridgePageWorldFallback) {
            val call = if (reconfigure) {
                "globalThis.__candyReconfigureContentTopInset?.();"
            } else {
                "globalThis.__candyReconcileContentTopInset?.();"
            }
            evaluateJavascript(call, null)
        }
    }

    fun contentScrollRangePx(): Int = computeVerticalScrollRange()

    fun updatePolicy(
        topInsetEnabled: Boolean,
        animationsEnabled: Boolean,
        navigationGeneration: Int,
        policyRevision: Long,
        safeAreaLayoutQuietPeriodMillis: Int,
        safeAreaRequiredFailureCount: Int,
    ) {
        val wasEnabled = this.topInsetEnabled
        val previousNavigationGeneration = this.navigationGeneration
        val previousPolicyRevision = this.policyRevision
        val settingsChanged =
            this.safeAreaLayoutQuietPeriodMillis != safeAreaLayoutQuietPeriodMillis ||
                this.safeAreaRequiredFailureCount != safeAreaRequiredFailureCount
        this.topInsetEnabled = topInsetEnabled
        this.animationsEnabled = animationsEnabled
        this.navigationGeneration = navigationGeneration
        this.safeAreaLayoutQuietPeriodMillis = safeAreaLayoutQuietPeriodMillis
        this.safeAreaRequiredFailureCount = safeAreaRequiredFailureCount
        this.policyRevision = policyRevision
        val previousTopInset = topInsetPx
        applyCurrentLayout()
        val stateChanged =
            wasEnabled != topInsetEnabled ||
                previousTopInset != topInsetPx ||
                settingsChanged ||
                previousNavigationGeneration != navigationGeneration ||
                previousPolicyRevision != policyRevision
        if (stateChanged) {
            notifyTopInsetStateChanged(
                reconfigure = settingsChanged || previousPolicyRevision != policyRevision,
            )
        }
    }

    override fun updateInsets(
        layout: GeckoViewInsetLayout,
        windowInsets: WindowInsetsCompat,
    ) {
        val animateTopInsetChange = animationsEnabled &&
            WebContentTopInsetTransitionRules.shouldAnimate(
                previousState = currentLayout.topInsetTransitionState,
                nextState = layout.topInsetTransitionState,
            )
        currentLayout = layout
        layoutTopInsetPx = layout.scrollableTopInsetPx
        val previousTopInset = topInsetPx
        val previousBottomPadding = paddingBottom
        applyCurrentLayout(animateTopInsetChange)
        val rendererInsets = layout.rendererSafeAreaOverride
            ?.let(windowInsets::withSafeAreaOverride)
            ?: windowInsets
        ViewCompat.dispatchApplyWindowInsets(this, rendererInsets)
        if (previousTopInset != topInsetPx || previousBottomPadding != paddingBottom) {
            notifyTopInsetStateChanged(reconfigure = false)
        }
    }

    private fun applyCurrentLayout(animateTopInsetChange: Boolean = false) {
        val layout = currentLayout
        val mode = WebContentTopInsetRules.resolve(
            drawsEdgeToEdge = layout.margins.top == 0 && layout.scrollableTopInsetPx == 0,
            forceSafeArea = layout.margins.top > 0,
            scrollableDocumentEnabled = topInsetBridgeEnabled && topInsetEnabled && layout.scrollableTopInsetPx > 0,
        )
        val nativeTopInset = when (mode) {
            WebContentTopInsetMode.NativeSafeArea ->
                layout.margins.top.coerceAtLeast(layout.scrollableTopInsetPx)
            WebContentTopInsetMode.EdgeToEdge,
            WebContentTopInsetMode.ScrollableDocument,
            -> layout.margins.top
        }
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            val previousTopMargin = params.topMargin
            if (
                params.leftMargin != layout.margins.left ||
                params.topMargin != nativeTopInset ||
                params.rightMargin != layout.margins.right ||
                params.bottomMargin != layout.margins.bottom
            ) {
                params.setMargins(
                    layout.margins.left,
                    nativeTopInset,
                    layout.margins.right,
                    layout.margins.bottom,
                )
                layoutParams = params
                smoothWebContentTopInsetChange(
                    previousTopInsetPx = previousTopMargin,
                    nextTopInsetPx = nativeTopInset,
                    animateChange = animateTopInsetChange,
                )
            }
        }
        topInsetPx = if (mode == WebContentTopInsetMode.ScrollableDocument) layoutTopInsetPx else 0
        setPadding(0, 0, 0, 0)
    }
}

private class SystemWebViewContainer(
    context: Context,
    private val currentHost: () -> SystemWebViewHost?,
) : FrameLayout(context), GeckoViewInsetHost {
    private var lastLayout: GeckoViewInsetLayout? = null
    private var lastWindowInsets: WindowInsetsCompat? = null

    override fun updateInsets(
        layout: GeckoViewInsetLayout,
        windowInsets: WindowInsetsCompat,
    ) {
        lastLayout = layout
        lastWindowInsets = windowInsets
        currentHost()?.updateInsets(layout, windowInsets)
    }

    fun replayInsets(target: SystemWebViewHost) {
        val layout = lastLayout ?: return
        val insets = lastWindowInsets ?: return
        target.updateInsets(layout, insets)
    }
}

private fun WindowInsetsCompat.withSafeAreaOverride(
    override: GeckoViewInsets,
): WindowInsetsCompat {
    val builder = WindowInsetsCompat.Builder(this)
    listOf(
        WindowInsetsCompat.Type.statusBars(),
        WindowInsetsCompat.Type.navigationBars(),
        WindowInsetsCompat.Type.displayCutout(),
    ).forEach { type ->
        builder.setInsets(type, getInsets(type).clampedTo(override))
        builder.setInsetsIgnoringVisibility(
            type,
            getInsetsIgnoringVisibility(type).clampedTo(override),
        )
    }
    return builder.build()
}

private fun Insets.clampedTo(maximum: GeckoViewInsets): Insets = Insets.of(
    left.coerceAtMost(maximum.left),
    top.coerceAtMost(maximum.top),
    right.coerceAtMost(maximum.right),
    bottom.coerceAtMost(maximum.bottom),
)
