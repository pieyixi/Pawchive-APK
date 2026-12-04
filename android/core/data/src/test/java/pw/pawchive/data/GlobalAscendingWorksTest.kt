package pw.pawchive.data

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class GlobalAscendingWorksTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun retriesUsingTheServersDelayAndStillPacesTheNextRequest() = runTest {
        val requests = AscendingSearchRequests(testScheduler.timeSource)
        val starts = mutableListOf<Long>()
        val first = requests.run {
            starts += currentTime
            if (starts.size == 1) throw WorkSearchRateLimited("5")
            "oldest"
        }
        requests.run { starts += currentTime }
        assertEquals("oldest", first)
        assertEquals(listOf(0L, 5000L, 6100L), starts)
    }

    @Test fun reachesOldArchiveTailAndResumesOriginalPagesWithoutOverlap() = runTest {
        MockWebServer().use { server ->
            val anchor = post("anchor", "2021-04-02")
            val newer = post("next", "2021-04-03")
            val oldest = post("oldest", "2017-06-04")
            val oldImport = post("import", "2019-09-10", "import")
            server.page(newer, anchor) // Readable boundary of the original search.
            server.page(oldImport, anchor, oldest) // Older interval includes both sources.
            server.page(newer, anchor) // Same boundary page after finishing the tail.
            val api = pawApi(siteClient(), server.url("/api/v1/").toString())
            val filters = SearchFilters(workOrder = "asc", ai = "hide", start = "2017-01-01", media = "image")
            val totals = mutableListOf<String>()
            val first = loadGlobalAscendingWorks(api, "双子", filters, 0, true, false, null) { q ->
                totals += q
                if ("before:" in q) 3 else 5970
            }
            assertEquals(listOf(oldest, anchor), first.rawPosts)
            assertEquals(listOf("双子 after:2017-01-01 has:image", "双子 has:image after:2017-01-01 before:2021-04-03"), totals)
            assertEquals(5000, first.nextOffset)
            assertTrue(first.more)
            val persisted = wireJson.encodeToString(SearchPageCursor(first.nextOffset, first.more, 1, 2, first.ascending))
            val cursor = wireJson.decodeFromString<SearchPageCursor>(persisted)
            val next = loadGlobalAscendingWorks(api, "双子", filters, cursor.nextOffset, false, false, cursor.ascending) {
                error("Continuing from the boundary must not need a new count")
            }
            assertEquals(listOf(newer), next.rawPosts)
            assertEquals(4950, next.nextOffset)
            val urls = List(3) { server.takeRequest().requestUrl!! }
            assertEquals(listOf("5000", "0", "5000"), urls.map { it.queryParameter("o") })
            assertTrue(urls.all { it.queryParameter("hide") == "ai" })
            assertEquals(totals.last(), urls[1].queryParameter("q"))
        }
    }

    @Test fun oversizeDateWindowSplitsWithoutDroppingTheBoundaryDate() = runTest {
        MockWebServer().use { server ->
            server.page(post("boundary", "2022-01-01", "other"))
            val older = post("before", "2021-01-01")
            val newer = post("after", "2022-01-01")
            server.page(older)
            server.page(newer)
            val api = pawApi(siteClient(), server.url("/api/v1/").toString())
            val filters = SearchFilters(workOrder = "asc", start = "2021-01-01", end = "2022-12-31")
            val first = loadGlobalAscendingWorks(api, "双子", filters, 0, true, false, null, LocalDate.parse("2023-01-01")) {
                if (it.endsWith("before:2022-01-01")) 1 else 6000
            }
            assertEquals(listOf(older), first.rawPosts)
            assertTrue(first.more)
            val next = loadGlobalAscendingWorks(api, "双子", filters, first.nextOffset, false, false, first.ascending) {
                assertEquals("双子 after:2022-01-01 before:2023-01-01", it)
                1
            }
            assertEquals(listOf(newer), next.rawPosts)
            assertFalse(next.more)
        }
    }

    @Test fun archiveResultsPrecedeAllImportsInReverseSiteOrder() = runTest {
        MockWebServer().use { server ->
            val newerArchive = post("archive", "2022-01-01")
            val olderImport = post("import", "2021-01-01", "import")
            server.page(olderImport) // Offset 5000 was still in imports.
            repeat(2) {
                server.page(olderImport) // Older date window.
                server.page(newerArchive) // Newer date window.
            }
            val api = pawApi(siteClient(), server.url("/api/v1/").toString())
            val filters = SearchFilters(workOrder = "asc", start = "2021-01-01", end = "2022-12-31")
            suspend fun count(q: String) =
                if ("before:2022-01-01" in q || "after:2022-01-01" in q) 1 else 6000
            val first = loadGlobalAscendingWorks(api, "双子", filters, 0, true, false, null, count = ::count)
            assertEquals(listOf(newerArchive), first.rawPosts)
            assertTrue(first.more)
            val second = loadGlobalAscendingWorks(api, "双子", filters, first.nextOffset, false, false, first.ascending, count = ::count)
            assertEquals(listOf(olderImport), second.rawPosts)
            val last = loadGlobalAscendingWorks(api, "双子", filters, second.nextOffset, false, false, second.ascending, count = ::count)
            assertTrue(last.rawPosts.isEmpty())
            assertFalse(last.more)
        }
    }

    private fun post(id: String, day: String, origin: String = "kemono") =
        Post(id, "fixture", "fanbox", published = JsonPrimitive("${day}T00:00:00"), origin = origin)

    private fun MockWebServer.page(vararg posts: Post) =
        enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(wireJson.encodeToString(posts.toList())))
}
