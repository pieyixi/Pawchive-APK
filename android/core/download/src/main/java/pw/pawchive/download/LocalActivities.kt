package pw.pawchive.download

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import pw.pawchive.data.CollectionRow
import pw.pawchive.data.Creator
import pw.pawchive.data.PawDao
import pw.pawchive.data.wireJson
import java.util.UUID

private const val ActivityKind = "local-activity"
private const val CleanupKind = "local-activity-cleanup"
private val activityWrites = Mutex()

@Serializable
data class LocalActivityMedia(val uri: String, val name: String, val mime: String, val bytes: Long = 0) {
    val isVideo get() = mime.startsWith("video/")
}

@Serializable
data class LocalActivity(
    val id: String, val folder: String, val created: Long, val title: String, val body: String,
    val creator: Creator?, val media: List<LocalActivityMedia>,
)

@Serializable
private data class ActivityCleanup(val folder: String, val media: List<LocalActivityMedia>)

class LocalActivityStore internal constructor(
    private val context: Context, private val dao: PawDao, private val storage: PublicWorkFiles,
) {
    constructor(context: Context, dao: PawDao) : this(context.applicationContext, dao, PublicWorkFiles(context.applicationContext))

    fun watch(owner: String): Flow<List<LocalActivity>> = dao.watchCollection(owner, ActivityKind)
        .distinctUntilChanged().map { rows -> rows.map { wireJson.decodeFromString<LocalActivity>(it.payload) } }
        .flowOn(Dispatchers.Default)

    suspend fun load(owner: String, id: String): LocalActivity? =
        dao.collectionRow(owner, ActivityKind, id)?.let { wireJson.decodeFromString(it.payload) }

    suspend fun save(
        owner: String, id: String, editing: Boolean, title: String, body: String, creator: Creator?, sources: List<String>,
    ) = withContext(Dispatchers.IO) {
        activityWrites.withLock {
            val old = load(owner, id)
            if (old != null && !editing) return@withLock
            check(!editing || old != null) { "这条动态已不存在" }
            require(body.isNotBlank() || title.isNotBlank() || sources.isNotEmpty()) { "请先输入文字或添加媒体" }
            check(cleanup(owner, id)) { "上次操作留下的文件暂时无法清理" }
            val folder = old?.folder ?: activityFolder(id, creator, title)
            val owned = old?.media.orEmpty().associateBy { it.uri }
            val created = ArrayList<LocalActivityMedia>()
            var committed = false
            try {
                val media = sources.distinct().map { source ->
                    owned[source] ?: copyMedia(Uri.parse(source), folder) { allocated ->
                        created.add(allocated)
                        dao.collect(requireNotNull(cleanupRow(owner, id, folder, created)))
                    }
                }
                currentCoroutineContext().ensureActive()
                val time = old?.created ?: System.currentTimeMillis()
                val activity = LocalActivity(id, folder, time, title.trim(), body.trim(), creator, media)
                val remaining = media.mapTo(HashSet()) { it.uri }
                val retired = old?.media.orEmpty().filterNot { it.uri in remaining }
                withContext(NonCancellable) {
                    created.forEach { storage.publish(Uri.parse(it.uri)) }
                    dao.replaceLocalActivity(owner, id,
                        CollectionRow(owner, ActivityKind, id, time, wireJson.encodeToString(activity)),
                        cleanupRow(owner, id, folder, retired))
                    committed = true
                    cleanup(owner, id)
                }
            } finally {
                if (!committed) withContext(NonCancellable) {
                    val leftovers = removeCopies(folder, created)
                    recordCleanup(owner, id, folder, leftovers)
                }
            }
        }
    }

    suspend fun delete(owner: String, id: String): Boolean = withContext(Dispatchers.IO) {
        activityWrites.withLock {
            val old = load(owner, id) ?: return@withLock cleanup(owner, id)
            withContext(NonCancellable) {
                val existing = pending(owner, id)?.media.orEmpty()
                dao.replaceLocalActivity(owner, id, null, cleanupRow(owner, id, old.folder, (existing + old.media).distinctBy { it.uri }))
                cleanup(owner, id)
            }
        }
    }

    suspend fun retryCleanup(owner: String) = withContext(Dispatchers.IO) {
        activityWrites.withLock { dao.collection(owner, CleanupKind).forEach { cleanup(owner, it.key) } }
    }

    private suspend fun copyMedia(source: Uri, folder: String, onAllocated: suspend (LocalActivityMedia) -> Unit): LocalActivityMedia {
        val resolver = context.contentResolver
        val displayName = if (source.scheme == "file") source.lastPathSegment else
            resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        val mime = resolver.getType(source)?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
            ?: PublicWorkFiles.mime(displayName.orEmpty())
        require(mime.startsWith("image/") || mime.startsWith("video/")) { "只能选择图片或视频" }
        val suffix = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val name = cleanDownloadName(displayName.orEmpty(), if (suffix == null) "媒体" else "媒体.$suffix", 160)
        val (uri, writtenName) = storage.create(folder, name, mime)
        val copied = LocalActivityMedia(uri.toString(), writtenName, mime)
        onAllocated(copied)
        val operation = currentCoroutineContext()
        val bytes = resolver.openInputStream(source)?.use { input ->
            resolver.openOutputStream(uri, "w")?.use { output ->
                val buffer = ByteArray(64 * 1024)
                var written = 0L
                while (true) {
                    operation.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    written += count
                }
                written
            }
        } ?: error("无法复制媒体文件")
        check(bytes > 0) { "无法添加空媒体文件" }
        return copied.copy(bytes = bytes)
    }

    private suspend fun pending(owner: String, id: String): ActivityCleanup? =
        dao.collectionRow(owner, CleanupKind, id)?.let { wireJson.decodeFromString(it.payload) }

    private suspend fun cleanup(owner: String, id: String): Boolean {
        val pending = pending(owner, id) ?: return true
        val remaining = removeCopies(pending.folder, pending.media)
        recordCleanup(owner, id, pending.folder, remaining)
        return remaining.isEmpty()
    }

    private fun removeCopies(folder: String, copies: List<LocalActivityMedia>): List<LocalActivityMedia> =
        copies.filter { item ->
            val uri = Uri.parse(item.uri)
            runCatching { !storage.delete(uri, folder) && storage.isReadable(uri) }.getOrDefault(true)
        }

    private suspend fun recordCleanup(owner: String, id: String, folder: String, copies: List<LocalActivityMedia>) {
        val row = cleanupRow(owner, id, folder, copies)
        if (row == null) dao.uncollect(owner, CleanupKind, id) else dao.collect(row)
    }
}

fun newLocalActivityId(): String = UUID.randomUUID().toString()

internal fun activityFolder(id: String, creator: Creator?, title: String): String {
    val author = cleanDownloadName(creator?.let { it.name.ifBlank { it.id } }.orEmpty(), "本地", 48)
    val label = cleanDownloadName(title, "动态", 96)
    return "[$author][local-${UUID.fromString(id)}] $label"
}

private fun cleanupRow(owner: String, id: String, folder: String, copies: List<LocalActivityMedia>): CollectionRow? =
    copies.takeIf { it.isNotEmpty() }?.let {
        CollectionRow(owner, CleanupKind, id, 0, wireJson.encodeToString(ActivityCleanup(folder, it)))
    }
