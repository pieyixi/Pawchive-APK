package pw.pawchive.download

import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pw.pawchive.data.Creator
import pw.pawchive.data.PawDatabase
import java.io.File

@RunWith(AndroidJUnit4::class)
class LocalActivitiesDeviceTest {
    @Test @SdkSuppress(minSdkVersion = 29)
    fun publicCopyIsPublishedUnderPawchiveAndOriginalSurvivesDeletion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = newLocalActivityId()
        val source = File.createTempFile("local-activity-source", ".jpg", context.cacheDir)
        val original = byteArrayOf(6, 2, 9)
        source.writeBytes(original)
        val resolver = context.contentResolver
        val db = Room.inMemoryDatabaseBuilder(context, PawDatabase::class.java).build()
        try {
            val store = LocalActivityStore(context, db.dao())
            try {
                store.save("guest", id, false, "媒体副本验证", "", null, listOf(Uri.fromFile(source).toString()))
                val activity = requireNotNull(store.load("guest", id))
                val copy = Uri.parse(activity.media.single().uri)
                val columns = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING)
                resolver.query(copy, columns, null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Download/Pawchive/${activity.folder}/", it.getString(0))
                    assertEquals(0, it.getInt(1))
                }
                assertArrayEquals(original, resolver.openInputStream(copy)!!.use { it.readBytes() })
                assertTrue(store.delete("guest", id))
                assertArrayEquals(original, source.readBytes())
            } finally {
                store.delete("guest", id)
                source.delete()
            }
        } finally {
            db.close()
        }
    }

    @Test fun originalsSurvivePublishEditAndDeleteAndActivityIsAccountScoped() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, newLocalActivityId()).apply { mkdirs() }
        val image = File(root, "原图.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val video = File(root, "原视频.mp4").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
        val db = Room.inMemoryDatabaseBuilder(context, PawDatabase::class.java).build()
        try {
            try {
                val storage = PublicWorkFiles(context, File(root, "downloads"))
                val store = LocalActivityStore(context, db.dao(), storage)
                val id = newLocalActivityId()
                val owner = "guest"
                val creator = Creator("123", "fanbox", "作者")
                val imageUri = Uri.fromFile(image).toString()
                val videoUri = Uri.fromFile(video).toString()
                val brokenUri = Uri.fromFile(File(root, "not-present.jpg")).toString()
                assertTrue(runCatching {
                    store.save(owner, id, false, "复制失败", "", null, listOf(imageUri, brokenUri))
                }.isFailure)
                assertNull(store.load(owner, id))
                assertTrue(File(root, "downloads").listFiles().orEmpty().isEmpty())
                store.save(owner, id, false, "第一条", "文字", creator, listOf(videoUri, imageUri))
                val entry = LocalActivityStore(context, db.dao(), storage).watch(owner).first().single()
                assertEquals(id, entry.id)
                assertEquals(creator, entry.creator)
                assertEquals(listOf("原视频.mp4", "原图.jpg"), entry.media.map { it.name })
                for ((source, copy) in listOf(video, image).zip(entry.media)) {
                    assertNotEquals(Uri.fromFile(source).toString(), copy.uri)
                    assertArrayEquals(source.readBytes(), File(Uri.parse(copy.uri).path!!).readBytes())
                }
                assertTrue(store.watch("account:other").first().isEmpty())
                store.save(owner, id, true, "修改标题", "正文", null, listOf(entry.media.last().uri))
                val edited = requireNotNull(store.load(owner, id))
                assertEquals(entry.folder, edited.folder)
                assertEquals(entry.created, edited.created)
                assertNull(edited.creator)
                assertEquals(entry.media.last(), edited.media.single())
                assertFalse(File(Uri.parse(entry.media.first().uri).path!!).exists())
                assertTrue(store.delete(owner, id))
                assertTrue(store.watch(owner).first().isEmpty())
                assertTrue(File(root, "downloads").listFiles().orEmpty().isEmpty())
                assertArrayEquals(byteArrayOf(1, 2, 3), image.readBytes())
                assertArrayEquals(byteArrayOf(4, 5, 6, 7), video.readBytes())
            } finally {
                root.deleteRecursively()
            }
        } finally {
            db.close()
        }
    }
}
