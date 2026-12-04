package pw.pawchive.download

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import pw.pawchive.data.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

internal val workDownloadMutex = Mutex()
private val invalidName = Regex("[<>:\"/\\\\|?*\\p{Cntrl}]")
private val reservedName = Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$")

internal fun cleanDownloadName(value: String, fallback: String, limit: Int = 200): String {
    val cleaned = invalidName.replace(value, "").trim().trim('.').trim()
    val safe = cleaned.ifBlank { fallback }
    val extension = safe.substringAfterLast('.', "").takeIf { it.length in 1..10 && '.' in safe }.orEmpty()
    val ending = if (extension.isEmpty()) "" else ".$extension"
    val base = safe.removeSuffix(ending)
    val prefix = if (reservedName.matches(base)) "_" else ""
    val max = limit - ending.toByteArray().size - prefix.length
    var bytes = 0
    val shortened = buildString {
        val points = base.codePoints().iterator()
        while (points.hasNext()) {
            val next = String(Character.toChars(points.nextInt()))
            bytes += next.toByteArray().size
            if (bytes > max) break
            append(next)
        }
    }.trimEnd(' ', '.').ifBlank { fallback }
    return prefix + shortened + ending
}

internal fun workFolder(post: Post, author: String): String =
    "[${cleanDownloadName(author, "作者", 48)}][${cleanDownloadName(post.id, "作品", 36)}] ${cleanDownloadName(post.title, "无标题", 96)}"

internal fun DownloadWork.fileDirectory(subdirectory: String): String =
    if (subdirectory.isEmpty()) folder else "$folder/$subdirectory"

internal fun pruneEmptyWorkDirectories(root: File, directory: String) {
    if (directory.split('/').any { it.isBlank() || it == "." || it == ".." || '\\' in it || ':' in it }) return
    val base = root.canonicalFile
    var current = File(base, directory)
    if (current.canonicalFile != current) return
    while (current != base) {
        val path = current.toPath()
        try {
            if (!Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isDirectory) return
            Files.delete(path)
        } catch (_: NoSuchFileException) {
            // A previous deletion may already have removed this level.
        } catch (_: IOException) {
            // A non-empty or inaccessible directory also protects its parents.
            return
        }
        current = current.parentFile ?: return
    }
}

internal class PublicWorkFiles(private val context: Context, private val privateDirectory: File? = null) {
    private val resolver get() = context.contentResolver
    private val root get() = "${Environment.DIRECTORY_DOWNLOADS}/Pawchive"
    private val directoryRoot get() = privateDirectory
        ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Pawchive")

    fun create(directory: String, name: String): Pair<Uri, String> {
        if (privateDirectory == null && Build.VERSION.SDK_INT >= 29) {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime(name))
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/$directory/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: error("无法在下载目录中创建文件")
            return uri to (resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name)
        }
        val dir = File(directoryRoot, directory)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建下载目录" }
        val base = name.substringBeforeLast('.', name)
        val ext = name.removePrefix(base)
        var suffix = 0
        while (true) {
            val candidate = File(dir, if (suffix == 0) name else "$base ($suffix)$ext")
            if (candidate.createNewFile()) return Uri.fromFile(candidate) to candidate.name
            suffix++
        }
    }

    fun publish(uri: Uri) {
        if (Build.VERSION.SDK_INT >= 29 && uri.authority == "media") {
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1) {
                "无法发布下载文件"
            }
        }
    }

    fun delete(uri: Uri, workDirectory: String? = null): Boolean {
        val deleted = if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
            else resolver.delete(uri, null, null) > 0
        if (workDirectory != null) {
            try {
                pruneEmptyWorkDirectories(directoryRoot, workDirectory)
            } catch (_: IOException) {
                // Directory cleanup is optional if shared storage is unavailable.
            } catch (_: SecurityException) {
                // Some devices do not allow path-based changes in shared storage.
            }
        }
        return deleted
    }

    fun accessibleUri(uri: Uri): Uri = if (uri.scheme == "file")
        FileProvider.getUriForFile(context, "${context.packageName}.downloads", File(requireNotNull(uri.path)))
    else uri

    companion object {
        fun mime(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
    }
}

private fun coverFile(context: Context, key: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    return File(context.filesDir, "download-covers/$hash")
}

internal fun localWorkCover(context: Context, key: String): File = coverFile(context, key)

internal suspend fun saveWorkCover(context: Context, repo: PawRepository, work: DownloadWork) {
    val url = work.cover ?: return
    val target = coverFile(context, work.key)
    if (target.isFile) return
    val temp = File(target.parentFile, UUID.randomUUID().toString())
    try {
        target.parentFile?.mkdirs()
        repo.publicClient.newCall(Request.Builder().url(url).build()).await().requireSuccess().use { response ->
            val body = response.body ?: return
            if (response.header("Content-Type")?.startsWith("image/", ignoreCase = true) != true) return
            body.byteStream().use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    var written = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > 8 * 1024 * 1024) return
                        out.write(buffer, 0, count)
                    }
                }
            }
        }
        if (temp.length() > 0) temp.renameTo(target)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
    } finally {
        temp.delete()
    }
}

internal fun saveWorkCoverFallback(context: Context, work: DownloadWork, file: File, mime: String?) {
    val target = coverFile(context, work.key)
    if (target.isFile) return
    val image = runCatching {
        when {
            mime?.startsWith("image/") == true -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 480) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            }
            mime?.startsWith("video/") == true && Build.VERSION.SDK_INT >= 27 -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.path)
                    retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                } finally { retriever.release() }
            }
            else -> null
        }
    }.getOrNull() ?: Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).also { bitmap ->
        Canvas(bitmap).apply {
            drawColor(0xFF303034.toInt())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCAA09B.toInt() }
            drawOval(125f, 89f, 195f, 134f, paint)
            drawOval(113f, 65f, 134f, 88f, paint)
            drawOval(138f, 48f, 157f, 79f, paint)
            drawOval(163f, 48f, 182f, 79f, paint)
            drawOval(188f, 65f, 209f, 88f, paint)
        }
    }
    target.parentFile?.mkdirs()
    val temp = File(target.parentFile, UUID.randomUUID().toString())
    try {
        if (temp.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 87, it) } && !target.exists()) temp.renameTo(target)
    } finally {
        image.recycle()
        temp.delete()
    }
}
