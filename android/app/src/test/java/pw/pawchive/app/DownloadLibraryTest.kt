package pw.pawchive.app

import org.junit.Assert.*
import org.junit.Test
import pw.pawchive.data.DownloadRow
import pw.pawchive.data.DownloadWork

class DownloadLibraryTest {
    private val works = listOf(DownloadWork("a", "a", "A", "Artist", null), DownloadWork("b", "b", "B", "Artist", null))
    @Test fun progressDoesNotRebuildWorkCardsButCompletionDoes() {
        val file = DownloadRow("file", "1.jpg", "", "", "running", 20, 100, postKey = "a")
        val first = buildDownloadLibrary(listOf(file), works, emptyList())
        assertEquals(first, buildDownloadLibrary(listOf(file.copy(bytes = 90)), works, emptyList()))
        val complete = buildDownloadLibrary(listOf(file.copy(status = "complete", bytes = 100)), works, emptyList())
        assertNotEquals(first, complete)
        assertEquals(1, complete.groups["a"]!!.completed)
    }
    @Test fun savedOrderKeepsNewWorksFirstAndExcludesFinishedArchives() {
        val rows = listOf(
            DownloadRow("a-file", "a.jpg", "", "", "complete", created = 100, postKey = "a"),
            DownloadRow("b-file", "b.jpg", "", "", "complete", created = 200, postKey = "b"),
            DownloadRow("archive", "a.zip", "", "", "extracted", postKey = "a"),
        )
        val result = buildDownloadLibrary(rows, works, listOf("a", "b"))
        assertEquals(listOf("a", "b"), result.entries.map { it.key })
        assertEquals(listOf("a-file"), result.groups["a"]!!.ids)
        assertEquals(listOf("a.jpg"), result.groups["a"]!!.names)
        assertEquals(listOf("b", "a"), buildDownloadLibrary(rows, works, listOf("a")).entries.map { it.key })
    }
}
