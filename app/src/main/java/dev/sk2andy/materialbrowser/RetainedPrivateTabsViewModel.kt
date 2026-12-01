package dev.sk2andy.materialbrowser

import androidx.lifecycle.ViewModel
import dev.sk2andy.materialbrowser.browser.BrowserTab

internal data class RetainedPrivateTabsSnapshot(
    val tabs: List<BrowserTab>,
    val selectedPrivateTabId: String?,
)

/**
 * In-memory only retention for private tabs across Activity configuration-change recreation.
 * Private tabs are never persisted to disk and are cleared as soon as they are consumed or the
 * host finishes without a configuration change.
 */
internal class RetainedPrivateTabsViewModel : ViewModel() {
    private var snapshot: RetainedPrivateTabsSnapshot? = null

    fun retain(tabs: List<BrowserTab>, selectedPrivateTabId: String?) {
        val privateTabs = tabs.filter(BrowserTab::isIncognito)
        if (privateTabs.isEmpty()) {
            snapshot = null
            return
        }
        val selectedId = selectedPrivateTabId?.takeIf { id -> privateTabs.any { it.id == id } }
        snapshot = RetainedPrivateTabsSnapshot(
            tabs = privateTabs,
            selectedPrivateTabId = selectedId,
        )
    }

    fun consume(): RetainedPrivateTabsSnapshot? = snapshot.also { snapshot = null }

    fun clear() {
        snapshot = null
    }

    override fun onCleared() {
        clear()
    }
}
