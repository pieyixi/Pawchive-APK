package pw.pawchive.download

import org.junit.Assert.*
import org.junit.Test
import pw.pawchive.data.Post

class DownloadPathTest {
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
}
