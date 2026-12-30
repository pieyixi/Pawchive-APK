package pw.pawchive.data

val Post.hasVisualMedia: Boolean get() {
    file?.let { if (it.path.isNotBlank() && (it.isImage || it.isVideo)) return true }
    for (i in attachments.indices) {
        val candidate = attachments[i]
        if (candidate.path.isNotBlank() && (candidate.isImage || candidate.isVideo)) return true
    }
    return false
}
fun List<Post>.visibleWorks(mediaOnly: Boolean): List<Post> = if (mediaOnly) filter { it.hasVisualMedia } else this

data class WorkSearchPage(
    val rawPosts: List<Post>,
    val nextOffset: Int,
    val more: Boolean,
    val ascending: AscendingWorkCursor? = null,
)

/** Filtering never changes the server offset. Bound sparse searches to three requests per load. */
suspend fun loadWorkSearchPage(api: PawApi, query: String, offset: Int, mediaOnly: Boolean, filters: SearchFilters = SearchFilters()): WorkSearchPage {
    val raw = mutableListOf<Post>()
    var nextOffset = offset
    var more = true
    repeat(if (mediaOnly) 3 else 1) {
        val batch = api.posts(filters.workQuery(query), nextOffset, hide = "ai".takeIf { filters.ai == "hide" }, only = "ai".takeIf { filters.ai == "only" })
        nextOffset += batch.size
        raw.addAll(batch)
        more = batch.size >= 50
        if (!more || !mediaOnly || raw.any { it.hasVisualMedia }) return WorkSearchPage(raw, nextOffset, more)
    }
    return WorkSearchPage(raw, nextOffset, more)
}

@kotlinx.serialization.Serializable
data class SearchPageCursor(
    val nextOffset: Int,
    val more: Boolean,
    val checkedAt: Long,
    val rawCount: Int,
    val ascending: AscendingWorkCursor? = null,
)
data class CachedWorkPage(val page: WorkSearchPage, val checkedAt: Long)

/** Walk real server pages backwards; a partial oldest page does not mean exhaustion. */
suspend fun loadAscendingWorkSearchPage(api: PawApi, query: String, offset: Int, mediaOnly: Boolean, filters: SearchFilters): WorkSearchPage {
    require(offset >= 0 && offset % 50 == 0)
    val rows = mutableListOf<Post>()
    var cursor = offset
    repeat(if (mediaOnly) 3 else 1) {
        val batch = api.posts(filters.workQuery(query), cursor, hide = "ai".takeIf { filters.ai == "hide" }, only = "ai".takeIf { filters.ai == "only" })
        rows += batch.reversed()
        cursor -= 50
        if (cursor < 0 || !mediaOnly || rows.any { it.hasVisualMedia }) return WorkSearchPage(rows, cursor, cursor >= 0)
    }
    return WorkSearchPage(rows, cursor, cursor >= 0)
}
