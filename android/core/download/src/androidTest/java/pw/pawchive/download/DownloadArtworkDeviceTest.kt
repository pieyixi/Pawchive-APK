package pw.pawchive.download

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import pw.pawchive.data.DownloadWork
import pw.pawchive.data.PawDatabase
import pw.pawchive.data.PawRepository
import pw.pawchive.data.Post
import pw.pawchive.data.RemoteFile

@RunWith(AndroidJUnit4::class)
class DownloadArtworkDeviceTest {
    private val archiveOnly = Post("42", "creator", "fanbox", "Work",
        attachments = listOf(RemoteFile("pages.zip", "/pages.zip")))
    private val image = RemoteFile("cover.jpg", "/cover.jpg")

    @Test fun keepsAuthorCoverWhenDetailOnlyListsAnArchive() = withRepository { repo, coordinator ->
        assertNull(archiveOnly.cover)
        // No files are scheduled. This exercises the work record without writing to Downloads.
        coordinator.enqueueWork(archiveOnly, emptyList(), coverHint = image)
        assertEquals(image.thumbnail, repo.dao.downloadWork(archiveOnly.key)?.cover)
        assertEquals(image, repo.downloadedArtwork(archiveOnly.key))
    }

    @Test fun authorPageBackfillsAnExistingArchiveDownload() = withRepository { repo, _ ->
        val legacy = DownloadWork(archiveOnly.key, "existing-folder", "Work", "Creator", null)
        repo.dao.downloadWork(legacy)
        repo.backfillDownloadArtwork(listOf(archiveOnly.copy(file = image)))
        assertEquals(legacy.copy(cover = image.thumbnail), repo.dao.downloadWork(archiveOnly.key))
        assertEquals(image, repo.downloadedArtwork(archiveOnly.key))
    }

    private fun withRepository(check: suspend (PawRepository, DownloadCoordinator) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PawDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = PawRepository(context, scope, database = db)
            check(repo, DownloadCoordinator(context, repo))
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
