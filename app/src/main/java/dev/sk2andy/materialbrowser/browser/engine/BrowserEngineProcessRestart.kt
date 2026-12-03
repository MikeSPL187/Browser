package dev.sk2andy.materialbrowser.browser.engine

import android.app.Activity
import android.content.Intent
import android.os.Process
import dev.sk2andy.materialbrowser.BrowserEngineRestartActivity
import dev.sk2andy.materialbrowser.BrowsingHistoryLifecycle
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository

/** Restarts Candy in a fresh process so only the selected browser runtime remains resident. */
internal object BrowserEngineProcessRestart {
    fun commitSwitchBeforeRestart(
        store: BrowserSessionStore,
        historyRepository: BrowsingHistoryRepository,
        tabs: List<BrowserTab>,
        selectedTabId: String,
        kind: AndroidBrowserEngineKind,
    ): Boolean = store.saveTabsImmediately(tabs, selectedTabId) &&
        store.flush() &&
        historyRepository.prepareForProcessRestart() &&
        store.saveAndroidBrowserEngineKind(kind) &&
        store.flush()

    fun restart(activity: Activity) {
        val endTransientFlow = BrowsingHistoryLifecycle.beginTransientExternalFlow()
        val started = runCatching {
            activity.startActivity(
                BrowserEngineRestartActivity.createIntent(
                    context = activity,
                    mainProcessId = Process.myPid(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        if (!started) {
            endTransientFlow()
            activity.recreate()
        }
    }
}
