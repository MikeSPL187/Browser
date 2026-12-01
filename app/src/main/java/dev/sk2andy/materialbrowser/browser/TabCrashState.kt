package dev.sk2andy.materialbrowser.browser

/** Tracks tabs whose engine process crashed and must wait for explicit reload or navigation. */
internal class TabCrashState {
    private val crashedTabIds = mutableSetOf<String>()

    fun markCrashed(tabId: String) {
        crashedTabIds += tabId
    }

    fun isCrashed(tabId: String): Boolean = tabId in crashedTabIds

    fun clear(tabId: String): Boolean = crashedTabIds.remove(tabId)

    fun clearAll() {
        crashedTabIds.clear()
    }
}
