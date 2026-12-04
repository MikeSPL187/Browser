package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.blocking.CandyRuleAction
import dev.sk2andy.materialbrowser.blocking.CandyRuleKind
import dev.sk2andy.materialbrowser.browser.engine.BrowserWebContentColorScheme
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParseResult
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.data.HistoryEntry
import dev.sk2andy.materialbrowser.data.SnoozedTab
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserStartupCoordinatorTest {
    @Test
    fun `background loads trace expected startup sections and prune only active gecko engine`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        val tracer = RecordingTracer()
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { false },
            tracer = tracer,
        )

        var appliedRules: List<CandyRule>? = null
        var appliedSnoozed: List<SnoozedTab>? = null
        var appliedHistory: List<HistoryEntry>? = null
        var geckoPruned = false
        var webViewPruned = false
        var settled = false

        val expectedRule = sampleRule("rule-1")
        val expectedSnoozed = sampleSnoozed("snoozed-1")
        val expectedHistory = HistoryEntry("https://example.com/", "Example", 10L)

        coordinator.startBackgroundLoads(
            usesGeckoEngine = true,
            loadFilterRules = { listOf(expectedRule) },
            applyFilterRules = { appliedRules = it },
            loadSnoozedTabs = { listOf(expectedSnoozed) },
            applySnoozedTabs = { appliedSnoozed = it },
            pruneGeckoSessionStates = { geckoPruned = true },
            pruneWebViewSessionStates = { webViewPruned = true },
            onSnoozedSettled = { settled = true },
            loadHistory = { listOf(expectedHistory) },
            applyHistory = { appliedHistory = it },
        )

        assertFalse(coordinator.canPersistFilterRulesOnDestroy())
        assertEquals(0, main.pendingCount())
        background.drainAll()
        assertEquals(
            listOf("LoadFilterRules", "LoadSnoozedTabs", "LoadHistory"),
            tracer.sections,
        )

        main.drainAll()
        assertTrue(coordinator.canPersistFilterRulesOnDestroy())
        assertTrue(coordinator.isHistoryApplied)
        assertEquals(listOf(expectedRule), appliedRules)
        assertEquals(listOf(expectedSnoozed), appliedSnoozed)
        assertEquals(listOf(expectedHistory), appliedHistory)
        assertTrue(geckoPruned)
        assertFalse(webViewPruned)
        assertTrue(settled)
    }

    @Test
    fun `system webview startup prunes only webview session states`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        var geckoPruned = false
        var webViewPruned = false

        coordinator.startBackgroundLoads(
            usesGeckoEngine = false,
            loadFilterRules = ::emptyList,
            applyFilterRules = {},
            loadSnoozedTabs = ::emptyList,
            applySnoozedTabs = {},
            pruneGeckoSessionStates = { geckoPruned = true },
            pruneWebViewSessionStates = { webViewPruned = true },
            onSnoozedSettled = {},
            loadHistory = ::emptyList,
            applyHistory = {},
        )

        background.drainAll()
        main.drainAll()

        assertFalse(geckoPruned)
        assertTrue(webViewPruned)
    }

    @Test
    fun `concurrent mutations in first 200ms prevent stale async overwrite`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )

        val liveRules = mutableListOf<CandyRule>()
        val liveSnoozed = mutableListOf<SnoozedTab>()
        val liveHistory = mutableListOf<HistoryEntry>()
        var settledCount = 0

        coordinator.startBackgroundLoads(
            usesGeckoEngine = true,
            loadFilterRules = { listOf(sampleRule("stale-rule")) },
            applyFilterRules = { liveRules += it },
            loadSnoozedTabs = { listOf(sampleSnoozed("stale-snooze")) },
            applySnoozedTabs = { liveSnoozed += it },
            pruneGeckoSessionStates = {},
            pruneWebViewSessionStates = {},
            onSnoozedSettled = { settledCount++ },
            loadHistory = { listOf(HistoryEntry("https://stale.example/", "Stale", 1L)) },
            applyHistory = { liveHistory += it },
        )

        // Concurrent user actions before background tasks complete and post to main thread:
        val userRule = sampleRule("user-rule")
        liveRules += userRule
        coordinator.markFilterRulesMutated()

        val userSnoozed = sampleSnoozed("user-snoozed")
        liveSnoozed += userSnoozed
        coordinator.markSnoozedTabsMutated()

        val userHistory = HistoryEntry("https://user.example/", "User", 2L)
        liveHistory += userHistory
        coordinator.markHistoryMutated()

        background.drainAll()
        main.drainAll()

        assertEquals(listOf(userRule), liveRules)
        assertEquals(listOf(userSnoozed), liveSnoozed)
        assertEquals(listOf(userHistory), liveHistory)
        assertEquals(1, settledCount)
    }

    @Test
    fun `ensureHistoryApplied synchronously satisfies demand and blocks stale async apply`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        val liveHistory = mutableListOf<HistoryEntry>()
        val stale = HistoryEntry("https://stale.example/", "Stale", 1L)
        val demandLoaded = HistoryEntry("https://fresh.example/", "Fresh", 2L)

        coordinator.startBackgroundLoads(
            usesGeckoEngine = true,
            loadFilterRules = ::emptyList,
            applyFilterRules = {},
            loadSnoozedTabs = ::emptyList,
            applySnoozedTabs = {},
            pruneGeckoSessionStates = {},
            pruneWebViewSessionStates = {},
            onSnoozedSettled = {},
            loadHistory = { listOf(stale) },
            applyHistory = { liveHistory += it },
        )

        coordinator.ensureHistoryApplied(
            loadHistory = { listOf(demandLoaded) },
            applyHistory = { liveHistory += it },
        )
        assertTrue(coordinator.isHistoryApplied)
        assertEquals(listOf(demandLoaded), liveHistory)

        background.drainAll()
        main.drainAll()
        assertEquals(listOf(demandLoaded), liveHistory)
    }

    @Test
    fun `engine policies buffer before engine init and replay latest values when attached`() {
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = QueuedExecutor(),
            postToMainThread = { it() },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        val script = sampleUserScript("topping-1")

        coordinator.seedInitialEnginePolicies(
            blockThirdPartyCookies = true,
            webRtcProtectionMode = WebRtcProtectionMode.Default,
            dnsOverHttpsSettings = DnsOverHttpsSettings(DnsOverHttpsProvider.System),
            httpsOnlyMode = HttpsOnlyMode.Always,
            globalPrivacyControlEnabled = true,
            fingerprintingExceptions = setOf("initial.example"),
            webContentColorScheme = BrowserWebContentColorScheme.System,
            forceDarkWebsites = false,
            webContentFontSizeFactor = 1.0f,
        )

        // Mutate several policies before first frame / engine creation:
        coordinator.updateBlockThirdPartyCookies(false)
        coordinator.updateWebRtcProtectionMode(WebRtcProtectionMode.Block)
        val updatedDoh = DnsOverHttpsSettings(DnsOverHttpsProvider.Quad9)
        coordinator.updateDnsOverHttpsSettings(updatedDoh)
        coordinator.updateHttpsOnlyMode(HttpsOnlyMode.PrivateTabs)
        coordinator.updateGlobalPrivacyControl(false)
        coordinator.updateFingerprintingProtectionExceptions(setOf("updated.example"))
        coordinator.updateWebContentAppearance(BrowserWebContentColorScheme.Dark, forceDarkWebsites = true)
        coordinator.updateWebContentFontSizeFactor(1.35f)
        coordinator.updateUserScripts(listOf(script))
        assertFalse(coordinator.isEngineAttached)

        val target = RecordingEnginePolicyTarget()
        coordinator.attachEngine(target)

        assertTrue(coordinator.isEngineAttached)
        assertEquals(false, target.recordedBlockThirdPartyCookies)
        assertEquals(WebRtcProtectionMode.Block, target.recordedWebRtcProtectionMode)
        assertEquals(updatedDoh, target.recordedDnsOverHttpsSettings)
        assertEquals(HttpsOnlyMode.PrivateTabs, target.recordedHttpsOnlyMode)
        assertEquals(false, target.recordedGlobalPrivacyControlEnabled)
        assertEquals(setOf("updated.example"), target.recordedFingerprintingExceptions)
        assertEquals(BrowserWebContentColorScheme.Dark, target.recordedWebContentColorScheme)
        assertEquals(true, target.recordedForceDarkWebsites)
        assertEquals(1.35f, target.recordedWebContentFontSizeFactor!!, 0.001f)
        assertEquals(listOf(script), target.recordedReconciledScripts)

        // Post-attach updates forward immediately:
        coordinator.updateHttpsOnlyMode(HttpsOnlyMode.Off)
        assertEquals(HttpsOnlyMode.Off, target.recordedHttpsOnlyMode)
    }

    @Test
    fun `passkeys policy replays on attach and updates attached engine live`() {
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = QueuedExecutor(),
            postToMainThread = { it() },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        coordinator.seedInitialEnginePolicies(
            blockThirdPartyCookies = true,
            passkeysEnabled = true,
            webRtcProtectionMode = WebRtcProtectionMode.Default,
            dnsOverHttpsSettings = DnsOverHttpsSettings(),
            httpsOnlyMode = HttpsOnlyMode.Default,
            globalPrivacyControlEnabled = true,
            fingerprintingExceptions = emptySet(),
            webContentColorScheme = BrowserWebContentColorScheme.System,
            forceDarkWebsites = false,
            webContentFontSizeFactor = 1f,
        )
        val target = RecordingEnginePolicyTarget()
        coordinator.attachEngine(target)
        assertEquals(true, target.recordedPasskeysEnabled)

        coordinator.updatePasskeysEnabled(false)
        assertEquals(false, target.recordedPasskeysEnabled)
    }

    @Test
    fun `onFirstFrameRendered is idempotent and destroyed guard drops callbacks`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        var destroyed = false
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { destroyed },
            tracer = RecordingTracer(),
        )

        var persistCount = 0
        var engineInitCount = 0
        coordinator.onFirstFrameRendered(
            flushPersist = { persistCount++ },
            ensureEngineInitialized = { engineInitCount++ },
        )
        coordinator.onFirstFrameRendered(
            flushPersist = { persistCount++ },
            ensureEngineInitialized = { engineInitCount++ },
        )
        assertEquals(1, persistCount)
        assertEquals(1, engineInitCount)

        // Now verify destroyed guard drops pending background results and attachEngine:
        var appliedAfterDestroy = false
        coordinator.startBackgroundLoads(
            usesGeckoEngine = true,
            loadFilterRules = { listOf(sampleRule("r")) },
            applyFilterRules = { appliedAfterDestroy = true },
            loadSnoozedTabs = { listOf(sampleSnoozed("s")) },
            applySnoozedTabs = { appliedAfterDestroy = true },
            pruneGeckoSessionStates = { appliedAfterDestroy = true },
            pruneWebViewSessionStates = { appliedAfterDestroy = true },
            onSnoozedSettled = { appliedAfterDestroy = true },
            loadHistory = { listOf(HistoryEntry("https://a.example/", "A", 1L)) },
            applyHistory = { appliedAfterDestroy = true },
        )
        background.drainAll()
        destroyed = true
        main.drainAll()
        assertFalse(appliedAfterDestroy)
        assertFalse(coordinator.canPersistFilterRulesOnDestroy())

        val target = RecordingEnginePolicyTarget()
        coordinator.attachEngine(target)
        assertFalse(coordinator.isEngineAttached)
        assertNull(target.recordedBlockThirdPartyCookies)
    }

    @Test
    fun `markPersisted suppresses redundant deferred persist on first frame`() {
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = QueuedExecutor(),
            postToMainThread = { it() },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        coordinator.markPersisted()

        var persistCount = 0
        var engineInitCount = 0
        coordinator.onFirstFrameRendered(
            flushPersist = { persistCount++ },
            ensureEngineInitialized = { engineInitCount++ },
        )

        assertEquals(0, persistCount)
        assertEquals(1, engineInitCount)
    }

    @Test
    fun `resume snooze maintenance stays blocked until snoozed tabs settle and deferred prune completes`() {
        val background = QueuedExecutor()
        val main = QueuedExecutor()
        val coordinator = BrowserStartupCoordinator(
            backgroundExecutor = background,
            postToMainThread = { task -> main.execute(task) },
            isDestroyed = { false },
            tracer = RecordingTracer(),
        )
        var deferredStalePrunePending = true
        val liveSnoozed = mutableListOf<SnoozedTab>()

        assertFalse(coordinator.shouldRunResumeSnoozeMaintenance(deferredStalePrunePending))
        assertFalse(coordinator.shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending = false))

        coordinator.startBackgroundLoads(
            usesGeckoEngine = true,
            loadFilterRules = ::emptyList,
            applyFilterRules = {},
            loadSnoozedTabs = { listOf(sampleSnoozed("persisted-snoozed")) },
            applySnoozedTabs = { liveSnoozed += it },
            pruneGeckoSessionStates = {},
            pruneWebViewSessionStates = {},
            onSnoozedSettled = {
                assertTrue(coordinator.shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending = false))
                deferredStalePrunePending = false
            },
            loadHistory = ::emptyList,
            applyHistory = {},
        )

        // Even if background task runs or user mutates snoozed tabs, onResume must not prune before main-thread settle:
        background.drainAll()
        coordinator.markSnoozedTabsMutated()
        assertFalse(coordinator.shouldRunResumeSnoozeMaintenance(deferredStalePrunePending))
        assertFalse(coordinator.shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending = false))

        main.drainAll()
        assertTrue(liveSnoozed.isEmpty())
        assertTrue(coordinator.shouldRunResumeSnoozeMaintenance(deferredStalePrunePending))
        assertFalse(coordinator.shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending = true))
    }

    @Test
    fun `snooze callback delegates to background until snoozed tabs settle`() {
        var retried = 0
        var restored = 0
        val handledResults = mutableListOf<Boolean>()

        SnoozeCallbackRules.dispatch(
            destroyed = false,
            browsingDataClearPending = false,
            shouldRunResumeSnoozeMaintenance = false,
            onRetryLater = { retried++ },
            onHandleRestore = { restored++ },
            onHandled = { handledResults += it },
        )
        SnoozeCallbackRules.dispatch(
            destroyed = false,
            browsingDataClearPending = true,
            shouldRunResumeSnoozeMaintenance = false,
            onRetryLater = { retried++ },
            onHandleRestore = { restored++ },
            onHandled = { handledResults += it },
        )
        SnoozeCallbackRules.dispatch(
            destroyed = false,
            browsingDataClearPending = false,
            shouldRunResumeSnoozeMaintenance = true,
            onRetryLater = { retried++ },
            onHandleRestore = { restored++ },
            onHandled = { handledResults += it },
        )
        SnoozeCallbackRules.dispatch(
            destroyed = true,
            browsingDataClearPending = false,
            shouldRunResumeSnoozeMaintenance = true,
            onRetryLater = { retried++ },
            onHandleRestore = { restored++ },
            onHandled = { handledResults += it },
        )

        assertEquals(1, retried)
        assertEquals(1, restored)
        assertEquals(listOf(false, true, true, false), handledResults)
    }

    private fun sampleRule(id: String) = CandyRule(
        id = id,
        action = CandyRuleAction.Block,
        kind = CandyRuleKind.RequestHost,
        requestHost = "$id.example",
    )

    private fun sampleSnoozed(id: String) = SnoozedTab(
        tab = BrowserTab(
            id = id,
            lastAccessedAt = 1L,
            url = "https://example.com/$id",
        ),
        wakeAtMillis = 10_000L,
        createdAtMillis = 1L,
    )

    private fun sampleUserScript(id: String): UserScript {
        val source = """
            // ==UserScript==
            // @name $id
            // @match https://example.com/*
            // ==/UserScript==
            console.log('$id');
        """.trimIndent()
        return (UserScriptParser.parse(id = id, source = source) as UserScriptParseResult.Accepted).script
    }

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun pendingCount(): Int = tasks.size

        fun drainAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeFirst().run()
            }
        }
    }

    private class RecordingTracer : StartupSectionTracer {
        val sections = mutableListOf<String>()

        override fun <T> section(name: String, block: () -> T): T {
            sections += name
            return block()
        }
    }

    private class RecordingEnginePolicyTarget : EnginePolicyTarget {
        var recordedBlockThirdPartyCookies: Boolean? = null
        var recordedPasskeysEnabled: Boolean? = null
        var recordedWebRtcProtectionMode: WebRtcProtectionMode? = null
        var recordedDnsOverHttpsSettings: DnsOverHttpsSettings? = null
        var recordedHttpsOnlyMode: HttpsOnlyMode? = null
        var recordedGlobalPrivacyControlEnabled: Boolean? = null
        var recordedFingerprintingExceptions: Set<String>? = null
        var recordedWebContentColorScheme: BrowserWebContentColorScheme? = null
        var recordedForceDarkWebsites: Boolean? = null
        var recordedWebContentFontSizeFactor: Float? = null
        var recordedReconciledScripts: List<UserScript>? = null

        override fun setBlockThirdPartyCookies(blocked: Boolean) {
            recordedBlockThirdPartyCookies = blocked
        }

        override fun setPasskeysEnabled(enabled: Boolean) {
            recordedPasskeysEnabled = enabled
        }

        override fun setWebRtcProtectionMode(mode: WebRtcProtectionMode) {
            recordedWebRtcProtectionMode = mode
        }

        override fun setDnsOverHttpsSettings(settings: DnsOverHttpsSettings) {
            recordedDnsOverHttpsSettings = settings
        }

        override fun setHttpsOnlyMode(mode: HttpsOnlyMode) {
            recordedHttpsOnlyMode = mode
        }

        override fun setGlobalPrivacyControl(enabled: Boolean) {
            recordedGlobalPrivacyControlEnabled = enabled
        }

        override fun setFingerprintingProtectionExceptions(hosts: Set<String>) {
            recordedFingerprintingExceptions = hosts
        }

        override fun setWebContentColorScheme(colorScheme: BrowserWebContentColorScheme) {
            recordedWebContentColorScheme = colorScheme
        }

        override fun setForceDarkWebsites(enabled: Boolean) {
            recordedForceDarkWebsites = enabled
        }

        override fun setWebContentFontSizeFactor(factor: Float) {
            recordedWebContentFontSizeFactor = factor
        }

        override fun reconcileToppings(scripts: List<UserScript>) {
            recordedReconciledScripts = scripts
        }
    }
}
