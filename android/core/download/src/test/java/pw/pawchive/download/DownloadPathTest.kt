package pw.pawchive.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pw.pawchive.data.Post
import java.io.File

class DownloadPathTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun workFolderUsesAuthorPostIdAndTitle() {
        assertEquals("[Gwan-E][13911310] Flat Colors",
            workFolder(Post("13911310", "gwan-e", "fanbox", "Flat Colors"), "Gwan-E"))
        assertEquals("[AB][12] TestTitle",
            workFolder(Post("12", "u", "fanbox", "Test/Title?"), "A\\B"))
    }

    @Test fun fixedByteLimitPreservesExtensionAndUnicode() {
        val name = cleanDownloadName("作品😀".repeat(100) + ".zip", "文件", 96)
        assertTrue(name.toByteArray().size <= 96)
        assertTrue(name.endsWith(".zip"))
        assertFalse(name.contains('\uFFFD'))
        assertEquals("_CON.zip", cleanDownloadName("CON.zip", "文件"))
    }

    @Test fun nestedArchiveEntriesKeepTheirLevels() {
        assertEquals(listOf("作品", "图片", "01.jpg"), archiveSegments("作品\\图片\\01.jpg"))
        assertEquals(listOf("a", "b", "c.zip"), archiveSegments("a/b/c.zip"))
    }

    @Test fun archiveCannotEscapeWorkDirectory() {
        for (name in listOf("../secret", "nested/../../secret", "/absolute", "C:\\Windows\\bad", "\\\\host\\file", "x//file")) {
            assertThrows(IllegalArgumentException::class.java) { archiveSegments(name) }
        }
    }

    @Test fun deletingLastFilePrunesItsEmptyParentsButKeepsDownloadRoot() {
        val root = temporary.newFolder("Pawchive")
        val work = File(root, "work")
        val pages = File(work, "archive/pages").apply { mkdirs() }
        val sibling = File(root, "other").apply { mkdirs() }
        val lastFile = File(pages, "page.jpg").apply { writeText("fixture") }
        assertTrue(lastFile.delete())

        pruneEmptyWorkDirectories(root, "work/archive/pages")

        assertFalse(work.exists())
        assertTrue(root.isDirectory)
        assertTrue(sibling.isDirectory)
    }

    @Test fun pruningAnEmptyChildKeepsFilesInItsParent() {
        val root = temporary.newFolder("Pawchive")
        val work = File(root, "work").apply { mkdirs() }
        val empty = File(work, "empty").apply { mkdirs() }
        val otherFile = File(work, "keep.txt").apply { writeText("keep") }

        pruneEmptyWorkDirectories(root, "work/empty")
        pruneEmptyWorkDirectories(root, "work")

        assertFalse(empty.exists())
        assertEquals("keep", otherFile.readText())
    }

    @Test fun pruningCannotEscapeTheDownloadRoot() {
        val root = temporary.newFolder("Pawchive")
        val outside = temporary.newFolder("outside")

        pruneEmptyWorkDirectories(root, "../outside")
        pruneEmptyWorkDirectories(root, "")

        assertTrue(root.isDirectory)
        assertTrue(outside.isDirectory)
    }

    @Test fun pruningDoesNotDeleteAFileAtTheDirectoryPath() {
        val root = temporary.newFolder("Pawchive")
        val keep = File(root, "work").apply { writeText("keep") }

        pruneEmptyWorkDirectories(root, "work")

        assertEquals("keep", keep.readText())
    }
}
