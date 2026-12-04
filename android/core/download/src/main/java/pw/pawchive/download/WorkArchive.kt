package pw.pawchive.download

import android.content.Context
import android.net.Uri
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pw.pawchive.data.DownloadRow
import pw.pawchive.data.PawRepository
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import java.util.zip.ZipFile

internal val extractionMutex = Mutex()

internal fun archiveSegments(name: String): List<String> {
    val normalized = name.replace('\\', '/').trimEnd('/')
    val parts = normalized.split('/')
    require(parts.size in 1..32 && parts.none { it.isBlank() || it == "." || it == ".." || ':' in it }) {
        "压缩包中含有无效路径"
    }
    return parts.map { cleanDownloadName(it, "文件", 160) }
}

internal suspend fun extractWorkArchive(
    context: Context, repo: PawRepository, row: DownloadRow, deleteOriginal: Boolean, storage: PublicWorkFiles,
): Boolean =
    withContext(Dispatchers.IO) {
        extractionMutex.withLock {
            val dao = repo.dao
            val work = row.postKey?.let { dao.downloadWork(it) } ?: error("此压缩包没有关联作品")
            val marker = "archive-extracted:${row.id}"
            if (dao.metadata(marker) != null) return@withLock false
            require(row.status == "complete") { "压缩包还未下载完成" }
            val source = Uri.parse(row.destination)
            val staging = File(context.cacheDir, "extract-${UUID.randomUUID()}")
            check(staging.mkdir()) { "无法创建解压临时目录" }
            val outputs = ArrayList<DownloadRow>()
            val locations = LinkedHashMap<Uri, String>()
            val operation = currentCoroutineContext()
            var bytes = 0L
            var committed = false
            try {
                val archiveFile = File(staging, row.name.substringAfterLast('.').lowercase())
                context.contentResolver.openInputStream(source)?.use { input ->
                    archiveFile.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            operation.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                        }
                    }
                } ?: error("无法读取压缩包")

                fun write(raw: String, extract: (OutputStream) -> Unit) {
                    operation.ensureActive()
                    check(outputs.size < 30_000) { "压缩包内文件太多" }
                    val segments = archiveSegments(raw)
                    val relative = segments.dropLast(1).joinToString("/")
                    val path = work.fileDirectory(relative)
                    val (uri, name) = storage.create(path, segments.last())
                    locations[uri] = path
                    val initial = bytes
                    context.contentResolver.openOutputStream(uri, "w")?.use { target ->
                        extract(object : FilterOutputStream(target) {
                            override fun write(value: Int) {
                                account(1)
                                out.write(value)
                            }
                            override fun write(buffer: ByteArray, offset: Int, count: Int) {
                                account(count)
                                out.write(buffer, offset, count)
                            }
                            fun account(count: Int) {
                                operation.ensureActive()
                                bytes += count
                                check(bytes <= 32L * 1024 * 1024 * 1024) { "解压内容超过大小上限" }
                            }
                        })
                    } ?: error("无法写入解压文件")
                    outputs += DownloadRow(UUID.randomUUID().toString(), name, "", uri.toString(), "complete",
                        bytes - initial, bytes - initial, postKey = work.key, directory = relative)
                }

                when (archiveFile.name) {
                    "zip" -> ZipFile(archiveFile).use { zip ->
                        zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                            write(entry.name) { output ->
                                val checked = CheckedOutputStream(output, CRC32())
                                val count = zip.getInputStream(entry).use { it.copyTo(checked) }
                                check(count == entry.size && checked.checksum.value == entry.crc) { "ZIP 文件校验失败" }
                            }
                        }
                    }
                    "rar" -> Archive(archiveFile, ArchiveOptions.builder().maxDictionarySize(64L * 1024 * 1024).build()).use { archive ->
                        check(!archive.isEncrypted) { "此压缩包需要密码" }
                        while (true) {
                            val header = archive.nextFileHeader() ?: break
                            check(!header.isEncrypted && !header.isSplitBefore && !header.isSplitAfter) { "暂不支持加密或分卷压缩包" }
                            if (!header.isDirectory) write(header.fileName) { archive.extractFile(header, it) }
                        }
                    }
                    else -> error("暂只支持 ZIP 和 RAR")
                }
                check(outputs.isNotEmpty()) { "压缩包没有可解压的文件" }
                operation.ensureActive()
                withContext(NonCancellable) {
                    locations.keys.forEach(storage::publish)
                    dao.finishExtraction(outputs, marker)
                    committed = true
                    if (deleteOriginal && runCatching { storage.delete(source, work.fileDirectory(row.directory)) }.getOrDefault(false)) {
                        dao.markArchiveExtracted(row.id)
                    }
                }
                true
            } finally {
                if (!committed) locations.forEach { (uri, path) -> runCatching { storage.delete(uri, path) } }
                staging.deleteRecursively()
            }
        }
    }
