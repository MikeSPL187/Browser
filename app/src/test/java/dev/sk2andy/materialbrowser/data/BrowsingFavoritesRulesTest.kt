package dev.sk2andy.materialbrowser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsingFavoritesRulesTest {
    @Test
    fun `search matches title host and URL ignoring case`() {
        val titleMatch = favorite(
            url = "https://example.com/guide",
            title = "Kotlin Guide",
            addedAt = 1,
        )
        val hostMatch = favorite(
            url = "https://candy.example/article",
            title = "Article",
            addedAt = 2,
        )
        val urlMatch = favorite(
            url = "https://example.org/special-path",
            title = "Reference",
            addedAt = 3,
        )
        val favorites = listOf(titleMatch, hostMatch, urlMatch)

        assertEquals(listOf(titleMatch), BrowsingFavoritesRules.visibleEntries(favorites, "KOTLIN"))
        assertEquals(listOf(hostMatch), BrowsingFavoritesRules.visibleEntries(favorites, "candy"))
        assertEquals(listOf(urlMatch), BrowsingFavoritesRules.visibleEntries(favorites, "special"))
    }

    @Test
    fun `empty query preserves stored order and removes invalid duplicates`() {
        val older = favorite("https://older.example/", "Older", 10)
        val newer = favorite("https://newer.example/", "Newer", 20)
        val duplicate = favorite("https://newer.example:443/#fragment", "Duplicate", 30)
        val invalid = favorite("not a web URL", "Invalid", 30)
        val credentials = favorite("https://user:secret@private.example/", "Credentials", 40)

        assertEquals(
            listOf(older, newer),
            BrowsingFavoritesRules.visibleEntries(
                listOf(older, invalid, credentials, newer, duplicate),
                "",
            ),
        )
    }

    @Test
    fun `visible favorites are bounded to the library limit`() {
        val favorites = List(BrowsingLibraryRules.MAX_FAVORITES + 5) { index ->
            favorite("https://example$index.test/", "Favorite $index", index.toLong())
        }

        assertEquals(
            BrowsingLibraryRules.MAX_FAVORITES,
            BrowsingFavoritesRules.visibleEntries(favorites, "").size,
        )
    }

    @Test
    fun `remove uses canonical URL identity`() {
        val target = favorite("https://Example.com:443/#one", "Target", 10)
        val other = favorite("https://other.example/", "Other", 20)

        assertEquals(
            listOf(other),
            BrowsingFavoritesRules.remove(
                favorites = listOf(target, other),
                entry = favorite("https://example.com/", "Stale title", 0),
            ),
        )
    }

    @Test
    fun `folder rename delete keep-children and delete-with-children work cleanly`() {
        val parent = FavoriteFolder("parent", "Reading")
        val childFolder = FavoriteFolder("child", "Tech", parentFolderId = "parent")
        val nestedFav = FavoriteEntry("https://kotlinlang.org/", "Kotlin", 1L, id = "fav-1", parentFolderId = "child")
        val directFav = FavoriteEntry("https://news.example/", "News", 2L, id = "fav-2", parentFolderId = "parent")
        val library = FavoriteLibrary(listOf(parent, childFolder, nestedFav, directFav))

        val renamed = BrowsingFavoritesRules.rename(library, "parent", "  Articles  ")
        assertEquals("Articles", BrowsingFavoritesRules.folder(renamed, "parent")?.title)

        val kept = BrowsingFavoritesRules.deleteFolder(renamed, "child", keepChildren = true)
        assertNull(BrowsingFavoritesRules.folder(kept, "child"))
        assertEquals("parent", kept.favorites.first { it.id == "fav-1" }.parentFolderId)

        val deletedAll = BrowsingFavoritesRules.deleteFolder(renamed, "parent", keepChildren = false)
        assertTrue(deletedAll.folders.isEmpty())
        assertTrue(deletedAll.favorites.isEmpty())
    }

    @Test
    fun `move and edit favorite validate URLs and prevent folder cycles`() {
        val rootFolder = FavoriteFolder("f1", "Work")
        val subFolder = FavoriteFolder("f2", "Docs", parentFolderId = "f1")
        val fav1 = FavoriteEntry("https://a.example/", "A", 1L, id = "fav-1", parentFolderId = null)
        val fav2 = FavoriteEntry("https://b.example/", "B", 2L, id = "fav-2", parentFolderId = "f1")
        val library = FavoriteLibrary(listOf(rootFolder, subFolder, fav1, fav2))

        val moved = BrowsingFavoritesRules.move(library, "fav-1", "f2")
        assertEquals("f2", moved.favorites.first { it.id == "fav-1" }.parentFolderId)
        assertEquals(listOf(rootFolder, subFolder), BrowsingFavoritesRules.validMoveDestinations(library, "fav-1"))
        assertEquals(emptyList<FavoriteFolder>(), BrowsingFavoritesRules.validMoveDestinations(library, "f1"))

        val edited = BrowsingFavoritesRules.editFavorite(moved, "fav-1", "Updated A", "https://updated.example/path")
        val updatedEntry = edited.favorites.first { it.id == "fav-1" }
        assertEquals("Updated A", updatedEntry.title)
        assertEquals("https://updated.example/path", updatedEntry.url)

        assertEquals(edited, BrowsingFavoritesRules.editFavorite(edited, "fav-1", "Bad", "javascript:alert(1)"))
        assertEquals(edited, BrowsingFavoritesRules.editFavorite(edited, "fav-1", "Dup", "https://b.example/"))
        assertTrue(BrowsingFavoritesRules.isValidFavoriteUrl("https://valid.example/page"))
        assertFalse(BrowsingFavoritesRules.isValidFavoriteUrl("javascript:alert(1)"))
    }

    private fun favorite(url: String, title: String, addedAt: Long) = FavoriteEntry(
        url = url,
        title = title,
        addedAt = addedAt,
    )
}
