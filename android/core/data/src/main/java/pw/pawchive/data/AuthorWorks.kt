package pw.pawchive.data

import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import java.io.IOException

@Serializable
data class AuthorPageEnd(val checkedAt: Long, val offset: Int)

/** The total comes from this author's query, never from loaded rows or publication dates. */
fun authorLastPage(html: String): Int {
    val text = Jsoup.parse(html).text()
    val count = Regex("Showing\\s+[\\d,]+\\s*-\\s*[\\d,]+\\s+of\\s+([\\d,]+)", RegexOption.IGNORE_CASE)
        .find(text)?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull()
        ?: if (Regex("No posts|No results", RegexOption.IGNORE_CASE).containsMatchIn(text)) 0L else throw IOException("网站暂未提供作品总数，请重试")
    require(count <= Int.MAX_VALUE) { "作品数量超出范围" }
    return if (count == 0L) -50 else ((count - 1) / 50 * 50).toInt()
}

suspend fun loadAuthorWorkPage(api: PawApi, service: String, user: String, query: String, offset: Int, oldest: Boolean): WorkSearchPage {
    if (offset < 0) return WorkSearchPage(emptyList(), -50, false)
    require(offset % 50 == 0)
    val rows = api.authorPosts(service, user, offset, query)
    return if (oldest) WorkSearchPage(rows.reversed(), offset - 50, offset >= 50)
    else WorkSearchPage(rows, offset + rows.size, rows.size == 50)
}
