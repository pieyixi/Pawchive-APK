package pw.pawchive.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pw.pawchive.data.*
import pw.pawchive.download.DownloadCoordinator

class DownloadFileProvider : FileProvider()

@Composable
internal fun rememberWorkDownload(coordinator: DownloadCoordinator, message: (String) -> Unit): (Post, List<RemoteFile>, Boolean, RemoteFile?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val report by rememberUpdatedState(message)
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val start = pending
        pending = null
        if (granted) start?.invoke() else report("请允许写入下载文件夹")
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { post, files, original, coverHint ->
        val start: () -> Unit = {
            scope.launch {
                try {
                    val count = coordinator.enqueueWork(post, files, original, coverHint)
                    report(if (count == 0) "所选文件已下载或正在下载" else "已加入 $count 个下载任务")
                    if (count > 0 && Build.VERSION.SDK_INT >= 33 &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    report(e.message ?: "无法开始下载")
                }
            }
        }
        if (Build.VERSION.SDK_INT < 29 &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pending = start
            storage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else start()
    }
}

internal enum class DownloadKind(val label: String) {
    IMAGE("图片"), VIDEO("视频"), ARCHIVE("压缩包"), OTHER("其他文件")
}

internal fun downloadKind(row: DownloadRow): DownloadKind {
    val file = RemoteFile(name = row.name)
    return when {
        file.isImage -> DownloadKind.IMAGE
        file.isVideo -> DownloadKind.VIDEO
        file.extension in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") -> DownloadKind.ARCHIVE
        else -> DownloadKind.OTHER
    }
}

private val filenameNumbers = Regex("[0-9]+")
private fun naturalName(value: String): String = filenameNumbers.replace(value.lowercase()) {
    val number = it.value.trimStart('0')
    number.length.toString().padStart(8, '0') + number
}

internal fun sortDownloadedFiles(rows: List<DownloadRow>): List<DownloadRow> =
    rows.sortedWith(compareBy({ naturalName(it.directory) }, { naturalName(it.name) }, { it.id }))

private class DownloadSelection(
    val query: String,
    val checked: Set<String>?,
    val toggle: (String) -> Unit,
)

@Composable
private fun DownloadManagePage(
    title: String,
    back: () -> Unit,
    keys: (String) -> Set<String>,
    onDelete: (Set<String>, () -> Unit) -> Unit,
    content: @Composable ColumnScope.(DownloadSelection) -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var confirm by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    val visible = keys(query)
    val checked = selected.toSet()
    fun leave() {
        when {
            managing -> { managing = false; selected = arrayListOf() }
            searching -> { searching = false; query = "" }
            else -> back()
        }
    }
    BackHandler(managing || searching) { leave() }
    Page(title, ::leave, actions = {
        if (!managing) {
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                Icon(Icons.Outlined.Search, "搜索下载")
            }
            BulkManageButton { managing = true }
        }
    }) {
        if (searching && !managing) {
            ListSearchField(query, { query = it }, "搜索下载", "downloads_search_input")
        }
        content(DownloadSelection(query, checked.takeIf { managing }) { key ->
            managing = true
            selected = ArrayList(if (key in checked) checked - key else checked + key)
        })
        if (managing) {
            BulkSelectionBar(visible.isNotEmpty() && visible.all { it in checked }, visible.isNotEmpty(), {
                selected = ArrayList(if (it) checked + visible else checked - visible)
            }) {
                TextButton(enabled = checked.isNotEmpty() && !busy, onClick = { confirm = ArrayList(checked) }) {
                    Text(if (busy) "删除中" else "删除")
                }
            }
        }
    }
    if (confirm.isNotEmpty()) PawConfirmationDialog(
        title = "删除所选下载文件？", confirmLabel = "删除",
        onDismiss = { confirm = arrayListOf() },
        onConfirm = {
            val deleting = confirm.toSet()
            confirm = arrayListOf()
            busy = true
            onDelete(deleting) {
                busy = false
                selected = ArrayList(selected.toSet() - deleting)
            }
        },
    ) { Text("文件会从手机删除，正在下载的任务也会取消。") }
}

private val searchWhitespace = Regex("""\s+""")
private fun matchesDownload(query: String, vararg fields: String): Boolean =
    query.trim().split(searchWhitespace).all { term -> fields.any { it.contains(term, ignoreCase = true) } }

@Composable
fun TransferScreen(
    app: AppViewModel, coordinator: DownloadCoordinator, openWork: (String) -> Unit = {},
    openVideo: (String) -> Unit = {}, back: () -> Unit,
) {
    val transfers by app.transfers.collectAsStateWithLifecycle()
    val works by app.downloadWorks.collectAsStateWithLifecycle()
    val grouped = remember(transfers) { transfers.filter { it.status != "extracted" && it.postKey != null }.groupBy { it.postKey } }
    val entries = remember(works, grouped) {
        works.filter { it.key in grouped }.sortedByDescending { grouped[it.key]?.firstOrNull()?.created ?: 0L }
    }
    val legacy = remember(transfers) { transfers.filter { it.postKey == null } }
    var clear by rememberSaveable { mutableStateOf(false) }
    fun filtered(query: String) = entries.filter { work ->
        matchesDownload(query, work.title, work.author, work.folder, grouped[work.key].orEmpty().joinToString(" ") { it.name })
    }
    if (clear) PawConfirmationDialog("清除旧下载记录？", "清除记录", { clear = false }, {
        clear = false
        app.action { legacy.forEach { app.repo.dao.removeDownloadRecord(it.id) } }
    }) { Text("已下载文件和进行中的任务会保留。") }
    DownloadManagePage("下载管理", back, keys = { query ->
        (filtered(query).map { it.key } + legacy.filter { matchesDownload(query, it.name) }.map { "file:${it.id}" }).toSet()
    }, onDelete = { keys, done ->
        val files = keys.flatMap { key -> if (key.startsWith("file:")) listOf(key.removePrefix("file:"))
            else grouped[key].orEmpty().map { it.id } }.toSet()
        deleteDownloadSelection(app, coordinator, files, done)
    }) { state ->
        val listed = remember(entries, grouped, state.query) { filtered(state.query) }
        val old = remember(legacy, state.query) { legacy.filter { matchesDownload(state.query, it.name) } }
        LazyColumn(Modifier.weight(1f)) {
            if (old.isEmpty() && listed.isEmpty()) item { StatusContent(false, if (state.query.isBlank()) "暂无下载任务" else "没有匹配的下载") }
            items(listed, key = { it.key }) { work ->
                val rows = grouped[work.key].orEmpty()
                val cover by produceState<java.io.File?>(null, work, rows.any { it.status == "complete" }) {
                    value = withContext(Dispatchers.IO) { coordinator.coverFor(work) }
                    coordinator.recoverCover(work)?.let { value = it }
                }
                SideWorkCard(Post(id = work.key, user = work.author, service = "", title = work.title), work.author,
                    onClick = { if (state.checked == null) openWork(work.key) else state.toggle(work.key) },
                    selected = state.checked?.contains(work.key), localCover = cover,
                    onLongPress = { state.toggle(work.key) },
                    endByline = "${rows.count { it.status == "complete" }} 个文件",
                    endBylinePadding = 24.dp,
                ) {
                    Box(Modifier.width(34.dp), contentAlignment = Alignment.Center) {
                        if (state.checked == null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            if (old.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("早期下载", Modifier.weight(1f))
                        if (state.checked == null && old.any { it.status !in setOf("queued", "running") }) {
                            TextButton(onClick = { clear = true }) { Text("清除已结束记录") }
                        }
                    }
                }
                items(old, key = { it.id }) { row ->
                    val key = "file:${row.id}"
                    TransferFileRow(row, app, coordinator, openVideo = openVideo, checked = state.checked?.contains(key),
                        toggle = { state.toggle(key) })
                }
            }
        }
    }
}

private fun deleteDownloadSelection(app: AppViewModel, coordinator: DownloadCoordinator, files: Set<String>, done: () -> Unit) {
    app.action {
        try {
            val failed = coordinator.deleteFiles(files)
            app.messages.emit(if (failed == 0) "已删除下载文件" else "有 $failed 个文件未能删除")
        } finally { done() }
    }
}

private data class FileSection(val path: String, val name: String, val level: Int, val rows: List<DownloadRow>)

private fun fileSections(rows: List<DownloadRow>, collapsed: Set<String>): List<FileSection> = buildList {
    fun addChildren(directory: String, nested: List<DownloadRow>, level: Int) {
        val folders = nested.filter { it.directory != directory }
            .groupBy { it.directory.removePrefix(if (directory.isEmpty()) "" else "$directory/").substringBefore('/') }
        for ((name, files) in folders.entries.sortedBy { naturalName(it.key) }) {
            val path = if (directory.isEmpty()) name else "$directory/$name"
            add(FileSection(path, name, level, emptyList()))
            if (path !in collapsed) addChildren(path, files, level + 1)
        }
        val files = nested.filter { it.directory == directory }
        if (files.isNotEmpty()) add(FileSection(directory, "", level, files))
    }
    addChildren("", rows, 0)
}

@Composable
internal fun DownloadedWorkScreen(
    key: String, app: AppViewModel, coordinator: DownloadCoordinator, openVideo: (String) -> Unit, back: () -> Unit,
) {
    val works by app.downloadWorks.collectAsStateWithLifecycle()
    val transfers by app.transfers.collectAsStateWithLifecycle()
    val deleteArchive by app.deleteArchiveAfterExtract.collectAsStateWithLifecycle()
    val work = works.firstOrNull { it.key == key }
    var collapsed by rememberSaveable(key) { mutableStateOf(arrayListOf<String>()) }
    var extracting by remember(key) { mutableStateOf<String?>(null) }
    val rows = remember(transfers, key) { sortDownloadedFiles(transfers.filter { it.postKey == key && it.status != "extracted" }) }
    DownloadManagePage(work?.title ?: "已下载文件", back,
        keys = { query -> rows.filter { matchesDownload(query, it.name, it.directory) }.mapTo(mutableSetOf()) { it.id } },
        onDelete = { ids, done -> deleteDownloadSelection(app, coordinator, ids, done) }) { state ->
        val groups = remember(rows, state.query) { rows.filter { matchesDownload(state.query, it.name, it.directory) }.groupBy(::downloadKind) }
        LazyColumn(Modifier.weight(1f)) {
            if (groups.isEmpty()) item { StatusContent(false, if (state.query.isBlank()) "暂无文件" else "没有匹配的文件") }
            for (kind in DownloadKind.entries) {
                val files = groups[kind] ?: continue
                val sectionId = kind.name + ":"
                item(key = kind.name) {
                    Text(kind.label, Modifier.fillMaxWidth().padding(start = 12.dp, top = 14.dp, bottom = 8.dp),
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val sections = fileSections(files, collapsed.filter { it.startsWith(sectionId) }.mapTo(mutableSetOf()) { it.removePrefix(sectionId) })
                sections.forEach { section ->
                    if (section.name.isNotEmpty()) item(key = "$sectionId${section.path}") {
                        val folder = sectionId + section.path
                        Row(Modifier.fillMaxWidth().clickable {
                            collapsed = ArrayList(if (folder in collapsed) collapsed - folder else collapsed + folder)
                        }.padding(start = 12.dp + 10.dp * section.level.coerceAtMost(6), end = 12.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(if (folder in collapsed) "▸  ${section.name}" else "▾  ${section.name}")
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    } else items(section.rows, key = { it.id }) { row ->
                        val extractable = row.name.substringAfterLast('.', "").lowercase() in setOf("zip", "rar")
                        TransferFileRow(row, app, coordinator, depth = section.level, openVideo = openVideo,
                            checked = state.checked?.contains(row.id), toggle = { state.toggle(row.id) },
                            extract = if (extractable) { {
                                if (extracting == null) {
                                    extracting = row.id
                                    app.action {
                                        try {
                                            val result = coordinator.extractArchive(row, deleteArchive)
                                            app.messages.emit(when {
                                                result.written == 0 -> "这个压缩包已解压"
                                                result.restoring -> "已补回 ${result.written} 个文件"
                                                else -> "已解压到作品目录"
                                            })
                                        } finally { extracting = null }
                                    }
                                }
                            } } else null,
                            extracting = extracting == row.id)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TransferFileRow(
    row: DownloadRow, app: AppViewModel, coordinator: DownloadCoordinator, openVideo: (String) -> Unit, depth: Int = 0,
    extract: (() -> Unit)? = null, extracting: Boolean = false, checked: Boolean?, toggle: () -> Unit,
) {
    val context = LocalContext.current
    var showInfo by rememberSaveable(row.id) { mutableStateOf(false) }
    val kind = downloadKind(row)
    fun open() {
        if (row.status != "complete") return
        when (kind) {
            DownloadKind.IMAGE -> context.startActivity(ReaderActivity.downloadedIntent(context, row))
            DownloadKind.VIDEO -> openVideo(row.id)
            DownloadKind.ARCHIVE -> Unit
            DownloadKind.OTHER -> app.action {
                val uri = coordinator.openableUri(row.destination)
                val mime = withContext(Dispatchers.IO) {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { } ?: error("文件已移动、删除或无法读取")
                    context.contentResolver.getType(uri)?.takeUnless { it == "application/octet-stream" }
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(row.name.substringAfterLast('.', "").lowercase())
                        ?: "application/octet-stream"
                }
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(intent, "打开文件"))
            }
        }
    }
    val interaction = if (checked == null) Modifier.combinedClickable(onClick = { showInfo = true }, onLongClick = toggle)
        else Modifier.toggleable(checked, role = Role.Checkbox) { toggle() }
    Column(Modifier.fillMaxWidth().then(interaction)
        .padding(start = 12.dp + 10.dp * depth.coerceAtMost(6), end = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (checked != null) {
                BulkCheckMark(checked)
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                val status = when (row.status) {
                    "complete" -> if (row.postKey == null) "已完成" else ""
                    "running" -> {
                        val downloaded = android.text.format.Formatter.formatShortFileSize(context, row.bytes.coerceAtLeast(0))
                        val total = if (row.total >= 0) android.text.format.Formatter.formatShortFileSize(context, row.total) else "—"
                        "${row.error ?: "正在下载"}　$downloaded/$total"
                    }
                    "queued" -> "等待下载"
                    "cancelled" -> "已取消"
                    else -> row.error ?: "已暂停"
                }
                if (status.isNotEmpty()) Text(status, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (checked == null) {
                when (row.status) {
                    "complete" -> {
                        if (kind == DownloadKind.ARCHIVE) {
                            if (extract != null) TextButton(onClick = extract, enabled = !extracting) { Text(if (extracting) "解压中" else "解压") }
                        } else TextButton(onClick = ::open) { Text("打开") }
                    }
                    "running", "queued" -> TextButton(onClick = { app.action { coordinator.cancel(row.id) } }) { Text("取消") }
                    "failed", "paused" -> TextButton(onClick = { app.action { coordinator.schedule(row.id) } }) { Text("重试") }
                }
                if (row.postKey == null && row.status !in setOf("queued", "running"))
                    TextButton(onClick = { app.action { app.repo.dao.removeDownloadRecord(row.id) } }) { Text("清除记录") }
            }
        }
        if (row.status == "running" && row.total > 0) LinearProgressIndicator(progress = { (row.bytes.toFloat() / row.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    if (showInfo && checked == null) DownloadFileInfoSheet(row) { showInfo = false }
}

private data class DownloadFileInfo(val bytes: Long?, val dimensions: String? = null, val duration: String? = null)

private fun downloadFileInfo(context: Context, row: DownloadRow): DownloadFileInfo {
    val uri = Uri.parse(row.destination)
    val bytes = if (row.status == "complete") runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }?.takeIf { it >= 0 }
    }.getOrNull() ?: row.bytes.takeIf { it >= 0 } else row.total.takeIf { it >= 0 }
    if (row.status != "complete") return DownloadFileInfo(bytes)
    return when (downloadKind(row)) {
        DownloadKind.IMAGE -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            DownloadFileInfo(bytes, if (bounds.outWidth > 0 && bounds.outHeight > 0) "${bounds.outWidth} × ${bounds.outHeight}" else null)
        }
        DownloadKind.VIDEO -> {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.let { secondsString(it / 1000) }
                DownloadFileInfo(bytes, if (width != null && height != null) "$width × $height" else null, duration)
            } catch (_: Exception) {
                DownloadFileInfo(bytes)
            } finally { runCatching { retriever.release() } }
        }
        else -> DownloadFileInfo(bytes)
    }
}

private fun secondsString(seconds: Long): String {
    val hours = seconds / 3600
    return if (hours > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
    else String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

@Composable
private fun DownloadFileInfoSheet(row: DownloadRow, dismiss: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<DownloadFileInfo?>(null, row.id, row.status, row.total) {
        value = withContext(Dispatchers.IO) { downloadFileInfo(context, row) }
    }
    ExpandedContentSheet(dismiss) {
        Text(row.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val extension = row.name.substringAfterLast('.', "").uppercase()
        FileInformationLine("类型", listOf(downloadKind(row).label, extension).filter { it.isNotBlank() }.joinToString(" · "))
        FileInformationLine("大小", info?.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) } ?: "—")
        if (downloadKind(row) == DownloadKind.VIDEO) FileInformationLine("时长", info?.duration ?: "—")
        info?.dimensions?.let { FileInformationLine("分辨率", it) }
    }
}

@Composable
private fun FileInformationLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}
