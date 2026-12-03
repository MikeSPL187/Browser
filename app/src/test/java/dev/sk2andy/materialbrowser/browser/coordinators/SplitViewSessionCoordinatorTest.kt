/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.view.View
import android.widget.FrameLayout
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserContentFrame
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.EngineSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.data.GeckoSessionStateRepository
import dev.sk2andy.materialbrowser.data.GeckoSessionStateStore
import dev.sk2andy.materialbrowser.data.SessionStateRevisionCache
import dev.sk2andy.materialbrowser.data.TabWebViewStateAsyncCoordinator
import dev.sk2andy.materialbrowser.data.TabWebViewStateRepository
import dev.sk2andy.materialbrowser.data.TabWebViewStateStore
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitViewSessionCoordinatorTest {
    @Test
    fun `openSplitView, activateSplitCompanion, and restoreSplitView manage companionTabId`() {
        val harness = Harness()
        val t1 = BrowserTab(id = "t1", lastAccessedAt = 100L, url = "https://one.example/")
        val t2 = BrowserTab(id = "t2", lastAccessedAt = 200L, url = "https://two.example/")
        val t3 = BrowserTab(id = "t3", lastAccessedAt = 150L, url = "https://three.example/")
        harness.activeTabs += listOf(t1, t2, t3)
        harness.selectedTabId = "t1"
        val session2 = FakeSessionPort("t2")
        harness.sessions["t2"] = session2

        assertTrue(harness.coordinator.openSplitView())
        assertEquals("t2", harness.coordinator.splitView.companionTabId)
        assertEquals(listOf("t2" to 1L), harness.touchedTabs.map { it.first to 1L })

        harness.coordinator.activateSplitCompanion()
        assertEquals("t2", harness.selectedTabId)
        assertEquals("t1", harness.coordinator.splitView.companionTabId)

        // Closing split view deactivates the companion session if not selected.
        harness.selectedTabId = "t1"
        harness.coordinator.openSplitView("t2")
        harness.coordinator.splitView.close()
        assertNull(harness.coordinator.splitView.companionTabId)
        assertEquals(listOf(false), session2.activeChanges)

        // restoreSplitView ignores blank, missing, same-tab, or cross-kind private tab ids, and opens valid ones.
        val privateTab = BrowserTab(id = "priv", lastAccessedAt = 250L, isIncognito = true, url = "https://p.example/")
        harness.activeTabs += privateTab
        assertFalse(harness.coordinator.restoreSplitView(null))
        assertFalse(harness.coordinator.restoreSplitView("  "))
        assertFalse(harness.coordinator.restoreSplitView("missing"))
        assertFalse(harness.coordinator.restoreSplitView("t1"))
        assertFalse(harness.coordinator.restoreSplitView("priv"))
        assertTrue(harness.coordinator.restoreSplitView("t3"))
        assertEquals("t3", harness.coordinator.splitView.companionTabId)
    }

    @Test
    fun `protectedResidentTabIds protects selected, split companion, and extra protected tabs`() {
        val harness = Harness()
        harness.activeTabs += listOf(
            BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://a.example/"),
            BrowserTab(id = "t2", lastAccessedAt = 2L, url = "https://b.example/"),
            BrowserTab(id = "t3", lastAccessedAt = 3L, url = "https://c.example/"),
        )
        harness.selectedTabId = "t1"
        harness.extraProtected = setOf("pip-tab")
        harness.coordinator.openSplitView("t2")

        assertEquals(
            setOf("t1", "t2", "pip-tab"),
            harness.coordinator.protectedResidentTabIds(),
        )
    }

    @Test
    fun `trimResidentSessions evicts oldest unprotected sessions over limit and preserves split companion`() {
        val harness = Harness()
        val t1 = BrowserTab(id = "t1", lastAccessedAt = 10L, url = "https://a.example/")
        val t2 = BrowserTab(id = "t2", lastAccessedAt = 20L, url = "https://b.example/")
        val t3 = BrowserTab(id = "t3", lastAccessedAt = 30L, url = "https://c.example/")
        val t4 = BrowserTab(id = "t4", lastAccessedAt = 40L, url = "https://d.example/")
        harness.activeTabs += listOf(t1, t2, t3, t4)
        harness.selectedTabId = "t4"
        harness.residentTabLimit = 2
        listOf("t1", "t2", "t3", "t4").forEach { id ->
            harness.sessions[id] = FakeSessionPort(id)
            harness.nowMillis += 100L
            harness.coordinator.markAccessed(id)
        }
        // Protect t1 via Split View even though t1 is the oldest accessed.
        harness.coordinator.openSplitView("t1")

        harness.coordinator.trimResidentSessions()

        // Limit is 2, t4 (selected) and t1 (split companion) are protected, so t2 and t3 are evicted.
        assertEquals(setOf("t1", "t4"), harness.sessions.keys)
        assertEquals(listOf("t2", "t3"), harness.closedSessions)
        assertEquals(listOf("t2", "t3"), harness.stoppedLoadingTabs)
        assertEquals(1, harness.engineViewRevisionBumps)
    }

    @Test
    fun `persistEngineSessionState and restoreOrLoadSessionState handle Gecko and transient WebView states`() {
        val harness = Harness()
        val regular = BrowserTab(id = "reg-1", lastAccessedAt = 1L, profileId = "default", url = "https://example.org/")
        val incognito = BrowserTab(
            id = "priv-1",
            lastAccessedAt = 2L,
            profileId = "default",
            isIncognito = true,
            url = "https://secret.example/",
        )
        val blank = BrowserTab(id = "blank-1", lastAccessedAt = 3L, profileId = "default", url = BLANK_URL)
        val synced = BrowserTab(id = "sync-1", lastAccessedAt = 4L, profileId = "synced", url = "https://sync.example/")
        harness.activeTabs += listOf(regular, incognito, blank, synced)
        harness.syncedProfiles += "synced"

        val geckoSession = FakeSessionPort("reg-1", encodedSnapshot = "gecko-state-payload")
        harness.sessions["reg-1"] = geckoSession
        harness.coordinator.persistEngineSessionState("reg-1", geckoSession)

        // Cached Gecko snapshot is populated and restoration succeeds without disk I/O.
        assertEquals("gecko-state-payload", harness.geckoRepo.peekCached("reg-1")?.encodedState)
        assertEquals(1, harness.geckoExecutor.pendingCount())

        val restoringSession = FakeSessionPort("reg-1")
        var restoredOutcome: Boolean? = null
        harness.coordinator.restoreOrLoadSessionState(
            tab = regular,
            canRestorePersisted = true,
            replacesInitialAmpUrl = false,
            session = restoringSession,
            canApplyAsync = { true },
            onComplete = { restoredOutcome = it },
        )
        assertEquals(true, restoredOutcome)
        assertEquals(listOf("gecko-state-payload"), restoringSession.restoredEncodedStates)

        // Incognito, blank, and synced tabs delete persisted state instead of saving (1 prior + 4 new = 5).
        harness.coordinator.persistEngineSessionState("reg-1", geckoSession)
        harness.coordinator.persistEngineSessionState("priv-1", FakeSessionPort("priv-1", encodedSnapshot = "x"))
        harness.coordinator.persistEngineSessionState("blank-1", FakeSessionPort("blank-1", encodedSnapshot = "x"))
        harness.coordinator.persistEngineSessionState("sync-1", FakeSessionPort("sync-1", encodedSnapshot = "x"))
        assertEquals(5, harness.geckoExecutor.pendingCount())
        assertEquals(3, harness.webViewExecutor.pendingCount())

        // Clearing deletes cached Gecko snapshots and schedules repository clears.
        harness.coordinator.clearPersistedStates()
        assertNull(harness.geckoRepo.peekCached("reg-1"))
        assertTrue(harness.coordinator.flushGeckoStates())
        assertTrue(harness.coordinator.flushWebViewStates())

        // System WebView transient appearance recreation preserves Bundle in memory and restores it.
        harness.usesGeckoEngine = false
        harness.restoreTransientOnEnsure = true
        val bundle = allocateStub(Bundle::class.java)
        val wvSession = FakeSessionPort("reg-1", transientBundle = bundle)
        harness.sessions["reg-1"] = wvSession
        harness.coordinator.recreateSystemWebViewSessionsForAppearance()
        assertEquals(listOf("reg-1"), harness.closedSessions)
        assertTrue("reg-1" in harness.ensuredSessions)
        assertEquals(listOf(true), harness.transientRestoreOutcomes)
        val recreatedSession = requireNotNull(harness.sessions["reg-1"])
        assertEquals(1, recreatedSession.restoredBundles.size)
        assertTrue(recreatedSession.restoredBundles.single() === bundle)

        val wvRestoring = FakeSessionPort("reg-1")
        var wvRestored: Boolean? = null
        harness.coordinator.restoreOrLoadSessionState(
            tab = regular,
            canRestorePersisted = false,
            replacesInitialAmpUrl = false,
            session = wvRestoring,
            canApplyAsync = { true },
            onComplete = { wvRestored = it },
        )
        // recreateSystemWebViewSessionsForAppearance clears transientEngineSessionStates in finally block after reload.
        assertEquals(false, wvRestored)
    }

    @Test
    fun `updateSplitCompanionFrame and onDestroy clean up state`() {
        val harness = Harness()
        val frame = BrowserContentFrame(leftPx = 1, topPx = 2, rightPx = 3, bottomPx = 4)
        harness.coordinator.updateSplitCompanionFrame(frame)
        assertEquals(frame, harness.coordinator.splitCompanionFrame)
        assertEquals(1, harness.windowInsetsDispatches)

        // Same frame does not re-dispatch.
        harness.coordinator.updateSplitCompanionFrame(frame)
        assertEquals(1, harness.windowInsetsDispatches)

        harness.coordinator.markAccessed("t1")
        harness.coordinator.onStart()
        harness.coordinator.onStop()
        harness.coordinator.onDestroy()
        assertNull(harness.coordinator.splitCompanionContainer)
    }

    private class Harness {
        val activeTabs = mutableListOf<BrowserTab>()
        val sessions = mutableMapOf<String, FakeSessionPort>()
        val syncedProfiles = mutableSetOf<String>()
        val touchedTabs = mutableListOf<Pair<String, Long>>()
        val closedSessions = mutableListOf<String>()
        val ensuredSessions = mutableListOf<String>()
        val stoppedLoadingTabs = mutableListOf<String>()
        var extraProtected = emptySet<String>()
        var selectedTabId = ""
        var usesGeckoEngine = true
        var restoreTransientOnEnsure = false
        val transientRestoreOutcomes = mutableListOf<Boolean>()
        var residentTabLimit = 4
        var engineViewRevisionBumps = 0
        var windowInsetsDispatches = 0
        var nowMillis = 0L

        val geckoExecutor = RecordingExecutor()
        val webViewExecutor = RecordingExecutor()
        val geckoRepo = createGeckoRepo(geckoExecutor)
        val webViewRepo = createWebViewRepo(webViewExecutor)

        val host: SplitViewSessionCoordinator.Host = object : SplitViewSessionCoordinator.Host {
            override val isDestroyed: Boolean = false
            override val usesGeckoEngine: Boolean get() = this@Harness.usesGeckoEngine
            override val isActivityResumed: Boolean = true
            override val browsingDataClearPending: Boolean = false
            override val isActiveProfileLocked: Boolean = false
            override val selectedTabId: String get() = this@Harness.selectedTabId
            override val activeTabs: List<BrowserTab> get() = this@Harness.activeTabs
            override val residentTabLimit: Int get() = this@Harness.residentTabLimit
            override val activeEngineSessionIds: Set<String> get() = this@Harness.sessions.keys

            override fun tab(tabId: String): BrowserTab? = activeTabs.firstOrNull { it.id == tabId }
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = sessions[tabId]
            override fun isSyncedProfile(profileId: String): Boolean = profileId in syncedProfiles
            override fun isSessionEphemeralTab(tabId: String): Boolean = false
            override fun isTabHiddenByPrivateLock(tab: BrowserTab?): Boolean = false
            override fun selectTab(tabId: String) {
                this@Harness.selectedTabId = tabId
            }
            override fun touchTab(tabId: String, nowMillis: Long) {
                touchedTabs += tabId to nowMillis
            }
            override fun detachBrowserEngineView(container: FrameLayout) = Unit
            override fun attachSplitCompanionGeckoView(
                container: FrameLayout,
                onContentPresented: (String) -> Unit,
            ): View? = null
            override fun dispatchWindowInsets() {
                windowInsetsDispatches++
            }
            override fun closeEngineSession(tabId: String) {
                sessions.remove(tabId)
                closedSessions += tabId
            }
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort {
                ensuredSessions += tabId
                val session = sessions.getOrPut(tabId) { FakeSessionPort(tabId) }
                if (restoreTransientOnEnsure) {
                    tab(tabId)?.let { currentTab ->
                        coordinator.restoreOrLoadSessionState(
                            tab = currentTab,
                            canRestorePersisted = false,
                            replacesInitialAmpUrl = false,
                            session = session,
                            canApplyAsync = { true },
                            onComplete = { restored -> transientRestoreOutcomes += restored },
                        )
                    }
                }
                return session
            }
            override fun markTabStoppedLoading(tabId: String) {
                stoppedLoadingTabs += tabId
            }
            override fun bumpEngineViewRevision() {
                engineViewRevisionBumps++
            }
            override fun extraProtectedResidentTabIds(): Set<String> = extraProtected
            override fun postToMainThread(task: () -> Unit) = task()
            override fun postDelayed(task: Runnable, delayMillis: Long) = Unit
            override fun removeCallbacks(task: Runnable) = Unit
        }

        val coordinator: SplitViewSessionCoordinator = SplitViewSessionCoordinator(
            appContext = allocateStub(StubContext::class.java),
            host = host,
            geckoSessionStateStore = geckoRepo,
            webViewStateRepository = webViewRepo,
            nowElapsedRealtime = { nowMillis },
        )
    }

    private class RecordingExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            // If command is an awaitIdle latch (triggered by flush()), run only the latch task?
            // No, we simply track non-flush tasks and run awaitIdle latches immediately!
            if (command.javaClass.name.contains("RepositoryFlush")) {
                command.run()
            } else {
                tasks.addLast(command)
            }
        }

        fun pendingCount(): Int = tasks.size
    }

    private class FakeSessionPort(
        override val tabId: String,
        private val encodedSnapshot: String? = null,
        private val transientBundle: Bundle? = null,
    ) : AndroidBrowserEngineSessionPort {
        val activeChanges = mutableListOf<Boolean>()
        val restoredEncodedStates = mutableListOf<String>()
        val restoredBundles = mutableListOf<Bundle>()

        override fun execute(command: BrowserEngineCommand) = Unit
        override fun setActive(active: Boolean) {
            activeChanges += active
        }
        override fun captureSessionState(transient: Boolean): EngineSessionState? = when {
            transient && transientBundle != null ->
                EngineSessionState.PlatformBundle(bundle = transientBundle, transient = true)
            encodedSnapshot != null -> EngineSessionState.Encoded(encodedSnapshot)
            else -> null
        }

        override fun restoreEngineSessionState(state: EngineSessionState): Boolean = when (state) {
            is EngineSessionState.Encoded -> {
                restoredEncodedStates += state.payload
                true
            }
            is EngineSessionState.PlatformBundle -> {
                restoredBundles += state.bundle
                true
            }
        }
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
        ) = onReady()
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

    private open class StubContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private open class StubHandler : Handler()

    private companion object {
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            @Suppress("UNCHECKED_CAST")
            return allocate.invoke(unsafe, clazz) as T
        }

        fun setField(target: Any, name: String, value: Any?) {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            field.set(target, value)
        }

        fun createGeckoRepo(executor: Executor): GeckoSessionStateRepository {
            val repo = allocateStub(GeckoSessionStateRepository::class.java)
            setField(repo, "executor", executor)
            setField(repo, "store", allocateStub(GeckoSessionStateStore::class.java))
            setField(repo, "mainHandler", allocateStub(StubHandler::class.java))
            setField(repo, "cache", SessionStateRevisionCache<Any>())
            return repo
        }

        fun createWebViewRepo(executor: Executor): TabWebViewStateRepository {
            val repo = allocateStub(TabWebViewStateRepository::class.java)
            val store = allocateStub(TabWebViewStateStore::class.java)
            val mainHandler = allocateStub(StubHandler::class.java)
            setField(repo, "store", store)
            setField(repo, "mainHandler", mainHandler)
            setField(
                repo,
                "coordinator",
                TabWebViewStateAsyncCoordinator<Bundle>(
                    loadState = store::load,
                    saveState = { tabId, state -> store.save(tabId, state) },
                    deleteState = store::delete,
                    pruneStates = store::prune,
                    clearStates = store::clear,
                    executor = executor,
                    postToMain = { action -> mainHandler.post(action) },
                ),
            )
            return repo
        }
    }
}
