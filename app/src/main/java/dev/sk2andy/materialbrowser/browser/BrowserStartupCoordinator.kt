package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.browser.credentials.PasskeySupport
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.engine.BrowserWebContentColorScheme
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.data.BrowserAppearanceMode
import dev.sk2andy.materialbrowser.data.HistoryEntry
import dev.sk2andy.materialbrowser.data.SnoozedTab
import java.util.concurrent.Executor

internal enum class SnoozeCallbackAction {
    HandleRestore,
    RetryLater,
    DelegateToBackground,
}

internal object SnoozeCallbackRules {
    fun decide(
        destroyed: Boolean,
        browsingDataClearPending: Boolean,
        shouldRunResumeSnoozeMaintenance: Boolean,
    ): SnoozeCallbackAction = when {
        destroyed -> SnoozeCallbackAction.DelegateToBackground
        browsingDataClearPending -> SnoozeCallbackAction.RetryLater
        !shouldRunResumeSnoozeMaintenance -> SnoozeCallbackAction.DelegateToBackground
        else -> SnoozeCallbackAction.HandleRestore
    }

    fun dispatch(
        destroyed: Boolean,
        browsingDataClearPending: Boolean,
        shouldRunResumeSnoozeMaintenance: Boolean,
        onRetryLater: () -> Unit,
        onHandleRestore: () -> Unit,
        onHandled: (Boolean) -> Unit,
    ) {
        when (decide(destroyed, browsingDataClearPending, shouldRunResumeSnoozeMaintenance)) {
            SnoozeCallbackAction.RetryLater -> { onRetryLater(); onHandled(true) }
            SnoozeCallbackAction.HandleRestore -> { onHandleRestore(); onHandled(true) }
            SnoozeCallbackAction.DelegateToBackground -> onHandled(false)
        }
    }
}

internal interface StartupSectionTracer {
    fun <T> section(name: String, block: () -> T): T
}

internal object TimelineStartupSectionTracer : StartupSectionTracer {
    override fun <T> section(name: String, block: () -> T): T =
        StartupTimeline.section(name, block)
}

internal fun AndroidBrowserEngineFactory.asPolicyTarget(): EnginePolicyTarget = object : EnginePolicyTarget {
    override fun setBlockThirdPartyCookies(blocked: Boolean) =
        this@asPolicyTarget.setBlockThirdPartyCookies(blocked)

    override fun setPasskeysEnabled(enabled: Boolean) =
        this@asPolicyTarget.setPasskeysEnabled(enabled)

    override fun setWebRtcProtectionMode(mode: WebRtcProtectionMode) =
        this@asPolicyTarget.setWebRtcProtectionMode(mode)

    override fun setDnsOverHttpsSettings(settings: DnsOverHttpsSettings) =
        this@asPolicyTarget.setDnsOverHttpsSettings(settings)

    override fun setHttpsOnlyMode(mode: HttpsOnlyMode) =
        this@asPolicyTarget.setHttpsOnlyMode(mode)

    override fun setGlobalPrivacyControl(enabled: Boolean) =
        this@asPolicyTarget.setGlobalPrivacyControl(enabled)

    override fun setFingerprintingProtectionExceptions(hosts: Set<String>) =
        this@asPolicyTarget.setFingerprintingProtectionExceptions(hosts)

    override fun setWebContentColorScheme(colorScheme: BrowserWebContentColorScheme) =
        this@asPolicyTarget.setWebContentColorScheme(colorScheme)

    override fun setForceDarkWebsites(enabled: Boolean) =
        this@asPolicyTarget.setForceDarkWebsites(enabled)

    override fun setWebContentFontSizeFactor(factor: Float) =
        this@asPolicyTarget.setWebContentFontSizeFactor(factor)

    override fun reconcileToppings(scripts: List<UserScript>) =
        this@asPolicyTarget.reconcileToppings(scripts)
}

internal fun BrowserAppearanceMode.toEngineColorScheme(): BrowserWebContentColorScheme = when (this) {
    BrowserAppearanceMode.System -> BrowserWebContentColorScheme.System
    BrowserAppearanceMode.Light -> BrowserWebContentColorScheme.Light
    BrowserAppearanceMode.Dark -> BrowserWebContentColorScheme.Dark
}

internal interface EnginePolicyTarget {
    fun setBlockThirdPartyCookies(blocked: Boolean)
    fun setPasskeysEnabled(enabled: Boolean) = Unit
    fun setWebRtcProtectionMode(mode: WebRtcProtectionMode)
    fun setDnsOverHttpsSettings(settings: DnsOverHttpsSettings)
    fun setHttpsOnlyMode(mode: HttpsOnlyMode)
    fun setGlobalPrivacyControl(enabled: Boolean)
    fun setFingerprintingProtectionExceptions(hosts: Set<String>)
    fun setWebContentColorScheme(colorScheme: BrowserWebContentColorScheme)
    fun setForceDarkWebsites(enabled: Boolean)
    fun setWebContentFontSizeFactor(factor: Float)
    fun reconcileToppings(scripts: List<UserScript>)
}

/**
 * Coordinates deferred cold-start disk I/O, active-engine-only session pruning, post-first-frame
 * persistence/runtime warm-up, and buffered engine policy replay with mutation/destroy guards.
 */
internal class BrowserStartupCoordinator(
    private val backgroundExecutor: Executor = defaultBackgroundExecutor(),
    private val postToMainThread: (() -> Unit) -> Unit,
    private val isDestroyed: () -> Boolean,
    private val tracer: StartupSectionTracer = TimelineStartupSectionTracer,
) {
    private var filterRulesGeneration = 0L
    private var filterRulesLoaded = false
    private var filterRulesMutated = false

    private var snoozedTabsGeneration = 0L
    private var snoozedTabsSettled = false

    private var historyGeneration = 0L
    @Volatile
    private var historyApplied = false

    private var needsDeferredPersist = true
    private var firstFrameRendered = false

    private var engineTarget: EnginePolicyTarget? = null
    private var blockThirdPartyCookies = true
    private var passkeysEnabled = PasskeySupport.DEFAULT_ENABLED
    private var webRtcProtectionMode = WebRtcProtectionMode.Default
    private var dnsOverHttpsSettings = DnsOverHttpsSettings()
    private var httpsOnlyMode = HttpsOnlyMode.Default
    private var globalPrivacyControlEnabled = true
    private var fingerprintingExceptions: Set<String> = emptySet()
    private var webContentColorScheme = BrowserWebContentColorScheme.System
    private var forceDarkWebsites = false
    private var webContentFontSizeFactor = 1f
    private var userScripts: List<UserScript> = emptyList()

    val isHistoryApplied: Boolean
        get() = historyApplied

    val isSnoozedTabsSettled: Boolean
        get() = snoozedTabsSettled

    val isEngineAttached: Boolean
        get() = engineTarget != null

    fun markFilterRulesMutated() {
        filterRulesGeneration += 1L
        filterRulesMutated = true
    }

    fun canPersistFilterRulesOnDestroy(): Boolean = filterRulesLoaded || filterRulesMutated

    fun markSnoozedTabsMutated() {
        snoozedTabsGeneration += 1L
    }

    fun shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending: Boolean): Boolean =
        snoozedTabsSettled && !deferredStaleTabPrunePending

    fun markHistoryMutated() {
        historyGeneration += 1L
        historyApplied = true
    }

    fun markPersisted() {
        needsDeferredPersist = false
    }

    fun ensureHistoryApplied(
        loadHistory: () -> List<HistoryEntry>,
        applyHistory: (List<HistoryEntry>) -> Unit,
    ) {
        if (isDestroyed() || historyApplied) return
        historyGeneration += 1L
        historyApplied = true
        val snapshot = tracer.section("LoadHistory") { loadHistory() }
        applyHistory(snapshot)
    }

    fun startBackgroundLoads(
        usesGeckoEngine: Boolean,
        loadFilterRules: () -> List<CandyRule>,
        applyFilterRules: (List<CandyRule>) -> Unit,
        loadSnoozedTabs: () -> List<SnoozedTab>,
        applySnoozedTabs: (List<SnoozedTab>) -> Unit,
        pruneGeckoSessionStates: () -> Unit,
        pruneWebViewSessionStates: () -> Unit,
        onSnoozedSettled: () -> Unit,
        loadHistory: () -> List<HistoryEntry>,
        applyHistory: (List<HistoryEntry>) -> Unit,
    ) {
        val expectedFilterGeneration = filterRulesGeneration
        val expectedSnoozeGeneration = snoozedTabsGeneration
        val expectedHistoryGeneration = historyGeneration

        backgroundExecutor.execute {
            if (isDestroyed()) return@execute
            val rules = tracer.section("LoadFilterRules") { loadFilterRules() }
            postToMainThread {
                if (isDestroyed()) return@postToMainThread
                filterRulesLoaded = true
                if (filterRulesGeneration == expectedFilterGeneration) {
                    applyFilterRules(rules)
                }
            }
        }

        backgroundExecutor.execute {
            if (isDestroyed()) return@execute
            val snoozed = tracer.section("LoadSnoozedTabs") { loadSnoozedTabs() }
            postToMainThread {
                if (isDestroyed()) return@postToMainThread
                if (snoozedTabsGeneration == expectedSnoozeGeneration) {
                    applySnoozedTabs(snoozed)
                }
                snoozedTabsSettled = true
                if (usesGeckoEngine) {
                    pruneGeckoSessionStates()
                } else {
                    pruneWebViewSessionStates()
                }
                onSnoozedSettled()
            }
        }

        backgroundExecutor.execute {
            if (isDestroyed()) return@execute
            val snapshot = tracer.section("LoadHistory") { loadHistory() }
            postToMainThread {
                if (isDestroyed()) return@postToMainThread
                if (historyGeneration == expectedHistoryGeneration && !historyApplied) {
                    historyApplied = true
                    applyHistory(snapshot)
                }
            }
        }
    }

    fun seedInitialEnginePolicies(
        blockThirdPartyCookies: Boolean,
        passkeysEnabled: Boolean = PasskeySupport.DEFAULT_ENABLED,
        webRtcProtectionMode: WebRtcProtectionMode,
        dnsOverHttpsSettings: DnsOverHttpsSettings,
        httpsOnlyMode: HttpsOnlyMode,
        globalPrivacyControlEnabled: Boolean,
        fingerprintingExceptions: Set<String>,
        webContentColorScheme: BrowserWebContentColorScheme,
        forceDarkWebsites: Boolean,
        webContentFontSizeFactor: Float,
    ) {
        this.blockThirdPartyCookies = blockThirdPartyCookies
        this.passkeysEnabled = passkeysEnabled
        this.webRtcProtectionMode = webRtcProtectionMode
        this.dnsOverHttpsSettings = dnsOverHttpsSettings
        this.httpsOnlyMode = httpsOnlyMode
        this.globalPrivacyControlEnabled = globalPrivacyControlEnabled
        this.fingerprintingExceptions = fingerprintingExceptions
        this.webContentColorScheme = webContentColorScheme
        this.forceDarkWebsites = forceDarkWebsites
        this.webContentFontSizeFactor = webContentFontSizeFactor
    }

    fun updateBlockThirdPartyCookies(blocked: Boolean) {
        blockThirdPartyCookies = blocked
        engineTarget?.setBlockThirdPartyCookies(blocked)
    }

    fun updatePasskeysEnabled(enabled: Boolean) {
        passkeysEnabled = enabled
        engineTarget?.setPasskeysEnabled(enabled)
    }

    fun updateWebRtcProtectionMode(mode: WebRtcProtectionMode) {
        webRtcProtectionMode = mode
        engineTarget?.setWebRtcProtectionMode(mode)
    }

    fun updateDnsOverHttpsSettings(settings: DnsOverHttpsSettings) {
        dnsOverHttpsSettings = settings
        engineTarget?.setDnsOverHttpsSettings(settings)
    }

    fun updateHttpsOnlyMode(mode: HttpsOnlyMode) {
        httpsOnlyMode = mode
        engineTarget?.setHttpsOnlyMode(mode)
    }

    fun updateGlobalPrivacyControl(enabled: Boolean) {
        globalPrivacyControlEnabled = enabled
        engineTarget?.setGlobalPrivacyControl(enabled)
    }

    fun updateFingerprintingProtectionExceptions(hosts: Set<String>) {
        fingerprintingExceptions = hosts
        engineTarget?.setFingerprintingProtectionExceptions(hosts)
    }

    fun updateWebContentAppearance(
        colorScheme: BrowserWebContentColorScheme,
        forceDarkWebsites: Boolean,
    ) {
        this.webContentColorScheme = colorScheme
        this.forceDarkWebsites = forceDarkWebsites
        engineTarget?.setWebContentColorScheme(colorScheme)
        engineTarget?.setForceDarkWebsites(forceDarkWebsites)
    }

    fun updateWebContentFontSizeFactor(factor: Float) {
        webContentFontSizeFactor = factor
        engineTarget?.setWebContentFontSizeFactor(factor)
    }

    fun updateUserScripts(scripts: List<UserScript>) {
        userScripts = scripts.toList()
        engineTarget?.reconcileToppings(userScripts)
    }

    fun attachEngine(target: EnginePolicyTarget) {
        if (isDestroyed()) return
        engineTarget = target
        target.setBlockThirdPartyCookies(blockThirdPartyCookies)
        target.setPasskeysEnabled(passkeysEnabled)
        target.setWebRtcProtectionMode(webRtcProtectionMode)
        target.setDnsOverHttpsSettings(dnsOverHttpsSettings)
        target.setHttpsOnlyMode(httpsOnlyMode)
        target.setGlobalPrivacyControl(globalPrivacyControlEnabled)
        target.setFingerprintingProtectionExceptions(fingerprintingExceptions)
        target.setWebContentColorScheme(webContentColorScheme)
        target.setForceDarkWebsites(forceDarkWebsites)
        target.setWebContentFontSizeFactor(webContentFontSizeFactor)
        target.reconcileToppings(userScripts)
    }

    fun onFirstFrameRendered(
        flushPersist: () -> Unit,
        ensureEngineInitialized: () -> Unit,
    ) {
        if (isDestroyed() || firstFrameRendered) return
        firstFrameRendered = true
        if (needsDeferredPersist) {
            needsDeferredPersist = false
            flushPersist()
        }
        ensureEngineInitialized()
    }

    companion object {
        fun defaultBackgroundExecutor(): Executor =
            BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
    }
}
