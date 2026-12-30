package pw.pawchive.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import pw.pawchive.data.*
import pw.pawchive.download.*
import pw.pawchive.media.ReferenceVideo
import pw.pawchive.media.VideoCoverPlaceholder
import pw.pawchive.media.reader.ReaderThumbnail
import pw.pawchive.media.displayVideoRatio
import pw.pawchive.media.reader.ReaderThumbnailGrid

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
                    report(if (count == 0) DownloadAlreadyQueued else "已加入 $count 个下载任务")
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

private class DownloadSelection(
    val query: String,
    val checked: Set<String>?,
    val playVideo: (DownloadRow) -> Unit,
    val toggle: (String) -> Unit,
)

internal val LocalDownloadVideoFullscreen = compositionLocalOf<MutableState<Boolean>?> { null }

@Composable
private fun DownloadManagePage(
    title: String,
    back: () -> Unit,
    keys: (String) -> Set<String>,
    onDelete: (Set<String>, (Boolean) -> Unit) -> Unit,
    showToolbarDivider: Boolean = true,
    renamableFiles: List<DownloadRow>? = null,
    renameFile: (suspend (String, String) -> Unit)? = null,
    content: @Composable ColumnScope.(DownloadSelection) -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    val focusOnSearchOpen = remember { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var confirm by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameName by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var video by remember { mutableStateOf<DownloadRow?>(null) }
    val playerVisibility = remember { MutableTransitionState(false) }
    val fullscreen = LocalDownloadVideoFullscreen.current ?: remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(playerVisibility.isIdle, playerVisibility.currentState) {
        if (playerVisibility.isIdle && !playerVisibility.currentState) video = null
    }
    fun playVideo(row: DownloadRow) {
        focus.clearFocus()
        keyboard?.hide()
        video = row
        playerVisibility.targetState = true
    }
    val visible = if (managing) remember(query, keys) { keys(query) } else emptySet()
    val checked = selected.toSet().intersect(visible)
    val renameTarget = checked.singleOrNull()?.let { id -> renamableFiles?.firstOrNull { it.id == id && it.status == "complete" } }
    fun finishManaging() {
        selected = arrayListOf()
        managing = false
    }
    fun leave() {
        if (busy) return
        when {
            playerVisibility.targetState -> playerVisibility.targetState = false
            managing -> finishManaging()
            searching -> { searching = false; query = "" }
            else -> back()
        }
    }
    BackHandler(!fullscreen.value && (managing || searching || playerVisibility.targetState)) { leave() }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val playerHeight = if (fullscreen.value) maxHeight else (maxWidth * 9f / 16f).coerceAtMost(maxHeight * .55f)
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(!playerVisibility.targetState && !fullscreen.value,
                enter = expandVertically(PawMotion.section(), expandFrom = Alignment.Top) + fadeIn(PawMotion.section()),
                exit = shrinkVertically(PawMotion.section(), shrinkTowards = Alignment.Top) + fadeOut(PawMotion.section())) {
                Column {
                    PageToolbar(title, ::leave, showToolbarDivider) {
                        if (!managing) {
                            IconButton(onClick = {
                                searching = !searching
                                if (searching) focusOnSearchOpen.value = true else query = ""
                            }) { Icon(Icons.Outlined.Search, "搜索下载") }
                            BulkManageButton { managing = true }
                        }
                    }
                    if (searching && !managing) {
                        ListSearchField(query, { query = it }, "搜索下载", "downloads_search_input", focusOnSearchOpen)
                    }
                }
            }
            AnimatedVisibility(playerVisibility,
                enter = expandVertically(PawMotion.section(), expandFrom = Alignment.Top),
                exit = shrinkVertically(PawMotion.section(), shrinkTowards = Alignment.Top)) {
                video?.let { row -> key(row.id, row.destination) {
                    val artwork = rememberLocalVideoPreview(row.destination, row.bytes)
                    ReferenceVideo(RemoteFile(row.name, row.id), row.name,
                        { playerVisibility.targetState = false }, {}, Modifier.fillMaxWidth().height(playerHeight),
                        mediaUri = row.destination, sourceLink = "", suspended = !playerVisibility.targetState,
                        privateMedia = true, previewBitmap = artwork?.frame, initialDisplayRatio = artwork?.displayRatio ?: 0f,
                        startPlaying = true, fullscreenInPlace = fullscreen)
                } }
            }
            content(DownloadSelection(query, checked.takeIf { managing }, ::playVideo) { key ->
                if (!busy) {
                    managing = true
                    selected = ArrayList(if (key in checked) checked - key else checked + key)
                }
            })
            if (managing) {
                BulkSelectionBar(visible.isNotEmpty() && visible.all { it in checked }, visible.isNotEmpty() && !busy, {
                    selected = ArrayList(if (it) checked + visible else checked - visible)
                }) {
                    if (renamableFiles != null && renameFile != null) {
                        TextButton(enabled = renameTarget != null && !busy, onClick = {
                            renameTarget?.let { row -> renameName = row.name; renameId = row.id }
                        }) { Text("重命名") }
                    }
                    TextButton(enabled = checked.isNotEmpty() && !busy, onClick = { confirm = ArrayList(checked) }) {
                        Text(if (busy) "删除中" else "删除")
                    }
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
            onDelete(deleting) { removed ->
                busy = false
                if (removed) {
                    video?.id?.let { if (it in deleting || "file:$it" in deleting) playerVisibility.targetState = false }
                    finishManaging()
                }
            }
        },
    ) { Text("文件会从手机删除，正在下载的任务也会取消。") }
    val editing = renameId
    if (editing != null && renameFile != null) DownloadFileNameDialog(
        editing, renameName, dismiss = { renameId = null }, rename = renameFile,
        saved = { renameId = null; finishManaging() },
    )
}

@Composable
private fun DownloadFileNameDialog(
    id: String, originalName: String, dismiss: () -> Unit,
    rename: suspend (String, String) -> Unit, saved: () -> Unit,
) {
    var name by rememberSaveable(id) { mutableStateOf(originalName) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var saving by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PawConfirmationDialog(
        title = "重命名文件", confirmLabel = "保存", onDismiss = { if (!saving) dismiss() },
        confirmEnabled = !saving && name.isNotBlank() && name.trim() != originalName,
        onConfirm = save@{
            if (saving) return@save
            saving = true
            scope.launch {
                try {
                    rename(id, name)
                    saved()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "重命名失败"
                } finally { saving = false }
            }
        },
    ) {
        OutlinedTextField(name, { name = it; error = null },
            modifier = Modifier.fillMaxWidth().testTag("download_file_name"), enabled = !saving, singleLine = true,
            label = { Text("文件名") }, isError = error != null,
            supportingText = error?.let { message -> { Text(message) } })
    }
}

private val searchWhitespace = Regex("""\s+""")
private fun matchesDownload(query: String, vararg fields: String): Boolean =
    query.trim().split(searchWhitespace).all { term -> fields.any { it.contains(term, ignoreCase = true) } }

internal fun orderDownloadedWorkKeys(newestFirst: List<String>, savedOrder: List<String>): List<String> {
    val current = newestFirst.toSet()
    val saved = savedOrder.distinct().filter { it in current }
    val ranked = saved.toSet()
    return newestFirst.filterNot { it in ranked } + saved
}

@Composable
fun TransferScreen(
    app: AppViewModel, coordinator: DownloadCoordinator, openWork: (String) -> Unit = {},
    openPost: (Post) -> Unit = {}, back: () -> Unit,
) {
    val library by app.downloadLibrary.collectAsStateWithLifecycle()
    val grouped = library.groups
    val entries = library.entries
    val legacy = library.legacy
    var clear by rememberSaveable { mutableStateOf(false) }
    fun filtered(query: String): List<DownloadWork> {
        if (query.isBlank()) return entries
        val terms = query.trim().split(searchWhitespace)
        return entries.filter { work -> terms.all { term ->
            work.title.contains(term, true) || work.author.contains(term, true) || work.folder.contains(term, true) ||
                grouped[work.key]?.names?.any { it.contains(term, true) } == true
        } }
    }
    if (clear) PawConfirmationDialog("清除旧下载记录？", "清除记录", { clear = false }, {
        clear = false
        app.action { legacy.forEach { app.repo.dao.removeDownloadRecord(it.id) } }
    }) { Text("已下载文件和进行中的任务会保留。") }
    DownloadManagePage("下载管理", back, keys = { query ->
        (filtered(query).map { it.key } + legacy.filter { matchesDownload(query, it.name) }.map { "file:${it.id}" }).toSet()
    }, onDelete = { keys, done ->
        val files = keys.flatMap { key -> if (key.startsWith("file:")) listOf(key.removePrefix("file:"))
            else grouped[key]?.ids.orEmpty() }.toSet()
        deleteDownloadSelection(app, coordinator, files, done)
    }) { state ->
        val listed = remember(entries, grouped, state.query) { filtered(state.query) }
        val old = remember(legacy, state.query) { legacy.filter { matchesDownload(state.query, it.name) } }
        val byKey = remember(listed) { listed.associateBy { it.key } }
        val keys = remember(listed) { listed.map { it.key } }
        ReorderableWorkList(
            keys, state.checked != null && state.query.isBlank() && keys.size > 1, Modifier.weight(1f),
            "download_work_list", "download_drag_handle",
            emptyMessage = if (old.isNotEmpty()) null else if (state.query.isBlank()) "暂无下载任务" else "没有匹配的下载",
            afterWorks = {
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
                        TransferFileRow(row, app, coordinator, openVideo = state.playVideo, checked = state.checked?.contains(key),
                            toggle = { state.toggle(key) })
                    }
                }
            },
            onOrder = app::reorderDownloadWorks,
        ) { key, handle ->
            val work = byKey[key] ?: return@ReorderableWorkList
            val group = grouped[work.key]
            val cover by produceState<java.io.File?>(null, work, (group?.completed ?: 0) > 0) {
                value = withContext(Dispatchers.IO) { coordinator.coverFor(work) }
                if (value == null) coordinator.recoverCover(work)?.let { value = it }
            }
            val post = remember(work.key, work.title) {
                val parts = work.key.split(':', limit = 3)
                if (parts.size == 3 && parts.all(String::isNotBlank)) {
                    Post(id = parts[2], user = parts[1], service = parts[0], title = work.title)
                } else null
            }
            SideWorkCard(post ?: Post(id = work.key, user = work.author, service = "", title = work.title), work.author,
                onClick = { if (state.checked == null) openWork(work.key) else state.toggle(work.key) },
                selected = state.checked?.contains(work.key), localCover = cover,
                onLongPress = { state.toggle(work.key) },
                endByline = "${group?.completed ?: 0} 个文件",
                endBylinePadding = 24.dp,
                onCoverClick = post?.let { { openPost(it) } },
            ) {
                if (handle != null) handle()
                else Box(Modifier.width(34.dp), contentAlignment = Alignment.Center) {
                    if (state.checked == null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

private fun deleteDownloadSelection(app: AppViewModel, coordinator: DownloadCoordinator, files: Set<String>, done: (Boolean) -> Unit) {
    app.action {
        var removed = false
        try {
            val failed = coordinator.deleteFiles(files)
            removed = failed == 0 || failed < files.size
            app.messages.tryEmit(if (failed == 0) "已删除下载文件" else "有 $failed 个文件未能删除")
        } finally { done(removed) }
    }
}

private data class FileSection(val path: String, val name: String, val level: Int, val rows: List<DownloadRow>)

private fun fileSections(rows: List<DownloadRow>, collapsed: Set<String>): List<FileSection> = buildList {
    fun addChildren(directory: String, nested: List<DownloadRow>, level: Int) {
        val folders = nested.filter { it.directory != directory }
            .groupBy { it.directory.removePrefix(if (directory.isEmpty()) "" else "$directory/").substringBefore('/') }
        for ((name, files) in folders.entries.sortedBy { naturalDownloadName(it.key) }) {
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
    key: String, app: AppViewModel, coordinator: DownloadCoordinator, back: () -> Unit,
) {
    val works by app.downloadWorks.collectAsStateWithLifecycle()
    val deleteArchive by app.deleteArchiveAfterExtract.collectAsStateWithLifecycle()
    val work = works.firstOrNull { it.key == key }
    val source = remember(app.repo, key) { downloadedWorkFiles(app.repo, key) }
    val contents by source.collectAsStateWithLifecycle(initialValue = null)
    var collapsed by rememberSaveable(key) { mutableStateOf(arrayListOf<String>()) }
    var extracting by remember(key) { mutableStateOf<String?>(null) }

    val ready = contents
    val pager = if (ready != null) rememberPagerState(
        initialPage = if (ready.images.isNotEmpty()) 0 else if (ready.videos.isNotEmpty()) 1 else if (ready.files.isNotEmpty()) 2 else 0,
        pageCount = { 3 },
    ) else null
    DownloadManagePage(work?.title ?: "已下载文件", back, keys = { query ->
        ready?.search(query)?.let { filtered ->
            (filtered.images.flatMap { it.rows } + filtered.videos.flatMap { it.rows } + filtered.files)
                .mapTo(mutableSetOf()) { it.id }
        }.orEmpty()
    }, onDelete = { ids, done -> deleteDownloadSelection(app, coordinator, ids, done) }, showToolbarDivider = false,
        renamableFiles = ready?.files?.takeIf { pager?.currentPage == 2 },
        renameFile = { id, name -> coordinator.renameFile(id, name); app.messages.tryEmit("已重命名") },
    ) { state ->
        if (ready == null || pager == null) {
            Box(Modifier.weight(1f)) { StatusContent(true) }
        } else {
            val filtered = remember(ready, state.query) { ready.search(state.query) }
            val imagesState = rememberLazyGridState()
            val videosState = rememberLazyListState()
            val filesState = rememberLazyListState()
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                PagerTabStrip(listOf("图片", "视频", "文件"), pager, tabWidth = maxWidth / 3)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f).testTag("downloaded_work_pager"), key = { it }) { page ->
                val empty = if (state.query.isBlank()) listOf("暂无图片", "暂无视频", "暂无文件")[page] else "没有匹配的下载"
                when (page) {
                    0 -> DownloadedImages(filtered.images, imagesState, state, empty) { row ->
                        TransferFileRow(row, app, coordinator, checked = state.checked?.contains(row.id), toggle = { state.toggle(row.id) })
                    }
                    1 -> LazyColumn(Modifier.fillMaxSize(), state = videosState) {
                        if (filtered.videos.isEmpty()) item { StatusContent(false, empty) }
                        for ((index, group) in filtered.videos.withIndex()) {
                            val title = group.label ?: "直接下载".takeIf { filtered.videos.size > 1 }
                            if (title != null) item(key = "source:${group.key}") {
                                DownloadSourceHeading(title, index > 0, "${group.rows.size} 个")
                            }
                            items(group.rows, key = { it.id }) { row ->
                                TransferFileRow(row, app, coordinator, openVideo = state.playVideo, inlineVideo = true,
                                    checked = state.checked?.contains(row.id), toggle = { state.toggle(row.id) })
                            }
                        }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize(), state = filesState) {
                        if (filtered.files.isEmpty()) item { StatusContent(false, empty) }
                        val groups = filtered.files.groupBy(::downloadKind)
                        for ((index, kind) in listOf(DownloadKind.ARCHIVE, DownloadKind.OTHER).withIndex()) {
                            val files = groups[kind] ?: continue
                            val prefix = "${kind.name}:"
                            item(key = prefix) { DownloadSourceHeading(kind.label, index > 0 && DownloadKind.ARCHIVE in groups) }
                            val hidden = collapsed.filter { it.startsWith(prefix) }.mapTo(mutableSetOf()) { it.removePrefix(prefix) }
                            for (section in fileSections(files, hidden)) {
                                if (section.name.isNotEmpty()) item(key = prefix + section.path) {
                                    val folder = prefix + section.path
                                    Row(Modifier.fillMaxWidth().clickable {
                                        collapsed = ArrayList(if (folder in collapsed) collapsed - folder else collapsed + folder)
                                    }.padding(start = 12.dp + 10.dp * section.level.coerceAtMost(6), end = 12.dp)
                                        .heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (folder in collapsed) "▸  ${section.name}" else "▾  ${section.name}")
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                } else items(section.rows, key = { it.id }) { row ->
                                    val extractable = row.name.substringAfterLast('.', "").lowercase() in setOf("zip", "rar")
                                    TransferFileRow(row, app, coordinator, depth = section.level,
                                        archiveExtracted = row.id in ready.extractedArchiveIds,
                                        checked = state.checked?.contains(row.id), toggle = { state.toggle(row.id) },
                                        extract = if (extractable) { {
                                            if (extracting == null) {
                                                extracting = row.id
                                                app.action {
                                                    try {
                                                        val result = coordinator.extractArchive(row, deleteArchive)
                                                        app.messages.emit(when {
                                                            result.written == 0 -> ArchiveAlreadyExtracted
                                                            result.restoring -> "已补回 ${result.written} 个文件"
                                                            else -> ArchiveExtractionComplete
                                                        })
                                                    } finally { extracting = null }
                                                }
                                            }
                                        } } else null, extracting = extracting == row.id)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DownloadedWorkFiles.search(query: String): DownloadedWorkFiles {
    if (query.isBlank()) return this
    fun filter(groups: List<DownloadMediaGroup>) = groups.mapNotNull { group ->
        val rows = group.rows.filter { matchesDownload(query, it.name, it.directory, group.label.orEmpty(), it.archiveName.orEmpty()) }
        group.copy(rows = rows).takeIf { rows.isNotEmpty() }
    }
    return copy(images = filter(images), videos = filter(videos), files = files.filter {
        matchesDownload(query, it.name, it.directory, it.archiveName.orEmpty())
    })
}

@Composable
private fun DownloadSourceHeading(title: String, divider: Boolean, count: String? = null) {
    Column {
        if (divider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f), fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (count != null) Text(count, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadedImages(
    groups: List<DownloadMediaGroup>, gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    state: DownloadSelection, empty: String, transfer: @Composable (DownloadRow) -> Unit,
) {
    val context = LocalContext.current
    ReaderThumbnailGrid(gridState, Modifier.fillMaxSize().testTag("downloaded_images_grid")) {
        if (groups.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { StatusContent(false, empty) }
        for ((index, group) in groups.withIndex()) {
            group.label?.let { label ->
                item(key = "source:${group.key}", span = { GridItemSpan(maxLineSpan) }) {
                    DownloadSourceHeading(label, index > 0, "${group.rows.count { it.status == "complete" }} 张")
                }
            }
            items(group.rows.filter { it.status == "complete" }, key = { it.id }) { row ->
                val checked = state.checked
                val interaction = if (checked != null) Modifier.toggleable(row.id in checked, role = Role.Checkbox) { state.toggle(row.id) }
                    else Modifier.combinedClickable(role = Role.Button, onLongClick = { state.toggle(row.id) },
                        onClick = { context.startActivity(ReaderActivity.downloadedIntent(context, row)) })
                ReaderThumbnail(Uri.parse(row.destination), interaction.semantics { contentDescription = row.name }) {
                    if (checked != null) {
                        Box(Modifier.align(Alignment.TopStart).padding(6.dp)
                            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.extraSmall)) {
                            BulkCheckMark(row.id in checked)
                        }
                    }
                }
            }
            items(group.rows.filter { it.status != "complete" }, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { transfer(it) }
        }
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TransferFileRow(
    row: DownloadRow, app: AppViewModel, coordinator: DownloadCoordinator, openVideo: (DownloadRow) -> Unit = {}, depth: Int = 0,
    extract: (() -> Unit)? = null, extracting: Boolean = false, checked: Boolean?, toggle: () -> Unit,
    inlineVideo: Boolean = false, archiveExtracted: Boolean = false,
) {
    val context = LocalContext.current
    var showInfo by rememberSaveable(row.id) { mutableStateOf(false) }
    val kind = downloadKind(row)
    fun open() {
        if (row.status != "complete") return
        when (kind) {
            DownloadKind.IMAGE -> context.startActivity(ReaderActivity.downloadedIntent(context, row))
            DownloadKind.VIDEO -> openVideo(row)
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
            if (inlineVideo && row.status == "complete") {
                DownloadVideoCover(row, if (checked == null) ::open else null)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                val status = when (row.status) {
                    "complete" -> when {
                        inlineVideo -> android.text.format.Formatter.formatShortFileSize(context, row.bytes)
                        kind == DownloadKind.ARCHIVE && row.postKey != null -> {
                            val size = android.text.format.Formatter.formatShortFileSize(context, row.bytes)
                            if (archiveExtracted) "$size · 已解压" else size
                        }
                        row.postKey == null -> "已完成"
                        else -> ""
                    }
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
                        } else if (!inlineVideo) TextButton(onClick = ::open) { Text("打开") }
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

internal data class LocalVideoPreview(val frame: Bitmap?, val duration: String?, val displayRatio: Float = 0f)
private val localVideoPreviews = android.util.LruCache<String, LocalVideoPreview>(64)
private val localVideoPreviewGate = Semaphore(2)
private val localThumbPruneCounter = java.util.concurrent.atomic.AtomicInteger(0)

internal fun cachedLocalVideoPreview(uri: String, bytes: Long): LocalVideoPreview? = localVideoPreviews.get("$uri:$bytes")

@Composable
internal fun rememberLocalVideoPreview(uri: String, bytes: Long): LocalVideoPreview? {
    val context = LocalContext.current
    val key = "$uri:$bytes"
    val preview by produceState(localVideoPreviews.get(key), key) {
        value = withContext(Dispatchers.IO) {
            localVideoPreviewGate.withPermit {
                localVideoPreviews.get(key) ?: readVideoPreview(context, Uri.parse(uri), key)
                    ?.also { localVideoPreviews.put(key, it) }
            }
        }
    }
    return preview
}

@Composable
private fun DownloadVideoCover(row: DownloadRow, play: (() -> Unit)?) {
    val preview = rememberLocalVideoPreview(row.destination, row.bytes)
    Box(Modifier.width(114.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.extraSmall)
        .background(MaterialTheme.colorScheme.surfaceVariant)) {
        val bitmap = preview?.frame
        if (bitmap != null) {
            Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else VideoCoverPlaceholder(Modifier.matchParentSize())
        if (play != null) {
            IconButton(onClick = play, modifier = Modifier.align(Alignment.Center)) {
                Icon(Icons.Outlined.PlayCircle, "播放 ${row.name}", Modifier.size(28.dp), tint = Color.White)
            }
        }
        preview?.duration?.let { duration ->
            Text(duration, Modifier.align(Alignment.BottomEnd).padding(3.dp)
                .background(Color.Black.copy(alpha = .55f), MaterialTheme.shapes.extraSmall).padding(horizontal = 3.dp),
                color = Color.White, fontSize = 10.sp)
        }
    }
}

private fun localVideoThumbHash(key: String): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

private fun readCachedVideoPreview(context: Context, key: String): LocalVideoPreview? {
    val dir = java.io.File(context.cacheDir, "local-video-thumbs")
    val hash = localVideoThumbHash(key)
    val meta = java.io.File(dir, "$hash.meta")
    if (!meta.isFile) return null
    val parts = runCatching { meta.readText().split('|', limit = 3) }.getOrNull() ?: return null
    if (parts.size != 3) return null
    val duration = parts[0].takeIf(String::isNotEmpty)
    val ratio = parts[1].toFloatOrNull() ?: 0f
    val image = java.io.File(dir, "$hash.jpg")
    val frame = if (image.isFile) BitmapFactory.decodeFile(image.path) else null
    if (parts[2] == "1" && frame == null) return null
    return LocalVideoPreview(frame, duration, ratio)
}

private fun writeCachedVideoPreview(context: Context, key: String, preview: LocalVideoPreview) {
    val dir = java.io.File(context.cacheDir, "local-video-thumbs").apply { mkdirs() }
    val hash = localVideoThumbHash(key)
    val image = java.io.File(dir, "$hash.jpg")
    var hasImage = false
    if (preview.frame != null) {
        val temp = java.io.File(dir, "$hash-${java.util.UUID.randomUUID()}.tmp")
        hasImage = runCatching {
            temp.outputStream().use { preview.frame.compress(Bitmap.CompressFormat.JPEG, 82, it) } && temp.renameTo(image)
        }.getOrDefault(false)
        temp.delete()
    }
    runCatching {
        java.io.File(dir, "$hash.meta").writeText("${preview.duration.orEmpty()}|${preview.displayRatio}|${if (hasImage) 1 else 0}")
    }
    if (localThumbPruneCounter.incrementAndGet() % 16 == 0) {
        val files = dir.listFiles()?.filter { it.isFile && (it.extension == "jpg" || it.extension == "meta") } ?: return
        val keep = files.groupBy { it.nameWithoutExtension }.entries
            .sortedByDescending { (_, group) -> group.maxOf { it.lastModified() } }
            .take(128).map { it.key }.toSet()
        files.filterNot { it.nameWithoutExtension in keep }.forEach { it.delete() }
    }
}

private fun readVideoPreview(context: Context, uri: Uri, cacheKey: String): LocalVideoPreview? {
    readCachedVideoPreview(context, cacheKey)?.let { return it }
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { secondsString(it / 1000) }
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val ratio = displayVideoRatio(width, height, rotation)
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 224, 126)
            } else uri.path?.let { android.media.ThumbnailUtils.createVideoThumbnail(it, android.provider.MediaStore.Video.Thumbnails.MINI_KIND) }
            LocalVideoPreview(frame, duration, ratio).also { writeCachedVideoPreview(context, cacheKey, it) }
        } finally { retriever.release() }
    }.getOrNull()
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
    ExpandedContentSheet(dismiss) {
        Text(row.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        DownloadFileInformation(row)
    }
}

@Composable
internal fun DownloadFileInformation(row: DownloadRow, compact: Boolean = false) {
    val context = LocalContext.current
    val info by produceState<DownloadFileInfo?>(null, row.id, row.status, row.total) {
        value = withContext(Dispatchers.IO) { downloadFileInfo(context, row) }
    }
    val kind = downloadKind(row)
    val extension = row.name.substringAfterLast('.', "").uppercase()
    val linePadding = if (compact) 4.dp else 10.dp
    val bytes = info?.bytes ?: row.bytes.takeIf { row.status == "complete" && it > 0 }
    FileInformationLine("类型", listOf(kind.label, extension).filter { it.isNotBlank() }.joinToString(" · "), linePadding)
    FileInformationLine("大小", bytes?.let { android.text.format.Formatter.formatFileSize(context, it) } ?: "—", linePadding)
    if (kind == DownloadKind.VIDEO) FileInformationLine("时长", info?.duration ?: "—", linePadding)
    val dimensions = info?.dimensions
    if (dimensions != null || compact) FileInformationLine("分辨率", dimensions ?: "—", linePadding)
}

@Composable
private fun FileInformationLine(label: String, value: String, verticalPadding: Dp) {
    Row(Modifier.fillMaxWidth().padding(vertical = verticalPadding), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}
