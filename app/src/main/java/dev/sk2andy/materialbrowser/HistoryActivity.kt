package dev.sk2andy.materialbrowser

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import dev.sk2andy.materialbrowser.browser.integration.HistoryActivityContract
import dev.sk2andy.materialbrowser.browser.integration.LauncherShortcutPublisher
import dev.sk2andy.materialbrowser.browser.integration.LauncherShortcutTarget
import dev.sk2andy.materialbrowser.browser.ProfileProtectionSession
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository
import dev.sk2andy.materialbrowser.data.HistoryClearRequest
import dev.sk2andy.materialbrowser.data.HistoryEntry
import dev.sk2andy.materialbrowser.data.RecallRepository
import dev.sk2andy.materialbrowser.reader.ReaderLibraryRepository
import dev.sk2andy.materialbrowser.reader.ReaderSnapshot
import dev.sk2andy.materialbrowser.ui.HistoryLibraryV5
import dev.sk2andy.materialbrowser.ui.LibrarySwitch
import dev.sk2andy.materialbrowser.ui.ReadLaterLibraryV5
import dev.sk2andy.materialbrowser.ui.theme.setCandyContent
import dev.sk2andy.materialbrowser.ui.theme.v5.V5ActivityRoot
import dev.sk2andy.materialbrowser.ui.v5.V5LibrarySegment
import dev.sk2andy.materialbrowser.recall.RecallMatch
import dev.sk2andy.materialbrowser.recall.RecallRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal class HistoryActivityViewModel : ViewModel() {
    var history by mutableStateOf<List<HistoryEntry>>(emptyList())
    var recallMatches by mutableStateOf<List<RecallMatch>>(emptyList())
    val clearRequests = mutableListOf<HistoryClearRequest>()
    var hasHistoryMutations = false
    var accessibleProfileIds: Set<String> = emptySet()
    var pendingCompletion: ((HistoryActivity) -> Unit)? = null
    var activeHost: HistoryActivity? = null

    val mutations = HistoryMutationQueue(
        scope = ProcessLifecycleOwner.get().lifecycleScope,
        mutex = mutationMutex,
        onIdle = ::runPendingCompletion,
    )

    fun runPendingCompletion() {
        val action = pendingCompletion ?: return
        val host = activeHost?.takeUnless { it.isDestroyed } ?: return
        pendingCompletion = null
        action(host)
    }

    fun whenIdle(action: (HistoryActivity) -> Unit) {
        if (mutations.isBusy) {
            pendingCompletion = action
        } else {
            val host = activeHost?.takeUnless { it.isDestroyed } ?: return
            action(host)
        }
    }

    fun deleteEntries(
        repository: BrowsingHistoryRepository,
        entries: List<HistoryEntry>,
        onFailed: () -> Unit,
    ) {
        mutations.enqueue {
            val previous = history
            val mutation = withContext(Dispatchers.IO) { repository.remove(entries) }
            history = mutation.history.filter { entry -> entry.profileId in accessibleProfileIds }
            if (!mutation.committed) {
                onFailed()
                return@enqueue
            }
            hasHistoryMutations = hasHistoryMutations || history != previous
            val deletedKeys = entries.mapNotNullTo(hashSetOf()) { entry ->
                RecallRules.canonicalUrl(entry.url)?.let { url -> "${entry.profileId}\u0000$url" }
            }
            recallMatches = recallMatches.filterNot { match ->
                "${match.profileId}\u0000${match.url}" in deletedKeys
            }
        }
    }

    fun clearHistory(
        repository: BrowsingHistoryRepository,
        request: HistoryClearRequest,
        onFailed: () -> Unit,
    ) {
        mutations.enqueue {
            val previous = history
            val mutation = withContext(Dispatchers.IO) { repository.clearRange(request) }
            history = mutation.history.filter { entry -> entry.profileId in accessibleProfileIds }
            if (!mutation.committed) {
                onFailed()
                return@enqueue
            }
            if (history != previous) {
                hasHistoryMutations = true
                clearRequests += request
                activeHost?.takeUnless { it.isDestroyed }?.publishClearResult()
            }
            recallMatches = recallMatches.filterNot { match ->
                match.profileId in request.profileIds &&
                    match.visitedAt >= request.sinceInclusiveMillis &&
                    match.visitedAt < request.untilExclusiveMillis
            }
        }
    }

    private companion object {
        /** One History screen's edits never interleave with a recreated screen's. */
        val mutationMutex = Mutex()
    }
}

class HistoryActivity : ComponentActivity() {
    private val model: HistoryActivityViewModel by viewModels()
    private val historyRepository by lazy { BrowsingHistoryRepository.get(this) }
    private val recallRepository by lazy { RecallRepository.get(this) }
    // The articles saved offline, read only when the v5 library shows «Read later»; null until then.
    private var readLater by mutableStateOf<List<ReaderSnapshot>?>(null)
    private var recallRequestId = 0
    private var isFullImmersiveModeEnabled = false
    private var recallEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AppDataTransferLock.isActive(this)) {
            finish()
            return
        }
        BrowsingHistoryLifecycle.install(application)
        enableEdgeToEdge()
        val store = BrowserSessionStore.getInstance(this)
        isFullImmersiveModeEnabled = store.loadFullImmersiveModeEnabled()
        applyFullImmersiveMode(isFullImmersiveModeEnabled)
        val (storedProfiles, storedActiveProfileId) = store.loadProfiles()
        val configuredProfiles = if (store.loadProfilesEnabled()) {
            storedProfiles
        } else {
            storedProfiles.take(1)
        }
        val profiles = configuredProfiles.filter { profile ->
            profile.protection == null || ProfileProtectionSession.isUnlocked(profile.id)
        }
        if (profiles.isEmpty()) {
            finish()
            return
        }
        setRecentsPreviewEnabled(profiles.none { profile -> profile.protection != null })
        model.accessibleProfileIds = profiles.mapTo(hashSetOf()) { profile -> profile.id }
        val activeProfileId = storedActiveProfileId.takeIf { candidate ->
            profiles.any { profile -> profile.id == candidate }
        } ?: profiles.first().id
        if (model.clearRequests.isEmpty()) {
            model.clearRequests += HistoryActivityContract.clearRequestsFrom(savedInstanceState)
        }
        if (model.clearRequests.isNotEmpty() || model.hasHistoryMutations) {
            publishClearResult()
        }
        if (!model.mutations.isBusy) {
            model.history = accessibleHistory()
        }
        model.activeHost = this
        model.runPendingCompletion()
        val appearanceSettings = store.loadAppearanceSettings()
        val workspaceAccent = store.loadActiveWorkspaceAccent()
        recallEnabled = store.loadRecallEnabled()

        setCandyContent(animationsEnabled = appearanceSettings.animationsEnabled) {
            val appearanceDark = appearanceSettings.usesDarkColors(isSystemInDarkTheme())
            SideEffect { applyAppearanceSystemBars(appearanceDark) }
            V5ActivityRoot(
                settings = appearanceSettings,
                workspaceAccent = workspaceAccent,
            ) {
                // «History» and «Read later» are one screen: the segment switches here, without a transition.
                var segment by rememberSaveable {
                    mutableStateOf(
                        if (HistoryActivityContract.opensReadLater(intent)) V5LibrarySegment.ReadLater else V5LibrarySegment.History,
                    )
                }
                if (segment == V5LibrarySegment.ReadLater) {
                    LaunchedEffect(Unit) { if (readLater == null) loadReadLater() }
                    ReadLaterLibraryV5(
                        snapshots = readLater,
                        onOpen = ::openReadLater,
                        onDelete = ::deleteReadLater,
                        onSwitch = { next ->
                            if (next == V5LibrarySegment.History) segment = next else switchLibrary(next)
                        },
                        onClose = { whenMutationsSaved { it.finishWithResult() } },
                        isChangingConfigurations = { isChangingConfigurations },
                    )
                    return@V5ActivityRoot
                }
                HistoryLibraryV5(
                    profileId = activeProfileId,
                    history = model.history,
                    recallMatches = model.recallMatches,
                    onRecallQuery = ::searchRecall,
                    onDelete = { entry -> model.deleteEntries(historyRepository, listOf(entry), ::showMutationFailed) },
                    onClear = { request -> model.clearHistory(historyRepository, request, ::showMutationFailed) },
                    onOpen = ::openEntry,
                    onSwitch = { next ->
                        if (next == V5LibrarySegment.ReadLater) segment = next else switchLibrary(next)
                    },
                    onClose = { whenMutationsSaved { it.finishWithResult() } },
                    onNewTab = ::openNewTab,
                    profileName = profiles.takeIf { it.size > 1 }
                        ?.firstOrNull { profile -> profile.id == activeProfileId }
                        ?.name?.takeIf(String::isNotBlank),
                    isChangingConfigurations = { isChangingConfigurations },
                )
            }
        }
    }

    override fun onDestroy() {
        if (model.activeHost === this) model.activeHost = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullImmersiveMode(isFullImmersiveModeEnabled)
    }

    override fun onResume() {
        super.onResume()
        val currentAccessibleProfileIds = BrowserSessionStore.getInstance(this).let { store ->
            val (storedProfiles) = store.loadProfiles()
            val configuredProfiles = if (store.loadProfilesEnabled()) {
                storedProfiles
            } else {
                storedProfiles.take(1)
            }
            configuredProfiles.asSequence()
                .filter { profile ->
                    profile.protection == null || ProfileProtectionSession.isUnlocked(profile.id)
                }
                .mapTo(hashSetOf()) { profile -> profile.id }
        }
        if (currentAccessibleProfileIds != model.accessibleProfileIds) {
            recreate()
            return
        }
        if (!model.mutations.isBusy) {
            model.history = accessibleHistory()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        HistoryActivityContract.saveClearRequests(outState, model.clearRequests)
        super.onSaveInstanceState(outState)
    }

    internal fun publishClearResult() {
        setResult(
            Activity.RESULT_OK,
            HistoryActivityContract.resultIntent(clearRequests = model.clearRequests),
        )
    }

    /** Pages whose text matches [query] («Page memory»), when it is on; a newer query wins. */
    private fun searchRecall(query: String, profileIds: Set<String>) {
        val requestId = ++recallRequestId
        val recallQuery = RecallRules.historyQuery(query)
        model.recallMatches = emptyList()
        if (!recallEnabled || recallQuery == null) return
        recallRepository.search(
            profileIds = profileIds,
            query = recallQuery,
            limit = RecallRules.MAX_HISTORY_RESULTS,
        ) { matches ->
            if (requestId == recallRequestId && !isFinishing) {
                model.recallMatches = matches
            }
        }
    }

    private fun openEntry(entry: HistoryEntry) = whenMutationsSaved { host ->
        host.setResult(Activity.RESULT_OK, HistoryActivityContract.resultIntent(entry, host.model.clearRequests))
        host.finish()
    }

    private fun openReadLater(snapshot: ReaderSnapshot) = whenMutationsSaved { host ->
        host.setResult(
            Activity.RESULT_OK,
            HistoryActivityContract.resultIntent(
                clearRequests = host.model.clearRequests,
                snapshotId = snapshot.id,
            ),
        )
        host.finish()
    }

    private fun loadReadLater() {
        ReaderLibraryRepository.get(this).load(isPrivate = false) { state ->
            if (!isFinishing) readLater = state.snapshots
        }
    }

    /** The row goes at once; the repository deletes the article in the background. */
    private fun deleteReadLater(snapshot: ReaderSnapshot) {
        readLater = readLater?.filterNot { it.id == snapshot.id }
        ReaderLibraryRepository.get(applicationContext).deleteSnapshot(snapshot.id, isPrivate = false) {}
    }

    /** Another segment of the v5 library: the browser starts it once this screen's edits are saved. */
    private fun switchLibrary(segment: V5LibrarySegment) = whenMutationsSaved { host ->
        host.setResult(
            Activity.RESULT_OK,
            LibrarySwitch.request(segment, HistoryActivityContract.resultIntent(clearRequests = host.model.clearRequests)),
        )
        host.finish()
        @Suppress("DEPRECATION")
        host.overridePendingTransition(0, 0)
    }

    private fun showMutationFailed() {
        Toast.makeText(applicationContext, R.string.history_clear_failed, Toast.LENGTH_SHORT).show()
    }

    /** Leaves only once every confirmed edit is saved, so the result reports all of them. */
    private fun whenMutationsSaved(action: (HistoryActivity) -> Unit) = model.whenIdle(action)

    private fun accessibleHistory(): List<HistoryEntry> =
        historyRepository.snapshot().filter { entry -> entry.profileId in model.accessibleProfileIds }

    /** The empty history's way back to browsing: a fresh tab, as the launcher's shortcut opens it. */
    private fun openNewTab() = whenMutationsSaved { host ->
        host.finishWithResult()
        host.startActivity(
            LauncherShortcutPublisher(host).launchIntent(LauncherShortcutTarget.NewTab),
        )
    }

    private fun finishWithResult() {
        if (model.hasHistoryMutations || model.clearRequests.isNotEmpty()) {
            publishClearResult()
        }
        finish()
    }
}
