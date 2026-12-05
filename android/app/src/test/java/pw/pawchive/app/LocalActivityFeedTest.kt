package pw.pawchive.app

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import pw.pawchive.data.Creator
import pw.pawchive.data.Post
import pw.pawchive.download.LocalActivity

class LocalActivityFeedTest {
    @Test fun localActivityIsInterleavedByPublishTimeEvenWithAnAssociatedAuthor() {
        val remote = Post("old", "author", "fanbox", published = JsonPrimitive(1), added = JsonPrimitive(3))
        val newer = remote.copy(id = "new", added = JsonPrimitive(7))
        val local = LocalActivity("old", "folder", 5_000L, "本地动态", "", Creator("author", "fanbox"), emptyList())
        val entries = mergeActivityFeed(listOf(remote, newer), listOf(local))
        assertEquals(listOf(newer.key, "local-activity:old", remote.key), entries.map { it.key })
        assertEquals(local, (entries[1] as ActivityFeedEntry.Local).activity)
    }
}
