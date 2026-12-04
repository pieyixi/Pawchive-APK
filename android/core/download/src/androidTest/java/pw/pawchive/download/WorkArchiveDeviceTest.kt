package pw.pawchive.download

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import pw.pawchive.data.DownloadRow
import pw.pawchive.data.DownloadWork
import pw.pawchive.data.PawDatabase
import pw.pawchive.data.PawRepository
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class WorkArchiveDeviceTest {
    @Test fun nestedFilesArePublishedAndSourceIsDeletedAfterSuccess() = archiveCase("pages/1.jpg", false)
    @Test fun invalidSecondPathRollsBackAndKeepsSource() = archiveCase("C:blocked.jpg", true)
    @Test fun deletingAFileAlsoRemovesItsDownloadRecord() = withArchive("fixture.zip", { context, uri ->
        writeZip(context, uri, "pages/1.jpg")
    }) { context, repo, coordinator, source, row ->
        assertEquals(0, coordinator.deleteFiles(setOf(row.id)))
        assertNull(repo.dao.download(row.id))
        assertNull(runCatching { context.contentResolver.openInputStream(source)?.use { it.read() } }.getOrNull())
        assertFalse(File(requireNotNull(source.path)).parentFile!!.exists())
    }

    @Test fun rar5UsesTheSameWorkDirectory() {
        val fixture = InstrumentationRegistry.getArguments().getString("rar5")
        assumeNotNull(fixture)
        withArchive("fixture.rar", { context, source ->
            requireNotNull(context.contentResolver.openOutputStream(source)).use {
                it.write(Base64.decode(fixture, Base64.DEFAULT))
            }
        }) { context, repo, coordinator, source, row ->
            assertTrue(coordinator.extractArchive(row, false))
            assertEquals("complete", repo.dao.download(row.id)?.status)
            val files = repo.dao.downloads().first().filter { it.id != row.id }
            assertTrue(files.isNotEmpty())
            assertTrue(files.all { it.status == "complete" && it.bytes > 0 && it.postKey == row.postKey })
            assertNotNull(context.contentResolver.openInputStream(source)?.use { it.read() })
        }
    }

    private fun archiveCase(secondEntry: String, rejected: Boolean) = withArchive("fixture.zip", { context, uri ->
        writeZip(context, uri, secondEntry)
    }) { context, repo, coordinator, source, row ->
        if (rejected) {
            val error = runCatching { coordinator.extractArchive(row, true) }.exceptionOrNull()
            assertTrue(error.toString(), error is IllegalArgumentException)
            assertEquals(1, repo.dao.downloads().first().size)
            assertTrue(context.contentResolver.openInputStream(source)?.use { it.read() >= 0 } == true)
            assertFalse(File(File(requireNotNull(source.path)).parentFile, "docs").exists())
        } else {
            assertTrue(coordinator.extractArchive(row, true))
            val files = repo.dao.downloads().first().filter { it.status == "complete" }
            assertEquals(setOf("pages", "docs/notes"), files.map { it.directory }.toSet())
            assertEquals("extracted", repo.dao.download(row.id)?.status)
            assertNull(runCatching { context.contentResolver.openInputStream(source)?.use { it.read() } }.getOrNull())
            assertFalse(coordinator.extractArchive(row, true))
            for (file in files) {
                assertEquals("fixture", context.contentResolver.openInputStream(Uri.parse(file.destination))?.bufferedReader()?.use { it.readText() })
            }
        }
    }

    private fun withArchive(
        filename: String,
        write: (Context, Uri) -> Unit,
        verify: suspend (Context, PawRepository, DownloadCoordinator, Uri, DownloadRow) -> Unit,
    ) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, PawDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = PawRepository(context, scope, database = database)
        val id = UUID.randomUUID().toString()
        val fixtureRoot = File(context.cacheDir, "archive-fixture-$id")
        val storage = PublicWorkFiles(context, privateDirectory = fixtureRoot)
        val coordinator = DownloadCoordinator(context, repo, storage)
        val work = DownloadWork(id, "work", "Fixture", "QA", null)
        try {
            val (source, name) = storage.create(work.folder, filename)
            write(context, source)
            storage.publish(source)
            val row = DownloadRow(id, name, "", source.toString(), "complete", postKey = id)
            repo.dao.downloadWork(work)
            repo.dao.download(row)
            verify(context, repo, coordinator, source, row)
        } finally {
            scope.cancel()
            database.close()
            fixtureRoot.deleteRecursively()
        }
    }

    private fun writeZip(context: Context, uri: Uri, secondEntry: String) {
        ZipOutputStream(requireNotNull(context.contentResolver.openOutputStream(uri))).use { zip ->
            for (name in listOf("docs/notes/readme.txt", secondEntry)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("fixture".toByteArray())
                zip.closeEntry()
            }
        }
    }
}
