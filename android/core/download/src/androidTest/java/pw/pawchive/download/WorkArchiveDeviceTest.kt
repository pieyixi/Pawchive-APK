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
import pw.pawchive.data.Metadata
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

    @Test fun restoresOnlyTheMissingZipMember() = restoreDeletedMember(legacy = false)
    @Test fun migratesTheLegacyMarkerAndRestoresOnlyTheMissingMember() = restoreDeletedMember(legacy = true)

    @Test fun restoresAMemberDeletedOutsideTheAppWithoutADuplicateRecord() = restoreExternallyDeletedMember(legacy = false)
    @Test fun restoresALegacyMemberDeletedOutsideTheAppWithoutADuplicateRecord() = restoreExternallyDeletedMember(legacy = true)

    @Test fun renamesRealArchiveAndKeepsRenamedMemberInTheRecoveryManifest() =
        withArchive("fixture.bin", { context, uri -> writeZip(context, uri, "pages/1.jpg") }) { context, repo, coordinator, source, row ->
            coordinator.renameFile(row.id, "fixture.zip")
            val archive = requireNotNull(repo.dao.download(row.id))
            assertEquals("fixture.zip", archive.name)
            assertEquals(DownloadKind.ARCHIVE, downloadKind(archive))
            assertFalse(File(requireNotNull(source.path)).exists())
            assertTrue(File(requireNotNull(Uri.parse(archive.destination).path)).exists())
            assertEquals(2, coordinator.extractArchive(archive, false).written)

            val member = repo.dao.downloads().first().single { it.directory == "pages" }
            coordinator.renameFile(member.id, "renamed.jpg")
            val renamed = requireNotNull(repo.dao.download(member.id))
            assertEquals("renamed.jpg", renamed.name)
            assertEquals(0, coordinator.extractArchive(archive, false).written)
            assertEquals(0, coordinator.deleteFiles(setOf(member.id)))
            assertEquals(ArchiveExtractionResult(1, true), coordinator.extractArchive(archive, false))
            val restored = requireNotNull(repo.dao.download(member.id))
            assertEquals(renamed.destination, restored.destination)
            assertEquals("fixture", context.contentResolver.openInputStream(Uri.parse(restored.destination))
                ?.bufferedReader()?.use { it.readText() })
        }

    @Test fun renameDoesNotOverwriteAnExistingFileOrAcceptAPath() =
        withArchive("fixture.bin", { context, uri -> writeZip(context, uri, "pages/1.jpg") }) { _, repo, coordinator, source, row ->
            val original = File(requireNotNull(source.path))
            val existing = File(original.parentFile, "existing.zip").apply { writeText("existing") }
            for (name in listOf(existing.name, "../other.zip", "subdir/other.zip")) {
                assertTrue(runCatching { coordinator.renameFile(row.id, name) }.isFailure)
                assertEquals(row, repo.dao.download(row.id))
                assertTrue(original.exists())
                assertEquals("existing", existing.readText())
            }
        }

    private fun restoreExternallyDeletedMember(legacy: Boolean) =
        withArchive("fixture.zip", { context, uri -> writeZip(context, uri, "pages/1.jpg") }) { _, repo, coordinator, _, row ->
            assertEquals(2, coordinator.extractArchive(row, false).written)
            val missing = repo.dao.downloads().first().single { it.directory == "pages" }
            if (legacy) repo.dao.metadata(Metadata("archive-extracted:${row.id}", "1"))
            assertTrue(File(requireNotNull(Uri.parse(missing.destination).path)).delete())

            assertEquals(ArchiveExtractionResult(1, true), coordinator.extractArchive(row, false))
            val files = repo.dao.downloads().first().filterNot { it.id == row.id }
            assertEquals(2, files.size)
            assertEquals(missing.destination, files.single { it.id == missing.id }.destination)
            assertEquals(0, coordinator.extractArchive(row, false).written)
        }

    private fun restoreDeletedMember(legacy: Boolean) =
        withArchive("fixture.zip", { context, uri -> writeZip(context, uri, "pages/1.jpg") }) { context, repo, coordinator, _, row ->
            assertEquals(2, coordinator.extractArchive(row, false).written)
            val extracted = repo.dao.downloads().first().filterNot { it.id == row.id }
            val missing = extracted.single { it.directory == "pages" }
            val retained = extracted.single { it.directory == "docs/notes" }
            if (legacy) repo.dao.metadata(Metadata("archive-extracted:${row.id}", "1"))
            assertEquals(0, coordinator.deleteFiles(setOf(missing.id)))

            assertEquals(ArchiveExtractionResult(1, true), coordinator.extractArchive(row, false))
            val restored = repo.dao.downloads().first().filterNot { it.id == row.id }
            assertEquals(2, restored.size)
            assertEquals(retained, restored.single { it.directory == retained.directory })
            val recovered = restored.single { it.directory == missing.directory }
            assertEquals(missing.name, recovered.name)
            assertEquals("fixture", context.contentResolver.openInputStream(Uri.parse(recovered.destination))?.bufferedReader()?.use { it.readText() })
            assertEquals(0, coordinator.extractArchive(row, false).written)
        }

    @Test fun rar5UsesTheSameWorkDirectory() {
        val fixture = InstrumentationRegistry.getArguments().getString("rar5")
        assumeNotNull(fixture)
        withArchive("fixture.rar", { context, source ->
            requireNotNull(context.contentResolver.openOutputStream(source)).use {
                it.write(Base64.decode(fixture, Base64.DEFAULT))
            }
        }) { context, repo, coordinator, source, row ->
            assertTrue(coordinator.extractArchive(row, false).written > 0)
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
            assertEquals(2, coordinator.extractArchive(row, true).written)
            val files = repo.dao.downloads().first().filter { it.status == "complete" }
            assertEquals(setOf("pages", "docs/notes"), files.map { it.directory }.toSet())
            assertEquals("extracted", repo.dao.download(row.id)?.status)
            assertNull(runCatching { context.contentResolver.openInputStream(source)?.use { it.read() } }.getOrNull())
            assertEquals(0, coordinator.extractArchive(row, true).written)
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
