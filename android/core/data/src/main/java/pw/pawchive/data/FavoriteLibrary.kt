package pw.pawchive.data

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

const val DefaultFavoriteFolder = "default"

data class FavoriteFolder(val id: String, val name: String)
val DefaultFavorites = FavoriteFolder(DefaultFavoriteFolder, "默认收藏夹")

data class FavoriteEntry(val post: Post, val folderId: String)

data class FavoriteLibrary(
    val owner: String = "",
    val folders: List<FavoriteFolder> = listOf(DefaultFavorites),
    val entries: List<FavoriteEntry> = emptyList(),
) {
    fun folderOf(key: String): String? = entries.firstOrNull { it.post.key == key }?.folderId
}

private fun sequence(post: Post) = (post.favoriteSequence as? JsonPrimitive)?.longOrNull

internal fun reconcileFavorites(owner: String, previous: List<CollectionRow>, remote: List<Post>, now: Long): List<CollectionRow> {
    val oldByKey = previous.associateBy(CollectionRow::key)
    val remotePosts = remote.distinctBy(Post::key)
    val websiteOrder = if (remotePosts.all { sequence(it) != null }) {
        remotePosts.sortedByDescending(::sequence)
    } else remotePosts
    val initialOrder = previous.all { it.favoriteRank == 0L }
    val needsRank = if (initialOrder && remotePosts.all { sequence(it) != null }) websiteOrder
        else websiteOrder.filterNot { it.key in oldByKey }
    val topRank = (previous.maxOfOrNull(CollectionRow::displayRank) ?: 0L).coerceAtLeast(now)
    val ranks = needsRank.mapIndexed { index, post -> post.key to (topRank + needsRank.size - index) }.toMap()
    return remotePosts.map { post ->
        val old = oldByKey[post.key]
        CollectionRow(
            owner, "favorite", post.key, old?.time ?: now, wireJson.encodeToString(post.compact()),
            old?.folderId ?: DefaultFavoriteFolder, ranks[post.key] ?: old?.displayRank ?: now,
        )
    }
}
