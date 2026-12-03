package dev.sk2andy.materialbrowser

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.sk2andy.materialbrowser.browser.ProfileProtectionRules
import dev.sk2andy.materialbrowser.browser.ProfileProtectionSession
import dev.sk2andy.materialbrowser.browser.integration.FavoritesActivityContract
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.BrowsingFavoritesRules
import dev.sk2andy.materialbrowser.data.FavoriteBookmarkMergeResult
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteFaviconRepository
import dev.sk2andy.materialbrowser.data.FavoriteFolder
import dev.sk2andy.materialbrowser.data.FavoriteFolderIcon
import dev.sk2andy.materialbrowser.data.FavoriteFolderIconStore
import dev.sk2andy.materialbrowser.data.FavoriteLibrary
import dev.sk2andy.materialbrowser.data.FavoriteLibrarySignal
import dev.sk2andy.materialbrowser.data.FavoriteMutation
import dev.sk2andy.materialbrowser.data.FavoriteUndoRules
import dev.sk2andy.materialbrowser.ui.FavoritesLibraryV5
import dev.sk2andy.materialbrowser.ui.FavoritesSort
import dev.sk2andy.materialbrowser.ui.LibrarySwitch
import dev.sk2andy.materialbrowser.ui.theme.setCandyContent
import dev.sk2andy.materialbrowser.ui.theme.v5.V5ActivityRoot
import dev.sk2andy.materialbrowser.ui.v5.V5LibrarySegment
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FavoritesActivity : ComponentActivity() {
    private val store by lazy { BrowserSessionStore.getInstance(this) }
    // The profile whose favorites this screen edits: the active one when it opened (v5 V11).
    private val profileId by lazy { store.loadActiveProfileId() }
    private val favoriteFaviconRepository by lazy { FavoriteFaviconRepository.get(applicationContext) }
    private val folderIconStore by lazy { FavoriteFolderIconStore(applicationContext) }
    private var favoriteLibrary by mutableStateOf(FavoriteLibrary())
    private var favoriteFavicons by mutableStateOf<Map<String, Bitmap>>(emptyMap())
    private var folderIcons by mutableStateOf<Map<String, Bitmap>>(emptyMap())
    // Retain replaced images until the composition is disposed; rendered frames may still use them.
    private val retiredIcons = mutableListOf<Bitmap>()
    private var favoriteRevision = 0L
    // Observed by the screen: once a later change makes it stale, its «Undo» goes away.
    private var undoLibrary by mutableStateOf<FavoriteLibrary?>(null)
    private var isFullImmersiveModeEnabled = false
    // A destroyed screen runs nothing more; its queued taps go with it.
    private val favoriteOperations = FavoriteOperationQueue(isClosed = { !lifecycleScope.isActive })
    private var pendingIconFolderId: String? = null
    private val bookmarksImporter by lazy {
        FavoriteBookmarksImporter(this, lifecycleScope, ::mergeImportedFavorites)
    }
    private val chooseBookmarks = registerTransientExternalLauncher(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) bookmarksImporter.import(uri)
    }
    private var favoritesSort by mutableStateOf(FavoritesSort.Manual)
    private val chooseFolderIcon = registerTransientExternalLauncher(ActivityResultContracts.GetContent()) { uri ->
        val folderId = pendingIconFolderId
        pendingIconFolderId = null
        if (uri != null && folderId != null) whenIdle { importFolderIcon(folderId, uri) }
    }

    private fun importFolderIcon(folderId: String, uri: Uri) {
        val before = favoriteLibrary
        if (before.folders.none { it.id == folderId }) return
        favoriteOperations.begin()
        lifecycleScope.launch {
            var previousBitmap: Bitmap? = null
            var importedBitmap: Bitmap? = null
            var committed = false
            var ownershipTransferred = false
            try {
                withContext(Dispatchers.IO) {
                    previousBitmap = folderIconStore.load(folderId)
                    importedBitmap = folderIconStore.import(folderId, uri)
                }
                val bitmap = importedBitmap
                if (bitmap == null) {
                    Toast.makeText(this@FavoritesActivity, R.string.favorites_icon_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val updated = withFolderIcon(before, folderId, FavoriteFolderIcon.Custom)
                withContext(Dispatchers.IO) { committed = store.saveFavoriteLibraryCommitted(updated, before, profileId) }
                if (!committed) {
                    showSaveFailure()
                    return@launch
                }
                folderIcons[folderId]?.let(retiredIcons::add)
                folderIcons = folderIcons + (folderId to bitmap)
                ownershipTransferred = true
                favoriteLibrary = updated
                favoriteRevision++
                undoLibrary = null
            } finally {
                if (importedBitmap != null && !committed) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        val previous = previousBitmap
                        if (previous == null) folderIconStore.delete(folderId)
                        else folderIconStore.save(folderId, previous)
                    }
                }
                previousBitmap?.let { if (!it.isRecycled) it.recycle() }
                if (!ownershipTransferred) importedBitmap?.let { if (!it.isRecycled) it.recycle() }
                favoriteOperations.end()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AppDataTransferLock.isActive(this)) {
            finish()
            return
        }
        val profileAccess = resolveProtectedProfileState()
        if (!profileAccess.accessible) {
            finish()
            return
        }
        setRecentsPreviewEnabled(profileAccess.recentsPreviewEnabled)
        pendingIconFolderId = savedInstanceState?.getString(STATE_ICON_FOLDER)
        enableEdgeToEdge()
        isFullImmersiveModeEnabled = store.loadFullImmersiveModeEnabled()
        applyFullImmersiveMode(isFullImmersiveModeEnabled)
        favoriteLibrary = store.loadFavoriteLibrary(profileId)
        favoritesSort = getPreferences(MODE_PRIVATE).getString(KEY_SORT, null)
            ?.let { saved -> FavoritesSort.entries.firstOrNull { it.name == saved } }
            ?: FavoritesSort.Manual
        val appearanceSettings = store.loadAppearanceSettings()
        val workspaceAccent = store.loadActiveWorkspaceAccent()
        setCandyContent(animationsEnabled = appearanceSettings.animationsEnabled) {
            val appearanceDark = appearanceSettings.usesDarkColors(isSystemInDarkTheme())
            SideEffect { applyAppearanceSystemBars(appearanceDark) }
            V5ActivityRoot(
                settings = appearanceSettings,
                workspaceAccent = workspaceAccent,
            ) {
                FavoritesLibraryV5(
                    library = favoriteLibrary,
                    favicons = favoriteFavicons,
                    onOpen = ::openFavorite,
                    onDelete = ::deleteFavorite,
                    onUndoDelete = ::undoDelete,
                    onCreateFolder = ::createFolder,
                    onImport = ::importBookmarks,
                    onSwitch = ::switchLibrary,
                    onClose = ::finishWhenIdle,
                    onRenameFolder = ::renameFolder,
                    onDeleteFolder = ::deleteFolder,
                    onMoveEntry = ::moveEntry,
                    onEditFavorite = ::editFavorite,
                )
            }
        }
        loadIcons()
    }

    override fun onResume() {
        super.onResume()
        val profileAccess = resolveProtectedProfileState()
        if (AppDataTransferLock.isActive(this) || !profileAccess.accessible) {
            finish()
            return
        }
        setRecentsPreviewEnabled(profileAccess.recentsPreviewEnabled)
    }

    private fun resolveProtectedProfileState() = ProfileProtectionRules.favoritesAccess(
        profiles = store.loadProfiles().first,
        profilesEnabled = store.loadProfilesEnabled(),
        profileId = profileId,
        isUnlocked = ProfileProtectionSession::isUnlocked,
    )

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_ICON_FOLDER, pendingIconFolderId)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullImmersiveMode(isFullImmersiveModeEnabled)
    }

    override fun onDestroy() {
        (favoriteFavicons.values + folderIcons.values + retiredIcons).distinct().forEach { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        favoriteFavicons = emptyMap()
        folderIcons = emptyMap()
        retiredIcons.clear()
        super.onDestroy()
    }

    private fun loadIcons() {
        val snapshot = favoriteLibrary
        lifecycleScope.launch {
            val loadedFavicons = mutableMapOf<String, Bitmap>()
            val loadedFolders = mutableMapOf<String, Bitmap>()
            var ownershipTransferred = false
            try {
                withContext(Dispatchers.IO) {
                    favoriteFaviconRepository.prune(keptFavoriteUrls(snapshot))
                    favoriteFaviconRepository.flush()
                    loadedFavicons += favoriteFaviconRepository.loadAll(snapshot.favorites.map(FavoriteEntry::url))
                    val customIds = snapshot.folders.filter { it.icon == FavoriteFolderIcon.Custom }.map(FavoriteFolder::id)
                    loadedFolders += folderIconStore.loadAll(customIds)
                }
                ensureActive()
                favoriteFavicons = loadedFavicons.toMap()
                // The picker or icon editor may finish while the initial cache load is running.
                val currentCustomIds = favoriteLibrary.folders
                    .filter { it.icon == FavoriteFolderIcon.Custom }
                    .map(FavoriteFolder::id)
                    .toSet()
                loadedFolders.filterKeys { it !in currentCustomIds || it in folderIcons }
                    .values.forEach(retiredIcons::add)
                folderIcons.filterKeys { it !in currentCustomIds }.values.forEach(retiredIcons::add)
                folderIcons = loadedFolders.filterKeys(currentCustomIds::contains) +
                    folderIcons.filterKeys(currentCustomIds::contains)
                ownershipTransferred = true
            } finally {
                if (!ownershipTransferred) {
                    (loadedFavicons.values + loadedFolders.values).distinct().forEach { bitmap ->
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }
            }
        }
    }

    private fun whenIdle(operation: () -> Unit) = favoriteOperations.run(operation)

    private fun mutateLibrary(transform: (FavoriteLibrary) -> FavoriteLibrary) = whenIdle {
        val before = favoriteLibrary
        val updated = transform(before)
        if (updated != before) {
            commitLibrary(before, updated) { saved ->
                if (saved) {
                    favoriteRevision++
                    undoLibrary = null
                }
            }
        }
    }

    private fun commitLibrary(before: FavoriteLibrary, updated: FavoriteLibrary, onComplete: (Boolean) -> Unit) {
        favoriteOperations.begin()
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { store.saveFavoriteLibraryCommitted(updated, before, profileId) }
                if (saved) {
                    favoriteLibrary = updated
                    FavoriteLibrarySignal.markChanged()
                    val retainedIconIds = updated.folders.filter { it.icon == FavoriteFolderIcon.Custom }.map(FavoriteFolder::id).toSet()
                    withContext(Dispatchers.IO) { folderIconStore.prune(keptFolderIconIds(updated)) }
                    folderIcons.filterKeys { it !in retainedIconIds }.values.forEach(retiredIcons::add)
                    folderIcons = folderIcons.filterKeys(retainedIconIds::contains)
                } else showSaveFailure()
                onComplete(saved)
            } finally {
                favoriteOperations.end()
            }
        }
    }

    // Every profile keeps its own favorites: an icon stays while any of them uses it.
    private fun keptFavoriteUrls(current: FavoriteLibrary): Set<String> =
        (store.loadAllFavoriteLibraries() + current).flatMapTo(hashSetOf()) { library ->
            library.favorites.map(FavoriteEntry::url)
        }

    private fun keptFolderIconIds(current: FavoriteLibrary): Set<String> =
        (store.loadAllFavoriteLibraries() + current).flatMapTo(hashSetOf()) { library ->
            library.folders.filter { it.icon == FavoriteFolderIcon.Custom }.map(FavoriteFolder::id)
        }

    private fun openFavorite(favorite: FavoriteEntry) = whenIdle {
        setResult(Activity.RESULT_OK, FavoritesActivityContract.resultIntent(favorite))
        finish()
    }

    private fun finishWhenIdle() = whenIdle { finish() }

    private fun createFolder(parentId: String?, title: String) = mutateLibrary { library ->
        BrowsingFavoritesRules.addFolder(library, FavoriteFolder(UUID.randomUUID().toString(), title, parentId))
    }

    private fun renameFolder(folderId: String, title: String) = mutateLibrary { library ->
        BrowsingFavoritesRules.rename(library, folderId, title)
    }

    private fun deleteFolder(folderId: String, keepChildren: Boolean) = mutateLibrary { library ->
        BrowsingFavoritesRules.deleteFolder(library, folderId, keepChildren = keepChildren)
    }

    private fun moveEntry(entryId: String, destinationFolderId: String?) = mutateLibrary { library ->
        BrowsingFavoritesRules.move(library, entryId, destinationFolderId)
    }

    private fun editFavorite(entryId: String, title: String, url: String) = mutateLibrary { library ->
        BrowsingFavoritesRules.editFavorite(library, entryId, title, url)
    }

    private fun importBookmarks() = whenIdle { chooseBookmarks.launch(FavoriteBookmarksImporter.MIME_TYPES) }

    // The browser opens the other segment at once, so the library reads as one screen.
    private fun switchLibrary(segment: V5LibrarySegment) = whenIdle {
        setResult(Activity.RESULT_OK, LibrarySwitch.request(segment))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun deleteFavorite(entry: FavoriteEntry, onComplete: (FavoriteMutation?) -> Unit) = whenIdle {
        val before = favoriteLibrary
        val updated = before.copy(entries = before.entries.filterNot { it.id == entry.id })
        if (updated == before) {
            onComplete(null)
            return@whenIdle
        }
        commitLibrary(before, updated) { saved ->
            if (!saved) {
                onComplete(null)
            } else {
                undoLibrary = before
                lifecycleScope.launch {
                    val kept = withContext(Dispatchers.IO) { keptFavoriteUrls(updated) }
                    favoriteFaviconRepository.prune(kept)
                }
                onComplete(FavoriteMutation(before.favorites, updated.favorites, added = false, revision = ++favoriteRevision))
            }
        }
    }

    private fun undoDelete(mutation: FavoriteMutation) = whenIdle {
        val restored = undoLibrary ?: return@whenIdle
        FavoriteUndoRules.restore(favoriteLibrary.favorites, favoriteRevision, mutation) ?: return@whenIdle
        commitLibrary(favoriteLibrary, restored) { saved ->
            if (saved) {
                favoriteRevision++
                undoLibrary = null
                mutation.before.firstOrNull { entry -> mutation.applied.none { it.id == entry.id } }?.let { entry ->
                    favoriteFaviconRepository.capture(entry.url, favoriteFavicons[entry.url])
                }
            }
        }
    }

    private fun mergeImportedFavorites(
        imported: List<FavoriteEntry>,
        onComplete: (FavoriteBookmarkMergeResult?) -> Unit,
    ) = whenIdle {
        favoriteOperations.begin()
        lifecycleScope.launch {
            try {
                val (result, merged) = withContext(Dispatchers.IO) {
                    val outcome = store.mergeImportedFavoritesCommitted(imported, profileId)
                    outcome to outcome?.takeIf { it.importedCount > 0 }?.let { store.loadFavoriteLibrary(profileId) }
                }
                if (merged != null) {
                    favoriteLibrary = merged
                    favoriteRevision++
                    undoLibrary = null
                }
                onComplete(result)
            } finally {
                favoriteOperations.end()
            }
        }
    }

    private fun withFolderIcon(library: FavoriteLibrary, folderId: String, icon: FavoriteFolderIcon?): FavoriteLibrary =
        BrowsingFavoritesRules.normalizeLibrary(
            library.copy(entries = library.entries.map { entry ->
                if (entry is FavoriteFolder && entry.id == folderId) entry.copy(icon = icon) else entry
            }),
        )

    private fun showSaveFailure() {
        Toast.makeText(this, R.string.favorites_save_failed, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val STATE_ICON_FOLDER = "favorite_icon_folder"
        const val KEY_SORT = "favorites_sort"
    }
}
