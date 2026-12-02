/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.sk2andy.materialbrowser.blocking.BlockerSettings
import dev.sk2andy.materialbrowser.blocking.BundledSitePrivacyDefaults
import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.blocking.CandyRuleAction
import dev.sk2andy.materialbrowser.blocking.CandyRuleKind
import dev.sk2andy.materialbrowser.blocking.FilterRuleBook
import dev.sk2andy.materialbrowser.blocking.PrivacyXRaySnapshot
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrides
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.HiddenDistractionsController
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.browser.PageDistractionsPort
import dev.sk2andy.materialbrowser.browser.PopupFilterDecision
import dev.sk2andy.materialbrowser.browser.PrivacySignalSettings
import dev.sk2andy.materialbrowser.browser.ProtectionReportController
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.data.AppearanceSettings
import dev.sk2andy.materialbrowser.data.DeveloperSettings
import dev.sk2andy.materialbrowser.data.HiddenDistractions
import dev.sk2andy.materialbrowser.data.HiddenDistractionsStorage
import dev.sk2andy.materialbrowser.data.ProtectionDay
import dev.sk2andy.materialbrowser.data.ProtectionDayTrackers
import dev.sk2andy.materialbrowser.data.ProtectionReportPersistence
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyProtectionCoordinatorTest {
    @Test
    fun `batched pendingBlockedCounts flush aggregates counts, report, snapshots, and rule hits`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://news.example/article")
        val privateTab = BrowserTab(
            id = "t-priv",
            lastAccessedAt = 2L,
            profileId = "default",
            isIncognito = true,
            url = "https://private.example/",
        )
        val rule = CandyRule(
            id = "rule-1",
            action = CandyRuleAction.Block,
            kind = CandyRuleKind.RequestHost,
            requestHost = "tracker.example",
        )
        harness.tabs += listOf(tab, privateTab)
        harness.filterRules += rule

        harness.coordinator.updateProtectionRequestContext(tab.id, tab.url)
        harness.coordinator.updateProtectionRequestContext(privateTab.id, privateTab.url)

        // Two built-in block events + one custom CandyRule block event on t1 -> schedules one delayed flush.
        harness.coordinator.onGeckoPrivacyEvent(
            tabId = tab.id,
            event = GeckoPrivacyEvent(
                requestUrl = "https://ads.example/a.js",
                pageUrl = tab.url,
                ruleId = null,
                wasBlocked = true,
                isBuiltIn = true,
                isCompatibilityObservation = false,
                source = "builtin",
            ),
            onPageSignalEvent = {},
        )
        harness.coordinator.onGeckoPrivacyEvent(
            tabId = tab.id,
            event = GeckoPrivacyEvent(
                requestUrl = "https://ads.example/b.js",
                pageUrl = tab.url,
                ruleId = null,
                wasBlocked = true,
                isBuiltIn = true,
                isCompatibilityObservation = false,
                source = "builtin",
            ),
            onPageSignalEvent = {},
        )
        harness.coordinator.onGeckoPrivacyEvent(
            tabId = tab.id,
            event = GeckoPrivacyEvent(
                requestUrl = "https://tracker.example/pixel",
                pageUrl = tab.url,
                ruleId = rule.id,
                wasBlocked = true,
                isBuiltIn = false,
                isCompatibilityObservation = false,
            ),
            onPageSignalEvent = {},
        )
        // Custom rule hit in private tab goes to filterBook.privateHits rather than saved hitCount.
        harness.coordinator.onGeckoPrivacyEvent(
            tabId = privateTab.id,
            event = GeckoPrivacyEvent(
                requestUrl = "https://tracker.example/p",
                pageUrl = privateTab.url,
                ruleId = rule.id,
                wasBlocked = true,
                isBuiltIn = false,
                isCompatibilityObservation = false,
            ),
            onPageSignalEvent = {},
        )

        // Before flush runs, tab blocked count has not yet ticked and only one delayed callback was scheduled.
        assertEquals(0, harness.currentTabBlockedCount(tab.id))
        assertEquals(1, harness.delayedCallbacks.size)

        harness.coordinator.flushBlockerCounts()

        assertEquals(3, harness.currentTabBlockedCount(tab.id))
        assertEquals(1, harness.currentTabBlockedCount(privateTab.id))
        assertEquals(3, harness.privacySnapshots[tab.id]?.totalBlocked)
        assertEquals(1, harness.filterRules.single().hitCount)
        assertEquals(1, harness.filterBook.privateHits[rule.id])
        // Protection report records regular tab blocks only, never private tabs.
        assertEquals(3, harness.protectionReport.week.total)
    }

    @Test
    fun `temporary and permanent per-site overrides respect profile, incognito, and sibling tabs`() {
        val harness = Harness()
        val tab1 = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "work", url = "https://shop.example/a")
        val tab2 = BrowserTab(id = "t2", lastAccessedAt = 2L, profileId = "work", url = "https://shop.example/b")
        val priv = BrowserTab(
            id = "tp",
            lastAccessedAt = 3L,
            profileId = "work",
            isIncognito = true,
            url = "https://shop.example/p",
        )
        val session1 = FakeSessionPort("t1")
        val session2 = FakeSessionPort("t2")
        val sessionP = FakeSessionPort("tp")
        harness.tabs += listOf(tab1, tab2, priv)
        harness.sessions["t1"] = session1
        harness.sessions["t2"] = session2
        harness.sessions["tp"] = sessionP

        // Temporary override (persistently = false) stays isolated to tab1 and does not save permanently.
        assertTrue(
            harness.coordinator.updateSitePrivacyOverrides(tabId = "t1", persistently = false) { current, _ ->
                current.copy(forceVerticalScrolling = true, fingerprintingProtectionDisabled = true)
            },
        )
        assertTrue(harness.savedOverridesHistory.isEmpty())
        assertTrue(harness.coordinator.siteProtectionState("t1").forceVerticalScrolling)
        assertFalse(harness.coordinator.siteProtectionState("t2").forceVerticalScrolling)
        assertEquals(setOf("shop.example"), harness.coordinator.fingerprintingExceptionHosts())
        assertEquals(setOf("shop.example"), harness.pushedFingerprintingExceptions.last())

        // Incognito tab override is always temporary even when persistently = true.
        assertTrue(
            harness.coordinator.updateSitePrivacyOverrides(tabId = "tp", persistently = true) { current, _ ->
                current.copy(forcePageZooming = true)
            },
        )
        assertTrue(harness.savedOverridesHistory.isEmpty())
        assertTrue(harness.coordinator.siteProtectionState("tp").forcePageZooming)
        assertFalse(harness.coordinator.siteProtectionState("t2").forcePageZooming)

        // Permanent override on regular tab saves, propagates to sibling tab2, and reloads resident sessions.
        assertTrue(harness.coordinator.setForceSafeArea("t1", true))
        assertEquals(1, harness.savedOverridesHistory.size)
        assertEquals(true, harness.savedOverridesHistory.last()["work"]?.get("shop.example")?.forceSafeArea)
        assertTrue(harness.coordinator.siteProtectionState("t2").forceSafeArea)

        // deleteProfileData cleans permanent exceptions & overrides for that profile.
        harness.coordinator.deleteProfileData("work")
        assertFalse(harness.coordinator.siteProtectionState("t2").forceSafeArea)
        assertEquals(emptyMap<String, Map<String, SitePrivacyOverrides>>(), harness.savedOverridesHistory.last())
    }

    @Test
    fun `privacySignalRevision and animationPolicyRevision bump and reload current sessions`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://site.example/page")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.navigationGenerations["t1"] = 7

        val initialSignalRev = harness.coordinator.privacySignalRevision
        val initialAnimRev = harness.coordinator.animationPolicyRevision

        // Identical settings do not bump revision.
        harness.coordinator.updatePrivacySignalSettings(harness.privacySignalSettings)
        assertEquals(initialSignalRev, harness.coordinator.privacySignalRevision)

        // Changed settings bump revision, update policy, and reload active HTTP session.
        val updatedSignals = PrivacySignalSettings(doNotTrackEnabled = false, globalPrivacyControlEnabled = false)
        harness.coordinator.updatePrivacySignalSettings(updatedSignals)
        assertTrue(harness.coordinator.privacySignalRevision > initialSignalRev)
        assertEquals(updatedSignals, harness.privacySignalSettings)
        assertEquals(listOf(false), harness.startupGpcUpdates)
        assertEquals(1, session.policyUpdates.size)
        assertEquals(listOf(BrowserEngineCommands.reload()), session.commands)

        // Bumping animation policy revision updates & reloads active HTTP session.
        val newAnimRev = harness.coordinator.bumpAnimationPolicyRevision()
        assertTrue(newAnimRev > initialAnimRev)
        assertEquals(newAnimRev, harness.coordinator.animationPolicyRevision)
        harness.coordinator.applyAnimationPolicyToActiveSessions()
        assertEquals(2, session.policyUpdates.size)
        assertEquals(2, session.commands.size)
    }

    @Test
    fun `buildPrivacyPolicy reflects revisions, exceptions, inline media, and non-gecko rules`() {
        val defaults = BundledSitePrivacyDefaults.parse(
            """
            # candy site privacy defaults v2
            cookie_banner_removal_disabled	banners.example
            force_vertical_scroll	scroll.example
            """.trimIndent(),
        )
        val harness = Harness(
            defaults = defaults,
            initialExceptions = mapOf("default" to setOf("paused.example")),
        )
        val regular = BrowserTab(id = "r1", lastAccessedAt = 1L, profileId = "default", url = "https://paused.example/home")
        val priv = BrowserTab(
            id = "p1",
            lastAccessedAt = 2L,
            profileId = "default",
            isIncognito = true,
            url = "https://banners.example/feed",
        )
        val rule = CandyRule(
            id = "r-block",
            action = CandyRuleAction.Block,
            kind = CandyRuleKind.RequestHost,
            requestHost = "ads.example",
        )
        harness.tabs += listOf(regular, priv)
        harness.selectedTabId = "r1"
        harness.filterRules += rule
        harness.developerSettings = DeveloperSettings(volaGeckoBlocker = false)

        val regularPolicy = requireNotNull(harness.coordinator.buildPrivacyPolicy("r1"))
        assertEquals("paused.example", regularPolicy.pageHost)
        assertTrue("paused.example" in regularPolicy.pausedHosts)
        assertEquals(harness.coordinator.privacySignalRevision, regularPolicy.privacySignalRevision)
        assertEquals(harness.coordinator.animationPolicyRevision, regularPolicy.animationPolicyRevision)
        assertTrue(regularPolicy.inlineMediaPlayerEnabled)
        assertFalse(regularPolicy.hideCookieConsent) // paused site disables cookie consent hiding
        assertTrue(regularPolicy.allowThirdPartyCookiesForSite)
        assertTrue(regularPolicy.candyRules.isEmpty()) // volaGeckoBlocker=false uses extension-owned ad filtering

        // When volaGeckoBlocker=true (default) or usesGeckoEngine=false, buildPrivacyPolicy attaches candyRules.
        harness.developerSettings = DeveloperSettings(volaGeckoBlocker = true)
        val geckoBlockerPolicy = requireNotNull(harness.coordinator.buildPrivacyPolicy("r1"))
        assertEquals(listOf(rule), geckoBlockerPolicy.candyRules)

        harness.usesGeckoEngine = false
        val webViewPrivatePolicy = requireNotNull(harness.coordinator.buildPrivacyPolicy("p1"))
        assertFalse(webViewPrivatePolicy.inlineMediaPlayerEnabled)
        assertTrue(webViewPrivatePolicy.cookieBannerRemovalDisabled)
        assertEquals(listOf(rule), webViewPrivatePolicy.candyRules)
        assertNotEquals(regularPolicy.topInsetPx, -1)
    }

    @Test
    fun `resetPrivacyXRay and clearPrivacyDataForTab reset counters, snapshots, and temporary state`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://example.org/")
        harness.tabs += tab
        harness.coordinator.updateProtectionRequestContext(tab.id, tab.url)
        harness.coordinator.temporarySiteExceptions[tab.id] = setOf("example.org")
        harness.coordinator.updateSitePrivacyOverrides(tab.id, persistently = false) { current, _ ->
            current.copy(forcePageZooming = true)
        }
        harness.coordinator.onGeckoPrivacyEvent(
            tabId = tab.id,
            event = GeckoPrivacyEvent(
                requestUrl = "https://tracker.example/x.js",
                pageUrl = tab.url,
                ruleId = null,
                wasBlocked = true,
                isBuiltIn = true,
                isCompatibilityObservation = false,
            ),
            onPageSignalEvent = {},
        )
        harness.coordinator.flushBlockerCounts()
        assertEquals(1, harness.currentTabBlockedCount(tab.id))
        assertNotNull(harness.privacySnapshots[tab.id])

        harness.coordinator.resetPrivacyXRay(tab.id)
        assertEquals(0, harness.currentTabBlockedCount(tab.id))
        assertNull(harness.privacySnapshots[tab.id])
        assertEquals(PrivacyXRaySnapshot.Empty, harness.coordinator.privacySnapshot(tab.id))

        harness.coordinator.clearPrivacyDataForTab(tab.id, clearTemporarySiteOverrides = true)
        assertNull(harness.coordinator.protectionContextOrNull(tab.id))
        assertFalse(harness.coordinator.siteProtectionState(tab.id).isPaused)
        assertFalse(harness.coordinator.siteProtectionState(tab.id).forcePageZooming)
    }

    private class Harness(
        defaults: BundledSitePrivacyDefaults = BundledSitePrivacyDefaults.Empty,
        initialExceptions: Map<String, Set<String>> = emptyMap(),
        initialOverrides: Map<String, Map<String, SitePrivacyOverrides>> = emptyMap(),
    ) {
        val tabs = mutableListOf<BrowserTab>()
        val sessions = mutableMapOf<String, FakeSessionPort>()
        val navigationGenerations = mutableMapOf<String, Int>()
        val blockedCounts = mutableMapOf<String, Int>()
        val filterRules = mutableListOf<CandyRule>()
        val privacySnapshots = mutableMapOf<String, PrivacyXRaySnapshot>()
        val delayedCallbacks = mutableListOf<Pair<Runnable, Long>>()
        val savedExceptionsHistory = mutableListOf<Map<String, Set<String>>>()
        val savedOverridesHistory = mutableListOf<Map<String, Map<String, SitePrivacyOverrides>>>()
        val pushedFingerprintingExceptions = mutableListOf<Set<String>>()
        val startupGpcUpdates = mutableListOf<Boolean>()

        var selectedTabId: String = "t1"
        var usesGeckoEngine: Boolean = true
        var workerSettings: BlockerSettings = BlockerSettings()
        var privacySignalSettings: PrivacySignalSettings = PrivacySignalSettings.Default
        var appearanceSettings: AppearanceSettings = AppearanceSettings()
        var developerSettings: DeveloperSettings = DeveloperSettings()

        val filterBook = FilterRuleBook(
            rules = filterRules,
            importedGroup = { "Imported" },
            subscriptionGroup = { "Subscriptions" },
            newId = { "id" },
            now = { 100L },
            onChanged = {},
        )

        val protectionReport = ProtectionReportController(
            store = object : ProtectionReportPersistence {
                override fun loadDays(): List<ProtectionDay> = emptyList()
                override fun loadTrackers(): Map<Long, ProtectionDayTrackers> = emptyMap()
                override fun saveDays(days: List<ProtectionDay>) = Unit
                override fun loadCardVisible(): Boolean = true
                override fun saveCardVisible(visible: Boolean) = Unit
            },
            host = object : ProtectionReportController.Host {
                override fun today(): Long = 10L
                override fun postDelayed(action: Runnable, delayMillis: Long) = Unit
                override fun removeCallbacks(action: Runnable) = Unit
            },
        )

        val hiddenDistractions = HiddenDistractionsController(
            storage = object : HiddenDistractionsStorage {
                override fun load(profileId: String): HiddenDistractions = HiddenDistractions()
                override fun save(profileId: String, state: HiddenDistractions) = Unit
                override fun delete(profileId: String) = Unit
                override fun clearAll() = Unit
            },
            host = object : HiddenDistractionsController.Host {},
            pageFor = { null },
            onChanged = {},
        )

        val host = object : PrivacyProtectionCoordinator.Host {
            override val isDestroyed: Boolean = false
            override val usesGeckoEngine: Boolean get() = this@Harness.usesGeckoEngine
            override val selectedTabId: String get() = this@Harness.selectedTabId
            override val selectedTab: BrowserTab get() = tab(selectedTabId) ?: tabs.first()
            override val tabs: List<BrowserTab> get() = this@Harness.tabs
            override val filterRules: MutableList<CandyRule> get() = this@Harness.filterRules
            override val privacySnapshots: MutableMap<String, PrivacyXRaySnapshot> get() = this@Harness.privacySnapshots
            override val workerSettings: BlockerSettings get() = this@Harness.workerSettings
            override val privacySignalSettings: PrivacySignalSettings get() = this@Harness.privacySignalSettings
            override val appearanceSettings: AppearanceSettings get() = this@Harness.appearanceSettings
            override val developerSettings: DeveloperSettings get() = this@Harness.developerSettings
            override val isScrollBarEnabled: Boolean = false
            override val isInlineMediaPlayerSupported: Boolean = true
            override val inlineMediaPlayerMode: InlineMediaPlayerMode = InlineMediaPlayerMode.Default
            override val filterBook: FilterRuleBook get() = this@Harness.filterBook
            override val protectionReport: ProtectionReportController get() = this@Harness.protectionReport
            override val hiddenDistractions: HiddenDistractionsController get() = this@Harness.hiddenDistractions

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { it.id == tabId }
            override fun pageUrl(tabId: String): String? = tab(tabId)?.url
            override fun navigationGeneration(tabId: String): Int? = navigationGenerations[tabId] ?: 1
            override fun isProfileProtected(profileId: String): Boolean = false
            override fun isSessionEphemeralTab(tabId: String): Boolean = false
            override fun isAlwaysBlockPopupsEnabled(tab: BrowserTab, pageUrl: String?): Boolean = false
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = sessions[tabId]
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort =
                sessions.getOrPut(tabId) { FakeSessionPort(tabId) }
            override fun activeEngineSessions(): Map<String, AndroidBrowserEngineSessionPort> = sessions
            override fun contentTopInsetPx(tabId: String): Int = 24
            override fun applyWindowInsetsForTab(tabId: String) = Unit
            override fun updateTabBlockedCount(tabId: String, blockedCount: Int) {
                blockedCounts[tabId] = blockedCount
            }
            override fun currentTabBlockedCount(tabId: String): Int = blockedCounts[tabId] ?: 0
            override fun isEngineRendererCurrent(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                navigationGeneration: Int?,
                requireSelected: Boolean,
            ): Boolean = sessions[tabId] === session &&
                navigationGenerations[tabId] == navigationGeneration &&
                (!requireSelected || selectedTabId == tabId)
            override fun supportsFingerprintingException(host: String): Boolean = true
            override fun updateFingerprintingExceptions(hosts: Set<String>) {
                pushedFingerprintingExceptions += hosts
            }
            override fun updateBlockerState(settings: BlockerSettings) {
                this@Harness.workerSettings = settings
            }
            override fun updatePrivacySignalState(settings: PrivacySignalSettings) {
                this@Harness.privacySignalSettings = settings
            }
            override fun updateStartupBlockThirdPartyCookies(blocked: Boolean) = Unit
            override fun updateStartupGlobalPrivacyControl(enabled: Boolean) {
                startupGpcUpdates += enabled
            }
            override fun savePermanentSiteExceptions(exceptions: Map<String, Set<String>>) {
                savedExceptionsHistory += exceptions
            }
            override fun saveSitePrivacyOverrides(overrides: Map<String, Map<String, SitePrivacyOverrides>>) {
                savedOverridesHistory += overrides
            }
            override fun refreshAuxiliaryPoliciesForBlocker() = Unit
            override fun refreshAuxiliaryPoliciesForPrivacySignals(revision: Long, isCurrentRevision: () -> Boolean) = Unit
            override fun builtinFilterRuleLabel(): String = "Built-in"
            override fun inlineMediaPlayerLabels(): InlineMediaPlayerLabels = InlineMediaPlayerLabels()
            override fun postToMainThread(task: () -> Unit) = task()
            override fun postDelayed(runnable: Runnable, delayMillis: Long) {
                delayedCallbacks += runnable to delayMillis
            }
            override fun removeCallbacks(runnable: Runnable) {
                delayedCallbacks.removeAll { it.first === runnable }
            }
        }

        val coordinator = PrivacyProtectionCoordinator(
            bundledSitePrivacyDefaults = defaults,
            decidePopup = { _, _ -> PopupFilterDecision.NoMatch },
            preloadPopupFilter = {},
            initialPermanentSiteExceptions = initialExceptions,
            initialPermanentSitePrivacyOverrides = initialOverrides,
            host = host,
        )

        fun currentTabBlockedCount(tabId: String): Int = blockedCounts[tabId] ?: 0
    }

    private class FakeSessionPort(override val tabId: String) : AndroidBrowserEngineSessionPort {
        val policyUpdates = mutableListOf<GeckoPrivacyPolicy>()
        val commands = mutableListOf<BrowserEngineCommand>()

        override fun execute(command: BrowserEngineCommand) {
            commands += command
        }
        override fun setActive(active: Boolean) = Unit
        override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit
        override fun setScrollListener(listener: BrowserEngineScrollListener?) = Unit
        override fun setContentTargetListener(listener: BrowserContentTargetListener?) = Unit
        override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) = Unit
        override fun setVideoAutoplayBlocked(blocked: Boolean) = Unit
        override fun setAudioMuted(muted: Boolean) = Unit
        override fun executeMediaCommand(command: GeckoMediaCommand) = Unit
        override fun seekMedia(positionMillis: Long) = Unit
        override fun goToHistoryIndex(index: Int) = Unit
        override fun historyUrlAtOffset(offset: Int): String? = null
        override fun extractPageForReader(onComplete: (String?) -> Unit) = onComplete(null)
        override fun updatePrivacyPolicy(
            policy: GeckoPrivacyPolicy,
            reloadOnCookiePermissionChange: Boolean,
            onReady: () -> Unit,
        ) {
            policyUpdates += policy
            onReady()
        }
        override fun createView(context: Context): View = throw UnsupportedOperationException()
        override fun awaitContentPresented(listener: () -> Unit) = Unit
        override fun releaseView(view: View) = Unit
        override fun capturePreview(
            targetWidthPx: Int,
            visibleViewHeightPx: Int,
            maximumTargetHeightPx: Int,
            onComplete: (Bitmap?) -> Unit,
        ): BrowserEnginePreviewCapture? = null
        override fun printPage(): Boolean = false
        override fun setDesktopMode(enabled: Boolean) = Unit
        override fun findInPage(query: String, forward: Boolean, onComplete: (GeckoFindResult?) -> Unit) =
            onComplete(null)
        override fun clearFindInPage() = Unit
    }
}
