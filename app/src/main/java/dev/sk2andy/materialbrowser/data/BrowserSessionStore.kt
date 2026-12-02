package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.blocking.BlockerSettings
import dev.sk2andy.materialbrowser.blocking.SiteExceptionRules
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrides
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.AddressBarPreferenceStore
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineRules
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.DEFAULT_BROWSER_PROFILE
import dev.sk2andy.materialbrowser.browser.DEFAULT_PROFILE_ID
import dev.sk2andy.materialbrowser.browser.DesktopSiteRules
import dev.sk2andy.materialbrowser.browser.DnsOverHttpsProvider
import dev.sk2andy.materialbrowser.browser.DnsOverHttpsRules
import dev.sk2andy.materialbrowser.browser.DnsOverHttpsSettings
import dev.sk2andy.materialbrowser.browser.HttpsOnlyMode
import dev.sk2andy.materialbrowser.browser.WorkspaceAccent
import dev.sk2andy.materialbrowser.browser.DomainMuteRules
import dev.sk2andy.materialbrowser.browser.ExternalAppLinkHandling
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.browser.PageTranslationProvider
import dev.sk2andy.materialbrowser.browser.PopupSiteRules
import dev.sk2andy.materialbrowser.browser.PrivacySignalSettings
import dev.sk2andy.materialbrowser.browser.SearchEngine
import dev.sk2andy.materialbrowser.browser.StartupAddressFocusMode
import dev.sk2andy.materialbrowser.browser.SearxngRules
import dev.sk2andy.materialbrowser.browser.SearxngSettings
import dev.sk2andy.materialbrowser.browser.BrowserSessionResidencyRules
import dev.sk2andy.materialbrowser.browser.TabStack
import dev.sk2andy.materialbrowser.browser.TabStackColor
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionMode
import dev.sk2andy.materialbrowser.browser.LinkLongPressAction
import dev.sk2andy.materialbrowser.browser.LinkPeekActionLayout
import dev.sk2andy.materialbrowser.browser.LinkPeekActionLayoutRules
import dev.sk2andy.materialbrowser.browser.suggestions.SearchSuggestionProvider
import dev.sk2andy.materialbrowser.shared.browser.AddressBarLongPressAction
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuLayout
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuLayoutRules
import dev.sk2andy.materialbrowser.sync.SyncTabRules
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserSessionStore internal constructor(
    private val preferences: SharedPreferences,
    /** The history's own file; null keeps it in [preferences], as tests with fake preferences do. */
    private val historyFile: HistoryFile? = null,
    private val defaultResidentTabLimit: Int = BrowserSessionResidencyRules.DEFAULT_LIMIT,
    private val ioDispatcher: CoroutineDispatcher = DEFAULT_IO_DISPATCHER,
    private val debounceDelayMillis: Long = DEFAULT_PERSIST_DEBOUNCE_MILLIS,
) : AddressBarPreferenceStore {
    internal constructor(
        context: Context,
        defaultResidentTabLimit: Int = BrowserSessionResidencyRules.DEFAULT_LIMIT,
    ) : this(
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
        HistoryFile.forContext(context.applicationContext),
        defaultResidentTabLimit,
    )

    private val persistScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var pendingSessionSnapshot: PendingSessionSnapshot? = null
    private var inFlightSessionSnapshot: PendingSessionSnapshot? = null
    private var pendingPersistJob: Job? = null
    private var pendingGeneration: Long = 0L
    private var cachedUnreadableProfileEntries: List<Any>? = null
    private var lastWrittenProfilesRaw: String? = null

    private val preferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_PROFILES || key == null) {
                synchronized(STORE_LOCK) {
                    if (key == null) {
                        cachedUnreadableProfileEntries = null
                        lastWrittenProfilesRaw = null
                    } else {
                        val currentRaw = preferences.getString(KEY_PROFILES, null)
                        if (currentRaw != lastWrittenProfilesRaw) {
                            cachedUnreadableProfileEntries = null
                            lastWrittenProfilesRaw = null
                        }
                    }
                }
            }
        }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
    }

    fun loadTabs(nowMillis: Long = System.currentTimeMillis()): Pair<List<BrowserTab>, String?> =
        synchronized(STORE_LOCK) {
            val snapshot = pendingSessionSnapshot?.takeIf { it.hasTabsUpdate }
                ?: inFlightSessionSnapshot?.takeIf { it.hasTabsUpdate }
            if (snapshot != null) {
                val persistentTabs = TabPinningRules.orderedTabs(
                    TabPersistenceRules.persistentTabs(snapshot.tabs).map { tab ->
                        val safeTime = if (tab.lastAccessedAt > 0L) {
                            tab
                        } else {
                            tab.copy(lastAccessedAt = nowMillis)
                        }
                        val safeCandyId = tab.syncCandyId?.takeIf(SyncTabRules::isValidCandyId)
                        if (safeTime === tab && safeCandyId == tab.syncCandyId) {
                            tab
                        } else {
                            safeTime.copy(syncCandyId = safeCandyId)
                        }
                    },
                )
                val selection = TabPersistenceRules.persistentSelection(
                    persistentTabs,
                    snapshot.selectedTabId,
                )
                return@synchronized persistentTabs to selection
            }
            val raw = preferences.getString(KEY_TABS, null)
                ?: return@synchronized emptyList<BrowserTab>() to null
            val persistentTabs = decodeTabs(raw, nowMillis)
            persistentTabs to preferences.getString(KEY_SELECTED_TAB, null)
                ?.takeIf { selectedId -> persistentTabs.any { it.id == selectedId } }
        }

    fun saveTabs(tabs: List<BrowserTab>, selectedTabId: String) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                clearPendingTabsLocked()
                tabsEditor(tabs, selectedTabId).apply()
            }
        }
    }

    fun saveTabsImmediately(tabs: List<BrowserTab>, selectedTabId: String): Boolean =
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                clearPendingTabsLocked()
                val encodedTabs = encodeTabs(tabs)
                val persistentSelection = TabPersistenceRules.persistentSelection(tabs, selectedTabId)
                if (
                    encodedTabs == preferences.getString(KEY_TABS, null) &&
                    persistentSelection == preferences.getString(KEY_SELECTED_TAB, null)
                ) return@synchronized true
                tabsEditor(encodedTabs, persistentSelection).commit()
            }
        }

    fun scheduleSessionPersist(
        tabs: List<BrowserTab>,
        selectedTabId: String,
        tabStacks: List<TabStack>,
        profiles: List<BrowserProfile>,
        activeProfileId: String,
    ) {
        val tabsCopy = tabs.toList()
        val stacksCopy = tabStacks.toList()
        val profilesCopy = profiles.toList()
        synchronized(STORE_LOCK) {
            val nextGeneration = ++pendingGeneration
            val staged = pendingSessionSnapshot ?: PendingSessionSnapshot()
            staged.tabs = tabsCopy
            staged.selectedTabId = selectedTabId
            staged.hasTabsUpdate = true
            staged.tabStacks = stacksCopy
            staged.tabStacksReferenceTabs = tabsCopy
            staged.hasTabStacksUpdate = true
            staged.profiles = profilesCopy
            staged.activeProfileId = activeProfileId
            staged.hasProfilesUpdate = true
            staged.generation = nextGeneration
            pendingSessionSnapshot = staged
            pendingPersistJob?.cancel()
            pendingPersistJob = persistScope.launch {
                if (debounceDelayMillis > 0L) {
                    delay(debounceDelayMillis)
                }
                commitPendingSessionSnapshot(expectedGeneration = nextGeneration)
            }
        }
    }

    fun flushSessionPersist(): Boolean {
        synchronized(STORE_LOCK) {
            pendingPersistJob?.cancel()
            pendingPersistJob = null
        }
        return commitPendingSessionSnapshot(expectedGeneration = null)
    }

    fun flush(): Boolean {
        val sessionFlushed = flushSessionPersist()
        val prefsFlushed = synchronized(COMMIT_LOCK) {
            preferences.edit().commit()
        }
        return sessionFlushed && prefsFlushed
    }

    fun clearAll(): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            pendingPersistJob?.cancel()
            pendingPersistJob = null
            pendingSessionSnapshot = null
            inFlightSessionSnapshot = null
            cachedUnreadableProfileEntries = null
            lastWrittenProfilesRaw = null
            preferences.edit().clear().commit()
        }
    }

    fun saveTabsAndSnoozedImmediately(
        tabs: List<BrowserTab>,
        selectedTabId: String,
        snoozedTabs: List<SnoozedTab>,
    ): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            clearPendingTabsLocked()
            val encodedTabs = encodeTabs(tabs)
            val persistentSelection = TabPersistenceRules.persistentSelection(tabs, selectedTabId)
            val encodedSnoozed = SnoozedTabStore.encodeTabs(snoozedTabs)
            val originalTabs = preferences.getString(KEY_TABS, null)
            val originalSelection = preferences.getString(KEY_SELECTED_TAB, null)
            val originalSnoozedTabs = preferences.getString(SnoozedTabStore.KEY_TABS, null)
            if (
                encodedTabs == originalTabs &&
                persistentSelection == originalSelection &&
                encodedSnoozed == originalSnoozedTabs
            ) return@synchronized true
            val committed = tabsEditor(encodedTabs, persistentSelection)
                .putString(SnoozedTabStore.KEY_TABS, encodedSnoozed)
                .commit()
            if (committed) return@synchronized true

            preferences.edit()
                .restoreString(KEY_TABS, originalTabs)
                .restoreString(KEY_SELECTED_TAB, originalSelection)
                .restoreString(SnoozedTabStore.KEY_TABS, originalSnoozedTabs)
                .commit()
            false
        }
    }

    private fun SharedPreferences.Editor.restoreString(
        key: String,
        value: String?,
    ): SharedPreferences.Editor = if (value == null) remove(key) else putString(key, value)

    private fun clearPendingTabsLocked() {
        pendingSessionSnapshot?.let { pending ->
            pending.hasTabsUpdate = false
            pending.tabs = emptyList()
            pending.selectedTabId = ""
            if (!pending.hasAnyUpdate) pendingSessionSnapshot = null
        }
    }

    private fun clearPendingTabStacksLocked() {
        pendingSessionSnapshot?.let { pending ->
            pending.hasTabStacksUpdate = false
            pending.tabStacks = emptyList()
            pending.tabStacksReferenceTabs = emptyList()
            if (!pending.hasAnyUpdate) pendingSessionSnapshot = null
        }
    }

    private fun clearPendingProfilesLocked() {
        pendingSessionSnapshot?.let { pending ->
            pending.hasProfilesUpdate = false
            pending.profiles = emptyList()
            pending.activeProfileId = ""
            if (!pending.hasAnyUpdate) pendingSessionSnapshot = null
        }
    }

    private fun ensureUnreadableProfileEntriesLocked(): List<Any> {
        cachedUnreadableProfileEntries?.let { return it }
        val raw = preferences.getString(KEY_PROFILES, null)
        val decoded = WorkspaceProfilesCodec.decode(raw)
        cachedUnreadableProfileEntries = decoded.unreadableEntries
        lastWrittenProfilesRaw = raw
        return decoded.unreadableEntries
    }

    private fun commitPendingSessionSnapshot(expectedGeneration: Long? = null): Boolean =
        synchronized(COMMIT_LOCK) {
            val batch = synchronized(STORE_LOCK) {
                val pending = pendingSessionSnapshot ?: return@synchronized null
                if (expectedGeneration != null && pending.generation != expectedGeneration) {
                    return@synchronized null
                }
                if (!pending.hasAnyUpdate) {
                    pendingSessionSnapshot = null
                    return@synchronized null
                }
                val snapshot = pending.copySnapshot()
                pendingSessionSnapshot = null
                inFlightSessionSnapshot = snapshot
                val unreadableEntries = if (snapshot.hasProfilesUpdate) {
                    ensureUnreadableProfileEntriesLocked()
                } else {
                    emptyList()
                }
                snapshot to unreadableEntries
            } ?: return@synchronized true

            val (snapshot, unreadableEntries) = batch
            val encodedTabs = if (snapshot.hasTabsUpdate) encodeTabs(snapshot.tabs) else null
            val persistentSelection = if (snapshot.hasTabsUpdate) {
                TabPersistenceRules.persistentSelection(snapshot.tabs, snapshot.selectedTabId)
            } else {
                null
            }
            val encodedStacks = if (snapshot.hasTabStacksUpdate) {
                encodeTabStacks(snapshot.tabStacks, snapshot.tabStacksReferenceTabs)
            } else {
                null
            }
            val safeProfiles = if (snapshot.hasProfilesUpdate) {
                snapshot.profiles.ifEmpty { listOf(DEFAULT_BROWSER_PROFILE) }
            } else {
                emptyList()
            }
            val encodedProfiles = if (snapshot.hasProfilesUpdate) {
                WorkspaceProfilesCodec.encode(safeProfiles, unreadableEntries)
            } else {
                null
            }
            val resolvedActiveProfileId = if (snapshot.hasProfilesUpdate) {
                snapshot.activeProfileId.takeIf { id -> safeProfiles.any { it.id == id } }
                    ?: safeProfiles.first().id
            } else {
                null
            }

            if (encodedProfiles != null) {
                synchronized(STORE_LOCK) {
                    lastWrittenProfilesRaw = encodedProfiles
                }
            }
            val editor = preferences.edit()
            if (snapshot.hasTabsUpdate && encodedTabs != null) {
                editor.putString(KEY_TABS, encodedTabs)
                if (persistentSelection == null) editor.remove(KEY_SELECTED_TAB)
                else editor.putString(KEY_SELECTED_TAB, persistentSelection)
            }
            if (snapshot.hasTabStacksUpdate && encodedStacks != null) {
                editor.putString(KEY_TAB_STACKS, encodedStacks)
            }
            if (
                snapshot.hasProfilesUpdate &&
                encodedProfiles != null &&
                resolvedActiveProfileId != null
            ) {
                editor.putString(KEY_PROFILES, encodedProfiles)
                editor.putString(KEY_ACTIVE_PROFILE, resolvedActiveProfileId)
            }
            val committed = runCatching { editor.commit() }.getOrDefault(false)
            synchronized(STORE_LOCK) {
                if (!committed && encodedProfiles != null) {
                    lastWrittenProfilesRaw = null
                }
                if (inFlightSessionSnapshot === snapshot) {
                    inFlightSessionSnapshot = null
                }
            }
            committed
        }

    private fun encodeTabs(tabs: List<BrowserTab>): String {
        val persistentTabs = TabPersistenceRules.persistentTabs(tabs)
        val array = JSONArray()
        persistentTabs.forEach { tab ->
            array.put(
                JSONObject()
                    .put("id", tab.id)
                    .put("lastAccessedAt", tab.lastAccessedAt)
                    .put("openerTabId", tab.openerTabId)
                    .put("profileId", tab.profileId)
                    .put("isIncognito", false)
                    .put("isPinned", tab.isPinned)
                    .put("title", tab.title)
                    .put("url", tab.url)
                    .put("syncCandyId", tab.syncCandyId),
            )
        }
        return array.toString()
    }

    private fun encodeTabStacks(stacks: List<TabStack>, tabs: Collection<BrowserTab>): String {
        val array = JSONArray()
        TabStackRules.persistent(stacks, tabs).forEach { stack ->
            array.put(
                JSONObject()
                    .put("id", stack.id)
                    .put("profileId", stack.profileId)
                    .put("name", stack.name)
                    .put("color", stack.color.wireValue)
                    .put("tabIds", JSONArray(stack.tabIds))
                    .put("previewTabId", stack.previewTabId)
                    .put("collapsedAnchorTabId", stack.collapsedAnchorTabId)
                    .put("isCollapsed", stack.isCollapsed),
            )
        }
        return array.toString()
    }

    private fun tabsEditor(tabs: List<BrowserTab>, selectedTabId: String) =
        tabsEditor(
            encodedTabs = encodeTabs(tabs),
            persistentSelection = TabPersistenceRules.persistentSelection(tabs, selectedTabId),
        )

    private fun tabsEditor(encodedTabs: String, persistentSelection: String?) =
        preferences.edit().also { editor ->
            editor.putString(KEY_TABS, encodedTabs)
            if (persistentSelection == null) editor.remove(KEY_SELECTED_TAB)
            else editor.putString(KEY_SELECTED_TAB, persistentSelection)
        }

    fun saveSelectedTab(selectedTabId: String) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                pendingSessionSnapshot?.takeIf { it.hasTabsUpdate }?.let { pending ->
                    pending.selectedTabId = selectedTabId
                }
                preferences.edit().putString(KEY_SELECTED_TAB, selectedTabId).apply()
            }
        }
    }

    fun loadTabStacks(tabs: Collection<BrowserTab>): List<TabStack> = synchronized(STORE_LOCK) {
        val snapshot = pendingSessionSnapshot?.takeIf { it.hasTabStacksUpdate }
            ?: inFlightSessionSnapshot?.takeIf { it.hasTabStacksUpdate }
        if (snapshot != null) {
            val persisted = TabStackRules.persistent(
                snapshot.tabStacks,
                snapshot.tabStacksReferenceTabs,
            )
            return@synchronized TabStackRules.persistent(persisted, tabs)
        }
        val raw = preferences.getString(KEY_TAB_STACKS, null) ?: return@synchronized emptyList()
        decodeTabStacks(raw, tabs)
    }

    fun saveTabStacks(stacks: List<TabStack>, tabs: Collection<BrowserTab>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                clearPendingTabStacksLocked()
                preferences.edit().putString(KEY_TAB_STACKS, encodeTabStacks(stacks, tabs)).apply()
            }
        }
    }

    fun loadProfiles(): Pair<List<BrowserProfile>, String> =
        loadStoredProfiles().let { stored -> stored.profiles to stored.activeProfileId }

    /** The stored workspaces; a damaged entry is skipped and reported, never fatal to the rest. */
    fun loadStoredProfiles(): StoredProfiles = synchronized(STORE_LOCK) {
        val snapshot = pendingSessionSnapshot?.takeIf { it.hasProfilesUpdate }
            ?: inFlightSessionSnapshot?.takeIf { it.hasProfilesUpdate }
        if (snapshot != null) {
            val profiles = snapshot.profiles.ifEmpty { listOf(DEFAULT_BROWSER_PROFILE) }
            val activeProfileId = snapshot.activeProfileId
                .takeIf { id -> profiles.any { it.id == id } }
                ?: profiles.first().id
            val hasUnreadable = ensureUnreadableProfileEntriesLocked().isNotEmpty()
            return@synchronized StoredProfiles(profiles, activeProfileId, hasUnreadable)
        }
        val raw = preferences.getString(KEY_PROFILES, null)
        val decoded = WorkspaceProfilesCodec.decode(raw)
        cachedUnreadableProfileEntries = decoded.unreadableEntries
        lastWrittenProfilesRaw = raw
        val profiles = decoded.profiles.ifEmpty { listOf(DEFAULT_BROWSER_PROFILE) }
        val activeProfileId = preferences.getString(KEY_ACTIVE_PROFILE, null)
            ?.takeIf { candidate -> profiles.any { it.id == candidate } }
            ?: profiles.first().id
        StoredProfiles(profiles, activeProfileId, decoded.hasUnreadableEntries)
    }

    /** Accent of the active workspace: screens outside the browser take their colors from it. */
    fun loadActiveWorkspaceAccent(): WorkspaceAccent {
        val (profiles, activeProfileId) = loadProfiles()
        return profiles.firstOrNull { profile -> profile.id == activeProfileId }?.accent
            ?: WorkspaceAccent.Default
    }

    fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                clearPendingProfilesLocked()
                val safeProfiles = profiles.ifEmpty { listOf(DEFAULT_BROWSER_PROFILE) }
                // Entries this version could not read stay as they were instead of being dropped.
                val unreadableEntries = ensureUnreadableProfileEntriesLocked()
                val encoded = WorkspaceProfilesCodec.encode(safeProfiles, unreadableEntries)
                lastWrittenProfilesRaw = encoded
                preferences.edit()
                    .putString(KEY_PROFILES, encoded)
                    .putString(
                        KEY_ACTIVE_PROFILE,
                        activeProfileId.takeIf { id -> safeProfiles.any { it.id == id } }
                            ?: safeProfiles.first().id,
                    )
                    .apply()
            }
        }
    }

    fun loadProfilesEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_PROFILES_ENABLED, true)
    }

    fun saveProfilesEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_PROFILES_ENABLED, enabled).apply()
            }
        }
    }

    fun loadHistory(): List<HistoryEntry> = synchronized(STORE_LOCK) {
        HistoryJsonCodec.decode(
            historyFile?.read(preferences, KEY_HISTORY) ?: preferences.getString(KEY_HISTORY, null),
        )
    }

    fun saveHistory(history: List<HistoryEntry>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                commitHistory(history)
            }
        }
    }

    /** Changes whenever the saved history may have; null when it lives in the preferences. */
    internal fun historyStamp(): String? = historyFile?.stamp()

    internal fun commitHistory(history: List<HistoryEntry>): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            val text = encodeHistory(history)
            historyFile?.write(text, clearing = history.isEmpty())
                ?: preferences.edit().putString(KEY_HISTORY, text).commit()
        }
    }

    internal fun saveHistoryAndSessionState(
        history: List<HistoryEntry>,
        sessionActive: Boolean,
    ): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            commitHistory(history) &&
                preferences.edit().putBoolean(KEY_HISTORY_SESSION_ACTIVE, sessionActive).commit()
        }
    }

    internal fun saveHistoryAndTrailRedaction(
        history: List<HistoryEntry>,
        redaction: PendingCandyTrailRedaction,
        sessionActive: Boolean? = null,
    ): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            val pending = loadPendingCandyTrailRedactions()
                .filterNot { existing -> existing.id == redaction.id } + redaction
            // The trail's redaction is journaled first: if the history then fails to save, the trail
            // is still cleaned of the same visits, the safe side of the two.
            preferences.edit()
                .putString(KEY_PENDING_CANDY_TRAIL_REDACTIONS, encodeTrailRedactions(pending))
                .apply {
                    if (sessionActive != null) {
                        putBoolean(KEY_HISTORY_SESSION_ACTIVE, sessionActive)
                    }
                }
                .commit() && commitHistory(history)
        }
    }

    internal fun loadPendingCandyTrailRedactions(): List<PendingCandyTrailRedaction> =
        synchronized(STORE_LOCK) {
            loadArray(KEY_PENDING_CANDY_TRAIL_REDACTIONS) { item ->
                PendingCandyTrailRedaction(
                    id = item.getString("id"),
                    tabIds = buildSet {
                        val values = item.getJSONArray("tabIds")
                        repeat(values.length()) { index ->
                            values.optString(index).takeIf(String::isNotBlank)?.let(::add)
                        }
                    },
                    sinceInclusiveMillis = item.getLong("sinceInclusiveMillis"),
                    untilExclusiveMillis = item.getLong("untilExclusiveMillis"),
                )
            }.filter { redaction ->
                redaction.id.isNotBlank() &&
                    redaction.tabIds.isNotEmpty() &&
                    redaction.sinceInclusiveMillis < redaction.untilExclusiveMillis
            }
        }

    internal fun removePendingCandyTrailRedaction(id: String): Boolean =
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val retained = loadPendingCandyTrailRedactions().filterNot { redaction ->
                    redaction.id == id
                }
                preferences.edit()
                    .putString(KEY_PENDING_CANDY_TRAIL_REDACTIONS, encodeTrailRedactions(retained))
                    .commit()
            }
        }

    internal fun loadHistoryRecordingMode(): HistoryRecordingMode = synchronized(STORE_LOCK) {
        HistoryRecordingMode.fromStoredValue(
            preferences.getString(KEY_HISTORY_RECORDING_MODE, null),
        )
    }

    internal fun saveHistoryRecordingMode(
        mode: HistoryRecordingMode,
        sessionActive: Boolean = mode == HistoryRecordingMode.ClearOnExit,
    ): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            preferences.edit()
                .putString(KEY_HISTORY_RECORDING_MODE, mode.storedId)
                .putBoolean(KEY_HISTORY_SESSION_ACTIVE, sessionActive)
                .commit()
        }
    }

    internal fun loadHistorySessionActive(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_HISTORY_SESSION_ACTIVE, false)
    }

    internal fun saveHistorySessionActive(active: Boolean): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            preferences.edit().putBoolean(KEY_HISTORY_SESSION_ACTIVE, active).commit()
        }
    }

    /** The profile whose favorites the screens outside the browser show: the active one. */
    fun loadActiveProfileId(): String = loadStoredProfiles().activeProfileId

    private fun ensureFavoritesLegacyOwnerReady() {
        val hasOwner = synchronized(STORE_LOCK) {
            preferences.contains(KEY_FAVORITES_LEGACY_OWNER)
        }
        if (hasOwner) return
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                favoritesKeyLocked(DEFAULT_PROFILE_ID)
            }
        }
    }

    // Each profile keeps its own favorites (v5 V11); `FavoriteProfileKeys` says where.
    private fun favoritesKeyLocked(profileId: String): String {
        val owner = preferences.getString(KEY_FAVORITES_LEGACY_OWNER, null)
            ?: FavoriteProfileKeys.legacyOwner(loadStoredProfiles().profiles.map(BrowserProfile::id)).also { owner ->
                preferences.edit().putString(KEY_FAVORITES_LEGACY_OWNER, owner).apply()
            }
        return FavoriteProfileKeys.key(profileId, owner)
    }

    fun loadFavorites(profileId: String = loadActiveProfileId()): List<FavoriteEntry> =
        loadFavoriteLibrary(profileId).favorites

    fun loadFavoriteLibrary(profileId: String = loadActiveProfileId()): FavoriteLibrary {
        ensureFavoritesLegacyOwnerReady()
        return synchronized(STORE_LOCK) {
            readFavoriteLibrary(preferences.getString(favoritesKeyLocked(profileId), null))
        }
    }

    private fun readFavoriteLibrary(raw: String?): FavoriteLibrary {
        raw ?: return FavoriteLibrary()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return FavoriteLibrary()
        val entries = buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let(::readFavoriteLibraryEntry)?.let(::add)
            }
        }
        return BrowsingFavoritesRules.normalizeLibrary(FavoriteLibrary(entries))
    }

    /** Every profile's favorites, for cleaning icons no profile uses any more. */
    fun loadAllFavoriteLibraries(): List<FavoriteLibrary> = synchronized(STORE_LOCK) {
        preferences.all
            .filterKeys(FavoriteProfileKeys::isFavoritesKey)
            .values
            .map { raw -> readFavoriteLibrary(raw as? String) }
    }

    fun deleteFavorites(profileId: String) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().remove(favoritesKeyLocked(profileId)).apply()
            }
        }
    }

    fun saveFavorites(favorites: List<FavoriteEntry>, profileId: String = loadActiveProfileId()) {
        saveFavoriteLibrary(FavoriteLibrary(favorites), profileId)
    }

    fun saveFavoriteLibrary(library: FavoriteLibrary, profileId: String = loadActiveProfileId()) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                saveArray(
                    key = favoritesKeyLocked(profileId),
                    values = BrowsingFavoritesRules.normalizeLibrary(library).entries,
                    write = ::writeFavoriteLibraryEntry,
                )
            }
        }
    }

    internal fun saveFavoritesCommitted(
        favorites: List<FavoriteEntry>,
        expectedCurrent: List<FavoriteEntry>? = null,
        profileId: String = loadActiveProfileId(),
    ): Boolean = saveFavoriteLibraryCommitted(
        library = FavoriteLibrary(favorites),
        expectedCurrent = expectedCurrent?.let(::FavoriteLibrary),
        profileId = profileId,
    )

    internal fun saveFavoriteLibraryCommitted(
        library: FavoriteLibrary,
        expectedCurrent: FavoriteLibrary? = null,
        profileId: String = loadActiveProfileId(),
    ): Boolean =
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) favoriteWrite@{
                val key = favoritesKeyLocked(profileId)
                if (
                    expectedCurrent != null &&
                    readFavoriteLibrary(preferences.getString(key, null)) != expectedCurrent
                ) {
                    return@favoriteWrite false
                }
                saveArrayCommitted(
                    key = key,
                    values = BrowsingFavoritesRules.normalizeLibrary(library).entries,
                    write = ::writeFavoriteLibraryEntry,
                )
            }
        }

    internal fun mergeImportedFavoritesCommitted(
        imported: List<FavoriteEntry>,
        profileId: String = loadActiveProfileId(),
    ): FavoriteBookmarkMergeResult? = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            val current = readFavoriteLibrary(preferences.getString(favoritesKeyLocked(profileId), null))
            val result = FavoriteBookmarkImportRules.merge(
                current = current.favorites,
                imported = imported,
            )
            val importedRootEntries = result.favorites.take(result.importedCount)
            val merged = FavoriteLibrary(
                entries = importedRootEntries + current.entries,
            )
            if (
                result.importedCount == 0 ||
                saveFavoriteLibraryCommitted(
                    library = merged,
                    expectedCurrent = current,
                    profileId = profileId,
                )
            ) {
                result
            } else {
                null
            }
        }
    }

    fun loadBlockerSettings(): BlockerSettings = synchronized(STORE_LOCK) {
        BlockerSettings(
            blockAdsAndTrackers = preferences.getBoolean(KEY_BLOCK_ADS, true),
            hideCookieConsent = preferences.getBoolean(KEY_HIDE_CONSENT, true),
            blockThirdPartyCookies = preferences.getBoolean(KEY_BLOCK_THIRD_PARTY_COOKIES, true),
        )
    }

    fun saveBlockerSettings(settings: BlockerSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit()
                    .putBoolean(KEY_BLOCK_ADS, settings.blockAdsAndTrackers)
                    .putBoolean(KEY_HIDE_CONSENT, settings.hideCookieConsent)
                    .putBoolean(KEY_BLOCK_THIRD_PARTY_COOKIES, settings.blockThirdPartyCookies)
                    .apply()
            }
        }
    }

    fun loadPermanentSiteExceptions(): Map<String, Set<String>> = synchronized(STORE_LOCK) {
        loadProfileHosts(KEY_SITE_EXCEPTIONS)
    }

    fun savePermanentSiteExceptions(exceptions: Map<String, Set<String>>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                saveProfileHosts(KEY_SITE_EXCEPTIONS, exceptions)
            }
        }
    }

    fun loadMutedDomains(): Map<String, Set<String>> = synchronized(STORE_LOCK) {
        loadProfileHosts(
            key = KEY_MUTED_DOMAINS,
            normalizeHost = DomainMuteRules::normalizedDomain,
            limit = DomainMuteRules.MAX_PER_PROFILE,
        )
    }

    fun saveMutedDomains(domainsByProfile: Map<String, Set<String>>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                saveProfileHosts(
                    key = KEY_MUTED_DOMAINS,
                    hostsByProfile = domainsByProfile,
                    normalizeHost = DomainMuteRules::normalizedDomain,
                    limit = DomainMuteRules.MAX_PER_PROFILE,
                )
            }
        }
    }

    fun loadDesktopViewDomains(): Map<String, Set<String>> = synchronized(STORE_LOCK) {
        loadProfileHosts(
            key = KEY_DESKTOP_VIEW_DOMAINS,
            normalizeHost = DesktopSiteRules::normalizedDomain,
            limit = DesktopSiteRules.MAX_PER_PROFILE,
        )
    }

    fun saveDesktopViewDomains(domainsByProfile: Map<String, Set<String>>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                saveProfileHosts(
                    key = KEY_DESKTOP_VIEW_DOMAINS,
                    hostsByProfile = domainsByProfile,
                    normalizeHost = DesktopSiteRules::normalizedDomain,
                    limit = DesktopSiteRules.MAX_PER_PROFILE,
                )
            }
        }
    }

    fun loadAlwaysBlockPopupDomains(): Map<String, Set<String>> = synchronized(STORE_LOCK) {
        loadProfileHosts(
            key = KEY_ALWAYS_BLOCK_POPUP_DOMAINS,
            normalizeHost = PopupSiteRules::normalizedDomain,
            limit = PopupSiteRules.MAX_PER_PROFILE,
        )
    }

    fun saveAlwaysBlockPopupDomains(domainsByProfile: Map<String, Set<String>>) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                saveProfileHosts(
                    key = KEY_ALWAYS_BLOCK_POPUP_DOMAINS,
                    hostsByProfile = domainsByProfile,
                    normalizeHost = PopupSiteRules::normalizedDomain,
                    limit = PopupSiteRules.MAX_PER_PROFILE,
                )
            }
        }
    }

    fun loadSitePrivacyOverrides(): Map<String, Map<String, SitePrivacyOverrides>> =
        synchronized(STORE_LOCK) {
            loadArray(KEY_SITE_PRIVACY_OVERRIDES) { item ->
                Triple(
                    item.optString("profileId"),
                    item.optString("host"),
                    SitePrivacyOverrides(
                        cookieBannerRemovalDisabled = when {
                            item.has("cookieBannerRemovalDisabledOverride") ->
                                item.optBoolean("cookieBannerRemovalDisabledOverride")
                            item.optBoolean("cookieBannerRemovalDisabled", false) -> true
                            else -> null
                        },
                        forceVerticalScrolling = when {
                            item.has("forceVerticalScrollingOverride") ->
                                item.optBoolean("forceVerticalScrollingOverride")
                            item.optBoolean("forceVerticalScrolling", false) -> true
                            else -> null
                        },
                        forcePageZooming = item.optBoolean("forcePageZoomingOverride", false)
                            .takeIf { item.has("forcePageZoomingOverride") },
                        forceSafeArea = item.optBoolean("forceSafeAreaOverride", false)
                            .takeIf { item.has("forceSafeAreaOverride") },
                        thirdPartyLoginAllowed = item.optBoolean(
                            "thirdPartyLoginAllowedOverride",
                            false,
                        ).takeIf { item.has("thirdPartyLoginAllowedOverride") },
                        captchaCompatibilityAllowed = item.optBoolean(
                            "captchaCompatibilityAllowedOverride",
                            false,
                        ).takeIf { item.has("captchaCompatibilityAllowedOverride") },
                        strictProtection = item.optBoolean("strictProtectionOverride", false)
                            .takeIf { item.has("strictProtectionOverride") },
                        deAmpDisabled = item.optBoolean("deAmpDisabledOverride", false)
                            .takeIf { item.has("deAmpDisabledOverride") },
                        fingerprintingProtectionDisabled = item.optBoolean(
                            "fingerprintingProtectionDisabledOverride",
                            false,
                        ).takeIf { item.has("fingerprintingProtectionDisabledOverride") },
                    ),
                )
            }.mapNotNull { (profileId, host, overrides) ->
                val safeProfileId = profileId.trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val safeHost = SiteExceptionRules.normalizedException(host) ?: return@mapNotNull null
                if (overrides.isDefault) return@mapNotNull null
                Triple(safeProfileId, safeHost, overrides)
            }.groupBy(Triple<String, String, SitePrivacyOverrides>::first)
                .mapValues { (_, entries) ->
                    entries.asSequence()
                        .distinctBy { it.second }
                        .take(SiteExceptionRules.MAX_PER_PROFILE)
                        .associate { (_, host, overrides) -> host to overrides }
                }
        }

    fun saveSitePrivacyOverrides(
        overridesByProfile: Map<String, Map<String, SitePrivacyOverrides>>,
    ) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val values = overridesByProfile.asSequence()
                    .flatMap { (profileId, overridesByHost) ->
                        val safeProfileId = profileId.trim()
                        if (safeProfileId.isEmpty()) return@flatMap emptySequence()
                        overridesByHost.asSequence()
                            .mapNotNull { (host, overrides) ->
                                val safeHost = SiteExceptionRules.normalizedException(host)
                                    ?: return@mapNotNull null
                                if (overrides.isDefault) null else Triple(safeProfileId, safeHost, overrides)
                            }
                            .distinctBy { it.second }
                            .take(SiteExceptionRules.MAX_PER_PROFILE)
                    }
                    .sortedWith(compareBy({ it.first }, { it.second }))
                    .toList()
                saveArray(KEY_SITE_PRIVACY_OVERRIDES, values) { (profileId, host, overrides) ->
                    JSONObject()
                        .put("profileId", profileId)
                        .put("host", host)
                        .also { item ->
                            overrides.cookieBannerRemovalDisabled?.let { disabled ->
                                item.put("cookieBannerRemovalDisabledOverride", disabled)
                            }
                            overrides.forceVerticalScrolling?.let { enabled ->
                                item.put("forceVerticalScrollingOverride", enabled)
                            }
                            overrides.forcePageZooming?.let { enabled ->
                                item.put("forcePageZoomingOverride", enabled)
                            }
                            overrides.forceSafeArea?.let { enabled ->
                                item.put("forceSafeAreaOverride", enabled)
                            }
                            overrides.thirdPartyLoginAllowed?.let { enabled ->
                                item.put("thirdPartyLoginAllowedOverride", enabled)
                            }
                            overrides.captchaCompatibilityAllowed?.let { enabled ->
                                item.put("captchaCompatibilityAllowedOverride", enabled)
                            }
                            overrides.strictProtection?.let { strict ->
                                item.put("strictProtectionOverride", strict)
                            }
                            overrides.deAmpDisabled?.let { disabled ->
                                item.put("deAmpDisabledOverride", disabled)
                            }
                            overrides.fingerprintingProtectionDisabled?.let { disabled ->
                                item.put("fingerprintingProtectionDisabledOverride", disabled)
                            }
                        }
                }
            }
        }
    }

    private fun loadProfileHosts(
        key: String,
        normalizeHost: (String?) -> String? = SiteExceptionRules::normalizedException,
        limit: Int = SiteExceptionRules.MAX_PER_PROFILE,
    ): Map<String, Set<String>> =
        loadArray(key) { item ->
            item.optString("profileId") to item.optString("host")
        }.mapNotNull { (profileId, host) ->
            val safeProfileId = profileId.trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val safeHost = normalizeHost(host) ?: return@mapNotNull null
            safeProfileId to safeHost
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, hosts) ->
                hosts.distinct().take(limit).toSet()
            }

    private fun saveProfileHosts(
        key: String,
        hostsByProfile: Map<String, Set<String>>,
        normalizeHost: (String?) -> String? = SiteExceptionRules::normalizedException,
        limit: Int = SiteExceptionRules.MAX_PER_PROFILE,
    ) {
        val values = hostsByProfile.asSequence()
            .flatMap { (profileId, hosts) ->
                val safeProfileId = profileId.trim()
                if (safeProfileId.isEmpty()) return@flatMap emptySequence()
                hosts.asSequence()
                    .mapNotNull(normalizeHost)
                    .distinct()
                    .take(limit)
                    .map { host -> safeProfileId to host }
            }
            .distinct()
            .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            .toList()
        saveArray(key, values) { (profileId, host) ->
            JSONObject()
                .put("profileId", profileId)
                .put("host", host)
        }
    }

    fun loadInactiveTabLifetime(): InactiveTabLifetime = synchronized(STORE_LOCK) {
        InactiveTabLifetime.fromWireValue(preferences.getString(KEY_INACTIVE_TAB_LIFETIME, null))
    }

    fun saveInactiveTabLifetime(lifetime: InactiveTabLifetime) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_INACTIVE_TAB_LIFETIME, lifetime.wireValue).apply()
            }
        }
    }

    fun loadArchiveInactiveTabs(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_ARCHIVE_INACTIVE_TABS, true)
    }

    fun saveArchiveInactiveTabs(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_ARCHIVE_INACTIVE_TABS, enabled).apply()
            }
        }
    }

    fun loadPrivateTabsLockEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_PRIVATE_TABS_LOCK_ENABLED, false)
    }

    fun savePrivateTabsLockEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_PRIVATE_TABS_LOCK_ENABLED, enabled).apply()
            }
        }
    }

    fun loadPendingTabClearOnTaskRemoval(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_PENDING_TAB_CLEAR_ON_TASK_REMOVAL, false)
    }

    fun savePendingTabClearOnTaskRemoval(pending: Boolean): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            preferences.edit()
                .putBoolean(KEY_PENDING_TAB_CLEAR_ON_TASK_REMOVAL, pending)
                .commit()
        }
    }

    fun loadResidentTabLimit(
        defaultLimit: Int = defaultResidentTabLimit,
    ): Int = synchronized(STORE_LOCK) {
        runCatching {
            if (!preferences.contains(KEY_RESIDENT_TAB_LIMIT)) {
                defaultLimit
            } else {
                preferences.getInt(KEY_RESIDENT_TAB_LIMIT, defaultLimit)
            }
        }.getOrDefault(defaultLimit)
            .let(BrowserSessionResidencyRules::normalizedLimit)
    }

    fun saveResidentTabLimit(limit: Int) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit()
                    .putInt(KEY_RESIDENT_TAB_LIMIT, BrowserSessionResidencyRules.normalizedLimit(limit))
                    .apply()
            }
        }
    }

    fun loadSearchEngine(): SearchEngine = synchronized(STORE_LOCK) {
        SearchEngine.fromStableId(preferences.getString(KEY_SEARCH_ENGINE, null))
    }

    fun saveSearchEngine(searchEngine: SearchEngine) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_SEARCH_ENGINE, searchEngine.stableId).apply()
            }
        }
    }

    fun loadPageTranslationProvider(): PageTranslationProvider = synchronized(STORE_LOCK) {
        PageTranslationProvider.fromStableId(
            preferences.getString(KEY_PAGE_TRANSLATION_PROVIDER, null),
        )
    }

    fun savePageTranslationProvider(provider: PageTranslationProvider) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_PAGE_TRANSLATION_PROVIDER, provider.stableId).apply()
            }
        }
    }

    fun loadSearxngSettings(): SearxngSettings = synchronized(STORE_LOCK) {
        SearxngRules.sanitize(
            SearxngSettings(
                instanceUrl = preferences.getString(KEY_SEARXNG_INSTANCE_URL, null).orEmpty(),
                suggestionFallback = SearchSuggestionProvider.fromStableId(
                    preferences.getString(KEY_SEARXNG_SUGGESTION_FALLBACK, null),
                    fallback = SearchSuggestionProvider.None,
                ),
            ),
        )
    }

    fun saveSearxngSettings(settings: SearxngSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val safeSettings = SearxngRules.sanitize(settings)
                preferences.edit()
                    .putString(KEY_SEARXNG_INSTANCE_URL, safeSettings.instanceUrl)
                    .putString(
                        KEY_SEARXNG_SUGGESTION_FALLBACK,
                        safeSettings.suggestionFallback.stableId,
                    )
                    .apply()
            }
        }
    }

    fun loadAiModeToggleVisible(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_AI_MODE_TOGGLE_VISIBLE, false)
    }

    fun saveAiModeToggleVisible(visible: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_AI_MODE_TOGGLE_VISIBLE, visible).apply()
            }
        }
    }

    fun loadRecallEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_RECALL_ENABLED, false)
    }

    fun saveRecallEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_RECALL_ENABLED, enabled).apply()
            }
        }
    }

    fun loadSearchSuggestionProvider(
        fallback: SearchSuggestionProvider = SearchSuggestionProvider.DuckDuckGo,
    ): SearchSuggestionProvider = synchronized(STORE_LOCK) {
        SearchSuggestionProvider.fromStableId(
            preferences.getString(KEY_SEARCH_SUGGESTION_PROVIDER, null),
            fallback = fallback,
        )
    }

    fun saveSearchSuggestionProvider(provider: SearchSuggestionProvider) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_SEARCH_SUGGESTION_PROVIDER, provider.stableId).apply()
            }
        }
    }

    fun loadHistorySuggestionsEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_HISTORY_SUGGESTIONS_ENABLED, true)
    }

    fun saveHistorySuggestionsEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_HISTORY_SUGGESTIONS_ENABLED, enabled).apply()
            }
        }
    }

    fun loadDismissResistancePercent(): Int = synchronized(STORE_LOCK) {
        preferences.getInt(
            KEY_DISMISS_RESISTANCE_START_PERCENT,
            DEFAULT_DISMISS_RESISTANCE_START_PERCENT,
        ).coerceIn(MIN_DISMISS_RESISTANCE_START_PERCENT, MAX_DISMISS_RESISTANCE_START_PERCENT)
    }

    fun saveDismissResistancePercent(percent: Int) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit()
                    .putInt(
                        KEY_DISMISS_RESISTANCE_START_PERCENT,
                        percent.coerceIn(
                            MIN_DISMISS_RESISTANCE_START_PERCENT,
                            MAX_DISMISS_RESISTANCE_START_PERCENT,
                        ),
                    )
                    .apply()
            }
        }
    }

    fun loadTabOverviewMode(): TabOverviewMode = synchronized(STORE_LOCK) {
        TabOverviewMode.fromWireValue(preferences.getString(KEY_TAB_OVERVIEW_MODE, null))
    }

    fun saveTabOverviewMode(mode: TabOverviewMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_TAB_OVERVIEW_MODE, mode.wireValue).apply()
            }
        }
    }

    fun loadTabStackFolderMode(): TabOverviewMode = synchronized(STORE_LOCK) {
        TabOverviewMode.fromWireValue(
            value = preferences.getString(KEY_TAB_STACK_FOLDER_MODE, null),
            fallback = TabOverviewMode.Grid,
        )
    }

    fun saveTabStackFolderMode(mode: TabOverviewMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_TAB_STACK_FOLDER_MODE, mode.wireValue).apply()
            }
        }
    }

    fun loadTabListStartsAtBottom(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_TAB_LIST_STARTS_AT_BOTTOM, false)
    }

    fun saveTabListStartsAtBottom(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_TAB_LIST_STARTS_AT_BOTTOM, enabled).apply()
            }
        }
    }

    fun loadAutomaticTabSortingEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_AUTOMATIC_TAB_SORTING_ENABLED, false)
    }

    fun saveAutomaticTabSortingEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_AUTOMATIC_TAB_SORTING_ENABLED, enabled).apply()
            }
        }
    }

    fun loadClosedTabUndoEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_CLOSED_TAB_UNDO_ENABLED, false)
    }

    fun saveClosedTabUndoEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_CLOSED_TAB_UNDO_ENABLED, enabled).apply()
            }
        }
    }

    fun loadAddressBarDocked(): Boolean = synchronized(STORE_LOCK) {
        runCatching { preferences.getBoolean(KEY_ADDRESS_BAR_DOCKED, false) }.getOrDefault(false)
    }

    fun saveAddressBarDocked(docked: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_ADDRESS_BAR_DOCKED, docked).apply()
            }
        }
    }

    override fun loadAddressBarDockPlacement(): AddressBarDockPlacement? = synchronized(STORE_LOCK) {
        if (!loadAddressBarDocked()) return@synchronized null
        loadLastAddressBarDockPlacement() ?: AddressBarDockPlacement.Default
    }

    override fun loadLastAddressBarDockPlacement(): AddressBarDockPlacement? = synchronized(STORE_LOCK) {
        if (
            !preferences.contains(KEY_ADDRESS_BAR_DOCK_EDGE) &&
            !preferences.contains(KEY_ADDRESS_BAR_DOCK_VERTICAL_FRACTION)
        ) {
            return@synchronized null
        }
        AddressBarDockPlacement(
            edge = AddressBarDockEdge.fromWireValue(
                runCatching { preferences.getString(KEY_ADDRESS_BAR_DOCK_EDGE, null) }
                    .getOrNull(),
            ),
            verticalFraction = runCatching {
                preferences.getFloat(KEY_ADDRESS_BAR_DOCK_VERTICAL_FRACTION, 0f)
            }.getOrDefault(0f),
        ).normalized()
    }

    override fun saveAddressBarDockPlacement(placement: AddressBarDockPlacement?) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = placement?.normalized()
                preferences.edit()
                    .putBoolean(KEY_ADDRESS_BAR_DOCKED, normalized != null)
                    .apply {
                        if (normalized != null) {
                            putString(KEY_ADDRESS_BAR_DOCK_EDGE, normalized.edge.wireValue)
                            putFloat(
                                KEY_ADDRESS_BAR_DOCK_VERTICAL_FRACTION,
                                normalized.verticalFraction,
                            )
                        }
                    }
                    .apply()
            }
        }
    }

    override fun loadAddressBarDockingEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_ADDRESS_BAR_DOCKING_ENABLED, true)
    }

    override fun saveAddressBarDockingEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_ADDRESS_BAR_DOCKING_ENABLED, enabled).apply()
            }
        }
    }

    override fun loadCompactMode(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_COMPACT_MODE, false)
    }

    override fun saveCompactMode(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_COMPACT_MODE, enabled).apply()
            }
        }
    }

    fun loadExternalLinkPreviewEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_EXTERNAL_LINK_PREVIEW_ENABLED, false)
    }

    fun saveExternalLinkPreviewEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_EXTERNAL_LINK_PREVIEW_ENABLED, enabled).apply()
            }
        }
    }

    fun loadExternalAppLinkHandling(): ExternalAppLinkHandling = synchronized(STORE_LOCK) {
        ExternalAppLinkHandling.fromStableId(
            preferences.getString(KEY_EXTERNAL_APP_LINK_HANDLING, null),
        )
    }

    fun saveExternalAppLinkHandling(handling: ExternalAppLinkHandling) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_EXTERNAL_APP_LINK_HANDLING, handling.stableId).apply()
            }
        }
    }

    fun loadLinkLongPressAction(): LinkLongPressAction = synchronized(STORE_LOCK) {
        LinkLongPressAction.fromStableId(
            preferences.getString(KEY_LINK_LONG_PRESS_ACTION, null),
        )
    }

    fun saveLinkLongPressAction(action: LinkLongPressAction) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_LINK_LONG_PRESS_ACTION, action.stableId).apply()
            }
        }
    }

    override fun loadAddressBarLongPressAction(): AddressBarLongPressAction = synchronized(STORE_LOCK) {
        AddressBarLongPressAction.fromStableId(
            preferences.getString(KEY_ADDRESS_BAR_LONG_PRESS_ACTION, null),
        )
    }

    override fun saveAddressBarLongPressAction(action: AddressBarLongPressAction) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_ADDRESS_BAR_LONG_PRESS_ACTION, action.stableId).apply()
            }
        }
    }

    fun loadLinkPeekActionLayout(): LinkPeekActionLayout = synchronized(STORE_LOCK) {
        val stored = preferences.getString(KEY_LINK_PEEK_ACTION_LAYOUT, null)
            ?: return@synchronized LinkPeekActionLayout.Default
        runCatching {
            val encoded = JSONArray(stored)
            LinkPeekActionLayoutRules.fromWireValues(
                List(encoded.length()) { index -> encoded.opt(index) as? String },
            )
        }.getOrDefault(LinkPeekActionLayout.Default)
    }

    fun saveLinkPeekActionLayout(layout: LinkPeekActionLayout) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = LinkPeekActionLayoutRules.normalize(layout)
                val encoded = JSONArray().apply {
                    normalized.actions.forEach { action -> put(action?.wireValue ?: JSONObject.NULL) }
                }
                preferences.edit().putString(KEY_LINK_PEEK_ACTION_LAYOUT, encoded.toString()).apply()
            }
        }
    }

    override fun loadAddressBarActionLayout(): AddressBarActionLayout {
        val missingKey = synchronized(STORE_LOCK) {
            !preferences.contains(KEY_ADDRESS_BAR_ACTION_LAYOUT)
        }
        if (missingKey) {
            return synchronized(COMMIT_LOCK) {
                synchronized(STORE_LOCK) {
                    if (!preferences.contains(KEY_ADDRESS_BAR_ACTION_LAYOUT)) {
                        val legacyTabButtonVisible = runCatching {
                            preferences.getBoolean(KEY_TAB_BUTTON_VISIBLE, true)
                        }.getOrDefault(true)
                        val migrated = AddressBarActionLayout.Default.copy(
                            beforeAddress = AddressBarActionLayout.Default.beforeAddress
                                .takeIf { legacyTabButtonVisible }
                                .orEmpty(),
                        )
                        saveAddressBarActionLayout(migrated)
                        preferences.edit().remove(KEY_TAB_BUTTON_VISIBLE).apply()
                        migrated
                    } else {
                        loadStoredAddressBarActionLayoutLocked()
                    }
                }
            }
        }
        val (stored, normalized) = synchronized(STORE_LOCK) {
            val loaded = loadStoredAddressBarActionLayoutLocked()
            loaded to AddressBarActionLayoutRules.normalize(loaded)
        }
        if (normalized != stored) {
            saveAddressBarActionLayout(normalized)
        }
        return normalized
    }

    private fun loadStoredAddressBarActionLayoutLocked(): AddressBarActionLayout = runCatching {
        val root = JSONObject(preferences.getString(KEY_ADDRESS_BAR_ACTION_LAYOUT, null)!!)
        AddressBarActionLayoutRules.fromWireLists(
            beforeAddress = root.optJSONArray("beforeAddress").stringValues(),
            afterAddress = root.optJSONArray("afterAddress").stringValues(),
        )
    }.getOrElse { AddressBarActionLayout.Default }

    override fun saveAddressBarActionLayout(layout: AddressBarActionLayout) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = AddressBarActionLayoutRules.normalize(layout)
                val root = JSONObject()
                    .put(
                        "beforeAddress",
                        JSONArray(normalized.beforeAddress.map(AddressBarAction::wireValue)),
                    )
                    .put(
                        "afterAddress",
                        JSONArray(normalized.afterAddress.map(AddressBarAction::wireValue)),
                    )
                preferences.edit().putString(KEY_ADDRESS_BAR_ACTION_LAYOUT, root.toString()).apply()
            }
        }
    }

    fun loadBrowserMenuLayout(): BrowserMenuLayout = synchronized(STORE_LOCK) {
        val stored = preferences.getString(KEY_BROWSER_MENU_LAYOUT, null)
            ?: return@synchronized BrowserMenuLayout.Default
        runCatching {
            val root = JSONObject(stored)
            BrowserMenuLayoutRules.fromWireValues(
                root.keys().asSequence().associateWith { key -> root.optString(key) },
            )
        }.getOrDefault(BrowserMenuLayout.Default)
    }

    fun saveBrowserMenuLayout(layout: BrowserMenuLayout) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val root = JSONObject()
                BrowserMenuLayoutRules.toWireValues(layout).forEach { (entry, location) ->
                    root.put(entry, location)
                }
                preferences.edit().putString(KEY_BROWSER_MENU_LAYOUT, root.toString()).apply()
            }
        }
    }

    fun loadFullImmersiveModeEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_FULL_IMMERSIVE_MODE_ENABLED, false)
    }

    fun saveFullImmersiveModeEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_FULL_IMMERSIVE_MODE_ENABLED, enabled).apply()
            }
        }
    }

    fun loadStartupAnimationEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_STARTUP_ANIMATION_ENABLED, true)
    }

    fun saveStartupAnimationEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_STARTUP_ANIMATION_ENABLED, enabled).apply()
            }
        }
    }

    override fun loadStartupAddressFocusMode(): StartupAddressFocusMode = synchronized(STORE_LOCK) {
        StartupAddressFocusMode.fromStableId(
            preferences.getString(KEY_STARTUP_ADDRESS_FOCUS_MODE, null),
        )
    }

    override fun saveStartupAddressFocusMode(mode: StartupAddressFocusMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_STARTUP_ADDRESS_FOCUS_MODE, mode.stableId).apply()
            }
        }
    }

    fun loadHttpPasswordAutofillEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_HTTP_PASSWORD_AUTOFILL_ENABLED, false)
    }

    fun saveHttpPasswordAutofillEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_HTTP_PASSWORD_AUTOFILL_ENABLED, enabled).apply()
            }
        }
    }

    fun loadOpenHomeOnStartupEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_OPEN_HOME_ON_STARTUP_ENABLED, false)
    }

    fun saveOpenHomeOnStartupEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_OPEN_HOME_ON_STARTUP_ENABLED, enabled).apply()
            }
        }
    }

    fun loadScrollBarEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_SCROLL_BAR_ENABLED, false)
    }

    fun saveScrollBarEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_SCROLL_BAR_ENABLED, enabled).apply()
            }
        }
    }

    fun loadInlineMediaPlayerMode(): InlineMediaPlayerMode = synchronized(STORE_LOCK) {
        val storedMode = preferences.getString(KEY_INLINE_MEDIA_PLAYER_MODE, null)
        if (storedMode != null) return@synchronized InlineMediaPlayerMode.fromStableId(storedMode)
        if (preferences.getBoolean(KEY_INLINE_MEDIA_PLAYER_ENABLED, false)) {
            InlineMediaPlayerMode.ButtonInlineAndFullscreen
        } else {
            InlineMediaPlayerMode.Default
        }
    }

    fun saveInlineMediaPlayerMode(mode: InlineMediaPlayerMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit()
                    .putString(KEY_INLINE_MEDIA_PLAYER_MODE, mode.stableId)
                    .remove(KEY_INLINE_MEDIA_PLAYER_ENABLED)
                    .apply()
            }
        }
    }

    fun loadDeveloperOptionsUnlocked(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_DEVELOPER_OPTIONS_UNLOCKED, false)
    }

    fun saveDeveloperOptionsUnlocked(unlocked: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_DEVELOPER_OPTIONS_UNLOCKED, unlocked).apply()
            }
        }
    }

    fun loadDeveloperSettings(): DeveloperSettings = synchronized(STORE_LOCK) {
        DeveloperSettings(
            browserChromeScrollDispatchMode = BrowserChromeScrollDispatchMode.fromStableId(
                preferences.getString(KEY_DEVELOPER_BROWSER_CHROME_SCROLL_DISPATCH_MODE, null),
            ),
            safeAreaLayoutQuietPeriodMillis = loadBoundedInt(
                key = KEY_DEVELOPER_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
                defaultValue = DeveloperSettings.DEFAULT_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
                range = DeveloperSettings.MIN_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS..
                    DeveloperSettings.MAX_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
            ),
            safeAreaRequiredFailureCount = loadBoundedInt(
                key = KEY_DEVELOPER_SAFE_AREA_REQUIRED_FAILURE_COUNT,
                defaultValue = DeveloperSettings.DEFAULT_SAFE_AREA_REQUIRED_FAILURE_COUNT,
                range = DeveloperSettings.MIN_SAFE_AREA_REQUIRED_FAILURE_COUNT..
                    DeveloperSettings.MAX_SAFE_AREA_REQUIRED_FAILURE_COUNT,
            ),
            forceSafeAreaFallback = preferences.getBoolean(
                KEY_DEVELOPER_FORCE_SAFE_AREA_FALLBACK,
                false,
            ),
            volaGeckoBlocker = preferences.getBoolean(KEY_DEVELOPER_VOLA_GECKO_BLOCKER, true),
        ).normalized()
    }

    fun saveDeveloperSettings(settings: DeveloperSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = settings.normalized()
                preferences.edit()
                    .putString(
                        KEY_DEVELOPER_BROWSER_CHROME_SCROLL_DISPATCH_MODE,
                        normalized.browserChromeScrollDispatchMode.stableId,
                    )
                    .putInt(
                        KEY_DEVELOPER_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS,
                        normalized.safeAreaLayoutQuietPeriodMillis,
                    )
                    .putInt(
                        KEY_DEVELOPER_SAFE_AREA_REQUIRED_FAILURE_COUNT,
                        normalized.safeAreaRequiredFailureCount,
                    )
                    .putBoolean(
                        KEY_DEVELOPER_FORCE_SAFE_AREA_FALLBACK,
                        normalized.forceSafeAreaFallback,
                    )
                    .putBoolean(KEY_DEVELOPER_VOLA_GECKO_BLOCKER, normalized.volaGeckoBlocker)
                    .apply()
            }
        }
    }

    fun loadVideoAutoplayBlocked(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_VIDEO_AUTOPLAY_BLOCKED, true)
    }

    fun saveVideoAutoplayBlocked(blocked: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_VIDEO_AUTOPLAY_BLOCKED, blocked).apply()
            }
        }
    }

    fun loadWebRtcProtectionMode(): WebRtcProtectionMode = synchronized(STORE_LOCK) {
        WebRtcProtectionMode.fromStableId(
            preferences.getString(KEY_WEBRTC_PROTECTION_MODE, null),
        )
    }

    fun saveWebRtcProtectionMode(mode: WebRtcProtectionMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_WEBRTC_PROTECTION_MODE, mode.stableId).apply()
            }
        }
    }

    fun loadPrivacySignalSettings(): PrivacySignalSettings = synchronized(STORE_LOCK) {
        PrivacySignalSettings(
            doNotTrackEnabled = preferences.getBoolean(KEY_DO_NOT_TRACK_ENABLED, true),
            globalPrivacyControlEnabled = preferences.getBoolean(
                KEY_GLOBAL_PRIVACY_CONTROL_ENABLED,
                true,
            ),
        )
    }

    fun savePrivacySignalSettings(settings: PrivacySignalSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit()
                    .putBoolean(KEY_DO_NOT_TRACK_ENABLED, settings.doNotTrackEnabled)
                    .putBoolean(
                        KEY_GLOBAL_PRIVACY_CONTROL_ENABLED,
                        settings.globalPrivacyControlEnabled,
                    )
                    .apply()
            }
        }
    }

    fun loadAutoDeAmpEnabled(): Boolean = synchronized(STORE_LOCK) {
        preferences.getBoolean(KEY_AUTO_DE_AMP_ENABLED, true)
    }

    fun saveAutoDeAmpEnabled(enabled: Boolean) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putBoolean(KEY_AUTO_DE_AMP_ENABLED, enabled).apply()
            }
        }
    }

    fun loadDnsOverHttpsSettings(): DnsOverHttpsSettings = synchronized(STORE_LOCK) {
        DnsOverHttpsRules.sanitize(
            DnsOverHttpsSettings(
                provider = DnsOverHttpsProvider.fromStableId(
                    preferences.getString(KEY_DNS_OVER_HTTPS_PROVIDER, null),
                ),
                customEndpoint = preferences.getString(KEY_DNS_OVER_HTTPS_CUSTOM_ENDPOINT, "")
                    .orEmpty(),
            ),
        )
    }

    fun saveDnsOverHttpsSettings(settings: DnsOverHttpsSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val sanitized = DnsOverHttpsRules.sanitize(settings)
                preferences.edit()
                    .putString(KEY_DNS_OVER_HTTPS_PROVIDER, sanitized.provider.stableId)
                    .putString(KEY_DNS_OVER_HTTPS_CUSTOM_ENDPOINT, sanitized.customEndpoint)
                    .apply()
            }
        }
    }

    fun loadHttpsOnlyMode(): HttpsOnlyMode = synchronized(STORE_LOCK) {
        HttpsOnlyMode.fromStableId(
            preferences.getString(KEY_HTTPS_ONLY_MODE, null),
        )
    }

    fun saveHttpsOnlyMode(mode: HttpsOnlyMode) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().putString(KEY_HTTPS_ONLY_MODE, mode.stableId).apply()
            }
        }
    }

    fun loadAndroidBrowserEngineKind(): AndroidBrowserEngineKind = synchronized(STORE_LOCK) {
        AndroidBrowserEngineRules.persistedKind(
            stableId = preferences.getString(KEY_ANDROID_BROWSER_ENGINE, null),
            systemWebViewOnly = BuildConfig.SYSTEM_WEBVIEW_ONLY,
        )
    }

    fun saveAndroidBrowserEngineKind(kind: AndroidBrowserEngineKind): Boolean = synchronized(COMMIT_LOCK) {
        synchronized(STORE_LOCK) {
            if (!AndroidBrowserEngineRules.canSelect(kind, BuildConfig.SYSTEM_WEBVIEW_ONLY)) {
                return@synchronized false
            }
            preferences.edit().putString(KEY_ANDROID_BROWSER_ENGINE, kind.stableId).commit()
        }
    }

    fun loadAppearanceSettings(): AppearanceSettings {
        val needsLegacyMigration = synchronized(STORE_LOCK) {
            preferences.getString(KEY_APPEARANCE_MODE, null) ==
                BrowserAppearanceMode.LEGACY_AMOLED_STABLE_ID
        }
        if (needsLegacyMigration) {
            synchronized(COMMIT_LOCK) {
                synchronized(STORE_LOCK) {
                    if (
                        preferences.getString(KEY_APPEARANCE_MODE, null) ==
                        BrowserAppearanceMode.LEGACY_AMOLED_STABLE_ID
                    ) {
                        // The OLED mode merged into Dark, which is pure black now.
                        preferences.edit()
                            .putString(KEY_APPEARANCE_MODE, BrowserAppearanceMode.Dark.stableId)
                            .apply()
                    }
                }
            }
        }
        return synchronized(STORE_LOCK) {
            val frostedTransparencyPercent = loadBoundedInt(
                key = KEY_FROSTED_TRANSPARENCY_PERCENT,
                defaultValue = AppearanceSettings.DEFAULT_FROSTED_TRANSPARENCY_PERCENT,
                range = AppearanceSettings.MIN_FROSTED_TRANSPARENCY_PERCENT..
                    AppearanceSettings.MAX_FROSTED_TRANSPARENCY_PERCENT,
            )
            val storedAppearanceMode = preferences.getString(KEY_APPEARANCE_MODE, null)
            AppearanceSettings(
                appearanceMode = BrowserAppearanceMode.fromStableId(storedAppearanceMode),
                animationsEnabled = loadBoolean(KEY_ANIMATIONS_ENABLED, true),
                forceDarkWebsites = runCatching {
                    preferences.getBoolean(KEY_FORCE_DARK_WEBSITES, false)
                }.getOrDefault(false),
                webContentFontSizePercent = loadBoundedInt(
                    key = KEY_WEB_CONTENT_FONT_SIZE_PERCENT,
                    defaultValue = AppearanceSettings.DEFAULT_WEB_CONTENT_FONT_SIZE_PERCENT,
                    range = AppearanceSettings.MIN_WEB_CONTENT_FONT_SIZE_PERCENT..
                        AppearanceSettings.MAX_WEB_CONTENT_FONT_SIZE_PERCENT,
                ),
                colorPalette = BrowserColorPalette.fromStableId(
                    preferences.getString(KEY_COLOR_PALETTE, null),
                ),
                accentOverride = preferences.getString(KEY_ACCENT_OVERRIDE, null)
                    ?.let { stored -> WorkspaceAccent.entries.firstOrNull { it.wireValue == stored } },
                density = BrowserDensity.fromStableId(preferences.getString(KEY_DENSITY, null)),
                chromeStyle = BrowserChromeStyle.fromStableId(
                    preferences.getString(KEY_CHROME_STYLE, null),
                ),
                surfaceStyle = BrowserSurfaceStyle.fromStableId(
                    preferences.getString(KEY_SURFACE_STYLE, null),
                ),
                shapeStyle = BrowserShapeStyle.fromStableId(
                    preferences.getString(KEY_SHAPE_STYLE, null),
                ),
                addressBarStyle = BrowserAddressBarStyle.fromStableId(
                    preferences.getString(KEY_ADDRESS_BAR_STYLE, null),
                ),
                addressBarColorPreset = BrowserAddressBarColorPreset.fromStableId(
                    preferences.getString(KEY_ADDRESS_BAR_COLOR_PRESET, null),
                ),
                addressBarCustomColorHex = preferences.getString(
                    KEY_ADDRESS_BAR_CUSTOM_COLOR_HEX,
                    null,
                ).orEmpty(),
                frostedTransparencyPercent = frostedTransparencyPercent,
                frostedAddressBarTransparencyPercent = loadBoundedInt(
                    key = KEY_FROSTED_ADDRESS_BAR_TRANSPARENCY_PERCENT,
                    defaultValue = frostedTransparencyPercent,
                    range = AppearanceSettings.MIN_FROSTED_TRANSPARENCY_PERCENT..
                        AppearanceSettings.MAX_FROSTED_TRANSPARENCY_PERCENT,
                ),
                frostedBlurPercent = loadBoundedInt(
                    key = KEY_FROSTED_BLUR_PERCENT,
                    defaultValue = AppearanceSettings.DEFAULT_FROSTED_BLUR_PERCENT,
                    range = AppearanceSettings.MIN_FROSTED_BLUR_PERCENT..
                        AppearanceSettings.MAX_FROSTED_BLUR_PERCENT,
                ),
            ).normalized()
        }
    }

    fun saveAppearanceSettings(settings: AppearanceSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = settings.normalized()
                preferences.edit()
                    .putString(KEY_APPEARANCE_MODE, normalized.appearanceMode.stableId)
                    .putBoolean(KEY_ANIMATIONS_ENABLED, normalized.animationsEnabled)
                    .putBoolean(KEY_FORCE_DARK_WEBSITES, normalized.forceDarkWebsites)
                    .putInt(KEY_WEB_CONTENT_FONT_SIZE_PERCENT, normalized.webContentFontSizePercent)
                    .putString(KEY_COLOR_PALETTE, normalized.colorPalette.stableId)
                    .putString(KEY_ACCENT_OVERRIDE, normalized.accentOverride?.wireValue)
                    .putString(KEY_DENSITY, normalized.density.stableId)
                    .putString(KEY_CHROME_STYLE, normalized.chromeStyle.stableId)
                    .putString(KEY_SURFACE_STYLE, normalized.surfaceStyle.stableId)
                    .putString(KEY_SHAPE_STYLE, normalized.shapeStyle.stableId)
                    .putString(KEY_ADDRESS_BAR_STYLE, normalized.addressBarStyle.stableId)
                    .putString(KEY_ADDRESS_BAR_COLOR_PRESET, normalized.addressBarColorPreset.stableId)
                    .putString(KEY_ADDRESS_BAR_CUSTOM_COLOR_HEX, normalized.addressBarCustomColorHex)
                    .putInt(
                        KEY_FROSTED_TRANSPARENCY_PERCENT,
                        normalized.frostedTransparencyPercent,
                    )
                    .putInt(
                        KEY_FROSTED_ADDRESS_BAR_TRANSPARENCY_PERCENT,
                        normalized.frostedAddressBarTransparencyPercent,
                    )
                    .putInt(KEY_FROSTED_BLUR_PERCENT, normalized.frostedBlurPercent)
                    .apply()
            }
        }
    }

    private fun loadBoolean(key: String, defaultValue: Boolean): Boolean =
        runCatching { preferences.getBoolean(key, defaultValue) }.getOrDefault(defaultValue)

    private fun loadBoundedInt(
        key: String,
        defaultValue: Int,
        range: IntRange,
    ): Int = runCatching { preferences.getInt(key, defaultValue) }
        .getOrDefault(defaultValue)
        .coerceIn(range)

    fun loadDownloadSettings(): BrowserDownloadSettings = synchronized(STORE_LOCK) {
        BrowserDownloadSettings(
            managerMode = DownloadManagerMode.fromStableId(
                preferences.getString(KEY_DOWNLOAD_MANAGER_MODE, null),
            ),
            externalManagerId = preferences.getString(KEY_EXTERNAL_DOWNLOAD_MANAGER_ID, null),
            shareSessionDataWithOneDm = preferences.getBoolean(
                KEY_SHARE_SESSION_DATA_WITH_ONE_DM,
                false,
            ),
            downloadSubdirectory = preferences.getString(KEY_DOWNLOAD_SUBDIRECTORY, null),
        ).normalized()
    }

    fun saveDownloadSettings(settings: BrowserDownloadSettings) {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                val normalized = settings.normalized()
                preferences.edit()
                    .putString(KEY_DOWNLOAD_MANAGER_MODE, normalized.managerMode.stableId)
                    .apply {
                        if (normalized.externalManagerId == null) {
                            remove(KEY_EXTERNAL_DOWNLOAD_MANAGER_ID)
                        } else {
                            putString(KEY_EXTERNAL_DOWNLOAD_MANAGER_ID, normalized.externalManagerId)
                        }
                    }
                    .putBoolean(
                        KEY_SHARE_SESSION_DATA_WITH_ONE_DM,
                        normalized.shareSessionDataWithOneDm,
                    )
                    .apply {
                        if (normalized.downloadSubdirectory == null) {
                            remove(KEY_DOWNLOAD_SUBDIRECTORY)
                        } else {
                            putString(KEY_DOWNLOAD_SUBDIRECTORY, normalized.downloadSubdirectory)
                        }
                    }
                    .apply()
            }
        }
    }

    fun clearLegacyWebContentEdgeToEdgePreference() {
        synchronized(COMMIT_LOCK) {
            synchronized(STORE_LOCK) {
                preferences.edit().remove(KEY_WEB_CONTENT_EDGE_TO_EDGE).apply()
            }
        }
    }

    private fun <T> loadArray(key: String, read: (JSONObject) -> T): List<T> =
        preferences.getString(key, null)?.let { raw -> decodeArray(raw, read) }.orEmpty()

    private fun <T> saveArray(key: String, values: List<T>, write: (T) -> JSONObject) {
        val array = JSONArray()
        values.forEach { array.put(write(it)) }
        preferences.edit().putString(key, array.toString()).apply()
    }

    private fun <T> saveArrayCommitted(
        key: String,
        values: List<T>,
        write: (T) -> JSONObject,
    ): Boolean = runCatching {
        val array = JSONArray()
        values.forEach { array.put(write(it)) }
        preferences.edit().putString(key, array.toString()).commit()
    }.getOrDefault(false)

    private fun JSONArray?.stringValues(): List<String> = buildList {
        val source = this@stringValues ?: return@buildList
        for (index in 0 until source.length()) {
            (source.opt(index) as? String)?.let(::add)
        }
    }

    private fun encodeHistory(history: List<HistoryEntry>): String {
        val array = JSONArray()
        history.forEach { entry ->
            array.put(
                JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("lastVisitedAt", entry.lastVisitedAt)
                    .put("profileId", entry.profileId)
                    .put("visitId", entry.visitId),
            )
        }
        return array.toString()
    }

    private fun encodeTrailRedactions(redactions: List<PendingCandyTrailRedaction>): String {
        val array = JSONArray()
        redactions.forEach { redaction ->
            array.put(
                JSONObject()
                    .put("id", redaction.id)
                    .put("tabIds", JSONArray(redaction.tabIds.toList()))
                    .put("sinceInclusiveMillis", redaction.sinceInclusiveMillis)
                    .put("untilExclusiveMillis", redaction.untilExclusiveMillis),
            )
        }
        return array.toString()
    }

    private class PendingSessionSnapshot(
        var tabs: List<BrowserTab> = emptyList(),
        var selectedTabId: String = "",
        var hasTabsUpdate: Boolean = false,
        var tabStacks: List<TabStack> = emptyList(),
        var tabStacksReferenceTabs: List<BrowserTab> = emptyList(),
        var hasTabStacksUpdate: Boolean = false,
        var profiles: List<BrowserProfile> = emptyList(),
        var activeProfileId: String = "",
        var hasProfilesUpdate: Boolean = false,
        var generation: Long = 0L,
    ) {
        val hasAnyUpdate: Boolean
            get() = hasTabsUpdate || hasTabStacksUpdate || hasProfilesUpdate

        fun copySnapshot(): PendingSessionSnapshot = PendingSessionSnapshot(
            tabs = tabs,
            selectedTabId = selectedTabId,
            hasTabsUpdate = hasTabsUpdate,
            tabStacks = tabStacks,
            tabStacksReferenceTabs = tabStacksReferenceTabs,
            hasTabStacksUpdate = hasTabStacksUpdate,
            profiles = profiles,
            activeProfileId = activeProfileId,
            hasProfilesUpdate = hasProfilesUpdate,
            generation = generation,
        )
    }

    companion object {
        // Process-wide lock shared across all BrowserSessionStore instances (activities, workers)
        // to serialize in-memory state and read-modify-write sequences.
        private val STORE_LOCK = Any()
        private val COMMIT_LOCK = Any()
        @OptIn(ExperimentalCoroutinesApi::class)
        private val DEFAULT_IO_DISPATCHER: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
        internal const val DEFAULT_PERSIST_DEBOUNCE_MILLIS = 150L

        @Volatile
        private var instance: BrowserSessionStore? = null

        fun getInstance(context: Context): BrowserSessionStore =
            instance ?: synchronized(STORE_LOCK) {
                instance ?: BrowserSessionStore(context.applicationContext).also { instance = it }
            }

        const val PREFERENCES_NAME = "browser_session"
        const val KEY_TABS = "tabs"
        const val KEY_SELECTED_TAB = "selected_tab"
        const val KEY_TAB_STACKS = "tab_stacks"
        const val KEY_PROFILES = "profiles"
        const val KEY_ACTIVE_PROFILE = "active_profile"
        const val KEY_PROFILES_ENABLED = "profiles_enabled"
        const val KEY_BLOCK_ADS = "block_ads"
        const val KEY_HIDE_CONSENT = "hide_consent"
        const val KEY_BLOCK_THIRD_PARTY_COOKIES = "block_third_party_cookies"
        const val KEY_SITE_EXCEPTIONS = "site_exceptions"
        const val KEY_MUTED_DOMAINS = "muted_domains"
        const val KEY_DESKTOP_VIEW_DOMAINS = "desktop_view_domains"
        const val KEY_ALWAYS_BLOCK_POPUP_DOMAINS = "always_block_popup_domains"
        const val KEY_SITE_PRIVACY_OVERRIDES = "site_privacy_overrides"
        const val KEY_HISTORY = "history"
        const val KEY_HISTORY_RECORDING_MODE = "history_recording_mode"
        const val KEY_HISTORY_SESSION_ACTIVE = "history_session_active"
        const val KEY_PENDING_CANDY_TRAIL_REDACTIONS = "pending_candy_trail_redactions"
        const val KEY_FAVORITES_LEGACY_OWNER = "favorites_legacy_owner"
        const val KEY_INACTIVE_TAB_LIFETIME = "inactive_tab_lifetime"
        const val KEY_ARCHIVE_INACTIVE_TABS = "archive_inactive_tabs"
        const val KEY_PRIVATE_TABS_LOCK_ENABLED = "private_tabs_lock_enabled"
        const val KEY_PENDING_TAB_CLEAR_ON_TASK_REMOVAL =
            "pending_tab_clear_on_task_removal"
        const val KEY_RESIDENT_TAB_LIMIT = "resident_tab_limit"
        const val KEY_SEARCH_ENGINE = "search_engine"
        const val KEY_PAGE_TRANSLATION_PROVIDER = "page_translation_provider"
        const val KEY_SEARXNG_INSTANCE_URL = "searxng_instance_url"
        const val KEY_SEARXNG_SUGGESTION_FALLBACK = "searxng_suggestion_fallback"
        const val KEY_AI_MODE_TOGGLE_VISIBLE = "ai_mode_toggle_visible"
        const val KEY_RECALL_ENABLED = "recall_enabled"
        const val KEY_SEARCH_SUGGESTION_PROVIDER = "search_suggestion_provider"
        const val KEY_HISTORY_SUGGESTIONS_ENABLED = "history_suggestions_enabled"
        const val KEY_DISMISS_RESISTANCE_START_PERCENT = "dismiss_resistance_start_percent"
        const val KEY_TAB_OVERVIEW_MODE = "tab_overview_mode"
        const val KEY_TAB_STACK_FOLDER_MODE = "tab_stack_folder_mode"
        const val KEY_TAB_LIST_STARTS_AT_BOTTOM = "tab_list_starts_at_bottom"
        const val KEY_AUTOMATIC_TAB_SORTING_ENABLED = "automatic_tab_sorting_enabled"
        const val KEY_CLOSED_TAB_UNDO_ENABLED = "closed_tab_undo_enabled"
        const val KEY_ADDRESS_BAR_DOCKED = "address_bar_docked"
        const val KEY_ADDRESS_BAR_DOCK_EDGE = "address_bar_dock_edge"
        const val KEY_ADDRESS_BAR_DOCK_VERTICAL_FRACTION =
            "address_bar_dock_vertical_fraction"
        const val KEY_ADDRESS_BAR_DOCKING_ENABLED = "address_bar_docking_enabled"
        const val KEY_COMPACT_MODE = "compact_mode"
        const val KEY_EXTERNAL_LINK_PREVIEW_ENABLED = "external_link_preview_enabled"
        const val KEY_EXTERNAL_APP_LINK_HANDLING = "external_app_link_handling"
        const val KEY_LINK_LONG_PRESS_ACTION = "link_long_press_action"
        const val KEY_ADDRESS_BAR_LONG_PRESS_ACTION = "address_bar_long_press_action"
        const val KEY_LINK_PEEK_ACTION_LAYOUT = "link_peek_action_layout"
        const val KEY_ADDRESS_BAR_ACTION_LAYOUT = "address_bar_action_layout"
        const val KEY_BROWSER_MENU_LAYOUT = "browser_menu_layout"
        const val KEY_TAB_BUTTON_VISIBLE = "tab_button_visible"
        const val KEY_FULL_IMMERSIVE_MODE_ENABLED = "full_immersive_mode_enabled"
        const val KEY_STARTUP_ANIMATION_ENABLED = "startup_animation_enabled"
        const val KEY_STARTUP_ADDRESS_FOCUS_MODE = "startup_address_focus_mode"
        const val KEY_HTTP_PASSWORD_AUTOFILL_ENABLED = "http_password_autofill_enabled"
        const val KEY_OPEN_HOME_ON_STARTUP_ENABLED = "open_home_on_startup_enabled"
        const val KEY_SCROLL_BAR_ENABLED = "scroll_bar_enabled"
        const val KEY_INLINE_MEDIA_PLAYER_ENABLED = "inline_media_player_enabled"
        const val KEY_INLINE_MEDIA_PLAYER_MODE = "inline_media_player_mode"
        const val KEY_DEVELOPER_OPTIONS_UNLOCKED = "developer_options_unlocked"
        const val KEY_DEVELOPER_BROWSER_CHROME_SCROLL_DISPATCH_MODE =
            "developer_browser_chrome_scroll_dispatch_mode"
        const val KEY_DEVELOPER_SAFE_AREA_LAYOUT_QUIET_PERIOD_MILLIS =
            "developer_safe_area_layout_quiet_period_millis"
        const val KEY_DEVELOPER_SAFE_AREA_REQUIRED_FAILURE_COUNT =
            "developer_safe_area_required_failure_count"
        const val KEY_DEVELOPER_FORCE_SAFE_AREA_FALLBACK =
            "developer_force_safe_area_fallback"
        // A new key: every save of the developer options wrote the old one, off while the blocker
        // was in progress, and it must not keep the blocker off now that it is on by default.
        const val KEY_DEVELOPER_VOLA_GECKO_BLOCKER = "developer_vola_gecko_blocker_on"
        const val KEY_VIDEO_AUTOPLAY_BLOCKED = "video_autoplay_blocked"
        const val KEY_WEBRTC_PROTECTION_MODE = "webrtc_protection_mode"
        const val KEY_DO_NOT_TRACK_ENABLED = "do_not_track_enabled"
        const val KEY_GLOBAL_PRIVACY_CONTROL_ENABLED = "global_privacy_control_enabled"
        const val KEY_AUTO_DE_AMP_ENABLED = "auto_de_amp_enabled"
        const val KEY_DNS_OVER_HTTPS_PROVIDER = "dns_over_https_provider"
        const val KEY_DNS_OVER_HTTPS_CUSTOM_ENDPOINT = "dns_over_https_custom_endpoint"
        const val KEY_HTTPS_ONLY_MODE = "https_only_mode"
        const val KEY_ANDROID_BROWSER_ENGINE = "android_browser_engine"
        const val KEY_APPEARANCE_MODE = "appearance_mode"
        const val KEY_ANIMATIONS_ENABLED = "appearance_animations_enabled"
        const val KEY_FORCE_DARK_WEBSITES = "force_dark_websites"
        const val KEY_WEB_CONTENT_FONT_SIZE_PERCENT = "web_content_font_size_percent"
        const val KEY_COLOR_PALETTE = "color_palette"
        const val KEY_ACCENT_OVERRIDE = "accent_override"
        const val KEY_DENSITY = "density"
        const val KEY_CHROME_STYLE = "chrome_style"
        const val KEY_SURFACE_STYLE = "surface_style"
        const val KEY_SHAPE_STYLE = "shape_style"
        const val KEY_ADDRESS_BAR_STYLE = "address_bar_style"
        const val KEY_ADDRESS_BAR_COLOR_PRESET = "address_bar_color_preset"
        const val KEY_ADDRESS_BAR_CUSTOM_COLOR_HEX = "address_bar_custom_color_hex"
        const val KEY_FROSTED_TRANSPARENCY_PERCENT = "frosted_transparency_percent"
        const val KEY_FROSTED_ADDRESS_BAR_TRANSPARENCY_PERCENT =
            "frosted_address_bar_transparency_percent"
        const val KEY_FROSTED_BLUR_PERCENT = "frosted_blur_percent"
        const val KEY_DOWNLOAD_MANAGER_MODE = "download_manager_mode"
        const val KEY_EXTERNAL_DOWNLOAD_MANAGER_ID = "external_download_manager_id"
        const val KEY_DOWNLOAD_SUBDIRECTORY = "download_subdirectory"
        const val KEY_SHARE_SESSION_DATA_WITH_ONE_DM = "share_session_data_with_one_dm"
        const val KEY_WEB_CONTENT_EDGE_TO_EDGE = "web_content_edge_to_edge"
        const val DEFAULT_DISMISS_RESISTANCE_START_PERCENT = 40
        const val MIN_DISMISS_RESISTANCE_START_PERCENT = 10
        const val MAX_DISMISS_RESISTANCE_START_PERCENT = 90
        private const val MAX_TAB_STACKS_JSON_LENGTH = 256 * 1024

        /**
         * The saved tabs, each entry on its own: an entry that cannot be read is left out, not the
         * whole list, because the next save would write the empty list over every tab.
         */
        fun decodeTabs(raw: String, nowMillis: Long): List<BrowserTab> {
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val tabs = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").takeIf(String::isNotBlank) ?: continue
                    add(
                        BrowserTab(
                            id = id,
                            lastAccessedAt = item.optLong("lastAccessedAt")
                                .takeIf { it > 0L }
                                ?: nowMillis,
                            openerTabId = item.optString("openerTabId")
                                .takeIf(String::isNotBlank),
                            profileId = item.optString("profileId", DEFAULT_PROFILE_ID)
                                .takeIf(String::isNotBlank)
                                ?: DEFAULT_PROFILE_ID,
                            isIncognito = item.optBoolean("isIncognito", false),
                            isPinned = item.optBoolean("isPinned", false),
                            title = item.optString("title", ""),
                            url = item.optString("url", BLANK_URL),
                            syncCandyId = item.optString("syncCandyId")
                                .takeIf(SyncTabRules::isValidCandyId),
                        ),
                    )
                }
            }
            return TabPinningRules.orderedTabs(TabPersistenceRules.persistentTabs(tabs))
        }

        /**
         * A saved list of [JSONObject] entries, each read on its own: an entry that cannot be read is
         * left out, not the whole list, because the next save would write what is left over it.
         */
        fun <T> decodeArray(raw: String, read: (JSONObject) -> T): List<T> {
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    runCatching { read(item) }.getOrNull()?.let(::add)
                }
            }
        }

        /**
         * The saved tab groups; as with tabs, a group that cannot be read leaves only itself out, and
         * a list over the limit keeps the groups up to it.
         */
        fun decodeTabStacks(raw: String, tabs: Collection<BrowserTab>): List<TabStack> {
            if (raw.length > MAX_TAB_STACKS_JSON_LENGTH) return emptyList()
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val stacks = buildList {
                for (index in 0 until minOf(array.length(), TabStackRules.MAX_STORED_STACKS)) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").takeIf(String::isNotBlank) ?: continue
                    val profileId = item.optString("profileId").takeIf(String::isNotBlank)
                        ?: continue
                    if (!item.has("name")) continue
                    val tabIdsArray = item.optJSONArray("tabIds") ?: JSONArray()
                    if (tabIdsArray.length() > tabs.size) continue
                    val tabIds = buildList {
                        for (tabIndex in 0 until tabIdsArray.length()) {
                            tabIdsArray.optString(tabIndex)
                                .takeIf(String::isNotBlank)
                                ?.let(::add)
                        }
                    }
                    add(
                        TabStack(
                            id = id,
                            profileId = profileId,
                            name = item.optString("name"),
                            color = TabStackColor.fromWireValue(item.optString("color")),
                            tabIds = tabIds,
                            previewTabId = item.optString("previewTabId")
                                .takeIf(String::isNotBlank),
                            collapsedAnchorTabId = item.optString("collapsedAnchorTabId")
                                .takeIf(String::isNotBlank),
                            isCollapsed = item.optBoolean("isCollapsed", false),
                        ),
                    )
                }
            }
            return TabStackRules.persistent(stacks, tabs)
        }
    }
}

private fun writeFavoriteLibraryEntry(entry: FavoriteLibraryEntry): JSONObject = when (entry) {
    is FavoriteEntry -> JSONObject()
        .put("type", "favorite")
        .put("id", entry.id)
        .put("url", entry.url)
        .put("title", entry.title)
        .put("addedAt", entry.addedAt)
        .put("parentFolderId", entry.parentFolderId)
    is FavoriteFolder -> JSONObject()
        .put("type", "folder")
        .put("id", entry.id)
        .put("title", entry.title)
        .put("parentFolderId", entry.parentFolderId)
        .put("icon", entry.icon.toJson())
}

private fun readFavoriteLibraryEntry(item: JSONObject): FavoriteLibraryEntry? = runCatching {
    when (item.optString("type")) {
        "folder" -> FavoriteFolder(
            id = item.optString("id"),
            title = item.optString("title"),
            parentFolderId = item.optString("parentFolderId").takeIf(String::isNotBlank),
            icon = readFavoriteFolderIcon(item),
        )
        else -> {
            val url = item.getString("url")
            FavoriteEntry(
                url = url,
                title = item.optString("title"),
                addedAt = item.optLong("addedAt"),
                id = item.optString("id").ifBlank { favoriteEntryId(url) },
                parentFolderId = item.optString("parentFolderId").takeIf(String::isNotBlank),
            )
        }
    }
}.getOrNull()

private fun readFavoriteFolderIcon(item: JSONObject): FavoriteFolderIcon? {
    val icon = item.optJSONObject("icon") ?: return null
    return when (icon.optString("type")) {
        "emoji" -> icon.optString("value").takeIf(String::isNotBlank)
            ?.let(FavoriteFolderIcon::Emoji)
        "custom" -> FavoriteFolderIcon.Custom
        else -> null
    }
}

private fun FavoriteFolderIcon?.toJson(): Any = when (this) {
    null -> JSONObject.NULL
    is FavoriteFolderIcon.Emoji -> JSONObject().put("type", "emoji").put("value", value)
    FavoriteFolderIcon.Custom -> JSONObject().put("type", "custom")
}
