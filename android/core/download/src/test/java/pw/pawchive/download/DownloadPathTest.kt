package pw.pawchive.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pw.pawchive.data.Post
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test fun independentArchiveEntriesReadOnlyTheMissingFile() {
        assertArrayEquals(
            booleanArrayOf(false, true, false),
            archiveReadPlan(listOf(false, true, false), listOf(false, false, false)),
        )
    }

    @Test fun solidArchiveReadsTheMissingFilesDependenciesWithinTheirBlock() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, true, true, false),
            archiveReadPlan(listOf(false, false, false, false, true, false), listOf(false, true, false, true, true, true)),
        )
    }

    @Test fun restoresTheRequestedZipMemberWithItsNestedPathAndContents() {
        val zip = temporary.newFile("zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            for (name in listOf("pages/1.jpg", "pages/2.jpg")) {
                output.putNextEntry(ZipEntry(name))
                output.write(name.toByteArray())
                output.closeEntry()
            }
        }

        readArchiveMembers(zip) { members ->
            val reads = archiveReadPlan(members.map { it.name == "pages/2.jpg" }, members.map { it.solid })
            val restored = members.filterIndexed { index, _ -> reads[index] }.single()
            val data = ByteArrayOutputStream()
            restored.decode(data)
            assertEquals(listOf("pages", "2.jpg"), archiveSegments(restored.name))
            assertEquals("pages/2.jpg", data.toString(Charsets.UTF_8.name()))
        }
    }

    @Test fun restoresOneFileFromASolidRar() {
        // RAR5 solid archive of three small, generated text files.
        val bytes = Base64.getDecoder().decode(
            "UmFyIRoHAQAJ78hvCwEFBwQGAQGAgIAACOWddCUCAwu3AATgGCASEX0vgBsACWZpcnN0LnR4dAoDAhyHpGObg90BxKo0JUQy+FBD7tFNSNCpGIzioSR+b/BaBlITnpoeMqj2ZV0p7CxaGKduthUgjUuLkx/posHHoM74TjYmAgMLigAEwBkgLec/csAbAApzZWNvbmQudHh0CgMCTNWkY5uD3QFHGgdkQQxekHTizTACsCUCAwuKAATgGCAaEtIMwBsACXRoaXJkLnR4dAoDAkzVpGObg90BRBkHZXvEbc3EQB13VlEDBQQA"
        )
        val rar = temporary.newFile("rar").apply { writeBytes(bytes) }
        readArchiveMembers(rar) { members ->
            assertEquals(listOf("first.txt", "second.txt", "third.txt"), members.map { it.name })
            val missing = members.map { it.name == "second.txt" }
            val reads = archiveReadPlan(missing, members.map { it.solid })
            assertArrayEquals(booleanArrayOf(true, true, false), reads)
            val restored = ByteArrayOutputStream()
            members.forEachIndexed { index, member ->
                if (reads[index]) member.decode(if (missing[index]) restored else OutputStream.nullOutputStream())
            }
            assertEquals("Pawchive synthetic fixture second\n".repeat(96), restored.toString(Charsets.UTF_8.name()))
        }
    }

    @Test fun legacyZipAutomaticallyRestoresNamesAndContents() {
        for ((charset, name) in listOf(
            "GB18030" to "中文/作品.txt",
            "windows-31j" to "日本語/作品.txt",
            "Big5" to "繁體/檔案.txt",
            "EUC-KR" to "한국어.txt",
            "IBM437" to "café.txt",
            "windows-1252" to "café.txt",
        )) {
            val zip = temporary.newFolder().resolve("zip")
            ZipOutputStream(zip.outputStream(), java.nio.charset.Charset.forName(charset)).use {
                it.putNextEntry(ZipEntry(name))
                it.write("preview".toByteArray())
            }
            var detected: String? = null
            readArchiveMembers(zip, onZipEncoding = { detected = it }) { entries ->
                val entry = entries.single()
                assertEquals(charset, name, entry.name)
                val data = ByteArrayOutputStream()
                entry.decode(data)
                assertEquals("preview", data.toString("UTF-8"))
            }
            readArchiveMembers(zip, checkNotNull(detected)) { assertEquals(name, it.single().name) }
        }
    }

    @Test fun utf8FlagIsRespectedAndCorruptZipDoesNotTriggerLegacyDetection() {
        val good = temporary.newFile("zip")
        ZipOutputStream(good.outputStream()).use {
            it.putNextEntry(ZipEntry("한국어-中文.txt"))
            it.write(1)
        }
        readArchiveMembers(good, "GB18030") { assertEquals("한국어-中文.txt", it.single().name) }
        good.writeText("not an archive")
        assertThrows(java.util.zip.ZipException::class.java) { readArchiveMembers(good) {} }
    }
}
