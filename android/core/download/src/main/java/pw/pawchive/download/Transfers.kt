package pw.pawchive.download

import android.app.*
import android.app.job.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.*
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import pw.pawchive.data.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Configured by Application in every process, including system-restarted jobs. */
object TransferRuntime {
    lateinit var repository: PawRepository
    val running = ConcurrentHashMap<String, Job>()
    const val CHANNEL = "pawchive.downloads"
    fun notification(context: Context, id: String, name: String, bytes: Long = 0, total: Long = -1): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "文件下载", NotificationManager.IMPORTANCE_LOW))
        val cancel = Intent(context, CancelTransferReceiver::class.java).putExtra("id", id)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply { data = Uri.parse("pawchive://downloads"); flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        return NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(name).setContentText(if (total > 0) "${bytes * 100 / total}%" else "正在下载")
            .setProgress(100, if (total > 0) (bytes * 100 / total).toInt() else 0, total <= 0)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) })
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消", PendingIntent.getBroadcast(context, id.hashCode(), cancel, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build()
    }
    fun jobId(id: String) = id.hashCode() and 0x7fffffff
}

class DownloadCoordinator internal constructor(
    private val context: Context,
    private val repository: PawRepository,
    private val storage: PublicWorkFiles,
) {
    constructor(context: Context, repository: PawRepository) : this(context, repository, PublicWorkFiles(context))

    fun coverFor(work: DownloadWork): File? = localWorkCover(context, work.key)
    suspend fun recoverCover(work: DownloadWork): File? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(12_000) { saveWorkCover(context, repository, work) }
    }
    fun openableUri(destination: String): Uri = storage.accessibleUri(Uri.parse(destination))

    suspend fun enqueueWork(post: Post, files: List<RemoteFile>, original: Boolean = true, coverHint: RemoteFile? = null): Int = withContext(Dispatchers.IO) {
        val author = repository.dao.creatorsByKey(listOf(post.authorKey)).firstOrNull()?.name?.ifBlank { post.user } ?: post.user
        val artwork = coverHint ?: post.cover ?: repository.cachedDownloadArtwork(post.key)
        val workOrder = post.files.withIndex().associate { (index, file) -> file.path to index }
        workDownloadMutex.withLock {
            val dao = repository.dao
            val work = dao.downloadWork(post.key) ?: run {
                val base = workFolder(post, author)
                var folder = base
                var suffix = 1
                while (dao.hasDownloadFolder(folder)) folder = "$base (${++suffix})"
                DownloadWork(post.key, folder, post.title.ifBlank { "无标题" }, author, artwork?.thumbnail).also { dao.downloadWork(it) }
            }
            if (artwork != null) repository.rememberDownloadArtwork(work, artwork)
            var scheduled = 0
            for (file in files.distinctBy(RemoteFile::path)) {
                val preview = !original && file.isImage
                val url = if (preview) file.thumbnail else file.original
                val existing = dao.matchingDownload(work.key, url)
                if (existing != null) {
                    if (existing.status == "queued" || existing.status == "running") continue
                    if (existing.status == "complete") {
                        val present = runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(existing.destination), "r")?.use { true } ?: false }.getOrDefault(false)
                        if (present) continue
                        dao.removeDownloadRecord(existing.id)
                    } else if (existing.status != "extracted") {
                        schedule(existing.id)
                        scheduled++
                        continue
                    }
                }
                val rawName = file.name.ifBlank { file.path.substringAfterLast('/') }
                val name = if (preview) rawName.substringBeforeLast('.', rawName) + "（预览）." + file.extension else rawName
                val (uri, storedName) = storage.create(work.folder, cleanDownloadName(name, "文件"))
                val row = DownloadRow(UUID.randomUUID().toString(), storedName, url, uri.toString(),
                    postKey = work.key, workOrder = workOrder[file.path])
                try { dao.download(row) } catch (error: Exception) {
                    runCatching { storage.delete(uri, work.folder) }
                    throw error
                }
                schedule(row.id)
                scheduled++
            }
            scheduled
        }
    }

    suspend fun extractArchive(row: DownloadRow, deleteOriginal: Boolean): ArchiveExtractionResult =
        extractWorkArchive(context, repository, row, deleteOriginal, storage)

    suspend fun renameFile(id: String, name: String) = withContext(Dispatchers.IO) {
        val newName = name.trim()
        require(newName.isNotBlank() && cleanDownloadName(newName, "") == newName) { "文件名含无效字符或过长" }
        extractionMutex.withLock {
            workDownloadMutex.withLock workLock@{
                val dao = repository.dao
                val row = dao.download(id)?.takeIf { it.status == "complete" } ?: error("只能重命名已下载的文件")
                if (row.name == newName) return@workLock
                val work = row.postKey?.let { dao.downloadWork(it) } ?: error("文件没有关联作品")
                check(!dao.hasDownloadName(work.key, row.directory, id, newName)) { "当前目录已有同名文件" }
                val archiveIds = when {
                    row.archiveId != null -> listOf(requireNotNull(row.archiveId))
                    row.url.isEmpty() -> dao.archiveIdsForWork(work.key)
                    else -> emptyList()
                }
                val manifests = archiveIds.map { "archive-extracted:$it" }.chunked(500).flatMap { keys ->
                    dao.metadataRows(keys).mapNotNull { marker ->
                        if (marker.value == "1") return@mapNotNull null
                        val outputs = wireJson.decodeFromString<List<ArchiveOutput>>(marker.value)
                        if (outputs.any { it.id == id }) marker.key to outputs else null
                    }
                }
                val dir = work.fileDirectory(row.directory)
                withContext(NonCancellable) {
                    val uri = storage.rename(Uri.parse(row.destination), dir, row.name, newName)
                    val destination = uri.toString()
                    try {
                        dao.finishDownloadRename(row.copy(name = newName, destination = destination), manifests.map { (key, outputs) ->
                            Metadata(key, wireJson.encodeToString(outputs.map {
                                if (it.id == id) it.copy(name = newName, destination = destination) else it
                            }))
                        })
                    } catch (error: Exception) {
                        runCatching { storage.rename(uri, dir, newName, row.name) }.exceptionOrNull()?.let(error::addSuppressed)
                        throw error
                    }
                }
            }
        }
    }

    suspend fun deleteFiles(ids: Set<String>): Int = withContext(Dispatchers.IO) {
        extractionMutex.withLock {
            workDownloadMutex.withLock {
                var failed = 0
                for (id in ids) {
                    try {
                        val row = repository.dao.download(id) ?: continue
                        if (row.status in setOf("running", "queued")) cancel(id)
                        val uri = Uri.parse(row.destination)
                        val directory = row.postKey?.let { repository.dao.downloadWork(it) }?.fileDirectory(row.directory)
                        val removed = storage.delete(uri, directory)
                        if (!removed) {
                            val present = try {
                                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                            } catch (_: java.io.FileNotFoundException) { false }
                            check(!present) { "无法删除文件" }
                        }
                        File(context.cacheDir, "transfers/$id.part").delete()
                        repository.dao.removeDownloadRecord(id)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        failed++
                    }
                }
                failed
            }
        }
    }

    suspend fun reconcileInterruptedTasks() {
        val scheduled = if (Build.VERSION.SDK_INT >= 34) context.getSystemService(JobScheduler::class.java).allPendingJobs.mapNotNull { it.extras.getString("id") }.toSet() else emptySet()
        repository.dao.unfinishedDownloads().filter { !TransferRuntime.running.containsKey(it.id) && it.id !in scheduled }.forEach {
            repository.dao.download(it.copy(status = "paused", error = "下载已中断，可重试续传"))
        }
    }
    suspend fun enqueue(file: RemoteFile, destination: Uri): String {
        val id = UUID.randomUUID().toString()
        val row = DownloadRow(id, file.name.ifBlank { file.path.substringAfterLast('/') }, file.original, destination.toString())
        repository.dao.download(row)
        try { schedule(id) } catch (e: Exception) { repository.dao.download(row.copy(status = "failed", error = e.message)); throw e }
        return id
    }
    suspend fun schedule(id: String) {
        val previous = repository.dao.download(id) ?: error("下载记录不存在")
        repository.dao.download(previous.copy(status = "queued", error = null))
        try { if (Build.VERSION.SDK_INT >= 34) {
            val job = JobInfo.Builder(TransferRuntime.jobId(id), ComponentName(context, TransferJobService::class.java))
                .setUserInitiated(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setExtras(PersistableBundle().apply { putString("id", id) }).build()
            check(context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS) { "系统暂时无法启动下载，请保持应用在前台重试" }
        } else ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java).putExtra("id", id))
        } catch (error: Exception) {
            repository.dao.download(previous.copy(status = "paused", error = error.message))
            throw error
        }
    }
    suspend fun cancel(id: String) {
        TransferRuntime.running[id]?.cancelAndJoin()
        context.getSystemService(JobScheduler::class.java).cancel(TransferRuntime.jobId(id))
        repository.dao.download(id)?.takeUnless { it.status == "complete" }?.let {
            repository.dao.download(it.copy(status = "cancelled", error = null))
            File(context.cacheDir, "transfers/$id.part").delete()
            if (it.postKey != null || Build.VERSION.SDK_INT >= 29 && Uri.parse(it.destination).authority == "media") {
                runCatching { storage.delete(Uri.parse(it.destination)) }
            }
        }
    }
}

private class SourceChangedException : IOException("文件版本已变化，重试后将重新下载")
internal const val AutomaticDownloadRetries = 3

internal suspend fun downloadWithRetries(
    pause: suspend (Long) -> Unit = { delay(it) },
    attempt: suspend (index: Int, last: Boolean) -> Boolean,
) {
    for (index in 0..AutomaticDownloadRetries) {
        val last = index == AutomaticDownloadRetries
        if (attempt(index, last) || last) return
        pause(900L shl index)
    }
}

private suspend fun transfer(context: Context, id: String, progress: (Notification) -> Unit) = withContext(Dispatchers.IO) {
    try {
        downloadWithRetries { retry, last -> transferAttempt(context, id, retry, last, progress) }
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) {
            val dao = TransferRuntime.repository.dao
            dao.download(id)?.takeIf { it.status in setOf("queued", "running") }?.let {
                dao.download(it.copy(status = "paused", error = "下载已暂停"))
            }
        }
        throw cancelled
    }
}

private suspend fun transferAttempt(
    context: Context, id: String, retry: Int, last: Boolean, progress: (Notification) -> Unit,
): Boolean {
    val repo = TransferRuntime.repository
    var row = repo.dao.download(id) ?: return true
    if (row.status == "cancelled" || row.status == "complete") return true
    val partial = File(context.cacheDir, "transfers/$id.part").apply { parentFile!!.mkdirs() }
    try {
        row = row.copy(status = "running", error = null); repo.dao.download(row)
        var offset = if (row.etag != null && partial.exists()) partial.length() else 0L
        if (offset == 0L) partial.delete()
        suspend fun open() = repo.publicClient.newCall(Request.Builder().url(row.url).apply {
            if (offset > 0) header("Range", "bytes=$offset-").header("If-Range", row.etag!!)
        }.build()).await()
        var opened = open()
        if (offset > 0 && (opened.code == 416 || opened.code == 206 &&
                (opened.header("ETag") != row.etag ||
                    opened.header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull() != offset))) {
            opened.close()
            partial.delete()
            offset = 0
            row = row.copy(bytes = 0, etag = null)
            repo.dao.download(row)
            opened = open()
        }
        var mediaType: String? = null
        opened.requireSuccess().use { response ->
            val etag = response.header("ETag")
            if (response.code == 206) {
                val start = response.header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull()
                if (start != offset || (row.etag != null && etag != row.etag)) throw SourceChangedException()
            } else { offset = 0; partial.delete() }
            val body = response.body ?: throw IOException("空文件响应")
            mediaType = body.contentType()?.let { "${it.type}/${it.subtype}" }
            val total = body.contentLength().takeIf { it >= 0 }?.plus(offset) ?: -1
            row = row.copy(bytes = offset, total = total, etag = etag); repo.dao.download(row)
            var last = 0L
            var written = offset
            body.byteStream().use { input -> java.io.FileOutputStream(partial, offset > 0).use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(buffer); if (size < 0) break
                    out.write(buffer, 0, size); written += size
                    if (SystemClock.elapsedRealtime() - last > 750) {
                        row = row.copy(bytes = written)
                        repo.dao.download(row); progress(TransferRuntime.notification(context, id, row.name, row.bytes, total)); last = SystemClock.elapsedRealtime()
                    }
                }
                out.fd.sync()
            } }
            row = row.copy(bytes = written)
            if (total >= 0 && partial.length() != total) throw IOException("文件尚未完整下载")
        }
        currentCoroutineContext().ensureActive()
        context.contentResolver.openOutputStream(Uri.parse(row.destination), "wt")?.use { output -> partial.inputStream().use { it.copyTo(output) } }
            ?: throw IOException("无法写入所选位置")
        if (row.postKey != null) {
            val uri = Uri.parse(row.destination)
            val previewType = mediaType?.takeIf { row.url.startsWith("https://img.pawchive.pw/thumbnail/") && it.startsWith("image/") }
            if (Build.VERSION.SDK_INT >= 29 && uri.authority == "media" && previewType != null) {
                val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(previewType)
                val name = extension?.let { row.name.substringBeforeLast('.') + "." + it } ?: row.name
                context.contentResolver.update(uri, ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, previewType)
                    if (name != row.name) put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                }, null, null)
                row = row.copy(name = context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name)
            }
            PublicWorkFiles(context).publish(Uri.parse(row.destination))
            repo.dao.downloadWork(row.postKey!!)?.let { work ->
                withTimeoutOrNull(4_000) { saveWorkCover(context, repo, work) }
                try {
                    saveWorkCoverFallback(context, work, partial, mediaType ?: PublicWorkFiles.mime(row.name))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        } else if (Build.VERSION.SDK_INT >= 29 && Uri.parse(row.destination).authority == "media") {
            context.contentResolver.update(Uri.parse(row.destination), ContentValues().apply { put("is_pending", 0) }, null, null)
        }
        partial.delete(); repo.dao.download(row.copy(status = "complete", bytes = row.bytes, error = null))
        return true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (e is SourceChangedException) { partial.delete(); row = row.copy(bytes = 0, etag = null) }
        repo.dao.download(row.copy(
            status = if (last) "failed" else "running",
            error = if (last) e.message ?: "下载失败" else "正在自动重试（${retry + 1}/$AutomaticDownloadRetries）",
        ))
        return false
    }
}

class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getString("id") ?: return false
        if (Build.VERSION.SDK_INT >= 34) setNotification(params, TransferRuntime.jobId(id), TransferRuntime.notification(this, id, "Pawchive 下载"), JOB_END_NOTIFICATION_POLICY_REMOVE)
        val task = scope.launch {
            try { transfer(this@TransferJobService, id) { getSystemService(NotificationManager::class.java).notify(TransferRuntime.jobId(id), it) } }
            finally { TransferRuntime.running.remove(id); jobFinished(params, false) }
        }
        TransferRuntime.running[id] = task
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { params.extras.getString("id")?.let { TransferRuntime.running.remove(it)?.cancel() }; return false }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id") ?: return START_NOT_STICKY
        val notification = TransferRuntime.notification(this, id, "Pawchive 下载")
        if (Build.VERSION.SDK_INT >= 29) startForeground(TransferRuntime.jobId(id), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(TransferRuntime.jobId(id), notification)
        TransferRuntime.running[id] = scope.launch {
            try { transfer(this@TransferService, id) { getSystemService(NotificationManager::class.java).notify(TransferRuntime.jobId(id), it) } }
            finally { TransferRuntime.running.remove(id); if (TransferRuntime.running.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { scope.cancel(); stopSelf() }
}

class CancelTransferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { DownloadCoordinator(context, TransferRuntime.repository).cancel(id) } finally { pending.finish() } }
    }
}
