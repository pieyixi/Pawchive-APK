package pw.pawchive.data

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class OptimizationRulesTest {
    @Test fun derivedClientsSharePoolAndDispatcherWhileIsolatingCookies() {
        val jarA = SiteCookieJar()
        val jarB = SiteCookieJar()
        val origin = SITE.toHttpUrl()
        jarA.saveFromResponse(
            origin,
            listOf(Cookie.parse(origin, "session=fixture-a; Domain=pawchive.pw; Path=/; Secure; HttpOnly")!!),
        )
        val publicA = siteClient(readTimeoutSeconds = 30)
        val publicB = siteClient(callTimeoutSeconds = 4)
        val authA = siteClient(jarA)
        val authB = siteClient(jarB)

        assertSame(publicA.connectionPool, publicB.connectionPool)
        assertSame(publicA.dispatcher, publicB.dispatcher)
        assertSame(publicA.connectionPool, authA.connectionPool)
        assertSame(publicA.dispatcher, authB.dispatcher)
        assertEquals(30_000, publicA.readTimeoutMillis)
        assertEquals(4_000, publicB.callTimeoutMillis)
        assertEquals(1, authA.cookieJar.loadForRequest(origin).size)
        assertTrue(authB.cookieJar.loadForRequest(origin).isEmpty())
        assertTrue(publicA.cookieJar.loadForRequest(origin).isEmpty())
    }

    @Test fun parseResultTotalHandlesPlainFallbackEmptyAndMissingHtml() {
        assertEquals(1234L, parseResultTotal("<html><body>Showing 1 - 50 of 1,234</body></html>"))
        assertEquals(5200L, parseResultTotal("<div><span>Showing</span> 1 - 50 of 5,200</div>"))
        assertEquals(0L, parseResultTotal("<html><body><p>No posts found</p></body></html>"))
        assertEquals(0L, parseResultTotal("<html><body><p>No results</p></body></html>"))
        assertNull(parseResultTotal("<html><body><p>Temporary error</p></body></html>"))
    }

    @Test fun boundedCacheEvictsLeastRecentlyUsedEntry() {
        val cache = BoundedCache<String, Int>(2)
        cache.put("a", 1)
        cache.put("b", 2)
        assertEquals(1, cache.get("a")) // Marks "a" most recently used.
        cache.put("c", 3)
        assertNull(cache.get("b"))
        assertEquals(1, cache.get("a"))
        assertEquals(3, cache.get("c"))
        cache.clear()
        assertNull(cache.get("a"))
    }

    @Test fun singlePassCoverAndHasVisualMediaMatchFileRules() {
        val archive = RemoteFile("pack.zip", "/pack.zip")
        val blankImage = RemoteFile("blank.png", "")
        val video = RemoteFile("clip.MP4", "/clip.mp4")
        val image = RemoteFile("art.PNG", "/art.png")

        val onlyArchive = Post("1", "u", "s", file = archive, attachments = listOf(blankImage))
        assertNull(onlyArchive.cover)
        assertFalse(onlyArchive.hasVisualMedia)

        val videoFirstThenImage = Post("2", "u", "s", file = video, attachments = listOf(archive, image))
        assertEquals(image, videoFirstThenImage.cover)
        assertTrue(videoFirstThenImage.hasVisualMedia)

        val videoOnly = Post("3", "u", "s", file = archive, attachments = listOf(blankImage, video))
        assertEquals(video, videoOnly.cover)
        assertTrue(videoOnly.hasVisualMedia)
    }
}
