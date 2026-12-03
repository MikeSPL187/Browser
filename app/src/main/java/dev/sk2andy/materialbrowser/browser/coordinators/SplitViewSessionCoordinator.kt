/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserContentFrame
import dev.sk2andy.materialbrowser.browser.BrowserSessionIdleUnload
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.SplitViewController
import dev.sk2andy.materialbrowser.browser.SplitViewRules
import dev.sk2andy.materialbrowser.browser.TabSessionStateRestorer
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.EngineSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateSnapshotRules
import dev.sk2andy.materialbrowser.data.GeckoSessionStateRepository
import dev.sk2andy.materialbrowser.data.TabWebViewStateRepository

/**
 * Coordinates Split View companion pane state, resident engine session eviction/protection,
 * and persisted engine session state snapshots (GeckoView & System WebView).
 */
internal class SplitViewSessionCoordinator(
    appContext: Context,
    private val host: Host,
    private val geckoSessionStateStore: GeckoSessionStateRepository =
        GeckoSessionStateRepository.get(appContext),
    private val webViewStateRepository: TabWebViewStateRepository =
        TabWebViewStateRepository.get(appContext),
    nowElapsedRealtime: () -> Long,
) {
    interface Host {
        val isDestroyed: Boolean
        val usesGeckoEngine: Boolean
        val isActivityResumed: Boolean
        val browsingDataClearPending: Boolean
        val isActiveProfileLocked: Boolean
        val selectedTabId: String
        val activeTabs: List<BrowserTab>
        val residentTabLimit: Int
        val activeEngineSessionIds: Set<String>

        fun tab(tabId: String): BrowserTab?
        fun engineSession(tabId: String): AndroidBrowserEngineSessionPort?
        fun isSyncedProfile(profileId: String): Boolean
        fun isSessionEphemeralTab(tabId: String): Boolean
        fun isTabHiddenByPrivateLock(tab: BrowserTab?): Boolean
        fun selectTab(tabId: String)
        fun touchTab(tabId: String, nowMillis: Long)
        fun detachBrowserEngineView(container: FrameLayout)
        fun attachSplitCompanionGeckoView(
            container: FrameLayout,
            onContentPresented: (String) -> Unit,
        ): View?
        fun dispatchWindowInsets()
        fun closeEngineSession(tabId: String)
        fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort
        fun markTabStoppedLoading(tabId: String)
        fun bumpEngineViewRevision()
        fun extraProtectedResidentTabIds(): Set<String>
        fun postToMainThread(task: () -> Unit)
        fun postDelayed(task: Runnable, delayMillis: Long)
        fun removeCallbacks(task: Runnable)
    }

    val splitView = SplitViewController { tabId ->
        if (tabId != host.selectedTabId) host.engineSession(tabId)?.setActive(false)
    }

    var splitCompanionFrame: BrowserContentFrame = BrowserContentFrame.None
        private set

    var splitCompanionContainer: FrameLayout? = null
        private set

    private val transientEngineSessionStates = mutableMapOf<String, EngineSessionState>()
    private var residentSessionTrimScheduled = false

    val residentSessionAccess = BrowserSessionIdleUnload(
        postDelayed = { tick, delayMillis -> host.postDelayed(tick, delayMillis) },
        removeCallbacks = host::removeCallbacks,
        check = ::scheduleResidentSessionTrim,
        clock = nowElapsedRealtime,
    )

    val isSplitCompanionLocked: Boolean
        get() = host.isTabHiddenByPrivateLock(host.tab(splitView.companionTabId.orEmpty()))

    fun attachSplitCompanionView(
        container: FrameLayout,
        onContentPresented: (String) -> Unit,
    ): View? {
        if (host.browsingDataClearPending || host.isActiveProfileLocked || isSplitCompanionLocked) {
            host.detachBrowserEngineView(container)
            return null
        }
        splitCompanionContainer = container
        return host.attachSplitCompanionGeckoView(
            container = container,
            onContentPresented = onContentPresented,
        )?.also { setSplitCompanionActive(host.isActivityResumed) }
    }

    fun setSplitCompanionActive(active: Boolean) {
        splitView.companionTabId?.let(host::engineSession)
            ?.setActive(
                active &&
                    !isSplitCompanionLocked &&
                    !host.isActiveProfileLocked &&
                    !host.browsingDataClearPending,
            )
    }

    fun openSplitView(companionTabId: String? = null): Boolean {
        val companion = SplitViewRules.companionFor(host.activeTabs, host.selectedTabId, companionTabId)
            ?: return false
        residentSessionAccess.markAccess(companion)
        host.touchTab(companion, System.currentTimeMillis())
        splitView.open(companion)
        return true
    }

    fun restoreSplitView(companionTabId: String?): Boolean {
        if (companionTabId == null || companionTabId == host.selectedTabId) return false
        val selected = host.activeTabs.firstOrNull { it.id == host.selectedTabId } ?: return false
        val companion = host.activeTabs.firstOrNull { it.id == companionTabId } ?: return false
        if (!SplitViewRules.pairs(selected, companion)) return false
        return openSplitView(companionTabId)
    }

    fun activateSplitCompanion() = splitView.activateCompanion(host.selectedTabId, host::selectTab)

    fun updateSplitCompanionFrame(frame: BrowserContentFrame) {
        if (splitCompanionFrame == frame) return
        splitCompanionFrame = frame
        host.dispatchWindowInsets()
    }

    fun markAccessed(tabId: String) {
        residentSessionAccess.markAccess(tabId)
    }

    fun forgetTab(tabId: String) {
        residentSessionAccess.forget(tabId)
    }

    fun scheduleResidentSessionTrim() {
        if (residentSessionTrimScheduled || host.isDestroyed) return
        residentSessionTrimScheduled = true
        host.postToMainThread {
            residentSessionTrimScheduled = false
            if (!host.isDestroyed) trimResidentSessions(limit = host.residentTabLimit)
        }
    }

    fun trimResidentSessions(limit: Int = host.residentTabLimit) {
        val evictionIds = residentSessionAccess.evictionOrder(
            host.activeEngineSessionIds,
            protectedResidentTabIds(),
            limit,
        )
        if (evictionIds.isEmpty()) return
        evictionIds.forEach(::evictResidentSession)
        host.bumpEngineViewRevision()
    }

    fun protectedResidentTabIds(): Set<String> = buildSet {
        host.selectedTabId.takeIf(String::isNotBlank)?.let(::add)
        splitView.companionTabId?.let(::add)
        addAll(host.extraProtectedResidentTabIds())
    }

    fun evictResidentSession(tabId: String) {
        if (tabId !in host.activeEngineSessionIds) return
        host.closeEngineSession(tabId)
        residentSessionAccess.forget(tabId)
        host.markTabStoppedLoading(tabId)
    }

    fun persistEngineSessionState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
    ) {
        val tab = host.tab(tabId)
        if (
            tab == null ||
            tab.url == BLANK_URL ||
            tab.isIncognito ||
            host.isSessionEphemeralTab(tabId) ||
            host.isSyncedProfile(tab.profileId)
        ) {
            geckoSessionStateStore.delete(tabId)
            webViewStateRepository.delete(tabId)
            return
        }
        when (val captured = session.captureSessionState(transient = false)) {
            is EngineSessionState.PlatformBundle -> webViewStateRepository.save(tabId, captured.bundle)
            is EngineSessionState.Encoded -> {
                val snapshot = GeckoSessionStateSnapshotRules.forPersistence(
                    tabId = tab.id,
                    profileId = tab.profileId,
                    isPrivate = false,
                    encodedState = captured.payload,
                ) ?: return
                geckoSessionStateStore.save(snapshot)
            }
            null -> Unit
        }
    }

    fun restoreOrLoadSessionState(
        tab: BrowserTab,
        canRestorePersisted: Boolean,
        replacesInitialAmpUrl: Boolean,
        session: AndroidBrowserEngineSessionPort,
        canApplyAsync: () -> Boolean,
        onComplete: (restored: Boolean) -> Unit,
    ) {
        TabSessionStateRestorer(
            usesGeckoEngine = host.usesGeckoEngine,
            geckoStateRepository = geckoSessionStateStore,
            webViewStateRepository = webViewStateRepository,
        ).restoreOrLoad(
            tabId = tab.id,
            profileId = tab.profileId,
            url = tab.url,
            isIncognito = tab.isIncognito,
            canRestorePersisted = canRestorePersisted,
            replacesInitialAmpUrl = replacesInitialAmpUrl,
            transientState = transientEngineSessionStates.remove(tab.id),
            session = session,
            canApplyAsync = canApplyAsync,
            onComplete = onComplete,
        )
    }

    fun recreateEngineSessions(
        tabIds: Set<String>,
        reloadImmediately: Boolean = false,
    ) {
        if (tabIds.isEmpty()) return
        tabIds.forEach(host::closeEngineSession)
        host.bumpEngineViewRevision()
        if (reloadImmediately) {
            tabIds.forEach { tabId ->
                host.tab(tabId)?.takeIf { tab -> tab.url != BLANK_URL }
                    ?.let { host.ensureEngineSession(tabId) }
            }
        }
    }

    fun recreateSystemWebViewSessionsForAppearance() {
        val tabIds = host.activeEngineSessionIds.toSet()
        if (tabIds.isEmpty()) return
        tabIds.forEach { tabId ->
            host.engineSession(tabId)?.captureSessionState(transient = true)?.let { state ->
                transientEngineSessionStates[tabId] = state
            }
        }
        try {
            recreateEngineSessions(tabIds, reloadImmediately = true)
        } finally {
            transientEngineSessionStates.keys.removeAll(tabIds)
        }
    }

    fun deletePersistedStates(tabId: String) {
        geckoSessionStateStore.delete(tabId)
        webViewStateRepository.delete(tabId)
    }

    fun pruneGeckoStates(validTabIds: Set<String>) {
        geckoSessionStateStore.prune(validTabIds)
    }

    fun pruneWebViewStates(validTabIds: Set<String>) {
        webViewStateRepository.prune(validTabIds)
    }

    fun clearPersistedStates() {
        geckoSessionStateStore.clear()
        webViewStateRepository.clear()
    }

    fun flushWebViewStates(): Boolean = webViewStateRepository.flush()

    fun flushGeckoStates(): Boolean = geckoSessionStateStore.flush()

    fun onStart() {
        residentSessionAccess.onForeground()
    }

    fun onStop() {
        residentSessionAccess.onBackground()
    }

    fun onDestroy() {
        residentSessionAccess.close()
        transientEngineSessionStates.clear()
        splitCompanionContainer = null
    }
}
