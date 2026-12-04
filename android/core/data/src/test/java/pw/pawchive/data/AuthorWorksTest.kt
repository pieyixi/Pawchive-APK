package pw.pawchive.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AuthorWorksTest {
    @Test fun totalHandlesCommaEmptyAndExactPageBoundary() {
        assertEquals(50, authorLastPage("<p>Showing 1 - 50 of 93</p>"))
        assertEquals(0, authorLastPage("<p>Showing 1 - 50 of 50</p>"))
        assertEquals(1200, authorLastPage("Showing 1 - 50 of 1,201"))
        assertEquals(-50, authorLastPage("No posts found"))
    }
    @Test(expected = java.io.IOException::class) fun unknownTotalDoesNotPretendLoadedPageIsTheOldest() { authorLastPage("temporarily unavailable") }
    @Test fun oldestKeepsQueryAndWalksPastPartialFinalPage() = runTest {
        MockWebServer().use { server ->
            val tail = (100..108).map { Post("$it", "author", "fanbox") }
            val previous = (50..99).map { Post("$it", "author", "fanbox") }
            listOf(tail, previous).forEach { rows -> server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(wireJson.encodeToString(rows))) }
            val api = pawApi(siteClient(), server.url("/api/v1/").toString())
            val first = loadAuthorWorkPage(api, "fanbox", "author", "水着 JK", 100, true)
            assertEquals(tail.reversed(), first.rawPosts)
            assertTrue(first.more)
            assertEquals(50, first.nextOffset)
            val second = loadAuthorWorkPage(api, "fanbox", "author", "水着 JK", first.nextOffset, true)
            assertEquals(previous.reversed(), second.rawPosts)
            repeat(2) { assertEquals("水着 JK", server.takeRequest().requestUrl!!.queryParameter("q")) }
        }
    }
    @Test fun oldestFirstPageAndEmptySearchEndWithoutExtraRequest() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("[]"))
            val api = pawApi(siteClient(), server.url("/api/v1/").toString())
            assertFalse(loadAuthorWorkPage(api, "fanbox", "author", "x", 0, true).more)
            assertFalse(loadAuthorWorkPage(api, "fanbox", "author", "x", -50, true).more)
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun bannerUsesWebsiteCreatorHeaderEndpoint() {
        assertEquals("https://pawchive.pw/banners/fanbox/10492304", Creator("10492304", "fanbox").banner)
    }
}
