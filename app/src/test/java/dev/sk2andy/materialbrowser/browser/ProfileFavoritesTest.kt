package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.data.FavoriteBookmarkMergeResult
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteFolder
import dev.sk2andy.materialbrowser.data.FavoriteLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileFavoritesTest {
    private class FakeStorage : ProfileFavorites.Storage {
        val libraries = mutableMapOf<String, FavoriteLibrary>()

        override fun load(profileId: String) = libraries[profileId] ?: FavoriteLibrary()

        override fun save(profileId: String, library: FavoriteLibrary) {
            libraries[profileId] = library
        }

        override fun mergeImported(profileId: String, imported: List<FavoriteEntry>): FavoriteBookmarkMergeResult {
            libraries[profileId] = FavoriteLibrary(imported + load(profileId).entries)
            return FavoriteBookmarkMergeResult(imported, imported.size, skippedCount = 0, limitReached = false)
        }

        override fun all() = libraries.values.toList()

        override fun delete(profileId: String) {
            libraries.remove(profileId)
        }
    }

    private val storage = FakeStorage()
    private var prunedUrls = emptySet<String>()
    private var prunedFolders = emptySet<String>()
    private val favorites = ProfileFavorites(
        storage = storage,
        runInBackground = { task -> task() },
        post = { task -> task() },
        isDestroyed = { false },
        pruneIcons = { urls, folderIds ->
            prunedUrls = urls
            prunedFolders = folderIds
        },
    )

    @Test
    fun eachProfileSeesAndSavesItsOwnFavorites() {
        storage.libraries["home"] = FavoriteLibrary(listOf(FavoriteEntry("https://home.example/", "Home", 1)))
        favorites.select("home")
        assertEquals(listOf("https://home.example/"), favorites.favorites.map(FavoriteEntry::url))

        favorites.select("work")
        assertTrue(favorites.favorites.isEmpty())
        assertNotNull(favorites.toggle("https://work.example/", "Work", now = 2))

        assertEquals(listOf("https://work.example/"), storage.load("work").favorites.map(FavoriteEntry::url))
        assertEquals(listOf("https://home.example/"), storage.load("home").favorites.map(FavoriteEntry::url))
        assertTrue(favorites.isFavorite("https://work.example/"))
        assertFalse(favorites.isFavorite("https://home.example/"))
    }

    @Test
    fun iconsStayWhileAnyProfileKeepsThem() {
        storage.libraries["home"] = FavoriteLibrary(
            listOf(FavoriteEntry("https://home.example/", "Home", 1), FavoriteFolder("trips", "Trips")),
        )
        favorites.select("work")
        favorites.toggle("https://work.example/", "Work", now = 2)

        assertEquals(setOf("https://home.example/", "https://work.example/"), prunedUrls)
        assertEquals(setOf("trips"), prunedFolders)

        favorites.forget("home")
        assertEquals(setOf("https://work.example/"), prunedUrls)
        assertTrue(prunedFolders.isEmpty())
    }

    @Test
    fun undoAppliesOnlyInTheProfileThatMadeTheChange() {
        favorites.select("work")
        val added = favorites.toggle("https://work.example/", "Work", now = 1)!!
        assertTrue(favorites.undo(added))
        assertTrue(storage.load("work").favorites.isEmpty())

        val again = favorites.toggle("https://work.example/", "Work", now = 2)!!
        favorites.select("home")
        favorites.select("work")
        assertFalse(favorites.undo(again))
        assertEquals(1, storage.load("work").favorites.size)
    }

    @Test
    fun importGoesToTheProfileThatStartedIt() {
        favorites.select("work")
        var result: FavoriteBookmarkMergeResult? = null
        favorites.import(listOf(FavoriteEntry("https://imported.example/", "Imported", 1))) { result = it }

        assertEquals(1, result?.importedCount)
        assertEquals(listOf("https://imported.example/"), favorites.favorites.map(FavoriteEntry::url))
        assertTrue(storage.load("home").favorites.isEmpty())
    }

    @Test
    fun aSyncedProfileUsesTheLocalListTheFavoritesScreenOpens() {
        // The controller maps a synced profile to the local one it keeps active (`persist()`).
        val mapped = ProfileFavorites(
            storage = storage,
            ownerOf = { id -> if (id == "synced-laptop") "home" else id },
            runInBackground = { task -> task() },
            post = { task -> task() },
            isDestroyed = { false },
            pruneIcons = { _, _ -> },
        )
        mapped.select("synced-laptop")
        assertEquals("home", mapped.profileId)
        assertNotNull(mapped.toggle("https://laptop.example/", "Laptop", now = 1))

        assertEquals(listOf("https://laptop.example/"), storage.load("home").favorites.map(FavoriteEntry::url))
        assertTrue(storage.libraries.keys.none { it == "synced-laptop" })
        // Switching between the synced profile and its local owner keeps the same list and its undo.
        mapped.select("home")
        assertTrue(mapped.isFavorite("https://laptop.example/"))
    }

    @Test
    fun deletingTheLocalProfileASyncedOneShowsMovesItToTheNextLocalOne() {
        val locals = mutableListOf("first", "second")
        storage.libraries["first"] = FavoriteLibrary(listOf(FavoriteEntry("https://first.example/", "First", 1)))
        storage.libraries["second"] = FavoriteLibrary(listOf(FavoriteEntry("https://second.example/", "Second", 2)))
        val mapped = ProfileFavorites(
            storage = storage,
            ownerOf = { id -> id.takeIf { it in locals } ?: locals.first() },
            runInBackground = { task -> task() },
            post = { task -> task() },
            isDestroyed = { false },
            pruneIcons = { _, _ -> },
        )
        mapped.select("synced-laptop")
        assertEquals("first", mapped.profileId)

        // The controller removes the profile, then forgets its favorites.
        locals.remove("first")
        mapped.forget("first")

        assertEquals("second", mapped.profileId)
        assertEquals(listOf("https://second.example/"), mapped.favorites.map(FavoriteEntry::url))
        assertNotNull(mapped.toggle("https://laptop.example/", "Laptop", now = 3))
        assertEquals(2, storage.load("second").favorites.size)
        assertTrue(storage.libraries.keys.none { it == "first" })
    }

    @Test
    fun nothingHappensBeforeAProfileIsSelected() {
        assertNull(favorites.toggle("https://work.example/", "Work", now = 1))
        var called = false
        favorites.import(emptyList()) { result ->
            called = true
            assertNull(result)
        }
        assertTrue(called)
        assertTrue(storage.libraries.isEmpty())
    }

    @Test
    fun toggleAndUndoPersistThroughBackgroundExecutor() {
        val queued = mutableListOf<() -> Unit>()
        val asyncFavorites = ProfileFavorites(
            storage = storage,
            runInBackground = { task -> queued += task },
            post = { task -> task() },
            isDestroyed = { false },
            pruneIcons = { _, _ -> },
        )
        asyncFavorites.select("work")
        queued.clear()

        val added = asyncFavorites.toggle("https://async.example/", "Async", now = 1)!!
        assertTrue(storage.load("work").favorites.isEmpty())
        assertTrue(queued.isNotEmpty())
        queued.forEach { it() }
        queued.clear()
        assertEquals(listOf("https://async.example/"), storage.load("work").favorites.map(FavoriteEntry::url))

        assertTrue(asyncFavorites.undo(added))
        assertEquals(1, storage.load("work").favorites.size)
        queued.forEach { it() }
        assertTrue(storage.load("work").favorites.isEmpty())
    }
}
