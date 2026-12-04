/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.blocking.BlockerSettings
import dev.sk2andy.materialbrowser.blocking.BundledSitePrivacyDefaults
import dev.sk2andy.materialbrowser.blocking.CandyDecisionAction
import dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer
import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.blocking.CandyRuleAction
import dev.sk2andy.materialbrowser.blocking.CandyRuleDecision
import dev.sk2andy.materialbrowser.blocking.CandyRuleKind
import dev.sk2andy.materialbrowser.blocking.CandyRuleOrigin
import dev.sk2andy.materialbrowser.blocking.FilterRuleBook
import dev.sk2andy.materialbrowser.blocking.PrivacyPolicyRules
import dev.sk2andy.materialbrowser.blocking.PrivacyRequestSanitizer
import dev.sk2andy.materialbrowser.blocking.PrivacyRuleDecisionAction
import dev.sk2andy.materialbrowser.blocking.PrivacyRuleDecisionSummary
import dev.sk2andy.materialbrowser.blocking.PrivacyXRayRepository
import dev.sk2andy.materialbrowser.blocking.PrivacyXRaySnapshot
import dev.sk2andy.materialbrowser.blocking.SiteExceptionRules
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrideRules
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrides
import dev.sk2andy.materialbrowser.blocking.SiteProtectionState
import dev.sk2andy.materialbrowser.browser.BlockerSettingsRules
import dev.sk2andy.materialbrowser.browser.BrowserPullToRefreshRules
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.CaptchaCompatibilityOffer
import dev.sk2andy.materialbrowser.browser.CaptchaCompatibilityOffers
import dev.sk2andy.materialbrowser.browser.CaptchaCompatibilityPromptChoice
import dev.sk2andy.materialbrowser.browser.FederatedLoginOffer
import dev.sk2andy.materialbrowser.browser.FederatedLoginOffers
import dev.sk2andy.materialbrowser.browser.FederatedLoginPromptChoice
import dev.sk2andy.materialbrowser.browser.HiddenDistractionsController
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.browser.PopupFilterDecision
import dev.sk2andy.materialbrowser.browser.PopupPromptContext
import dev.sk2andy.materialbrowser.browser.PopupPromptOffer
import dev.sk2andy.materialbrowser.browser.PopupPromptOffers
import dev.sk2andy.materialbrowser.browser.PrivacySignalSettings
import dev.sk2andy.materialbrowser.browser.ProtectionReportController
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicyRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoProfileStorageRules
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionCounts
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionPolicy
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionRules
import dev.sk2andy.materialbrowser.browser.protection.TemporarySitePrivacyOverrides
import dev.sk2andy.materialbrowser.data.AppearanceSettings
import dev.sk2andy.materialbrowser.data.DeveloperSettings
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal data class InlineMediaPlayerLabels(
    val actionLabel: String = "",
    val playLabel: String = "",
    val pauseLabel: String = "",
    val seekLabel: String = "",
    val enterFullscreenLabel: String = "",
    val exitFullscreenLabel: String = "",
    val closeLabel: String = "",
    val showControlsLabel: String = "",
    val hideControlsLabel: String = "",
)

internal data class ProtectionRequestContext(
    val profileId: String,
    val isIncognito: Boolean,
    val storageKey: String,
    val pageHost: String?,
    val cookieBannerRemovalDisabled: Boolean,
    val navigationGeneration: Int,
    val pendingFilterHits: ConcurrentHashMap<String, AtomicInteger> = ConcurrentHashMap(),
)

/**
 * Coordinates per-site privacy overrides, exception lists, blocker counts/X-Ray snapshots,
 * engine privacy policy construction, and compatibility offers (popup, federated login, CAPTCHA).
 */
internal class PrivacyProtectionCoordinator(
    private val bundledSitePrivacyDefaults: BundledSitePrivacyDefaults,
    private val decidePopup: (targetUrl: String, openerUrl: String) -> PopupFilterDecision,
    private val preloadPopupFilter: () -> Unit,
    initialPermanentSiteExceptions: Map<String, Set<String>>,
    initialPermanentSitePrivacyOverrides: Map<String, Map<String, SitePrivacyOverrides>>,
    private val host: Host,
) {
    interface Host {
        val isDestroyed: Boolean
        val usesGeckoEngine: Boolean
        val selectedTabId: String
        val selectedTab: BrowserTab
        val tabs: List<BrowserTab>
        val filterRules: MutableList<CandyRule>
        val privacySnapshots: MutableMap<String, PrivacyXRaySnapshot>
        val workerSettings: BlockerSettings
        val privacySignalSettings: PrivacySignalSettings
        val appearanceSettings: AppearanceSettings
        val developerSettings: DeveloperSettings
        val isScrollBarEnabled: Boolean
        val isInlineMediaPlayerSupported: Boolean
        val inlineMediaPlayerMode: InlineMediaPlayerMode
        val filterBook: FilterRuleBook
        val protectionReport: ProtectionReportController
        val hiddenDistractions: HiddenDistractionsController

        fun tab(tabId: String): BrowserTab?
        fun pageUrl(tabId: String): String?
        fun navigationGeneration(tabId: String): Int?
        fun isProfileProtected(profileId: String): Boolean
        fun isSessionEphemeralTab(tabId: String): Boolean
        fun isAlwaysBlockPopupsEnabled(tab: BrowserTab, pageUrl: String?): Boolean
        fun engineSession(tabId: String): AndroidBrowserEngineSessionPort?
        fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort
        fun activeEngineSessions(): Map<String, AndroidBrowserEngineSessionPort>
        fun contentTopInsetPx(tabId: String): Int
        fun applyWindowInsetsForTab(tabId: String)
        fun updateTabBlockedCount(tabId: String, blockedCount: Int)
        fun currentTabBlockedCount(tabId: String): Int
        fun isEngineRendererCurrent(
            tabId: String,
            session: AndroidBrowserEngineSessionPort,
            navigationGeneration: Int?,
            requireSelected: Boolean,
        ): Boolean

        fun supportsFingerprintingException(host: String): Boolean
        fun updateFingerprintingExceptions(hosts: Set<String>)
        fun updateBlockerState(settings: BlockerSettings)
        fun updatePrivacySignalState(settings: PrivacySignalSettings)
        fun updateStartupBlockThirdPartyCookies(blocked: Boolean)
        fun updateStartupGlobalPrivacyControl(enabled: Boolean)
        fun savePermanentSiteExceptions(exceptions: Map<String, Set<String>>)
        fun saveSitePrivacyOverrides(overrides: Map<String, Map<String, SitePrivacyOverrides>>)
        fun refreshAuxiliaryPoliciesForBlocker()
        fun refreshAuxiliaryPoliciesForPrivacySignals(revision: Long, isCurrentRevision: () -> Boolean)
        fun builtinFilterRuleLabel(): String
        fun inlineMediaPlayerLabels(): InlineMediaPlayerLabels
        fun postToMainThread(task: () -> Unit)
        fun postDelayed(runnable: Runnable, delayMillis: Long)
        fun removeCallbacks(runnable: Runnable)
    }

    private val pendingBlockedCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val pendingPrivacyTabs = ConcurrentHashMap.newKeySet<String>()
    private val reportedAllowedDecisions = ConcurrentHashMap<String, MutableSet<String>>()
    private val blockerFlushScheduled = AtomicBoolean(false)
    private val privacyXRayRepository = PrivacyXRayRepository()
    private val privacyEventLock = Any()
    private val protectionRequestContexts = ConcurrentHashMap<String, ProtectionRequestContext>()

    val temporarySiteExceptions = ConcurrentHashMap<String, Set<String>>()
    private val temporarySitePrivacyOverrides = TemporarySitePrivacyOverrides(::pushFingerprintingExceptions)

    @Volatile
    var permanentSiteExceptions: Map<String, Set<String>> = initialPermanentSiteExceptions

    @Volatile
    private var permanentSitePrivacyOverrides: Map<String, Map<String, SitePrivacyOverrides>> =
        initialPermanentSitePrivacyOverrides
        set(value) {
            field = value
            pushFingerprintingExceptions()
        }

    var siteExceptionRevision by mutableIntStateOf(0)
    var privacySignalRevision = PRIVACY_SIGNAL_REVISIONS.incrementAndGet()
        private set
    var animationPolicyRevision = ANIMATION_POLICY_REVISIONS.incrementAndGet()
        private set

    val popupPromptOffers = PopupPromptOffers(::popupPromptContext) { targetUrl, openerUrl ->
        decidePopup(targetUrl, openerUrl)
    }
    val popupPromptOffer: PopupPromptOffer?
        get() = popupPromptOffers.offer

    val federatedLoginOffers = FederatedLoginOffers(
        object : FederatedLoginOffers.Host {
            override val isDestroyed: Boolean get() = host.isDestroyed
            override val selectedTabId: String get() = host.selectedTabId
            override val blocksThirdPartyCookies: Boolean get() = host.workerSettings.blockThirdPartyCookies
            override fun tab(tabId: String): BrowserTab? = host.tab(tabId)
            override fun pageUrl(tabId: String): String? = host.pageUrl(tabId)
            override fun navigationGeneration(tabId: String): Int? = host.navigationGeneration(tabId)
            override fun isAllowed(tab: BrowserTab, pageUrl: String?): Boolean =
                isFederatedLoginCompatibilityEnabled(tab, pageUrl)
            override fun postToMainThread(task: () -> Unit) = host.postToMainThread(task)
            override fun allow(tabId: String, persistently: Boolean) {
                updateSitePrivacyOverrides(tabId = tabId, persistently = persistently) { current, _ ->
                    current.copy(thirdPartyLoginAllowed = true)
                }
            }
        },
    )
    val federatedLoginOffer: FederatedLoginOffer?
        get() = federatedLoginOffers.offer

    val captchaOffers = CaptchaCompatibilityOffers(
        object : CaptchaCompatibilityOffers.Host {
            override val isDestroyed: Boolean get() = host.isDestroyed
            override val selectedTabId: String get() = host.selectedTabId
            override val blocksThirdPartyCookies: Boolean get() = host.workerSettings.blockThirdPartyCookies
            override fun tab(tabId: String): BrowserTab? = host.tab(tabId)
            override fun pageUrl(tabId: String): String? = host.pageUrl(tabId)
            override fun navigationGeneration(tabId: String): Int? = host.navigationGeneration(tabId)
            override fun isRelaxed(tab: BrowserTab, pageUrl: String): Boolean =
                isSiteProtectionPaused(tab.id, pageUrl) ||
                    isFederatedLoginCompatibilityEnabled(tab, pageUrl) ||
                    isCaptchaCompatibilityEnabled(tab, pageUrl)
            override fun postToMainThread(task: () -> Unit) = host.postToMainThread(task)
            override fun allow(tabId: String, persistently: Boolean) {
                updateSitePrivacyOverrides(tabId = tabId, persistently = persistently) { current, _ ->
                    current.copy(captchaCompatibilityAllowed = true)
                }
            }
        },
    )
    val captchaCompatibilityOffer: CaptchaCompatibilityOffer?
        get() = captchaOffers.offer

    private val blockerCountFlush = Runnable { flushBlockerCounts() }

    fun flushBlockerCounts() {
        if (host.isDestroyed) {
            blockerFlushScheduled.set(false)
            return
        }
        pendingBlockedCounts.forEach { (tabId, count) ->
            val delta = count.getAndSet(0)
            val tab = host.tab(tabId)
            if (delta > 0 && tab != null) {
                host.updateTabBlockedCount(tabId, host.currentTabBlockedCount(tabId) + delta)
                val isPrivate = tab.isIncognito || host.isSessionEphemeralTab(tabId)
                host.protectionReport.record(
                    tabId,
                    tab.url,
                    delta,
                    isPrivate,
                    host.isProfileProtected(tab.profileId),
                )
                host.privacySnapshots[tabId] = privacyXRayRepository.snapshot(tabId)
            } else if (tab == null) {
                privacyXRayRepository.remove(tabId)
            }
        }
        pendingBlockedCounts.entries.removeAll { (tabId, count) ->
            count.get() == 0 && host.tab(tabId) == null
        }
        pendingPrivacyTabs.toList().forEach { tabId ->
            if (host.tab(tabId) != null) {
                host.privacySnapshots[tabId] = privacyXRayRepository.snapshot(tabId)
            }
            pendingPrivacyTabs.remove(tabId)
        }
        protectionRequestContexts.values.forEach(::flushPendingFilterHits)
        blockerFlushScheduled.set(false)
        if (!host.isDestroyed &&
            (
                pendingBlockedCounts.values.any { it.get() > 0 } ||
                    protectionRequestContexts.values.any { context ->
                        context.pendingFilterHits.values.any { it.get() > 0 }
                    } ||
                    pendingPrivacyTabs.isNotEmpty()
                ) &&
            blockerFlushScheduled.compareAndSet(false, true)
        ) {
            host.postDelayed(blockerCountFlush, BLOCKER_COUNT_FLUSH_DELAY_MS)
        }
    }

    fun pruneForRestoredProfiles(restoredProfileIds: Set<String>) {
        val prunedExceptions = permanentSiteExceptions.filterKeys(restoredProfileIds::contains).mapValues { (_, hosts) ->
            hosts.mapNotNull(SiteExceptionRules::normalizedException).take(SiteExceptionRules.MAX_PER_PROFILE).toSet()
        }
        if (prunedExceptions != permanentSiteExceptions) {
            permanentSiteExceptions = prunedExceptions
            host.savePermanentSiteExceptions(prunedExceptions)
        }
        val prunedOverrides = permanentSitePrivacyOverrides.filterKeys(restoredProfileIds::contains)
        if (prunedOverrides != permanentSitePrivacyOverrides) {
            permanentSitePrivacyOverrides = prunedOverrides
            host.saveSitePrivacyOverrides(prunedOverrides)
        }
    }

    fun deleteProfileData(profileId: String) {
        if (profileId in permanentSiteExceptions) {
            permanentSiteExceptions = permanentSiteExceptions - profileId
            host.savePermanentSiteExceptions(permanentSiteExceptions)
            siteExceptionRevision++
        }
        if (profileId in permanentSitePrivacyOverrides) {
            permanentSitePrivacyOverrides = permanentSitePrivacyOverrides - profileId
            host.saveSitePrivacyOverrides(permanentSitePrivacyOverrides)
            siteExceptionRevision++
        }
    }

    fun fingerprintingExceptionHosts(): Set<String> = SiteProtectionRules.fingerprintingExceptionHosts(
        permanentSitePrivacyOverrides.values + temporarySitePrivacyOverrides.values,
    )

    fun pushFingerprintingExceptions() {
        host.updateFingerprintingExceptions(fingerprintingExceptionHosts())
    }

    fun bumpAnimationPolicyRevision(): Long =
        ANIMATION_POLICY_REVISIONS.incrementAndGet().also { animationPolicyRevision = it }

    fun privacySnapshot(tabId: String): PrivacyXRaySnapshot =
        host.privacySnapshots[tabId] ?: PrivacyXRaySnapshot.Empty

    fun siteProtectionState(tabId: String): SiteProtectionState {
        siteExceptionRevision
        val tab = host.tab(tabId) ?: return SiteProtectionState()
        val hostName = PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: tab.url)
            ?: return SiteProtectionState(canPersist = SiteExceptionRules.mayPersist(tab.isIncognito))
        val temporaryPaused = SiteExceptionRules.isPaused(
            pageHost = hostName,
            exceptions = temporarySiteExceptions[tabId].orEmpty(),
        )
        val persistentPaused = !tab.isIncognito && SiteExceptionRules.isPaused(
            pageHost = hostName,
            exceptions = permanentSiteExceptions[tab.profileId].orEmpty(),
        )
        return SiteProtectionState(
            host = hostName,
            isPaused = temporaryPaused || persistentPaused,
            isPersistent = persistentPaused,
            canPersist = SiteExceptionRules.mayPersist(tab.isIncognito),
            cookieBannerRemovalDisabled = isCookieBannerRemovalDisabled(tab, hostName),
            forceVerticalScrolling = isForcedVerticalScrolling(tab, hostName),
            forcePageZooming = isPageZoomingForced(tab, hostName),
            forceSafeArea = isSafeAreaForced(tab, hostName),
            thirdPartyLoginAllowed = isFederatedLoginCompatibilityEnabled(tab, host.pageUrl(tabId)),
            captchaCompatibilityAllowed = isCaptchaCompatibilityEnabled(tab, host.pageUrl(tabId)),
        )
    }

    fun sitePolicyFor(tab: BrowserTab, pageUrl: String?, paused: Boolean): SiteProtectionPolicy {
        val hostName = PrivacyRequestSanitizer.webHost(pageUrl ?: tab.url)
        val overrides = hostName?.let { sitePrivacyOverridesFor(tab)[it] }
        return SiteProtectionRules.policy(
            level = SiteProtectionRules.level(paused, overrides),
            global = host.workerSettings,
            overrides = overrides,
            cookieBannerRemovalDisabledByDefault = bundledSitePrivacyDefaults.cookieBannerRemovalDisabled(hostName),
        )
    }

    fun updateBlockerSettings(settings: BlockerSettings) {
        val previous = host.workerSettings
        val thirdPartyCookieSettingChanged =
            previous.blockThirdPartyCookies != settings.blockThirdPartyCookies
        val refreshesSessionPolicy =
            BlockerSettingsRules.refreshesSessionPolicy(previous, settings, !host.usesGeckoEngine)
        host.updateBlockerState(settings)
        if (!refreshesSessionPolicy) return
        if (thirdPartyCookieSettingChanged) {
            host.updateStartupBlockThirdPartyCookies(settings.blockThirdPartyCookies)
        }
        host.activeEngineSessions().toMap().forEach { (tabId, session) ->
            updateProtectionRequestContext(tabId, host.pageUrl(tabId))
            val navigationGeneration = host.navigationGeneration(tabId)
            buildPrivacyPolicy(tabId)?.let { policy ->
                session.updatePrivacyPolicy(policy) {
                    if (
                        !host.isDestroyed &&
                        host.engineSession(tabId) === session &&
                        host.navigationGeneration(tabId) == navigationGeneration &&
                        BrowserUriPolicy.normalizeHttpUrl(host.pageUrl(tabId) ?: host.tab(tabId)?.url) != null
                    ) {
                        session.execute(BrowserEngineCommands.reload())
                    }
                }
            }
        }
        host.refreshAuxiliaryPoliciesForBlocker()
    }

    fun updatePrivacySignalSettings(settings: PrivacySignalSettings) {
        if (host.privacySignalSettings == settings) return
        privacySignalRevision = PRIVACY_SIGNAL_REVISIONS.incrementAndGet()
        host.updatePrivacySignalState(settings)
        host.updateStartupGlobalPrivacyControl(settings.globalPrivacyControlEnabled)
        val revision = privacySignalRevision
        host.activeEngineSessions().forEach { (tabId, session) ->
            val policy = buildPrivacyPolicy(tabId) ?: return@forEach
            val navigationGeneration = host.navigationGeneration(tabId)
            session.updatePrivacyPolicy(policy) {
                if (
                    revision == privacySignalRevision &&
                    host.engineSession(tabId) === session &&
                    host.navigationGeneration(tabId) == navigationGeneration &&
                    BrowserUriPolicy.normalizeHttpUrl(host.pageUrl(tabId)) != null
                ) {
                    session.execute(BrowserEngineCommands.reload())
                }
            }
        }
        host.refreshAuxiliaryPoliciesForPrivacySignals(revision) { revision == privacySignalRevision }
    }

    fun applyAnimationPolicyToActiveSessions() {
        val revision = animationPolicyRevision
        host.activeEngineSessions().forEach { (tabId, session) ->
            val policy = buildPrivacyPolicy(tabId) ?: return@forEach
            val navigationGeneration = host.navigationGeneration(tabId)
            session.updatePrivacyPolicy(policy) {
                if (
                    revision == animationPolicyRevision &&
                    host.engineSession(tabId) === session &&
                    host.navigationGeneration(tabId) == navigationGeneration &&
                    BrowserUriPolicy.normalizeHttpUrl(host.pageUrl(tabId)) != null
                ) {
                    session.execute(BrowserEngineCommands.reload())
                }
            }
        }
        host.refreshAuxiliaryPoliciesForPrivacySignals(revision) { revision == animationPolicyRevision }
    }

    fun setCookieBannerRemovalDisabled(tabId: String, disabled: Boolean): Boolean =
        updateSitePrivacyOverrides(tabId) { current, hostName ->
            current.copy(
                cookieBannerRemovalDisabled = SitePrivacyOverrideRules.overrideForSelection(
                    enabled = disabled,
                    bundledDefault = bundledSitePrivacyDefaults.cookieBannerRemovalDisabled(hostName),
                ),
            )
        }

    fun setForceVerticalScrolling(tabId: String, enabled: Boolean): Boolean =
        updateSitePrivacyOverrides(tabId) { current, hostName ->
            current.copy(
                forceVerticalScrolling = SitePrivacyOverrideRules.overrideForSelection(
                    enabled = enabled,
                    bundledDefault = bundledSitePrivacyDefaults.forceVerticalScrolling(hostName),
                ),
            )
        }

    fun setForcePageZooming(tabId: String, enabled: Boolean): Boolean =
        updateSitePrivacyOverrides(tabId) { current, _ ->
            current.copy(
                forcePageZooming = SitePrivacyOverrideRules.overrideForSelection(
                    enabled = enabled,
                    bundledDefault = false,
                ),
            )
        }

    fun setForceSafeArea(tabId: String, enabled: Boolean): Boolean =
        updateSitePrivacyOverrides(tabId, reloadAffectedPages = false) { current, _ ->
            current.copy(
                forceSafeArea = SitePrivacyOverrideRules.overrideForSelection(
                    enabled = enabled,
                    bundledDefault = false,
                ),
            )
        }

    fun revokeFederatedLoginCompatibility(tabId: String): Boolean =
        updateSitePrivacyOverrides(tabId) { current, _ ->
            current.copy(thirdPartyLoginAllowed = null)
        }

    fun revokeThirdPartyCookieCompatibility(tabId: String): Boolean =
        updateSitePrivacyOverrides(tabId) { current, _ ->
            SiteProtectionRules.withThirdPartyCookies(current, allow = false)
        }

    fun allowPopupPrompt(token: Long) = popupPromptOffers.allow(token)

    fun dismissPopupPrompt(token: Long) = popupPromptOffers.dismiss(token)

    fun showFederatedLoginOptions(token: Long) = federatedLoginOffers.showOptions(token)

    fun respondToFederatedLoginOffer(
        token: Long,
        choice: FederatedLoginPromptChoice,
    ) = federatedLoginOffers.respond(token, choice)

    fun showCaptchaCompatibilityOptions(token: Long) = captchaOffers.showOptions(token)

    fun respondToCaptchaCompatibilityOffer(
        token: Long,
        choice: CaptchaCompatibilityPromptChoice,
    ) = captchaOffers.respond(token, choice)

    fun updateSitePrivacyOverrides(
        tabId: String,
        reloadAffectedPages: Boolean = true,
        persistently: Boolean = true,
        transform: (SitePrivacyOverrides, String) -> SitePrivacyOverrides,
    ): Boolean {
        val tab = host.tab(tabId) ?: return false
        val hostName = PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: tab.url) ?: return false
        val current = sitePrivacyOverridesFor(tab)[hostName] ?: SitePrivacyOverrides()
        val updated = transform(current, hostName)
        if (updated == current) return false

        val affectedTabIds = linkedSetOf(tabId)
        if (tab.isIncognito || !persistently) {
            val byHost = SitePrivacyOverrideRules.withOverride(
                temporarySitePrivacyOverrides[tabId].orEmpty(),
                hostName,
                updated,
            )
            temporarySitePrivacyOverrides[tabId] = byHost
        } else {
            val byHost = SitePrivacyOverrideRules.withOverride(
                permanentSitePrivacyOverrides[tab.profileId].orEmpty(),
                hostName,
                updated,
            )
            permanentSitePrivacyOverrides = if (byHost.isEmpty()) {
                permanentSitePrivacyOverrides - tab.profileId
            } else {
                permanentSitePrivacyOverrides + (tab.profileId to byHost)
            }
            host.saveSitePrivacyOverrides(permanentSitePrivacyOverrides)
            temporarySitePrivacyOverrides.clearHost(tabId, hostName)
            host.tabs.asSequence()
                .filter { candidate -> candidate.profileId == tab.profileId && !candidate.isIncognito }
                .forEach { candidate ->
                    val candidateHost = PrivacyRequestSanitizer.webHost(
                        host.pageUrl(candidate.id) ?: candidate.url,
                    )
                    if (candidateHost == hostName) affectedTabIds += candidate.id
                }
        }
        siteExceptionRevision++
        affectedTabIds.forEach { affectedTabId ->
            val residentSession = host.engineSession(affectedTabId)
            val hasResidentEngineSession = affectedTabId == tabId || residentSession != null
            if (!reloadAffectedPages && residentSession != null) {
                val policy = buildPrivacyPolicy(affectedTabId)
                if (policy != null) {
                    residentSession.updatePrivacyPolicy(policy) {
                        host.applyWindowInsetsForTab(affectedTabId)
                    }
                } else {
                    host.applyWindowInsetsForTab(affectedTabId)
                }
            } else {
                host.applyWindowInsetsForTab(affectedTabId)
            }
            if (reloadAffectedPages && hasResidentEngineSession) {
                reloadTabWithProtection(affectedTabId)
            }
        }
        return true
    }

    fun buildPrivacyPolicy(
        tabId: String,
        topInsetPx: Int = host.contentTopInsetPx(tabId),
    ): GeckoPrivacyPolicy? {
        val tab = host.tab(tabId) ?: return null
        val pageUrl = host.pageUrl(tabId) ?: tab.url
        val context = protectionRequestContexts[tabId]
            ?: protectionRequestContextFor(tab, pageUrl).also { created ->
                protectionRequestContexts[tabId] = created
            }
        return buildPrivacyPolicy(
            tab = tab,
            pageUrl = pageUrl,
            context = context,
            topInsetPx = topInsetPx,
            navigationGeneration = host.navigationGeneration(tabId) ?: 0,
        )
    }

    fun buildPrivacyPolicy(
        tab: BrowserTab,
        pageUrl: String,
        context: ProtectionRequestContext,
        topInsetPx: Int = 0,
        navigationGeneration: Int = 0,
    ): GeckoPrivacyPolicy {
        val site = sitePolicyFor(tab, pageUrl, isSiteProtectionPaused(tab.id, context, pageUrl))
        val labels = host.inlineMediaPlayerLabels()
        val policy = GeckoPrivacyPolicyRules.extensionOwnedAdFilteringWithCandyCookieDefaults(
            pageHost = PrivacyRequestSanitizer.webHost(pageUrl),
            pausedHosts = siteExceptionHostsForTab(tab.id),
            hideCookieConsent = SiteProtectionRules.handlesCookieConsent(site, host.workerSettings),
            cookieBannerRemovalDisabled = context.cookieBannerRemovalDisabled,
            doNotTrackEnabled = host.privacySignalSettings.doNotTrackEnabled,
            globalPrivacyControlEnabled = host.privacySignalSettings.globalPrivacyControlEnabled,
            privacySignalRevision = privacySignalRevision,
            animationsEnabled = host.appearanceSettings.animationsEnabled,
            animationPolicyRevision = animationPolicyRevision,
            blockThirdPartyCookies = host.workerSettings.blockThirdPartyCookies,
            allowThirdPartyCookiesForSite = SiteProtectionRules.acceptsThirdPartyCookies(site),
            trimCrossSiteReferrer = site.trimCrossSiteReferrer,
            engineTrackingProtection = site.engineTrackingProtection,
            fingerprintingProtection = site.fingerprintingProtection,
            strictBlocking = site.ignoreCompatibilityAllowLists,
            globalBlockAdsAndTrackers = host.workerSettings.blockAdsAndTrackers,
            topInsetPx = topInsetPx,
            navigationGeneration = navigationGeneration,
            scrollMetricsEnabled = BrowserPullToRefreshRules.shouldCollectScrollMetrics(
                isScrollBarEnabled = host.isScrollBarEnabled,
                tabId = tab.id,
                selectedTabId = host.selectedTabId,
            ),
            inlineMediaPlayerEnabled = host.isInlineMediaPlayerSupported && !tab.isIncognito,
            inlineMediaPlayerMode = host.inlineMediaPlayerMode.stableId,
            inlineMediaPlayerActionLabel = labels.actionLabel,
            inlineMediaPlayerPlayLabel = labels.playLabel,
            inlineMediaPlayerPauseLabel = labels.pauseLabel,
            inlineMediaPlayerSeekLabel = labels.seekLabel,
            inlineMediaPlayerEnterFullscreenLabel = labels.enterFullscreenLabel,
            inlineMediaPlayerExitFullscreenLabel = labels.exitFullscreenLabel,
            inlineMediaPlayerCloseLabel = labels.closeLabel,
            inlineMediaPlayerShowControlsLabel = labels.showControlsLabel,
            inlineMediaPlayerHideControlsLabel = labels.hideControlsLabel,
            safeAreaLayoutQuietPeriodMillis = host.developerSettings.safeAreaLayoutQuietPeriodMillis,
            safeAreaRequiredFailureCount = host.developerSettings.safeAreaRequiredFailureCount,
            hiddenDistractions = host.hiddenDistractions.selectorsFor(tab, pageUrl),
        )
        return if (host.usesGeckoEngine && !host.developerSettings.volaGeckoBlocker) policy else policy.copy(
            blockAdsAndTrackers = site.blockAdsAndTrackers,
            strictBlocking = site.ignoreCompatibilityAllowLists,
            candyRules = host.filterBook.activeRulesFor(isPrivate = tab.isIncognito, profileId = tab.profileId),
        ).also { if (host.usesGeckoEngine) preloadPopupFilter() }
    }

    fun geckoBlocksPopups(tabId: String, url: String?): Boolean =
        host.usesGeckoEngine && host.developerSettings.volaGeckoBlocker &&
            host.tab(tabId)?.let { sitePolicyFor(it, url, paused = false).blockAdsAndTrackers } == true

    fun onGeckoPrivacyEvent(
        tabId: String,
        event: GeckoPrivacyEvent,
        onPageSignalEvent: (GeckoPrivacyEvent) -> Unit,
    ) {
        if (
            event.statusBarBackdropNavigationGeneration != null ||
            event.siteThemeColorNavigationGeneration != null ||
            event.readerAvailableNavigationGeneration != null ||
            event.safeAreaFallbackNavigationGeneration != null
        ) {
            onPageSignalEvent(event)
            return
        }
        val context = protectionRequestContexts[tabId] ?: return
        if (event.isCloudflareChallengeResponse) {
            val observedPageHost = event.pageUrl?.let(PrivacyRequestSanitizer::webHost) ?: return
            if (observedPageHost != context.pageHost) return
            captchaOffers.onMainFrameChallenge(
                tabId,
                event.requestUrl,
                context.pageHost,
                context.profileId,
                context.navigationGeneration,
            )
            return
        }
        if (event.isCompatibilityObservation) {
            val observedPageHost = event.pageUrl?.let(PrivacyRequestSanitizer::webHost) ?: return
            if (observedPageHost != context.pageHost) return
            federatedLoginOffers.onSubresourceRequest(
                tabId,
                event.requestUrl,
                context.pageHost,
                context.profileId,
                context.navigationGeneration,
            )
            captchaOffers.onSubresourceRequest(
                tabId,
                event.requestUrl,
                context.pageHost,
                context.profileId,
                context.navigationGeneration,
            )
            return
        }
        if (event.isBuiltIn) {
            if (event.wasBlocked) {
                queueBlockedRequest(
                    tabId = tabId,
                    requestUrl = event.requestUrl,
                    pageUrl = event.pageUrl,
                    expectedContext = context,
                    source = event.source,
                    decision = PrivacyRuleDecisionSummary(
                        ruleId = null,
                        label = host.builtinFilterRuleLabel(),
                        action = PrivacyRuleDecisionAction.Block,
                    ),
                )
            }
            return
        }
        val rule = host.filterRules.firstOrNull { candidate -> candidate.id == event.ruleId } ?: return
        queueCandyRuleDecision(
            tabId = tabId,
            requestUrl = event.requestUrl,
            pageUrl = event.pageUrl,
            expectedContext = context,
            decision = CandyRuleDecision(
                action = if (event.wasBlocked) CandyDecisionAction.Block else CandyDecisionAction.Allow,
                ruleId = rule.id,
                rule = rule,
            ),
        )
    }

    fun clearPrivacyDataForTab(
        tabId: String,
        clearTemporarySiteOverrides: Boolean = true,
    ) {
        synchronized(privacyEventLock) { protectionRequestContexts.remove(tabId) }
        resetPrivacyXRay(tabId)
        temporarySiteExceptions.remove(tabId)
        if (clearTemporarySiteOverrides) temporarySitePrivacyOverrides.remove(tabId)
        federatedLoginOffers.forgetTab(tabId)
        captchaOffers.forgetTab(tabId)
        siteExceptionRevision++
    }

    fun resetPrivacyXRay(tabId: String) {
        synchronized(privacyEventLock) {
            pendingBlockedCounts.remove(tabId).also { host.protectionReport.forgetTab(tabId) }
            privacyXRayRepository.remove(tabId)
            host.privacySnapshots.remove(tabId)
            reportedAllowedDecisions.remove(tabId)
        }
        if (host.currentTabBlockedCount(tabId) != 0) {
            host.updateTabBlockedCount(tabId, 0)
        }
    }

    fun protectionContextOrNull(tabId: String): ProtectionRequestContext? =
        protectionRequestContexts[tabId]

    fun updateProtectionRequestContext(tabId: String, pageUrl: String?) {
        val tab = host.tab(tabId) ?: return
        val context = protectionRequestContextFor(tab, pageUrl ?: tab.url)
        synchronized(privacyEventLock) {
            protectionRequestContexts[tabId] = context
        }
    }

    fun setProtectionContext(tabId: String, context: ProtectionRequestContext) {
        synchronized(privacyEventLock) {
            protectionRequestContexts[tabId] = context
        }
    }

    fun removeProtectionContext(tabId: String) {
        synchronized(privacyEventLock) {
            protectionRequestContexts.remove(tabId)?.let(::flushPendingFilterHits)
        }
    }

    fun protectionRequestContextFor(
        tab: BrowserTab,
        pageUrl: String,
    ): ProtectionRequestContext {
        val pageHost = PrivacyRequestSanitizer.webHost(pageUrl)
        return ProtectionRequestContext(
            profileId = tab.profileId,
            isIncognito = tab.isIncognito,
            storageKey = GeckoProfileStorageRules.privacyStorageKey(tab),
            pageHost = pageHost,
            cookieBannerRemovalDisabled = pageHost == null ||
                isCookieBannerRemovalDisabled(tab, pageHost),
            navigationGeneration = host.navigationGeneration(tab.id) ?: 0,
        )
    }

    fun deAmpsTo(tabId: String, publisherUrl: String): Boolean {
        val tab = host.tab(tabId) ?: return true
        val hostName = PrivacyRequestSanitizer.webHost(publisherUrl) ?: return true
        return sitePrivacyOverridesFor(tab)[hostName]?.deAmpDisabled != true
    }

    fun sitePrivacyOverrides(tabId: String): SitePrivacyOverrides? {
        val tab = host.tab(tabId) ?: return null
        return PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: tab.url)?.let {
            sitePrivacyOverridesFor(tab)[it]
        }
    }

    fun forcedVerticalScrollHostsForTab(
        tabId: String,
        pageUrl: String? = null,
    ): Set<String> {
        val tab = host.tab(tabId) ?: return emptySet()
        val overridesByHost = sitePrivacyOverridesFor(tab)
        val forcedHosts = overridesByHost.asSequence()
            .filter { (_, overrides) -> overrides.forceVerticalScrolling == true }
            .map { (hostName, _) -> hostName }
            .toMutableSet()
        val pageHost = PrivacyRequestSanitizer.webHost(pageUrl ?: host.pageUrl(tabId) ?: tab.url)
        if (pageHost != null && SitePrivacyOverrideRules.forceVerticalScrolling(
                overrides = overridesByHost[pageHost],
                bundledDefault = bundledSitePrivacyDefaults.forceVerticalScrolling(pageHost),
            )
        ) {
            forcedHosts += pageHost
        }
        return forcedHosts
    }

    fun forcedPageZoomHostsForTab(
        tabId: String,
        pageUrl: String? = null,
    ): Set<String> {
        val tab = host.tab(tabId) ?: return emptySet()
        val overridesByHost = sitePrivacyOverridesFor(tab)
        val forcedHosts = overridesByHost.asSequence()
            .filter { (_, overrides) -> overrides.forcePageZooming == true }
            .map { (hostName, _) -> hostName }
            .toMutableSet()
        val pageHost = PrivacyRequestSanitizer.webHost(pageUrl ?: host.pageUrl(tabId) ?: tab.url)
        if (pageHost != null && SitePrivacyOverrideRules.forcePageZooming(overridesByHost[pageHost])) {
            forcedHosts += pageHost
        }
        return forcedHosts
    }

    fun isSafeAreaForced(tab: BrowserTab, hostName: String): Boolean =
        SitePrivacyOverrideRules.forceSafeArea(sitePrivacyOverridesFor(tab)[hostName])

    fun isSafeAreaForced(tabId: String): Boolean {
        val tab = host.tab(tabId) ?: return false
        val hostName = PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: tab.url) ?: return false
        return isSafeAreaForced(tab, hostName)
    }

    fun isCookieBannerRemovalEnabled(tabId: String, pageUrl: String?): Boolean {
        if (!host.workerSettings.hideCookieConsent || isSiteProtectionPaused(tabId, pageUrl)) return false
        val tab = host.tab(tabId) ?: return false
        val hostName = PrivacyRequestSanitizer.webHost(pageUrl ?: tab.url) ?: return false
        return !isCookieBannerRemovalDisabled(tab, hostName)
    }

    fun reloadTabWithProtection(tabId: String) {
        updateProtectionRequestContext(tabId, host.pageUrl(tabId))
        val session = host.ensureEngineSession(tabId)
        val navigationGeneration = host.navigationGeneration(tabId)
        buildPrivacyPolicy(tabId)?.let { policy ->
            session.updatePrivacyPolicy(policy) {
                if (
                    !host.isDestroyed &&
                    host.engineSession(tabId) === session &&
                    host.navigationGeneration(tabId) == navigationGeneration &&
                    BrowserUriPolicy.normalizeHttpUrl(host.pageUrl(tabId) ?: host.tab(tabId)?.url) != null
                ) {
                    session.execute(BrowserEngineCommands.reload())
                }
            }
        }
    }

    fun refreshProtectionForProfile(profileId: String) {
        host.tabs.asSequence()
            .filter { tab -> tab.profileId == profileId && !tab.isIncognito }
            .forEach { tab ->
                updateProtectionRequestContext(tab.id, host.pageUrl(tab.id) ?: tab.url)
                host.engineSession(tab.id)?.let { session ->
                    buildPrivacyPolicy(tab.id)?.let { policy ->
                        session.updatePrivacyPolicy(policy)
                    }
                }
            }
    }

    fun clearAllForBrowsingData() {
        popupPromptOffers.clear()
        federatedLoginOffers.clear()
        captchaOffers.clear()
        host.removeCallbacks(blockerCountFlush)
        synchronized(privacyEventLock) {
            pendingBlockedCounts.clear()
            pendingPrivacyTabs.clear()
            reportedAllowedDecisions.clear()
            blockerFlushScheduled.set(false)
            privacyXRayRepository.clear()
        }
        host.privacySnapshots.clear()
        temporarySiteExceptions.clear()
        permanentSiteExceptions = emptyMap()
        host.savePermanentSiteExceptions(emptyMap())
        temporarySitePrivacyOverrides.clear()
        permanentSitePrivacyOverrides = emptyMap()
        host.saveSitePrivacyOverrides(emptyMap())
        siteExceptionRevision++
    }

    fun onDestroy() {
        popupPromptOffers.clear()
        federatedLoginOffers.clear()
        captchaOffers.clear()
        host.removeCallbacks(blockerCountFlush)
        synchronized(privacyEventLock) {
            pendingBlockedCounts.clear()
            pendingPrivacyTabs.clear()
            reportedAllowedDecisions.clear()
            blockerFlushScheduled.set(false)
            privacyXRayRepository.clear()
            protectionRequestContexts.clear()
        }
        temporarySiteExceptions.clear()
        temporarySitePrivacyOverrides.clear()
        host.privacySnapshots.clear()
    }

    @VisibleForTesting
    fun detectFederatedLoginForTesting(requestUrl: String) {
        val tabId = host.selectedTabId
        val pageHost = PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: host.selectedTab.url) ?: return
        federatedLoginOffers.onSubresourceRequest(
            tabId = tabId,
            requestUrl = requestUrl,
            pageHost = pageHost,
            profileId = host.selectedTab.profileId,
            navigationGeneration = host.navigationGeneration(tabId) ?: 0,
        )
    }

    @VisibleForTesting
    fun detectCaptchaForTesting(requestUrl: String) {
        val tabId = host.selectedTabId
        val pageHost = PrivacyRequestSanitizer.webHost(host.pageUrl(tabId) ?: host.selectedTab.url) ?: return
        captchaOffers.onSubresourceRequest(
            tabId = tabId,
            requestUrl = requestUrl,
            pageHost = pageHost,
            profileId = host.selectedTab.profileId,
            navigationGeneration = host.navigationGeneration(tabId) ?: 0,
        )
    }

    @VisibleForTesting
    fun acceptsThirdPartyCookiesForTesting(tabId: String = host.selectedTabId): Boolean {
        val tab = host.tab(tabId) ?: return false
        return PrivacyPolicyRules.acceptsThirdPartyCookies(
            blockThirdPartyCookies = host.workerSettings.blockThirdPartyCookies,
            sitePaused = isSiteProtectionPaused(tabId, tab.url),
        ) || isFederatedLoginCompatibilityEnabled(tab, tab.url) ||
            isCaptchaCompatibilityEnabled(tab, tab.url)
    }

    private fun popupPromptContext(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        generation: Int?,
    ): PopupPromptContext? {
        if (!host.isEngineRendererCurrent(tabId, session, generation, true)) return null
        val tab = host.tab(tabId) ?: return null
        val openerUrl = host.pageUrl(tabId) ?: tab.url
        return PopupPromptContext(
            openerUrl = openerUrl,
            alwaysBlockPopups = host.isAlwaysBlockPopupsEnabled(tab, openerUrl),
            blockerEnabled = sitePolicyFor(tab, openerUrl, paused = false).blockAdsAndTrackers,
            sitePaused = isSiteProtectionPaused(tabId, openerUrl),
        )
    }

    private fun queueBlockedRequest(
        tabId: String,
        requestUrl: String,
        pageUrl: String?,
        expectedContext: ProtectionRequestContext,
        decision: PrivacyRuleDecisionSummary? = null,
        source: String? = null,
    ) {
        synchronized(privacyEventLock) {
            if (host.isDestroyed || protectionRequestContexts[tabId] !== expectedContext) return
            if (decision == null) {
                privacyXRayRepository.record(tabId, requestUrl, pageUrl, source = source)
            } else {
                privacyXRayRepository.recordDecision(
                    tabId = tabId,
                    requestUrl = requestUrl,
                    pageUrl = pageUrl,
                    wasBlocked = true,
                    decision = decision,
                    source = source,
                )
            }
            pendingBlockedCounts.computeIfAbsent(tabId) { AtomicInteger() }.incrementAndGet()
            host.protectionReport.noteBlocked(tabId, requestUrl)
            pendingPrivacyTabs += tabId
            scheduleBlockerFlush()
        }
    }

    private fun queueCandyRuleDecision(
        tabId: String,
        requestUrl: String,
        pageUrl: String?,
        expectedContext: ProtectionRequestContext,
        decision: CandyRuleDecision,
    ) {
        synchronized(privacyEventLock) {
            if (host.isDestroyed || protectionRequestContexts[tabId] !== expectedContext) return
            expectedContext.pendingFilterHits
                .computeIfAbsent(decision.ruleId) { AtomicInteger() }
                .incrementAndGet()
            if (decision.action == CandyDecisionAction.Allow) {
                val requestHost = CandyHostCanonicalizer.webHost(requestUrl).orEmpty()
                val reported = reportedAllowedDecisions.computeIfAbsent(tabId) {
                    ConcurrentHashMap.newKeySet()
                }
                val key = "$requestHost\u0000${decision.ruleId}"
                if (reported.size >= MAX_REPORTED_ALLOW_DECISIONS || !reported.add(key)) {
                    scheduleBlockerFlush()
                    return
                }
            }
            val wasBlocked = decision.action == CandyDecisionAction.Block
            privacyXRayRepository.recordDecision(
                tabId = tabId,
                requestUrl = requestUrl,
                pageUrl = pageUrl,
                wasBlocked = wasBlocked,
                source = "user_rule",
                decision = PrivacyRuleDecisionSummary(
                    ruleId = decision.ruleId,
                    label = "${decision.rule.group} · ${decision.rule.id.take(8)}",
                    action = if (wasBlocked) {
                        PrivacyRuleDecisionAction.Block
                    } else {
                        PrivacyRuleDecisionAction.Allow
                    },
                ),
            )
            if (wasBlocked) {
                pendingBlockedCounts.computeIfAbsent(tabId) { AtomicInteger() }
                    .incrementAndGet().also { host.protectionReport.noteBlocked(tabId, requestUrl) }
            }
            pendingPrivacyTabs += tabId
            scheduleBlockerFlush()
        }
    }

    private fun scheduleBlockerFlush() {
        if (blockerFlushScheduled.compareAndSet(false, true)) {
            host.postDelayed(blockerCountFlush, BLOCKER_COUNT_FLUSH_DELAY_MS)
        }
    }

    private fun flushPendingFilterHits(context: ProtectionRequestContext) {
        context.pendingFilterHits.forEach { (ruleId, count) ->
            val delta = count.getAndSet(0)
            if (delta > 0) {
                val index = host.filterRules.indexOfFirst { it.id == ruleId }
                if (context.isIncognito) {
                    host.filterBook.privateHits[ruleId] = (
                        host.filterBook.privateHits.getOrDefault(ruleId, 0).toLong() + delta
                        ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } else if (index >= 0) {
                    val current = host.filterRules[index]
                    host.filterRules[index] = current.copy(
                        hitCount = (current.hitCount.toLong() + delta)
                            .coerceAtMost(Int.MAX_VALUE.toLong())
                            .toInt(),
                    )
                }
            }
        }
        context.pendingFilterHits.entries.removeAll { (_, count) -> count.get() == 0 }
    }

    fun isSiteProtectionPaused(tabId: String, pageUrl: String?): Boolean {
        val context = protectionRequestContexts[tabId] ?: return false
        return isSiteProtectionPaused(tabId, context, pageUrl)
    }

    private fun isSiteProtectionPaused(
        tabId: String,
        context: ProtectionRequestContext,
        pageUrl: String?,
    ): Boolean {
        val pageHost = pageUrl?.let(PrivacyRequestSanitizer::webHost) ?: context.pageHost ?: return false
        if (SiteExceptionRules.isPaused(pageHost, temporarySiteExceptions[tabId].orEmpty())) {
            return true
        }
        return !context.isIncognito && SiteExceptionRules.isPaused(
            pageHost,
            permanentSiteExceptions[context.profileId].orEmpty(),
        )
    }

    private fun siteExceptionHostsForTab(tabId: String): Set<String> {
        val context = protectionRequestContexts[tabId] ?: return emptySet()
        val temporary = temporarySiteExceptions[tabId].orEmpty()
        return if (context.isIncognito) {
            temporary
        } else {
            temporary + permanentSiteExceptions[context.profileId].orEmpty()
        }
    }

    private fun sitePrivacyOverridesFor(tab: BrowserTab): Map<String, SitePrivacyOverrides> {
        val temporary = temporarySitePrivacyOverrides[tab.id].orEmpty()
        if (tab.isIncognito) return temporary
        val permanent = permanentSitePrivacyOverrides[tab.profileId].orEmpty()
        if (temporary.isEmpty()) return permanent
        return permanent + temporary
    }

    private fun isCookieBannerRemovalDisabled(tab: BrowserTab, hostName: String): Boolean =
        SitePrivacyOverrideRules.cookieBannerRemovalDisabled(
            overrides = sitePrivacyOverridesFor(tab)[hostName],
            bundledDefault = bundledSitePrivacyDefaults.cookieBannerRemovalDisabled(hostName),
        )

    private fun isForcedVerticalScrolling(tab: BrowserTab, hostName: String): Boolean =
        SitePrivacyOverrideRules.forceVerticalScrolling(
            overrides = sitePrivacyOverridesFor(tab)[hostName],
            bundledDefault = bundledSitePrivacyDefaults.forceVerticalScrolling(hostName),
        )

    private fun isPageZoomingForced(tab: BrowserTab, hostName: String): Boolean =
        SitePrivacyOverrideRules.forcePageZooming(sitePrivacyOverridesFor(tab)[hostName])

    fun isFederatedLoginCompatibilityEnabled(tabId: String, pageUrl: String?): Boolean {
        val tab = host.tab(tabId) ?: return false
        return isFederatedLoginCompatibilityEnabled(tab, pageUrl)
    }

    fun isFederatedLoginCompatibilityEnabled(tab: BrowserTab, pageUrl: String?): Boolean {
        val hostName = PrivacyRequestSanitizer.webHost(pageUrl ?: tab.url) ?: return false
        return SitePrivacyOverrideRules.thirdPartyLoginAllowed(sitePrivacyOverridesFor(tab)[hostName])
    }

    private fun isCaptchaCompatibilityEnabled(tab: BrowserTab, pageUrl: String?): Boolean {
        val hostName = PrivacyRequestSanitizer.webHost(pageUrl ?: tab.url) ?: return false
        return SitePrivacyOverrideRules.captchaCompatibilityAllowed(
            sitePrivacyOverridesFor(tab)[hostName],
        )
    }

    private companion object {
        val ANIMATION_POLICY_REVISIONS = AtomicLong(0L)
        val PRIVACY_SIGNAL_REVISIONS = AtomicLong(0L)
        const val BLOCKER_COUNT_FLUSH_DELAY_MS = 250L
        const val MAX_REPORTED_ALLOW_DECISIONS = 64
    }
}
