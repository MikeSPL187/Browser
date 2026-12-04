package dev.sk2andy.materialbrowser.browser.engine

import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.blocking.CandyRuleAction
import dev.sk2andy.materialbrowser.blocking.CandyRuleKind
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollMetrics
import dev.sk2andy.materialbrowser.browser.BrowserViewportRect
import dev.sk2andy.materialbrowser.browser.CaptchaCompatibilityRules
import dev.sk2andy.materialbrowser.browser.FederatedLoginRules
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.data.DeveloperSettings
import dev.sk2andy.materialbrowser.data.HiddenDistractionsRules
import org.json.JSONArray
import org.json.JSONObject

internal object CandyPrivacyHostContract {
    const val EXTENSION_ID = "candy-privacy-host@sk2andy.dev"
    const val EXTENSION_LOCATION = "resource://android/assets/candy_privacy/"
    const val NATIVE_APP = "dev.sk2andy.materialbrowser.privacy"
    const val PROTOCOL_VERSION = 2

    fun isTrustedBootstrapNavigation(
        url: String,
        extensionBaseUrl: String,
        token: String,
        isDirectNavigation: Boolean,
        hasUserGesture: Boolean,
        isRedirect: Boolean,
    ): Boolean = isDirectNavigation &&
        !hasUserGesture &&
        !isRedirect &&
        url == "${extensionBaseUrl}bootstrap.html?token=$token"

    fun isTrustedSessionBindingMessage(
        nativeApp: String,
        extensionId: String,
        environmentType: Int,
        expectedEnvironmentType: Int,
        hasExpectedSession: Boolean,
        messageType: String?,
        messageToken: String?,
        expectedToken: String,
        messageRevision: Long,
        currentRevision: Long,
        bootstrapStarted: Boolean,
    ): Boolean = nativeApp == NATIVE_APP &&
        extensionId == EXTENSION_ID &&
        environmentType == expectedEnvironmentType &&
        hasExpectedSession &&
        bootstrapStarted &&
        messageType == "bound" &&
        messageToken == expectedToken &&
        messageRevision in 1..currentRevision

    fun isTrustedPopupBindingMessage(
        nativeApp: String,
        extensionId: String,
        environmentType: Int,
        expectedEnvironmentType: Int,
        hasExpectedSession: Boolean,
        isTopLevel: Boolean,
        messageType: String?,
        messageToken: String?,
        expectedToken: String,
        messageRevision: Long,
        currentRevision: Long,
        allowWithoutBootstrap: Boolean,
    ): Boolean = nativeApp == NATIVE_APP &&
        extensionId == EXTENSION_ID &&
        environmentType == expectedEnvironmentType &&
        hasExpectedSession &&
        isTopLevel &&
        allowWithoutBootstrap &&
        messageType == "bind-popup" &&
        messageToken == expectedToken &&
        messageRevision in 1..currentRevision
}

private val DEFAULT_COMPATIBILITY_REQUEST_HOSTS =
    FederatedLoginRules.compatibilityRequestHosts +
        CaptchaCompatibilityRules.compatibilityRequestHosts

internal data class PrivacyBlockingPolicy(
    val pageHost: String? = null,
    val blockAdsAndTrackers: Boolean = false,
    val hideCookieConsent: Boolean = false,
    val cookieBannerRemovalDisabled: Boolean = true,
    val pausedHosts: Set<String> = emptySet(),
    val candyRules: List<CandyRule> = emptyList(),
    val doNotTrackEnabled: Boolean = true,
    val globalPrivacyControlEnabled: Boolean = true,
    val privacySignalRevision: Long = 0L,
    val blockThirdPartyCookies: Boolean = true,
    val allowThirdPartyCookiesForSite: Boolean = false,
    /** Strict site protection: requests to other sites go without a Referer (`privacy_signals.js`). */
    val trimCrossSiteReferrer: Boolean = false,
    /** Strict site protection: Vola's Gecko blocker drops the lists' compatibility exceptions. */
    val strictBlocking: Boolean = false,
    /** Native C++ Gecko Enhanced Tracking Protection toggle for this session. */
    val engineTrackingProtection: Boolean = true,
    /** Per-site/pause anti-fingerprinting toggle (used by System WebView). */
    val fingerprintingProtection: Boolean = true,
    /** Global ad/tracker blocking setting for background/Service-Worker requests (`tabId < 0`). */
    val globalBlockAdsAndTrackers: Boolean = true,
    val compatibilityRequestHosts: Set<String> = DEFAULT_COMPATIBILITY_REQUEST_HOSTS,
)

internal data class PageChromePolicy(
    val animationsEnabled: Boolean = true,
    val animationPolicyRevision: Long = 0L,
    val topInsetPx: Int = 0,
    val navigationGeneration: Int = 0,
    val scrollMetricsEnabled: Boolean = false,
    val safeAreaLayoutQuietPeriodMillis: Int =
        DeveloperSettings.DEFAULT_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
    val safeAreaRequiredFailureCount: Int =
        DeveloperSettings.DEFAULT_SAFE_AREA_REQUIRED_FAILURE_COUNT,
    /** The page site's hidden distracting items (v5 V20), as selectors `hide_distractions.js` hides. */
    val hiddenDistractions: List<String> = emptyList(),
)

internal data class InlineMediaStrings(
    val actionLabel: String = "Open in Vola Player",
    val playLabel: String = "Play",
    val pauseLabel: String = "Pause",
    val seekLabel: String = "Seek",
    val enterFullscreenLabel: String = "Enter fullscreen",
    val exitFullscreenLabel: String = "Exit fullscreen",
    val closeLabel: String = "Close Vola Player",
    val showControlsLabel: String = "Show controls",
    val hideControlsLabel: String = "Hide controls",
)

internal class GeckoPrivacyPolicy(
    val blocking: PrivacyBlockingPolicy = PrivacyBlockingPolicy(),
    val chrome: PageChromePolicy = PageChromePolicy(),
    val inlineMediaEnabled: Boolean = false,
    val inlineMediaMode: String = InlineMediaPlayerMode.Default.stableId,
    val inlineMediaStrings: InlineMediaStrings = InlineMediaStrings(),
) {
    constructor(
        pageHost: String?,
        blockAdsAndTrackers: Boolean,
        hideCookieConsent: Boolean,
        cookieBannerRemovalDisabled: Boolean,
        pausedHosts: Set<String>,
        candyRules: List<CandyRule>,
        doNotTrackEnabled: Boolean = true,
        globalPrivacyControlEnabled: Boolean = true,
        privacySignalRevision: Long = 0L,
        animationsEnabled: Boolean = true,
        animationPolicyRevision: Long = 0L,
        blockThirdPartyCookies: Boolean = true,
        allowThirdPartyCookiesForSite: Boolean = false,
        trimCrossSiteReferrer: Boolean = false,
        strictBlocking: Boolean = false,
        engineTrackingProtection: Boolean = true,
        fingerprintingProtection: Boolean = true,
        globalBlockAdsAndTrackers: Boolean = true,
        compatibilityRequestHosts: Set<String> = DEFAULT_COMPATIBILITY_REQUEST_HOSTS,
        topInsetPx: Int = 0,
        navigationGeneration: Int = 0,
        scrollMetricsEnabled: Boolean = false,
        inlineMediaPlayerEnabled: Boolean = false,
        inlineMediaPlayerMode: String = InlineMediaPlayerMode.Default.stableId,
        inlineMediaPlayerActionLabel: String = "Open in Vola Player",
        inlineMediaPlayerPlayLabel: String = "Play",
        inlineMediaPlayerPauseLabel: String = "Pause",
        inlineMediaPlayerSeekLabel: String = "Seek",
        inlineMediaPlayerEnterFullscreenLabel: String = "Enter fullscreen",
        inlineMediaPlayerExitFullscreenLabel: String = "Exit fullscreen",
        inlineMediaPlayerCloseLabel: String = "Close Vola Player",
        inlineMediaPlayerShowControlsLabel: String = "Show controls",
        inlineMediaPlayerHideControlsLabel: String = "Hide controls",
        safeAreaLayoutQuietPeriodMillis: Int =
            DeveloperSettings.DEFAULT_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
        safeAreaRequiredFailureCount: Int =
            DeveloperSettings.DEFAULT_SAFE_AREA_REQUIRED_FAILURE_COUNT,
        hiddenDistractions: List<String> = emptyList(),
    ) : this(
        blocking = PrivacyBlockingPolicy(
            pageHost = pageHost,
            blockAdsAndTrackers = blockAdsAndTrackers,
            hideCookieConsent = hideCookieConsent,
            cookieBannerRemovalDisabled = cookieBannerRemovalDisabled,
            pausedHosts = pausedHosts,
            candyRules = candyRules,
            doNotTrackEnabled = doNotTrackEnabled,
            globalPrivacyControlEnabled = globalPrivacyControlEnabled,
            privacySignalRevision = privacySignalRevision,
            blockThirdPartyCookies = blockThirdPartyCookies,
            allowThirdPartyCookiesForSite = allowThirdPartyCookiesForSite,
            trimCrossSiteReferrer = trimCrossSiteReferrer,
            strictBlocking = strictBlocking,
            engineTrackingProtection = engineTrackingProtection,
            fingerprintingProtection = fingerprintingProtection,
            globalBlockAdsAndTrackers = globalBlockAdsAndTrackers,
            compatibilityRequestHosts = compatibilityRequestHosts,
        ),
        chrome = PageChromePolicy(
            animationsEnabled = animationsEnabled,
            animationPolicyRevision = animationPolicyRevision,
            topInsetPx = topInsetPx,
            navigationGeneration = navigationGeneration,
            scrollMetricsEnabled = scrollMetricsEnabled,
            safeAreaLayoutQuietPeriodMillis = safeAreaLayoutQuietPeriodMillis,
            safeAreaRequiredFailureCount = safeAreaRequiredFailureCount,
            hiddenDistractions = hiddenDistractions,
        ),
        inlineMediaEnabled = inlineMediaPlayerEnabled,
        inlineMediaMode = inlineMediaPlayerMode,
        inlineMediaStrings = InlineMediaStrings(
            actionLabel = inlineMediaPlayerActionLabel,
            playLabel = inlineMediaPlayerPlayLabel,
            pauseLabel = inlineMediaPlayerPauseLabel,
            seekLabel = inlineMediaPlayerSeekLabel,
            enterFullscreenLabel = inlineMediaPlayerEnterFullscreenLabel,
            exitFullscreenLabel = inlineMediaPlayerExitFullscreenLabel,
            closeLabel = inlineMediaPlayerCloseLabel,
            showControlsLabel = inlineMediaPlayerShowControlsLabel,
            hideControlsLabel = inlineMediaPlayerHideControlsLabel,
        ),
    )

    val pageHost: String? get() = blocking.pageHost
    val blockAdsAndTrackers: Boolean get() = blocking.blockAdsAndTrackers
    val hideCookieConsent: Boolean get() = blocking.hideCookieConsent
    val cookieBannerRemovalDisabled: Boolean get() = blocking.cookieBannerRemovalDisabled
    val pausedHosts: Set<String> get() = blocking.pausedHosts
    val candyRules: List<CandyRule> get() = blocking.candyRules
    val doNotTrackEnabled: Boolean get() = blocking.doNotTrackEnabled
    val globalPrivacyControlEnabled: Boolean get() = blocking.globalPrivacyControlEnabled
    val privacySignalRevision: Long get() = blocking.privacySignalRevision
    val animationsEnabled: Boolean get() = chrome.animationsEnabled
    val animationPolicyRevision: Long get() = chrome.animationPolicyRevision
    val blockThirdPartyCookies: Boolean get() = blocking.blockThirdPartyCookies
    val allowThirdPartyCookiesForSite: Boolean get() = blocking.allowThirdPartyCookiesForSite
    val trimCrossSiteReferrer: Boolean get() = blocking.trimCrossSiteReferrer
    val strictBlocking: Boolean get() = blocking.strictBlocking
    val engineTrackingProtection: Boolean get() = blocking.engineTrackingProtection
    val fingerprintingProtection: Boolean get() = blocking.fingerprintingProtection
    val globalBlockAdsAndTrackers: Boolean get() = blocking.globalBlockAdsAndTrackers
    val compatibilityRequestHosts: Set<String> get() = blocking.compatibilityRequestHosts
    val topInsetPx: Int get() = chrome.topInsetPx
    val navigationGeneration: Int get() = chrome.navigationGeneration
    val scrollMetricsEnabled: Boolean get() = chrome.scrollMetricsEnabled
    val inlineMediaPlayerEnabled: Boolean get() = inlineMediaEnabled
    val inlineMediaPlayerMode: String get() = inlineMediaMode
    val inlineMediaPlayerActionLabel: String get() = inlineMediaStrings.actionLabel
    val inlineMediaPlayerPlayLabel: String get() = inlineMediaStrings.playLabel
    val inlineMediaPlayerPauseLabel: String get() = inlineMediaStrings.pauseLabel
    val inlineMediaPlayerSeekLabel: String get() = inlineMediaStrings.seekLabel
    val inlineMediaPlayerEnterFullscreenLabel: String get() = inlineMediaStrings.enterFullscreenLabel
    val inlineMediaPlayerExitFullscreenLabel: String get() = inlineMediaStrings.exitFullscreenLabel
    val inlineMediaPlayerCloseLabel: String get() = inlineMediaStrings.closeLabel
    val inlineMediaPlayerShowControlsLabel: String get() = inlineMediaStrings.showControlsLabel
    val inlineMediaPlayerHideControlsLabel: String get() = inlineMediaStrings.hideControlsLabel
    val safeAreaLayoutQuietPeriodMillis: Int get() = chrome.safeAreaLayoutQuietPeriodMillis
    val safeAreaRequiredFailureCount: Int get() = chrome.safeAreaRequiredFailureCount
    val hiddenDistractions: List<String> get() = chrome.hiddenDistractions

    fun with(
        blocking: PrivacyBlockingPolicy = this.blocking,
        chrome: PageChromePolicy = this.chrome,
        inlineMediaEnabled: Boolean = this.inlineMediaEnabled,
        inlineMediaMode: String = this.inlineMediaMode,
        inlineMediaStrings: InlineMediaStrings = this.inlineMediaStrings,
    ): GeckoPrivacyPolicy = GeckoPrivacyPolicy(
        blocking = blocking,
        chrome = chrome,
        inlineMediaEnabled = inlineMediaEnabled,
        inlineMediaMode = inlineMediaMode,
        inlineMediaStrings = inlineMediaStrings,
    )

    fun copy(
        pageHost: String? = this.pageHost,
        blockAdsAndTrackers: Boolean = this.blockAdsAndTrackers,
        hideCookieConsent: Boolean = this.hideCookieConsent,
        cookieBannerRemovalDisabled: Boolean = this.cookieBannerRemovalDisabled,
        pausedHosts: Set<String> = this.pausedHosts,
        candyRules: List<CandyRule> = this.candyRules,
        doNotTrackEnabled: Boolean = this.doNotTrackEnabled,
        globalPrivacyControlEnabled: Boolean = this.globalPrivacyControlEnabled,
        privacySignalRevision: Long = this.privacySignalRevision,
        animationsEnabled: Boolean = this.animationsEnabled,
        animationPolicyRevision: Long = this.animationPolicyRevision,
        blockThirdPartyCookies: Boolean = this.blockThirdPartyCookies,
        allowThirdPartyCookiesForSite: Boolean = this.allowThirdPartyCookiesForSite,
        trimCrossSiteReferrer: Boolean = this.trimCrossSiteReferrer,
        strictBlocking: Boolean = this.strictBlocking,
        engineTrackingProtection: Boolean = this.engineTrackingProtection,
        fingerprintingProtection: Boolean = this.fingerprintingProtection,
        globalBlockAdsAndTrackers: Boolean = this.globalBlockAdsAndTrackers,
        compatibilityRequestHosts: Set<String> = this.compatibilityRequestHosts,
        topInsetPx: Int = this.topInsetPx,
        navigationGeneration: Int = this.navigationGeneration,
        scrollMetricsEnabled: Boolean = this.scrollMetricsEnabled,
        inlineMediaPlayerEnabled: Boolean = this.inlineMediaPlayerEnabled,
        inlineMediaPlayerMode: String = this.inlineMediaPlayerMode,
        inlineMediaPlayerActionLabel: String = this.inlineMediaPlayerActionLabel,
        inlineMediaPlayerPlayLabel: String = this.inlineMediaPlayerPlayLabel,
        inlineMediaPlayerPauseLabel: String = this.inlineMediaPlayerPauseLabel,
        inlineMediaPlayerSeekLabel: String = this.inlineMediaPlayerSeekLabel,
        inlineMediaPlayerEnterFullscreenLabel: String = this.inlineMediaPlayerEnterFullscreenLabel,
        inlineMediaPlayerExitFullscreenLabel: String = this.inlineMediaPlayerExitFullscreenLabel,
        inlineMediaPlayerCloseLabel: String = this.inlineMediaPlayerCloseLabel,
        inlineMediaPlayerShowControlsLabel: String = this.inlineMediaPlayerShowControlsLabel,
        inlineMediaPlayerHideControlsLabel: String = this.inlineMediaPlayerHideControlsLabel,
        safeAreaLayoutQuietPeriodMillis: Int = this.safeAreaLayoutQuietPeriodMillis,
        safeAreaRequiredFailureCount: Int = this.safeAreaRequiredFailureCount,
        hiddenDistractions: List<String> = this.hiddenDistractions,
    ): GeckoPrivacyPolicy = GeckoPrivacyPolicy(
        blocking = blocking.copy(
            pageHost = pageHost,
            blockAdsAndTrackers = blockAdsAndTrackers,
            hideCookieConsent = hideCookieConsent,
            cookieBannerRemovalDisabled = cookieBannerRemovalDisabled,
            pausedHosts = pausedHosts,
            candyRules = candyRules,
            doNotTrackEnabled = doNotTrackEnabled,
            globalPrivacyControlEnabled = globalPrivacyControlEnabled,
            privacySignalRevision = privacySignalRevision,
            blockThirdPartyCookies = blockThirdPartyCookies,
            allowThirdPartyCookiesForSite = allowThirdPartyCookiesForSite,
            trimCrossSiteReferrer = trimCrossSiteReferrer,
            strictBlocking = strictBlocking,
            engineTrackingProtection = engineTrackingProtection,
            fingerprintingProtection = fingerprintingProtection,
            globalBlockAdsAndTrackers = globalBlockAdsAndTrackers,
            compatibilityRequestHosts = compatibilityRequestHosts,
        ),
        chrome = chrome.copy(
            animationsEnabled = animationsEnabled,
            animationPolicyRevision = animationPolicyRevision,
            topInsetPx = topInsetPx,
            navigationGeneration = navigationGeneration,
            scrollMetricsEnabled = scrollMetricsEnabled,
            safeAreaLayoutQuietPeriodMillis = safeAreaLayoutQuietPeriodMillis,
            safeAreaRequiredFailureCount = safeAreaRequiredFailureCount,
            hiddenDistractions = hiddenDistractions,
        ),
        inlineMediaEnabled = inlineMediaPlayerEnabled,
        inlineMediaMode = inlineMediaPlayerMode,
        inlineMediaStrings = inlineMediaStrings.copy(
            actionLabel = inlineMediaPlayerActionLabel,
            playLabel = inlineMediaPlayerPlayLabel,
            pauseLabel = inlineMediaPlayerPauseLabel,
            seekLabel = inlineMediaPlayerSeekLabel,
            enterFullscreenLabel = inlineMediaPlayerEnterFullscreenLabel,
            exitFullscreenLabel = inlineMediaPlayerExitFullscreenLabel,
            closeLabel = inlineMediaPlayerCloseLabel,
            showControlsLabel = inlineMediaPlayerShowControlsLabel,
            hideControlsLabel = inlineMediaPlayerHideControlsLabel,
        ),
    )

    fun isPausedFor(hostOrUrl: String?): Boolean {
        if (pausedHosts.isEmpty() || hostOrUrl.isNullOrBlank()) return false
        val host = dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer.webHost(hostOrUrl)
            ?: dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer.canonicalHost(hostOrUrl)
            ?: return false
        return pausedHosts.any { paused ->
            val normalized = dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer.canonicalHost(paused)
                ?: return@any false
            host == normalized || host.endsWith(".$normalized")
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GeckoPrivacyPolicy) return false
        return blocking == other.blocking &&
            chrome == other.chrome &&
            inlineMediaEnabled == other.inlineMediaEnabled &&
            inlineMediaMode == other.inlineMediaMode &&
            inlineMediaStrings == other.inlineMediaStrings
    }

    override fun hashCode(): Int {
        var result = blocking.hashCode()
        result = 31 * result + chrome.hashCode()
        result = 31 * result + inlineMediaEnabled.hashCode()
        result = 31 * result + inlineMediaMode.hashCode()
        result = 31 * result + inlineMediaStrings.hashCode()
        return result
    }

    override fun toString(): String =
        "GeckoPrivacyPolicy(blocking=$blocking, chrome=$chrome, inlineMediaEnabled=$inlineMediaEnabled, " +
            "inlineMediaMode=$inlineMediaMode, inlineMediaStrings=$inlineMediaStrings)"

    companion object {
        val Disabled = GeckoPrivacyPolicy()
    }
}

internal object GeckoPrivacyPolicyRules {
    fun extensionOwnedAdFilteringWithCandyCookieDefaults(
        pageHost: String?,
        pausedHosts: Set<String>,
        hideCookieConsent: Boolean,
        cookieBannerRemovalDisabled: Boolean,
        blockThirdPartyCookies: Boolean,
        allowThirdPartyCookiesForSite: Boolean,
        trimCrossSiteReferrer: Boolean = false,
        doNotTrackEnabled: Boolean = true,
        globalPrivacyControlEnabled: Boolean = true,
        privacySignalRevision: Long = 0L,
        animationsEnabled: Boolean = true,
        animationPolicyRevision: Long = 0L,
        topInsetPx: Int = 0,
        navigationGeneration: Int = 0,
        scrollMetricsEnabled: Boolean = false,
        inlineMediaPlayerEnabled: Boolean = false,
        inlineMediaPlayerMode: String = InlineMediaPlayerMode.Default.stableId,
        inlineMediaPlayerActionLabel: String = "Open in Vola Player",
        inlineMediaPlayerPlayLabel: String = "Play",
        inlineMediaPlayerPauseLabel: String = "Pause",
        inlineMediaPlayerSeekLabel: String = "Seek",
        inlineMediaPlayerEnterFullscreenLabel: String = "Enter fullscreen",
        inlineMediaPlayerExitFullscreenLabel: String = "Exit fullscreen",
        inlineMediaPlayerCloseLabel: String = "Close Vola Player",
        inlineMediaPlayerShowControlsLabel: String = "Show controls",
        inlineMediaPlayerHideControlsLabel: String = "Hide controls",
        safeAreaLayoutQuietPeriodMillis: Int =
            DeveloperSettings.DEFAULT_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
        safeAreaRequiredFailureCount: Int =
            DeveloperSettings.DEFAULT_SAFE_AREA_REQUIRED_FAILURE_COUNT,
        hiddenDistractions: List<String> = emptyList(),
        engineTrackingProtection: Boolean = true,
        fingerprintingProtection: Boolean = true,
        strictBlocking: Boolean = false,
        globalBlockAdsAndTrackers: Boolean = true,
    ): GeckoPrivacyPolicy {
        val developerSettings = DeveloperSettings(
            safeAreaLayoutQuietPeriodMillis = safeAreaLayoutQuietPeriodMillis,
            safeAreaRequiredFailureCount = safeAreaRequiredFailureCount,
        ).normalized()
        return GeckoPrivacyPolicy(
            blocking = PrivacyBlockingPolicy(
                pageHost = pageHost,
                blockAdsAndTrackers = false,
                hideCookieConsent = hideCookieConsent,
                cookieBannerRemovalDisabled = cookieBannerRemovalDisabled,
                pausedHosts = pausedHosts,
                candyRules = emptyList(),
                doNotTrackEnabled = doNotTrackEnabled,
                globalPrivacyControlEnabled = globalPrivacyControlEnabled,
                privacySignalRevision = privacySignalRevision.coerceAtLeast(0L),
                blockThirdPartyCookies = blockThirdPartyCookies,
                allowThirdPartyCookiesForSite = allowThirdPartyCookiesForSite,
                trimCrossSiteReferrer = trimCrossSiteReferrer,
                strictBlocking = strictBlocking,
                engineTrackingProtection = engineTrackingProtection,
                fingerprintingProtection = fingerprintingProtection,
                globalBlockAdsAndTrackers = globalBlockAdsAndTrackers,
                compatibilityRequestHosts = DEFAULT_COMPATIBILITY_REQUEST_HOSTS,
            ),
            chrome = PageChromePolicy(
                animationsEnabled = animationsEnabled,
                animationPolicyRevision = animationPolicyRevision.coerceAtLeast(0L),
                topInsetPx = topInsetPx.coerceAtLeast(0),
                navigationGeneration = navigationGeneration.coerceAtLeast(0),
                scrollMetricsEnabled = scrollMetricsEnabled,
                safeAreaLayoutQuietPeriodMillis = developerSettings.safeAreaLayoutQuietPeriodMillis,
                safeAreaRequiredFailureCount = developerSettings.safeAreaRequiredFailureCount,
                hiddenDistractions = hiddenDistractions.filter(HiddenDistractionsRules::isValidSelector)
                    .takeLast(HiddenDistractionsRules.MAX_SELECTORS_PER_SITE),
            ),
            inlineMediaEnabled = inlineMediaPlayerEnabled,
            inlineMediaMode = InlineMediaPlayerMode.fromStableId(
                inlineMediaPlayerMode,
            ).stableId,
            inlineMediaStrings = InlineMediaStrings(
                actionLabel = inlineMediaPlayerActionLabel.take(80),
                playLabel = inlineMediaPlayerPlayLabel.take(80),
                pauseLabel = inlineMediaPlayerPauseLabel.take(80),
                seekLabel = inlineMediaPlayerSeekLabel.take(80),
                enterFullscreenLabel = inlineMediaPlayerEnterFullscreenLabel.take(80),
                exitFullscreenLabel = inlineMediaPlayerExitFullscreenLabel.take(80),
                closeLabel = inlineMediaPlayerCloseLabel.take(80),
                showControlsLabel = inlineMediaPlayerShowControlsLabel.take(80),
                hideControlsLabel = inlineMediaPlayerHideControlsLabel.take(80),
            ),
        )
    }
}

internal data class GeckoPrivacyEvent(
    val requestUrl: String,
    val pageUrl: String?,
    val ruleId: String?,
    val wasBlocked: Boolean,
    val isBuiltIn: Boolean,
    val isCompatibilityObservation: Boolean,
    val safeAreaFallbackNavigationGeneration: Int? = null,
    val safeAreaFallbackThemeColor: String? = null,
    val safeAreaFallbackIsTopHeader: Boolean = false,
    val statusBarBackdropNavigationGeneration: Int? = null,
    val statusBarBackdropThemeColor: String? = null,
    val siteThemeColorNavigationGeneration: Int? = null,
    val siteThemeColor: String? = null,
    val readerAvailableNavigationGeneration: Int? = null,
    val readerAvailable: Boolean = false,
    val isCloudflareChallengeResponse: Boolean = false,
    val source: String? = null,
)

internal fun interface GeckoPrivacyEventSink {
    fun onEvent(event: GeckoPrivacyEvent)
}

internal fun GeckoPrivacyPolicy.toMessage(token: String, revision: Long): JSONObject = JSONObject()
    .put("type", "policy")
    .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
    .put("token", token)
    .put("revision", revision)
    .put("pageHost", pageHost)
    .put("blockAds", blockAdsAndTrackers)
    .put("globalBlockAds", globalBlockAdsAndTrackers)
    .put("hideConsent", hideCookieConsent)
    .put("cookieBannerRemovalDisabled", cookieBannerRemovalDisabled)
    .put("doNotTrackEnabled", doNotTrackEnabled)
    .put("globalPrivacyControlEnabled", globalPrivacyControlEnabled)
    .put("trimCrossSiteReferrer", trimCrossSiteReferrer)
    .put("strictBlocking", strictBlocking)
    .put("privacySignalRevision", privacySignalRevision)
    .put("animationsEnabled", animationsEnabled)
    .put("animationPolicyRevision", animationPolicyRevision)
    .put("topInsetPx", topInsetPx)
    .put("navigationGeneration", navigationGeneration)
    .put("scrollMetricsEnabled", scrollMetricsEnabled)
    .put("inlineMediaPlayerEnabled", inlineMediaPlayerEnabled)
    .put("inlineMediaPlayerMode", inlineMediaPlayerMode)
    .put("inlineMediaPlayerActionLabel", inlineMediaPlayerActionLabel)
    .put("inlineMediaPlayerPlayLabel", inlineMediaPlayerPlayLabel)
    .put("inlineMediaPlayerPauseLabel", inlineMediaPlayerPauseLabel)
    .put("inlineMediaPlayerSeekLabel", inlineMediaPlayerSeekLabel)
    .put("inlineMediaPlayerEnterFullscreenLabel", inlineMediaPlayerEnterFullscreenLabel)
    .put("inlineMediaPlayerExitFullscreenLabel", inlineMediaPlayerExitFullscreenLabel)
    .put("inlineMediaPlayerCloseLabel", inlineMediaPlayerCloseLabel)
    .put("inlineMediaPlayerShowControlsLabel", inlineMediaPlayerShowControlsLabel)
    .put("inlineMediaPlayerHideControlsLabel", inlineMediaPlayerHideControlsLabel)
    .put("safeAreaLayoutQuietPeriodMillis", safeAreaLayoutQuietPeriodMillis)
    .put("safeAreaRequiredFailureCount", safeAreaRequiredFailureCount)
    .put(
        "compatibilityRequestHosts",
        JSONArray(compatibilityRequestHosts.sorted()),
    )
    .put("pausedHosts", JSONArray(pausedHosts.sorted()))
    .put("hiddenElements", JSONArray(hiddenDistractions))
    .put(
        "rules",
        JSONArray().also { values ->
            candyRules.asSequence()
                .filter { rule ->
                    rule.active && rule.kind != CandyRuleKind.CosmeticCss &&
                        rule.requestHost != null
                }
                .sortedBy(CandyRule::id)
                .forEach { rule ->
                    values.put(
                        JSONObject()
                            .put("id", rule.id)
                            .put("a", if (rule.action == CandyRuleAction.Allow) "A" else "B")
                            .put("k", if (rule.kind == CandyRuleKind.HostPair) "P" else "H")
                            .put("r", rule.requestHost)
                            .put("f", rule.firstPartyHost),
                    )
                }
        },
    )
    .put(
        "cosmetics",
        JSONArray().also { values ->
            candyRules.asSequence()
                .filter { rule ->
                    rule.active && rule.kind == CandyRuleKind.CosmeticCss &&
                        rule.action == CandyRuleAction.Cosmetic &&
                        rule.firstPartyHost != null && rule.cosmeticSelector != null
                }
                .sortedBy(CandyRule::id)
                .take(64)
                .forEach { rule ->
                    values.put(
                        JSONObject()
                            .put("id", rule.id)
                            .put("h", rule.firstPartyHost)
                            .put("s", rule.cosmeticSelector),
                    )
                }
        },
    )

internal fun pictureInPicturePlaybackMessage(
    token: String,
    revision: Long,
    expected: Boolean,
): JSONObject = JSONObject()
    .put("type", "picture-in-picture-playback")
    .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
    .put("token", token)
    .put("revision", revision)
    .put("expected", expected)

internal fun pictureInPicturePreparationMessage(
    token: String,
    revision: Long,
    navigationGeneration: Int,
    requestId: Long,
    identity: GeckoInlineVideoIdentity,
): JSONObject = pictureInPicturePlaybackMessage(
    token = token,
    revision = revision,
    expected = true,
)
    .put("navigationGeneration", navigationGeneration)
    .put("requestId", requestId)
    .put("documentNonce", identity.documentNonce)
    .put("elementNonce", identity.elementNonce)

internal fun pictureInPictureRestorationMessage(
    token: String,
    revision: Long,
    navigationGeneration: Int,
    requestId: Long,
): JSONObject = pictureInPicturePlaybackMessage(
    token = token,
    revision = revision,
    expected = false,
)
    .put("navigationGeneration", navigationGeneration)
    .put("requestId", requestId)

internal fun inlineVideoPresentationMessage(
    token: String,
    revision: Long,
    navigationGeneration: Int,
    requestId: Long,
    identity: GeckoInlineVideoIdentity?,
    expected: Boolean,
): JSONObject = JSONObject()
    .put("type", "inline-video-presentation")
    .put("protocolVersion", CandyPrivacyHostContract.PROTOCOL_VERSION)
    .put("token", token)
    .put("revision", revision)
    .put("navigationGeneration", navigationGeneration)
    .put("requestId", requestId)
    .put("expected", expected)
    .put("documentNonce", identity?.documentNonce.orEmpty())
    .put("elementNonce", identity?.elementNonce.orEmpty())

internal data class GeckoInlineVideoState(
    val isActive: Boolean,
    val isPlaying: Boolean,
    val isPresented: Boolean,
    val width: Int,
    val height: Int,
    val documentNonce: String?,
    val elementNonce: String?,
)

internal data class GeckoPictureInPicturePreparation(
    val identity: GeckoInlineVideoIdentity,
    val videoRect: BrowserViewportRect,
)

internal fun geckoPictureInPicturePreparationFromMessage(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
    expectedRequestId: Long,
    expectedIdentity: GeckoInlineVideoIdentity,
): GeckoPictureInPicturePreparation? {
    if (
        message.optLong("revision", -1) != currentRevision ||
        message.optInt("navigationGeneration", -1) != currentNavigationGeneration ||
        message.optLong("requestId", -1) != expectedRequestId ||
        message.optBoolean("prepared", false) != true ||
        message.optString("documentNonce") != expectedIdentity.documentNonce ||
        message.optString("elementNonce") != expectedIdentity.elementNonce
    ) {
        return null
    }
    val viewportWidth = message.optDouble("viewportWidth", Double.NaN)
    val viewportHeight = message.optDouble("viewportHeight", Double.NaN)
    val videoLeft = message.optDouble("videoLeft", Double.NaN)
    val videoTop = message.optDouble("videoTop", Double.NaN)
    val videoRight = message.optDouble("videoRight", Double.NaN)
    val videoBottom = message.optDouble("videoBottom", Double.NaN)
    if (
        !listOf(
            viewportWidth,
            viewportHeight,
            videoLeft,
            videoTop,
            videoRight,
            videoBottom,
        ).all(Double::isFinite) ||
        viewportWidth <= 0.0 ||
        viewportHeight <= 0.0 ||
        videoRight <= videoLeft ||
        videoBottom <= videoTop ||
        videoLeft < 0.0 ||
        videoTop < 0.0 ||
        videoRight > viewportWidth ||
        videoBottom > viewportHeight
    ) {
        return null
    }
    return GeckoPictureInPicturePreparation(
        identity = expectedIdentity,
        videoRect = BrowserViewportRect(
            leftFraction = (videoLeft / viewportWidth).toFloat(),
            topFraction = (videoTop / viewportHeight).toFloat(),
            rightFraction = (videoRight / viewportWidth).toFloat(),
            bottomFraction = (videoBottom / viewportHeight).toFloat(),
        ),
    )
}

internal fun geckoPictureInPictureRestorationResultFromMessage(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
    expectedRequestId: Long,
): Boolean? {
    if (
        message.optLong("revision", -1) != currentRevision ||
        message.optInt("navigationGeneration", -1) != currentNavigationGeneration ||
        message.optLong("requestId", -1) != expectedRequestId ||
        !message.has("prepared")
    ) {
        return null
    }
    return message.optBoolean("prepared", false)
}

internal fun isGeckoPictureInPictureRestorationResult(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
    expectedRequestId: Long,
): Boolean = geckoPictureInPictureRestorationResultFromMessage(
    message = message,
    currentRevision = currentRevision,
    currentNavigationGeneration = currentNavigationGeneration,
    expectedRequestId = expectedRequestId,
) == true

internal enum class GeckoPictureInPicturePlaybackResultRoute {
    Preparation,
    Restoration,
    Stale,
}

internal fun geckoPictureInPicturePlaybackResultRoute(
    message: JSONObject,
    preparationRequestId: Long?,
    restorationRequestId: Long?,
): GeckoPictureInPicturePlaybackResultRoute = when (message.optLong("requestId", -1)) {
    preparationRequestId -> GeckoPictureInPicturePlaybackResultRoute.Preparation
    restorationRequestId -> GeckoPictureInPicturePlaybackResultRoute.Restoration
    else -> GeckoPictureInPicturePlaybackResultRoute.Stale
}

internal fun shouldClearInlineVideoPresentationDesire(
    wasPresented: Boolean,
    isPresented: Boolean,
    presentationDesired: Boolean,
): Boolean = presentationDesired && wasPresented && !isPresented

internal fun geckoInlineVideoStateFromMessage(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
): GeckoInlineVideoState? {
    if (
        message.optLong("revision", -1) != currentRevision ||
        message.optInt("navigationGeneration", -1) != currentNavigationGeneration
    ) {
        return null
    }
    val width = message.optInt("videoWidth", -1)
    val height = message.optInt("videoHeight", -1)
    if (width !in 0..MAX_INLINE_VIDEO_DIMENSION || height !in 0..MAX_INLINE_VIDEO_DIMENSION) {
        return null
    }
    val active = message.optBoolean("active", false)
    val documentNonce = message.optString("documentNonce")
    val elementNonce = message.optString("elementNonce")
    if (active && (!INLINE_VIDEO_NONCE.matches(documentNonce) ||
            !INLINE_VIDEO_NONCE.matches(elementNonce))
    ) {
        return null
    }
    return GeckoInlineVideoState(
        isActive = active,
        isPlaying = active && message.optBoolean("playing", false),
        isPresented = active && message.optBoolean("presented", false),
        width = width.takeIf { active } ?: 0,
        height = height.takeIf { active } ?: 0,
        documentNonce = documentNonce.takeIf { active },
        elementNonce = elementNonce.takeIf { active },
    )
}

internal fun geckoInlineVideoOpenRequestFromMessage(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
): GeckoInlineVideoOpenRequest? {
    if (
        message.optLong("revision", -1) != currentRevision ||
        message.optInt("navigationGeneration", -1) != currentNavigationGeneration
    ) {
        return null
    }
    val documentNonce = message.optString("documentNonce")
    val elementNonce = message.optString("elementNonce")
    if (!INLINE_VIDEO_NONCE.matches(documentNonce) || !INLINE_VIDEO_NONCE.matches(elementNonce)) {
        return null
    }
    return GeckoInlineVideoOpenRequest(
        identity = GeckoInlineVideoIdentity(
            documentNonce = documentNonce,
            elementNonce = elementNonce,
        ),
        navigationGeneration = currentNavigationGeneration,
        expected = message.optBoolean("expected", true),
    )
}

internal fun geckoInlineVideoGestureHapticFromMessage(
    message: JSONObject,
    currentRevision: Long,
    currentNavigationGeneration: Int,
): GeckoInlineVideoGestureHaptic? {
    if (
        message.optLong("revision", -1) != currentRevision ||
        message.optInt("navigationGeneration", -1) != currentNavigationGeneration
    ) {
        return null
    }
    val documentNonce = message.optString("documentNonce")
    val elementNonce = message.optString("elementNonce")
    if (!INLINE_VIDEO_NONCE.matches(documentNonce) || !INLINE_VIDEO_NONCE.matches(elementNonce)) {
        return null
    }
    val phase = GeckoInlineVideoGestureHapticPhase.entries.firstOrNull { candidate ->
        candidate.stableId == message.optString("phase")
    } ?: return null
    return GeckoInlineVideoGestureHaptic(
        identity = GeckoInlineVideoIdentity(
            documentNonce = documentNonce,
            elementNonce = elementNonce,
        ),
        navigationGeneration = currentNavigationGeneration,
        phase = phase,
    )
}

internal fun geckoScrollMetricsFromMessage(
    message: JSONObject,
    currentRevision: Long,
): BrowserEngineScrollMetrics? {
    if (message.optLong("revision", -1) != currentRevision) return null
    val offsetPx = message.optLong("offsetPx", -1)
    val extentPx = message.optLong("extentPx", -1)
    val rangePx = message.optLong("rangePx", -1)
    if (
        offsetPx !in 0..Int.MAX_VALUE.toLong() ||
        extentPx !in 1..Int.MAX_VALUE.toLong() ||
        rangePx !in extentPx..Int.MAX_VALUE.toLong()
    ) {
        return null
    }
    return BrowserEngineScrollMetrics(
        offsetPx = offsetPx.coerceAtMost(rangePx - extentPx).toInt(),
        extentPx = extentPx.toInt(),
        rangePx = rangePx.toInt(),
    )
}

private const val MAX_INLINE_VIDEO_DIMENSION = 16_384
private val INLINE_VIDEO_NONCE = Regex("[a-f0-9]{32}")
