package pw.pawchive.download

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import pw.pawchive.data.*
import pw.pawchive.media.loadArtworkPreview
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

internal val workDownloadMutex = Mutex()
internal const val WorkDownloadFolder = "Pawchive"
internal fun publicWorkDirectory(): File =
    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), WorkDownloadFolder)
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
    private val root get() = "${Environment.DIRECTORY_DOWNLOADS}/$WorkDownloadFolder"
    private val directoryRoot get() = privateDirectory ?: publicWorkDirectory()

    fun create(directory: String, name: String, mimeType: String = mime(name)): Pair<Uri, String> {
        if (privateDirectory == null && Build.VERSION.SDK_INT >= 29) {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/$directory/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: error("无法在下载目录中创建文件")
            try {
                val writtenName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
                return uri to writtenName
            } catch (error: Exception) {
                runCatching { delete(uri, directory) }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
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

    fun hasFileAt(uri: Uri, directory: String, name: String): Boolean {
        if (uri.scheme == "file") {
            if (File(requireNotNull(uri.path)).canonicalFile != File(File(directoryRoot, directory), name).canonicalFile) return false
        } else if (Build.VERSION.SDK_INT >= 29 && uri.authority == "media") {
            val atPath = resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, null)?.use {
                it.moveToFirst() && it.getString(0) == "$root/$directory/" && it.getString(1) == name
            } ?: false
            if (!atPath) return false
        } else return false
        return isReadable(uri)
    }

    fun isReadable(uri: Uri): Boolean = try {
        resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (_: FileNotFoundException) {
        false
    }

    fun rename(uri: Uri, directory: String, oldName: String, newName: String): Uri {
        check(hasFileAt(uri, directory, oldName)) { "原文件已移动或不存在" }
        val target = File(File(directoryRoot, directory), newName)
        if (uri.scheme == "file") {
            val source = File(requireNotNull(uri.path))
            check(Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) { "原文件已移动或不存在" }
            try {
                Files.move(source.toPath(), target.toPath())
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                error("当前目录已有同名文件")
            }
            return Uri.fromFile(target)
        }
        check(Build.VERSION.SDK_INT >= 29 && uri.authority == "media") { "无法重命名此文件" }
        check(!target.exists() || target.canonicalFile == File(target.parentFile, oldName).canonicalFile) { "当前目录已有同名文件" }
        fun updateName(name: String): Int = resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime(name))
        }, null, null)
        check(updateName(newName) == 1) { "系统未能更改文件名" }
        try {
            check(hasFileAt(uri, directory, newName)) { "系统未能使用此文件名，请检查是否重名" }
        } catch (error: Exception) {
            runCatching { updateName(oldName) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        return uri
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

private fun coverFile(context: Context, key: String, suffix: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    return File(context.filesDir, "download-covers/$hash$suffix")
}

internal fun localWorkCover(context: Context, key: String): File? =
    coverFile(context, key, ".jpg").takeIf(File::isFile) ?: coverFile(context, key, "").takeIf(File::isFile)

private val coverLocks = Array(16) { Mutex() }
private val artworkGate = Semaphore(2)
private fun artworkLock(key: String) = coverLocks[(key.hashCode() and Int.MAX_VALUE) % coverLocks.size]

internal suspend fun saveWorkCover(context: Context, repo: PawRepository, work: DownloadWork): File? =
    artworkLock(work.key).withLock {
        // Older versions wrote paw placeholders under the extensionless name.
        val target = coverFile(context, work.key, ".jpg")
        if (target.isFile) return@withLock target
        try {
            val source = repo.downloadedArtwork(work.key) ?: repo.cachedDownloadArtwork(work.key)
            if (source == null && work.cover.isNullOrBlank()) return@withLock null
            val image = artworkGate.withPermit { loadArtworkPreview(context, work.cover, source) }
                ?: return@withLock null
            writeCover(target, image)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
    }

private fun writeCover(target: File, image: Bitmap): File? {
    val temp = File(target.parentFile, UUID.randomUUID().toString())
    try {
        target.parentFile?.mkdirs()
        return if (temp.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 87, it) } &&
            temp.renameTo(target)) target else null
    } finally {
        temp.delete()
    }
}

internal suspend fun saveWorkCoverFallback(context: Context, work: DownloadWork, file: File, mime: String?): Unit =
    artworkLock(work.key).withLock {
        val target = coverFile(context, work.key, ".jpg")
        if (target.isFile) return@withLock
        val image = when {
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
        } ?: return@withLock
        try {
            writeCover(target, image)
        } finally {
            image.recycle()
        }
    }
