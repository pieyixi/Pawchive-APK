package pw.pawchive.download

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Applies the Android media scanner marker to the entire Pawchive download tree. */
class DownloadGalleryVisibility(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val documentId get() = "primary:${Environment.DIRECTORY_DOWNLOADS}/$WorkDownloadFolder"
    private val authority = "com.android.externalstorage.documents"
    private val markerName = MediaStore.MEDIA_IGNORE_FILENAME
    private val parent get() = publicWorkDirectory()
    val initialDirectory: Uri get() = DocumentsContract.buildDocumentUri(authority, documentId)

    suspend fun isHidden(): Boolean = withContext(Dispatchers.IO) {
        val file = File(parent, markerName)
        if (file.isFile) true else savedTree()?.let { tree ->
            runCatching { findMarker(tree) != null }.getOrDefault(false)
        } ?: false
    }

    /** Returns false if the user needs to grant access to the exact download folder. */
    suspend fun setHidden(hidden: Boolean, pickedTree: Uri? = null): Boolean = withContext(Dispatchers.IO) {
        if (pickedTree != null) {
            require(isDownloadTree(pickedTree)) { "请选择 Download/Pawchive 文件夹" }
            updateDocument(pickedTree, hidden)
            runCatching {
                resolver.takePersistableUriPermission(pickedTree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        } else {
            val updatedThroughPicker = savedTree()?.let { tree -> attempt { updateDocument(tree, hidden) } } == true
            if (!updatedThroughPicker && !attempt { setDownloadMarker(parent, hidden) }) return@withContext false
        }
        MediaScannerConnection.scanFile(context, arrayOf(parent.absolutePath), null, null)
        true
    }

    private fun savedTree(): Uri? = resolver.persistedUriPermissions.firstOrNull {
        it.isReadPermission && it.isWritePermission && isDownloadTree(it.uri)
    }?.uri

    private fun isDownloadTree(uri: Uri): Boolean = uri.authority == authority &&
        DocumentsContract.isTreeUri(uri) && DocumentsContract.getTreeDocumentId(uri) == documentId

    private fun findMarker(tree: Uri): Uri? {
        // This provider uses the volume-relative path as the ID. A direct query also finds dotfiles hidden by a directory listing.
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "$documentId/$markerName")
        return resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { document ->
            if (!document.moveToFirst()) return@use null
            check(document.getString(0) != DocumentsContract.Document.MIME_TYPE_DIR) { "下载目录中已存在同名文件夹" }
            uri
        }
    }

    private fun updateDocument(tree: Uri, hidden: Boolean) {
        val existing = findMarker(tree)
        if (hidden && existing == null) {
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            val created = DocumentsContract.createDocument(resolver, root, "application/octet-stream", markerName)
                ?: throw IOException("无法创建相册隐藏标记")
            if (DocumentsContract.getDocumentId(created) != "$documentId/$markerName") {
                DocumentsContract.deleteDocument(resolver, created)
                throw IOException("系统未保留相册隐藏标记的文件名")
            }
        } else if (!hidden && existing != null && !DocumentsContract.deleteDocument(resolver, existing)) {
            throw IOException("无法移除相册隐藏标记")
        }
    }

    private inline fun attempt(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal fun setDownloadMarker(directory: File, hidden: Boolean) {
    val marker = File(directory, MediaStore.MEDIA_IGNORE_FILENAME).toPath()
    val attributes = try {
        Files.readAttributes(marker, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) { null }
    check(attributes == null || attributes.isRegularFile) { "下载目录中已存在同名目录或特殊文件" }
    if (hidden && attributes == null) {
        Files.createDirectories(directory.toPath())
        Files.createFile(marker)
    } else if (!hidden && attributes != null) {
        Files.deleteIfExists(marker)
    }
}
