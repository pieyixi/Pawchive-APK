package pw.pawchive.download

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import pw.pawchive.data.DownloadRow
import pw.pawchive.data.Metadata
import pw.pawchive.data.PawRepository
import pw.pawchive.data.wireJson
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipException

internal val extractionMutex = Mutex()
private const val MaxArchiveEntries = 30_000
private const val MaxArchiveBytes = 32L * 1024 * 1024 * 1024

data class ArchiveExtractionResult(val written: Int, val restoring: Boolean)

@Serializable
internal data class ArchiveOutput(val entryName: String, val name: String, val id: String, val destination: String)

internal data class ArchiveMember(
    val name: String, val size: Long, val crc: Long?, val solid: Boolean,
    val decode: (OutputStream) -> Unit,
)

private data class PlannedOutput(
    val directory: String, val fileName: String, val previous: ArchiveOutput?, val exists: Boolean,
)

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
): ArchiveExtractionResult =
    withContext(Dispatchers.IO) {
        extractionMutex.withLock {
            val dao = repo.dao
            val archiveRow = dao.download(row.id) ?: error("原压缩包已不存在")
            val work = archiveRow.postKey?.let { dao.downloadWork(it) } ?: error("此压缩包没有关联作品")
            val marker = "archive-extracted:${archiveRow.id}"
            val encodingKey = "archive-zip-encoding:${archiveRow.id}"
            var encoding = if (archiveRow.name.endsWith(".zip", true)) dao.metadata(encodingKey) else null
            val saved = dao.metadata(marker)
            val previous = saved?.takeUnless { it == "1" }?.let { wireJson.decodeFromString<List<ArchiveOutput>>(it) }
            val operation = currentCoroutineContext()
            val available = previous?.map { output ->
                operation.ensureActive()
                val directory = archiveSegments(output.entryName).dropLast(1).joinToString("/")
                storage.hasFileAt(Uri.parse(output.destination), work.fileDirectory(directory), output.name)
            }.orEmpty()
            if (available.isNotEmpty() && available.all { it }) return@withLock ArchiveExtractionResult(0, true)
            require(archiveRow.status == "complete") { "原压缩包已不存在或还未下载完成" }
            val source = Uri.parse(archiveRow.destination)
            val resolver = context.contentResolver
            val legacy = if (saved == "1") {
                val otherArchives = dao.archiveIdsForWork(work.key).filterNot { it == archiveRow.id }
                val otherOutputs = otherArchives.map { "archive-extracted:$it" }.chunked(500)
                    .flatMap { dao.metadataRows(it) }.filterNot { it.value == "1" }
                    .flatMap { wireJson.decodeFromString<List<ArchiveOutput>>(it.value) }.mapTo(HashSet()) { it.id }
                dao.extractedFilesForWork(work.key).filterNot { it.id == archiveRow.id || it.id in otherOutputs }
                    .groupBy { it.directory to archiveNameWithoutCounter(it.name) }
            } else emptyMap()
            val staging = File(context.cacheDir, "extract-${UUID.randomUUID()}")
            check(staging.mkdir()) { "无法创建解压临时目录" }
            val outputs = ArrayList<DownloadRow>()
            val manifest = ArrayList<ArchiveOutput>()
            val locations = LinkedHashMap<Uri, String>()
            var bytes = 0L
            var checkedLegacyBytes = 0L
            var committed = false
            try {
                val archiveFile = File(staging, archiveRow.name.substringAfterLast('.').lowercase())
                resolver.openInputStream(source)?.use { input ->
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

                fun account(count: Int) {
                    operation.ensureActive()
                    bytes += count
                    check(bytes <= MaxArchiveBytes) { "解压内容超过大小上限" }
                }
                readArchiveMembers(archiveFile, encoding, { encoding = it }) { members ->
                    check(members.isNotEmpty()) { "压缩包没有可解压的文件" }
                    check(previous == null || previous.map { it.entryName } == members.map { it.name }) {
                        "原压缩包的内容已变更，无法按原位置恢复"
                    }
                    val claimed = HashSet<String>()
                    val plan = members.mapIndexed { index, member ->
                        operation.ensureActive()
                        val segments = archiveSegments(member.name)
                        val directory = segments.dropLast(1).joinToString("/")
                        val name = segments.last()
                        val old = previous?.get(index)
                        if (old != null) {
                            PlannedOutput(directory, old.name, old, available[index])
                        } else {
                            // Old releases saved only a flag. Use matching bytes to avoid adopting a different work's file.
                            val candidates = legacy[directory to archiveNameWithoutCounter(name)].orEmpty()
                            val match = candidates.sortedBy { it.name != name }.firstOrNull { file ->
                                file.id !in claimed && file.bytes == member.size && member.crc != null &&
                                    storage.hasFileAt(Uri.parse(file.destination), work.fileDirectory(directory), file.name) &&
                                    matchesLegacyOutput(resolver, file, member.crc) { count ->
                                        operation.ensureActive()
                                        checkedLegacyBytes += count
                                        check(checkedLegacyBytes <= MaxArchiveBytes) { "已有文件校验超过大小上限" }
                                    }
                            }
                            val missingRecord = if (match == null) candidates.filter { file ->
                                file.id !in claimed && file.name == name && file.bytes == member.size &&
                                    !storage.isReadable(Uri.parse(file.destination))
                            }.singleOrNull() else null
                            val identified = match ?: missingRecord
                            if (identified != null) claimed.add(identified.id)
                            val found = identified?.let { ArchiveOutput(member.name, it.name, it.id, it.destination) }
                            PlannedOutput(directory, name, found, match != null)
                        }
                    }
                    val decode = archiveReadPlan(plan.map { !it.exists }, members.map { it.solid })
                    for ((index, member) in members.withIndex()) {
                        operation.ensureActive()
                        val item = plan[index]
                        if (item.exists) {
                            if (decode[index]) member.decode(countingOutput(null, ::account))
                            manifest += requireNotNull(item.previous)
                        } else {
                            val path = work.fileDirectory(item.directory)
                            val (uri, name) = storage.create(path, item.fileName)
                            locations[uri] = path
                            check(item.previous == null || name == item.fileName) { "原位置已有同名文件，无法恢复 ${item.fileName}" }
                            val startBytes = bytes
                            resolver.openOutputStream(uri, "w")?.use { member.decode(countingOutput(it, ::account)) }
                                ?: error("无法写入解压文件")
                            val size = bytes - startBytes
                            val id = item.previous?.id ?: UUID.randomUUID().toString()
                            outputs += DownloadRow(id, name, "", uri.toString(), "complete",
                                size, size, postKey = work.key, directory = item.directory,
                                archiveId = archiveRow.id, archiveName = archiveRow.name)
                            manifest += ArchiveOutput(member.name, name, id, uri.toString())
                        }
                    }
                }
                operation.ensureActive()
                withContext(NonCancellable) {
                    locations.keys.forEach(storage::publish)
                    dao.finishExtraction(outputs, Metadata(marker, wireJson.encodeToString(manifest)),
                        encoding?.let { Metadata(encodingKey, it) })
                    committed = true
                    if (outputs.isNotEmpty() && deleteOriginal &&
                        runCatching { storage.delete(source, work.fileDirectory(archiveRow.directory)) }.getOrDefault(false)) {
                        dao.markArchiveExtracted(archiveRow.id)
                    }
                }
                ArchiveExtractionResult(outputs.size, saved != null)
            } finally {
                if (!committed) locations.forEach { (uri, path) -> runCatching { storage.delete(uri, path) } }
                staging.deleteRecursively()
            }
        }
    }

internal fun archiveReadPlan(missing: List<Boolean>, solid: List<Boolean>): BooleanArray {
    val reads = BooleanArray(missing.size)
    var neededByNext = false
    for (index in missing.indices.reversed()) {
        reads[index] = missing[index] || neededByNext
        neededByNext = reads[index] && solid[index]
    }
    return reads
}

private fun countingOutput(target: OutputStream?, account: (Int) -> Unit) = object : OutputStream() {
    override fun write(value: Int) {
        account(1)
        target?.write(value)
    }
    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        account(count)
        target?.write(buffer, offset, count)
    }
}

private val archiveCopyCounter = Regex(""" \(\d+\)$""")
private fun archiveNameWithoutCounter(name: String): String {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return name.substring(0, dot).replace(archiveCopyCounter, "") + name.substring(dot)
}

private fun matchesLegacyOutput(resolver: ContentResolver, file: DownloadRow, crc: Long, account: (Int) -> Unit): Boolean {
    val actual = CRC32()
    var length = 0L
    resolver.openInputStream(Uri.parse(file.destination))?.use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            account(count)
            length += count
            if (length > file.bytes) return false
            actual.update(buffer, 0, count)
        }
    } ?: return false
    return length == file.bytes && actual.value == crc
}

private fun isZipNameError(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
    val message = it.message.orEmpty()
    it is CharacterCodingException ||
        it is IllegalArgumentException && (message.startsWith("MALFORMED") || message.startsWith("UNMAPPABLE")) ||
        it is ZipException && message.contains("bad entry name", ignoreCase = true)
}

private fun openZip(file: File, charset: Charset): Pair<ZipFile, List<ZipEntry>> {
    val zip = ZipFile(file, charset)
    try {
        check(zip.size() <= MaxArchiveEntries) { "压缩包内文件太多" }
        return zip to zip.entries().asSequence().filterNot { it.isDirectory }.toList()
    } catch (error: Exception) {
        runCatching { zip.close() }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
    }
}

// Probe names only. Payload errors must never trigger another extraction attempt.
private fun detectZipEncoding(file: File): Charset? = legacyZipCharsets().mapNotNull { charset ->
    try {
        val (zip, entries) = openZip(file, charset)
        zip.use {
            charset to entries.asSequence().map { it.name }.filter { name -> name.any { it.code > 127 } }
                .take(64).sumOf(::zipNameScore)
        }
    } catch (error: Exception) {
        if (!isZipNameError(error)) throw error
        null
    }
}.maxByOrNull { it.second }?.first

internal fun readArchiveMembers(
    file: File,
    zipEncoding: String? = null,
    onZipEncoding: (String) -> Unit = {},
    read: (List<ArchiveMember>) -> Unit,
) {
    when (file.name) {
        "zip" -> {
            val (opened, entries) = try {
                openZip(file, zipEncoding?.let(Charset::forName) ?: Charsets.UTF_8)
            } catch (error: Exception) {
                if (!isZipNameError(error)) throw error
                val detected = if (zipEncoding == null) detectZipEncoding(file) else null
                if (detected == null) throw IOException("无法读取 ZIP 内的文件名，原压缩包已保留", error)
                onZipEncoding(detected.name())
                openZip(file, detected)
            }
            opened.use { zip ->
                val members = entries.map { entry ->
                    ArchiveMember(entry.name, entry.size, entry.crc, false) { output ->
                        val checked = CheckedOutputStream(output, CRC32())
                        val count = zip.getInputStream(entry).use { it.copyTo(checked) }
                        check(count == entry.size && checked.checksum.value == entry.crc) { "ZIP 文件校验失败" }
                    }
                }
                read(members)
            }
        }
        "rar" -> Archive(file, ArchiveOptions.builder().maxDictionarySize(64L * 1024 * 1024).build()).use { archive ->
            check(!archive.isEncrypted) { "此压缩包需要密码" }
            val members = archive.fileHeaders.asSequence().filterNot { it.isDirectory }.take(MaxArchiveEntries + 1).map { header ->
                check(!header.isEncrypted && !header.isSplitBefore && !header.isSplitAfter) { "暂不支持加密或分卷压缩包" }
                val crc = (header.fileCRC.toLong() and 0xffffffffL).takeIf { it != 0L || header.fullUnpackSize == 0L }
                ArchiveMember(header.fileName, header.fullUnpackSize, crc, header.isSolid) { output -> archive.extractFile(header, output) }
            }.toList()
            check(members.size <= MaxArchiveEntries) { "压缩包内文件太多" }
            read(members)
        }
        else -> error("暂只支持 ZIP 和 RAR")
    }
}
