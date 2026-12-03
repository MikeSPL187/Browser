package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.EngineSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateRestoreDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateSnapshotRules
import dev.sk2andy.materialbrowser.data.GeckoSessionStateRepository
import dev.sk2andy.materialbrowser.data.TabWebViewStateRepository

/**
 * Coordinates off-main-thread restoration of persisted per-tab engine state for GeckoView and
 * System WebView without blocking session creation on disk I/O.
 */
internal class TabSessionStateRestorer(
    private val usesGeckoEngine: Boolean,
    private val geckoStateRepository: GeckoSessionStateRepository,
    private val webViewStateRepository: TabWebViewStateRepository,
) {
    fun restoreOrLoad(
        tabId: String,
        profileId: String,
        url: String,
        isIncognito: Boolean,
        canRestorePersisted: Boolean,
        replacesInitialAmpUrl: Boolean,
        transientState: EngineSessionState?,
        session: AndroidBrowserEngineSessionPort,
        canApplyAsync: () -> Boolean,
        onComplete: (restored: Boolean) -> Unit,
    ) {
        if (usesGeckoEngine) {
            if (!canRestorePersisted) {
                if (!isIncognito && url != BLANK_URL) geckoStateRepository.delete(tabId)
                onComplete(false)
                return
            }
            geckoStateRepository.loadAsync(tabId) { snapshot ->
                if (!canApplyAsync()) return@loadAsync
                val decision = GeckoSessionStateSnapshotRules.restoreDecision(
                    snapshot = snapshot,
                    tabId = tabId,
                    profileId = profileId,
                    isPrivate = isIncognito,
                )
                val restored = (decision as? GeckoSessionStateRestoreDecision.Restore)
                    ?.snapshot
                    ?.let { session.restoreEngineSessionState(EngineSessionState.Encoded(it.encodedState)) }
                    ?: false
                if (!restored && url != BLANK_URL) geckoStateRepository.delete(tabId)
                onComplete(restored)
            }
            return
        }
        val normalizedTransientState = if (transientState is EngineSessionState.PlatformBundle) {
            transientState.copy(expectedUrl = url)
        } else {
            transientState
        }
        val restoredTransient = !replacesInitialAmpUrl &&
            normalizedTransientState?.let(session::restoreEngineSessionState) == true
        if (restoredTransient || !canRestorePersisted) {
            if (!restoredTransient && !isIncognito && url != BLANK_URL) webViewStateRepository.delete(tabId)
            onComplete(restoredTransient)
            return
        }
        webViewStateRepository.loadAsync(tabId) { state ->
            if (!canApplyAsync()) return@loadAsync
            val restored = state?.let {
                session.restoreEngineSessionState(
                    EngineSessionState.PlatformBundle(bundle = it, expectedUrl = url),
                )
            } ?: false
            if (!restored && url != BLANK_URL) webViewStateRepository.delete(tabId)
            onComplete(restored)
        }
    }
}
