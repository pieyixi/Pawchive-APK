package pw.pawchive.data

import kotlinx.serialization.Serializable
import java.io.IOException
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private const val PAGE_SIZE = 50
private const val LAST_OFFSET = 5000
private const val ARCHIVE_ORIGIN = "kemono"
private const val IMPORT_ORIGIN = "import"

@Serializable
data class WorkDateWindow(val from: String? = null, val until: String? = null) {
    fun query(terms: String) = listOfNotNull(
        terms.takeIf(String::isNotBlank), from?.let { "after:$it" }, until?.let { "before:$it" },
    ).joinToString(" ")
}

@Serializable
data class AscendingWorkCursor(
    val window: WorkDateWindow?,
    val pending: List<WorkDateWindow> = emptyList(),
    val archiveUntil: String? = null,
    val source: String? = null,
    val nextSource: String? = null,
)

private val dateOperator = Regex("(after|before):(\\d{4}(?:-\\d{2}(?:-\\d{2})?)?)")
private fun WorkDateWindow.within(query: String): Pair<String, WorkDateWindow> {
    var lower = from
    var upper = until
    val terms = searchTerms(query).filter { term ->
        val match = dateOperator.matchEntire(term) ?: return@filter true
        val raw = match.groupValues[2]
        val day = runCatching { LocalDate.parse(when (raw.length) {
            4 -> "$raw-01-01"
            7 -> "$raw-01"
            else -> raw
        }) }.getOrNull()?.toString() ?: return@filter true
        if (match.groupValues[1] == "after") lower = maxOf(lower ?: day, day)
        else upper = minOf(upper ?: day, day)
        false
    }
    return terms.joinToString(" ") to WorkDateWindow(lower, upper)
}

private fun WorkDateWindow.split(today: LocalDate): Pair<WorkDateWindow, WorkDateWindow> {
    val end = until?.let(LocalDate::parse) ?: today.plusDays(1)
    val start = from?.let(LocalDate::parse) ?: minOf(LocalDate.of(2016, 1, 1), end.minusYears(4))
    val length = ChronoUnit.DAYS.between(start, end)
    if (length < 2) throw IOException("网站无法分页读取这一天的全部作品。")
    val middle = start.plusDays(length / 2).toString()
    return copy(until = middle) to copy(from = middle)
}

private fun Post.day(): String? {
    val date = published?.toString()?.trim('"')?.take(10) ?: return null
    return runCatching { LocalDate.parse(date).toString() }.getOrNull()
}

internal suspend fun loadGlobalAscendingWorks(
    api: PawApi,
    query: String,
    filters: SearchFilters,
    offset: Int,
    firstPage: Boolean,
    mediaOnly: Boolean,
    previous: AscendingWorkCursor?,
    today: LocalDate = LocalDate.now(),
    count: suspend (String) -> Int,
): WorkSearchPage {
    val originalQuery = filters.workQuery(query)
    val (terms, bounds) = WorkDateWindow().within(originalQuery)
    suspend fun posts(q: String, page: Int) = api.posts(q, page,
        hide = "ai".takeIf { filters.ai == "hide" }, only = "ai".takeIf { filters.ai == "only" })

    var next = offset
    var cursor = previous
    if (firstPage) {
        val total = count(originalQuery)
        if (total == 0) return WorkSearchPage(emptyList(), -PAGE_SIZE, false)
        next = (total - 1) / PAGE_SIZE * PAGE_SIZE
        if (next <= LAST_OFFSET) return loadAscendingWorkSearchPage(api, query, next, mediaOnly, filters)

        // Search serves imports ahead of archive results. When the final readable page
        // ends inside the archive, its date identifies the missing tail of that stream.
        val last = posts(originalQuery, LAST_OFFSET).lastOrNull()
        val archiveEnd = last?.takeIf { it.origin == ARCHIVE_ORIGIN }?.day()?.let {
            LocalDate.parse(it).plusDays(1).toString()
        }
        cursor = when {
            archiveEnd != null -> AscendingWorkCursor(
                bounds.copy(until = minOf(archiveEnd, bounds.until ?: archiveEnd)), archiveUntil = archiveEnd,
            )
            else -> {
                val (older, newer) = bounds.split(today)
                val grouped = last?.origin == IMPORT_ORIGIN
                // The cap itself is still inside imports. All archive results come first
                // in reverse site order, including archive posts with recent dates.
                AscendingWorkCursor(
                    older, pending = listOf(newer), source = ARCHIVE_ORIGIN.takeIf { grouped },
                    nextSource = IMPORT_ORIGIN.takeIf { grouped },
                )
            }
        }
        next = -PAGE_SIZE
    } else if (cursor == null) {
        if (next < 0) return WorkSearchPage(emptyList(), next, false)
        return loadAscendingWorkSearchPage(api, query, next, mediaOnly, filters)
    }

    val rows = mutableListOf<Post>()
    var pageReads = 0
    var countReads = 0
    while (pageReads < 3 && countReads < 8) {
        val current = cursor ?: return WorkSearchPage(rows, next, false)
        val window = current.window
        if (window != null && next < 0) {
            val total = count(window.query(terms))
            countReads++
            if (total == 0) {
                cursor = current.advance(bounds)
                next = if (cursor?.window == null && cursor != null) LAST_OFFSET else -PAGE_SIZE
                continue
            }
            next = (total - 1) / PAGE_SIZE * PAGE_SIZE
            if (next > LAST_OFFSET) {
                val (older, newer) = window.split(today)
                cursor = current.copy(window = older, pending = listOf(newer) + current.pending)
                next = -PAGE_SIZE
                continue
            }
        }

        val batch = posts(window?.query(terms) ?: originalQuery, next).asReversed()
        pageReads++
        rows += when {
            current.source != null -> batch.filter { it.origin == current.source }
            current.archiveUntil == null -> batch
            window != null -> batch.filter { it.origin == ARCHIVE_ORIGIN }
            else -> batch.filterNot { post ->
                post.origin == ARCHIVE_ORIGIN && post.day()?.let { it < current.archiveUntil } == true
            }
        }
        next -= PAGE_SIZE
        if (next < 0) {
            cursor = current.advance(bounds)
            if (cursor?.window == null && cursor != null) next = LAST_OFFSET
        }
        if (rows.any { !mediaOnly || it.hasVisualMedia }) break
    }
    return WorkSearchPage(rows, next, cursor != null, cursor)
}

private fun AscendingWorkCursor.advance(bounds: WorkDateWindow): AscendingWorkCursor? = when {
    pending.isNotEmpty() -> copy(window = pending.first(), pending = pending.drop(1))
    window != null && archiveUntil != null -> copy(window = null)
    nextSource != null -> copy(window = bounds, source = nextSource, nextSource = null)
    else -> null
}
