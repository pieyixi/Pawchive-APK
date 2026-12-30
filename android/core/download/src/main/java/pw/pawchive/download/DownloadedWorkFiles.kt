package pw.pawchive.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import pw.pawchive.data.DownloadRow
import pw.pawchive.data.PawRepository
import pw.pawchive.data.RemoteFile
import pw.pawchive.data.wireJson

enum class DownloadKind(val label: String) {
    IMAGE("图片"), VIDEO("视频"), ARCHIVE("压缩包"), OTHER("其他文件")
}

fun downloadKind(row: DownloadRow): DownloadKind {
    val file = RemoteFile(name = row.name)
    return when {
        file.isImage -> DownloadKind.IMAGE
        file.isVideo -> DownloadKind.VIDEO
        file.extension in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") -> DownloadKind.ARCHIVE
        else -> DownloadKind.OTHER
    }
}

private val filenameNumbers = Regex("[0-9]+")

fun naturalDownloadName(value: String): String = filenameNumbers.replace(value.lowercase()) {
    val number = it.value.trimStart('0')
    number.length.toString().padStart(8, '0') + number
}

internal data class ArchiveOrigin(val id: String, val name: String)

data class DownloadMediaGroup(val key: String, val label: String?, val rows: List<DownloadRow>)

data class DownloadedWorkFiles(
    val images: List<DownloadMediaGroup>,
    val videos: List<DownloadMediaGroup>,
    val files: List<DownloadRow>,
    val extractedArchiveIds: Set<String>,
)

fun downloadedWorkFiles(repository: PawRepository, key: String): Flow<DownloadedWorkFiles> = flow {
    val cachedOrder = buildMap {
        repository.cachedDownloadFiles(key).forEachIndexed { index, file ->
            put(file.thumbnail, index)
            runCatching { file.original }.getOrNull()?.let { put(it, index) }
        }
    }
    val dao = repository.dao
    var legacySources: Map<String, ArchiveOrigin>? = null
    var lastStructure: List<Any>? = null
    var lastOrganized: DownloadedWorkFiles? = null
    // Byte progress ticks every 750ms; keep live row values without re-running regex natural-name sorting.
    dao.downloadsForWork(key).collect { rows ->
        val structure = rows.map { listOf(it.id, it.name, it.directory, it.status, it.workOrder ?: -1, it.archiveId.orEmpty(), it.archiveName.orEmpty(), it.url) }
        val previous = lastOrganized
        if (previous != null && structure == lastStructure) {
            val byId = rows.associateBy(DownloadRow::id)
            emit(previous.copy(
                images = previous.images.map { g -> g.copy(rows = g.rows.map { byId[it.id] ?: it }) },
                videos = previous.videos.map { g -> g.copy(rows = g.rows.map { byId[it.id] ?: it }) },
                files = previous.files.map { byId[it.id] ?: it },
            ))
            return@collect
        }
        val known = legacySources ?: run {
            val markers = rows.filter { downloadKind(it) == DownloadKind.ARCHIVE }
                .associateBy { "archive-extracted:${it.id}" }
            buildMap {
                markers.keys.chunked(500).forEach { keys ->
                    dao.metadataRows(keys).forEach { marker ->
                        val archive = markers.getValue(marker.key)
                        val members = runCatching { wireJson.decodeFromString<List<ArchiveOutput>>(marker.value) }.getOrNull()
                        members?.forEach { put(it.id, ArchiveOrigin(archive.id, archive.name)) }
                    }
                }
            }.also { legacySources = it }
        }
        val organized = organizeDownloadedWork(rows, cachedOrder, known)
        lastStructure = structure
        lastOrganized = organized
        emit(organized)
    }
}.flowOn(Dispatchers.Default)

internal fun organizeDownloadedWork(
    rows: List<DownloadRow>,
    cachedOrder: Map<String, Int> = emptyMap(),
    legacySources: Map<String, ArchiveOrigin> = emptyMap(),
): DownloadedWorkFiles {
    val byName = compareBy<DownloadRow>({ naturalDownloadName(it.directory) }, { naturalDownloadName(it.name) }, { it.id })
    val byKind = rows.filter { it.status != "extracted" }.groupBy(::downloadKind)

    fun mediaGroups(media: List<DownloadRow>): List<DownloadMediaGroup> {
        val byOrigin = media.groupBy { row ->
            row.archiveId?.let { ArchiveOrigin(it, row.archiveName.orEmpty()) }
                ?: legacySources[row.id] ?: ArchiveOrigin("old", "").takeIf { row.url.isEmpty() }
        }
        val direct = byOrigin[null].orEmpty().sortedWith(
            compareBy<DownloadRow> { it.workOrder ?: cachedOrder[it.url] ?: Int.MAX_VALUE }.then(byName)
        )
        val extracted = byOrigin.entries.filter { it.key != null }
            .sortedWith(compareBy({ naturalDownloadName(it.key?.name.orEmpty()) }, { it.key?.id }))
        fun archiveTitle(source: ArchiveOrigin): String =
            source.name.substringBeforeLast('.').ifBlank { "已解压文件" }

        val groups = extracted.map { (source, files) ->
            val archive = requireNotNull(source)
            val folder = files.first().directory.substringBefore('/')
            val title = folder.takeIf { it.isNotBlank() && files.all { file -> file.directory.substringBefore('/') == it } }
                ?: archiveTitle(archive)
            DownloadMediaGroup(archive.id, title, files.sortedWith(byName))
        }
        val repeated = groups.groupingBy { it.label }.eachCount()
        val archiveById = extracted.mapNotNull { it.key }.associateBy { it.id }
        val usedLabels = HashSet<String>()
        return buildList {
            if (direct.isNotEmpty()) add(DownloadMediaGroup("direct", null, direct))
            for (group in groups) {
                val name = archiveTitle(archiveById.getValue(group.key))
                val title = if ((repeated[group.label] ?: 0) > 1 && group.label != name) "${group.label} · $name"
                    else group.label ?: name
                var label = title
                var occurrence = 1
                while (!usedLabels.add(label)) label = "$title (${++occurrence})"
                add(group.copy(label = label))
            }
        }
    }
    return DownloadedWorkFiles(
        mediaGroups(byKind[DownloadKind.IMAGE].orEmpty()),
        mediaGroups(byKind[DownloadKind.VIDEO].orEmpty()),
        byKind[DownloadKind.ARCHIVE].orEmpty().sortedWith(byName) + byKind[DownloadKind.OTHER].orEmpty().sortedWith(byName),
        rows.mapNotNullTo(mutableSetOf()) { it.archiveId } + legacySources.values.map { it.id },
    )
}
