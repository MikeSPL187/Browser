package dev.sk2andy.materialbrowser.browser.integration

import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.isSynced

/** Where a link from another app opens (V29 security audit). */
internal object IncomingTabRules {
    /**
     * Another app's link never joins the private session: in a private tab it would share that
     * session's cookies and sign-ins, even behind the private-tabs lock. Chrome and Firefox do the
     * same.
     */
    const val OPENS_PRIVATE = false

    /** «Back» returns to the tab the link came over only when both are on the same side. */
    fun openerTabId(selectedTabId: String, selectedIsPrivate: Boolean): String? =
        selectedTabId.takeUnless { selectedIsPrivate }

    /**
     * Resolves the local (non-synced) profile ID where an incoming external link should open.
     * Never returns a remote synced profile; falls back to the first unlocked local profile (or
     * the first local profile if all local profiles are locked) so [openUrlFromOtherApp] can
     * switch and unlock it before creating the tab.
     */
    fun targetLocalProfileId(
        profiles: List<BrowserProfile>,
        activeProfileId: String,
        profilesEnabled: Boolean,
        lockedProfileIds: Set<String> = emptySet(),
    ): String? {
        val local = profiles.filterNot(BrowserProfile::isSynced)
        if (local.isEmpty()) return null
        if (!profilesEnabled) return local.first().id
        val activeLocal = local.firstOrNull { it.id == activeProfileId }
        if (activeLocal != null) return activeLocal.id
        return local.firstOrNull { it.id !in lockedProfileIds }?.id ?: local.first().id
    }

    /**
     * Resolves whether a background tab may be incognito; synced remote profiles never host
     * incognito tabs (matching [BrowserController.createTab]).
     */
    fun resolveBackgroundTabIncognito(
        requestedIncognito: Boolean?,
        openerIncognito: Boolean?,
        selectedIncognito: Boolean,
        targetIsSynced: Boolean,
    ): Boolean = (requestedIncognito ?: openerIncognito ?: selectedIncognito) && !targetIsSynced
}

/** Opens [url] from another app in a new regular tab inside a local profile; false when no tab could be made. */
internal fun BrowserController.openUrlFromOtherApp(
    url: String,
    onOpened: ((String) -> Unit)? = null,
): Boolean {
    fun openNow(): Boolean {
        if (isSyncedProfile(activeProfileId) || isActiveProfileLocked) return false
        val previousTabId = selectedTabId
        val createdTabId = createTab(
            initialUrl = url,
            isIncognito = IncomingTabRules.OPENS_PRIVATE,
            openerTabId = IncomingTabRules.openerTabId(previousTabId, selectedTab.isIncognito),
        )
        if (createdTabId == previousTabId) return false
        onOpened?.invoke(createdTabId)
        return true
    }
    val targetProfileId = IncomingTabRules.targetLocalProfileId(
        profiles = profiles.toList(),
        activeProfileId = activeProfileId,
        profilesEnabled = profilesEnabled,
        lockedProfileIds = lockedProfileIds,
    ) ?: return false
    if (targetProfileId != activeProfileId || isActiveProfileLocked) {
        return requestProfileSelection(targetProfileId) { selected ->
            if (
                selected &&
                activeProfileId == targetProfileId &&
                !isActiveProfileLocked &&
                !isSyncedProfile(activeProfileId)
            ) {
                openNow()
            }
        }
    }
    return openNow()
}
