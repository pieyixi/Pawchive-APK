package pw.pawchive.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pw.pawchive.data.DownloadRow
import java.io.File

class DownloadedWorkFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun file(
        name: String, id: String = name, order: Int? = null, directory: String = "", url: String = "https://example.invalid/$id",
        archive: String? = null, archiveName: String? = null,
    ) = DownloadRow(id, name, url, "file:///$name", status = "complete", postKey = "work", directory = directory,
        workOrder = order, archiveId = archive, archiveName = archiveName)

    @Test fun directImagesFollowThePostOrderEvenWhenOnlySomePagesWereDownloaded() {
        val files = listOf(file("a.jpg", order = 7), file("b.jpg"), file("z.jpg", order = 1), file("10.jpg"), file("2.jpg"))
        val images = organizeDownloadedWork(files, mapOf("https://example.invalid/b.jpg" to 4)).images
        assertNull(images.single().label)
        assertEquals(listOf("z.jpg", "b.jpg", "a.jpg", "2.jpg", "10.jpg"), images.single().rows.map { it.name })
    }

    @Test fun extractedMediaStayGroupedByPackEvenAfterDeletingTheArchiveRecord() {
        val files = listOf(
            file("10.jpg", directory = "第 3 话", url = "", archive = "zip", archiveName = "原图.zip"),
            file("2.jpg", directory = "第 3 话", url = "", archive = "zip", archiveName = "原图.zip"),
            file("clip.mp4", directory = "第 3 话", url = "", archive = "zip", archiveName = "原图.zip"),
            file("readme.txt", directory = "第 3 话/资料", url = "", archive = "zip", archiveName = "原图.zip"),
        )
        val view = organizeDownloadedWork(files)
        assertEquals("第 3 话", view.images.single().label)
        assertEquals(listOf("2.jpg", "10.jpg"), view.images.single().rows.map { it.name })
        assertEquals("第 3 话", view.videos.single().label)
        assertEquals("第 3 话/资料", view.files.single().directory)
    }

    @Test fun archiveWithoutSharedFolderUsesItsNameAndKeepsLegacyFiles() {
        val files = listOf(file("cover.jpg"), file("1.jpg", directory = "Part A", url = ""),
            file("2.jpg", directory = "Part B", url = ""), file("old.jpg", url = ""))
        val archive = ArchiveOrigin("zip", "原图.zip")
        val view = organizeDownloadedWork(files, legacySources = mapOf("1.jpg" to archive, "2.jpg" to archive))
        assertEquals(listOf(null, "已解压文件", "原图"), view.images.map { it.label })
        assertEquals(files.map { it.id }.toSet(), view.images.flatMap { it.rows }.map { it.id }.toSet())
    }

    @Test fun markerCanBeToggledWithoutTouchingDownloadedFiles() {
        val directory = temporary.newFolder("Pawchive")
        val picture = File(directory, "image.jpg").apply { writeText("example") }
        val marker = File(directory, ".nomedia")
        repeat(2) { setDownloadMarker(directory, true) }
        assertTrue(marker.isFile)
        assertEquals(0L, marker.length())
        repeat(2) { setDownloadMarker(directory, false) }
        assertFalse(marker.exists())
        assertEquals("example", picture.readText())
    }

    @Test fun existingFolderNamedLikeTheMarkerIsPreserved() {
        val directory = temporary.newFolder("Pawchive", ".nomedia")
        assertThrows(IllegalStateException::class.java) { setDownloadMarker(directory.parentFile!!, false) }
        assertTrue(directory.isDirectory)
    }
}
