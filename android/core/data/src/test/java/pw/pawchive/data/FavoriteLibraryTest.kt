package pw.pawchive.data

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class FavoriteLibraryTest {
    private val owner = "account:test"
    private fun work(id: String, sequence: Long? = null) =
        Post(id, "author", "fanbox", favoriteSequence = sequence?.let(::JsonPrimitive))

    private fun stored(post: Post, rank: Long = 0L, folder: String = DefaultFavoriteFolder, time: Long = 50L) =
        CollectionRow(owner, "favorite", post.key, time, wireJson.encodeToString(post), folder, rank)

    @Test
    fun legacyFavoritesFollowWebsiteSaveSequenceWhenAvailable() {
        val older = work("old", 2)
        val newer = work("new", 7)
        val previous = listOf(stored(older, time = 90), stored(newer, time = 10))
        val results = reconcileFavorites(owner, previous, listOf(older, newer), now = 100)
            .sortedByDescending(CollectionRow::displayRank)
        assertEquals(listOf(newer.key, older.key), results.map(CollectionRow::key))
        assertEquals(setOf(DefaultFavoriteFolder), results.map { it.folderId }.toSet())
    }

    @Test
    fun synchronizationRetainsLocalFolderAndManualRankAndPrependsNewWorks() {
        val first = work("manually-first", 2)
        val second = work("manually-second", 8)
        val fresh = work("new", 9)
        val removed = work("removed", 3)
        val previous = listOf(stored(first, 120, "reading"), stored(second, 119, "reading"), stored(removed, 117))
        val results = reconcileFavorites(owner, previous, listOf(second, fresh, first), now = 200)
            .sortedByDescending(CollectionRow::displayRank)
        assertEquals(listOf(fresh.key, first.key, second.key), results.map(CollectionRow::key))
        assertEquals(listOf(DefaultFavoriteFolder, "reading", "reading"), results.map(CollectionRow::folderId))
        assertEquals(listOf(200L, 50L, 50L), results.map(CollectionRow::time))
    }

    @Test
    fun missingRemoteSequencePreservesKnownOrderAndPlacesNewDiscoveriesFirst() {
        val first = work("first")
        val second = work("second")
        val fresh = work("new")
        val results = reconcileFavorites(owner, listOf(stored(first, time = 90), stored(second, time = 10)),
            listOf(second, first, fresh), now = 100).sortedByDescending(CollectionRow::displayRank)
        assertEquals(listOf(fresh.key, first.key, second.key), results.map(CollectionRow::key))
    }
}
