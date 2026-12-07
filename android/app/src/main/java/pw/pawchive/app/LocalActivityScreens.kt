package pw.pawchive.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import pw.pawchive.data.RemoteFile
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pw.pawchive.data.Creator
import pw.pawchive.data.HomeWorkLayout
import pw.pawchive.data.Post
import pw.pawchive.data.wireJson
import pw.pawchive.download.LocalActivity
import pw.pawchive.download.LocalActivityMedia
import pw.pawchive.download.LocalActivityStore
import pw.pawchive.media.VideoCoverPlaceholder

internal sealed interface ActivityFeedEntry {
    val key: String
    val time: Long

    data class Remote(val post: Post) : ActivityFeedEntry {
        override val key get() = post.key
        override val time get() = post.feedTimestamp
    }

    data class Local(val activity: LocalActivity) : ActivityFeedEntry {
        override val key get() = "local-activity:${activity.id}"
        override val time get() = activity.created
    }
}

internal fun mergeActivityFeed(posts: List<Post>, local: List<LocalActivity>): List<ActivityFeedEntry> =
    (local.map { ActivityFeedEntry.Local(it) } + posts.map { ActivityFeedEntry.Remote(it) }).sortedByDescending { it.time }

@Composable
internal fun ComposeActivityButton(onClick: () -> Unit) {
    IconButton(onClick, Modifier.testTag("compose_local_activity")) {
        Icon(Icons.Outlined.DriveFileRenameOutline, "发动态", Modifier.size(23.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MyActivitiesScreen(
    app: AppViewModel, activities: List<LocalActivity>, back: () -> Unit,
    open: (LocalActivity) -> Unit, compose: () -> Unit, menu: @Composable (LocalActivity) -> Unit,
) {
    val compact by app.compactFeed.collectAsStateWithLifecycle()
    Page("我的动态", back, actions = { ComposeActivityButton(compose) }) {
        if (activities.isEmpty()) StatusContent(false, "还没有发布动态")
        else LazyColumn(Modifier.fillMaxSize().testTag("my_activities")) {
            items(activities, key = { it.id }) { entry ->
                LocalActivityCard(entry, app, compact == true, { open(entry) }) { menu(entry) }
            }
        }
    }
}

@Composable
internal fun LocalActivityCard(
    activity: LocalActivity, app: AppViewModel, compact: Boolean, open: () -> Unit,
    menu: @Composable () -> Unit,
) {
    val account by app.account.collectAsStateWithLifecycle()
    val profile = currentLocalProfile(app, account.owner)
    val nickname = profile.nickname.ifBlank { account.username.orEmpty().ifBlank { "我" } }
    val post = remember(activity.id, activity.title, activity.body) {
        Post(activity.id, "", "local", activity.title.ifBlank { activity.body.trim() })
    }
    val cover = remember(activity.media) { activity.media.firstOrNull { !it.isVideo } ?: activity.media.firstOrNull() }
    val coverModel = if (cover?.isVideo == true) rememberLocalVideoPreview(cover.uri, cover.bytes)?.frame
        else cover?.uri?.let(Uri::parse)
    val sideCover: (@Composable (Modifier) -> Unit)? = if (coverModel != null) {
        { modifier -> AsyncImage(coverModel, "作品封面", modifier, contentScale = ContentScale.Crop) }
    } else null
    FeedWorkCard(post, nickname, displayTime(activity.created), compact, open,
        coverKey = cover?.uri, coverModel = coverModel, fixedCoverRatio = 16f / 9f,
        avatar = { ProfileAvatar(profile.avatar, it.clip(CircleShape)) },
        sideCover = sideCover, menu = menu)
}

@Composable
internal fun LocalActivityDetail(
    activity: LocalActivity?, back: () -> Unit, author: (Creator) -> Unit,
    openImage: (LocalActivityMedia) -> Unit, menu: @Composable () -> Unit,
) {
    if (activity == null) {
        Page("作品详情", back) { StatusContent(false, "动态暂不可用") }
        return
    }
    val post = remember(activity.id, activity.title) { Post(activity.id, "", "local", activity.title.ifBlank { "本地动态" }) }
    val images = remember(activity.media) { activity.media.filterNot { it.isVideo } }
    val videos = remember(activity.media) { activity.media.filter { it.isVideo } }
    val imageFiles = remember(images) { images.map { RemoteFile(it.name, it.uri) } }
    val videoFiles = remember(videos) { videos.map { RemoteFile(it.name, it.uri) } }
    val videoByUri = remember(videos) { videos.associateBy { it.uri } }
    val viewImage: (Int) -> Unit = { page -> images.getOrNull(page)?.let(openImage) }
    WorkDetail(post, imageFiles, videoFiles, back, viewImage, {}, back, { it.path }, privateMedia = true,
        preview = { file, video, label, decoded ->
            if (video) {
                val media = videoByUri[file.path]
                val frame = rememberLocalVideoPreview(file.path, media?.bytes ?: 0)?.frame
                if (frame != null) {
                    SideEffect { decoded(frame) }
                    Image(remember(frame) { frame.asImageBitmap() }, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else VideoCoverPlaceholder(Modifier.fillMaxSize())
            } else AsyncImage(Uri.parse(file.path), label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        },
        info = {
            DetailTitle(post.title)
            val creator = activity.creator
            DetailByline(creator?.let { it.name.ifBlank { it.id } } ?: "本地动态",
                displayTime(activity.created), onAuthor = creator?.let { { author(it) } },
                nameLabel = "关联作者".takeIf { creator != null }, avatar = { Avatar(creator, it) })
            if (activity.body.isNotBlank()) DetailBody(AnnotatedString(activity.body))
        },
        toolbarActions = { menu() })
}

@Composable
internal fun LocalActivityMenu(
    app: AppViewModel, store: LocalActivityStore, owner: String, id: String,
    edit: () -> Unit, afterDelete: () -> Unit = {},
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    CardMenuButton("管理动态", enabled = !deleting) {
        listOf(
            CardMenuAction("编辑", Icons.Outlined.Edit, edit),
            CardMenuAction("删除", Icons.Outlined.DeleteOutline) { confirm = true },
        )
    }
    if (confirm) PawConfirmationDialog("删除这条动态？", "删除", { confirm = false }, {
        confirm = false
        deleting = true
        scope.launch {
            try {
                val clean = store.delete(owner, id)
                app.messages.tryEmit(if (clean) "动态已删除" else "动态已删除，部分副本稍后再清理")
                afterDelete()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.messages.tryEmit("删除失败，请重试")
            } finally { deleting = false }
        }
    }, supportingContent = { Text("只删除 Pawchive 里的副本，原文件会保留。") })
}

@Composable
private fun ActivityMediaTile(
    media: LocalActivityMedia, modifier: Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    Box(modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (media.isVideo) {
            val frame = rememberLocalVideoPreview(media.uri, media.bytes)?.frame
            if (frame != null) {
                Image(remember(frame) { frame.asImageBitmap() }, media.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else VideoCoverPlaceholder(Modifier.matchParentSize())
            Icon(Icons.Outlined.PlayArrow, media.name, Modifier.align(Alignment.Center).size(30.dp)
                .background(Color.Black.copy(alpha = .55f), CircleShape).padding(4.dp), tint = Color.White)
        } else AsyncImage(Uri.parse(media.uri), media.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        overlay()
    }
}

@Composable
internal fun LocalActivityEditor(
    app: AppViewModel, store: LocalActivityStore, destination: EditActivityKey,
    initial: LocalActivity?, active: Boolean, back: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(initial?.title.orEmpty()) }
    var body by rememberSaveable { mutableStateOf(initial?.body.orEmpty()) }
    val original = remember(initial?.id) { initial?.media.orEmpty().associateBy { it.uri } }
    var sources by rememberSaveable { mutableStateOf(ArrayList(original.keys)) }
    var grants by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selected by rememberSaveable { mutableStateOf(initial?.creator?.let { wireJson.encodeToString(it) }) }
    val creator = remember(selected) { selected?.let { wireJson.decodeFromString<Creator>(it) } }
    val mediaGrid = rememberLazyGridState()
    var choosing by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    val editor: LocalActivityEditorModel = viewModel(factory = vmFactory { LocalActivityEditorModel() })
    val work by editor.work.collectAsStateWithLifecycle()
    val saving = work.running
    val context = LocalContext.current
    val resolver = context.contentResolver
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun release(uris: List<String>) {
        uris.forEach { raw -> runCatching { resolver.releasePersistableUriPermission(Uri.parse(raw), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
    }
    fun close() {
        if (saving) return
        if (choosing) {
            focus.clearFocus()
            keyboard?.hide()
            choosing = false
        } else if (title != initial?.title.orEmpty() || body != initial?.body.orEmpty() ||
            creator != initial?.creator || sources != original.keys.toList()) discard = true
        else { release(grants); back() }
    }
    fun save() {
        if (saving) return
        focus.clearFocus()
        keyboard?.hide()
        val values = ActivityEditorValues(title, body, creator, sources.toList())
        editor.save {
            store.save(destination.owner, destination.id, destination.editing, values.title, values.body, values.creator, values.sources)
        }
    }
    LaunchedEffect(active, work) {
        if (active) work.result?.let { result ->
            editor.clear()
            if (result.isSuccess) {
                release(grants)
                grants = arrayListOf()
                app.messages.tryEmit(if (destination.editing) "动态已保存" else "动态已发布")
                back()
            } else {
                app.messages.tryEmit(result.exceptionOrNull()?.message ?: "保存失败，请重试")
            }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        val alreadyGranted = resolver.persistedUriPermissions.mapTo(HashSet()) { it.uri }
        val newSources = picked.map { it.toString() }.distinct().filterNot { it in sources }
        val acquired = newSources.map(Uri::parse).filter { uri ->
            uri !in alreadyGranted && runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
        }
        grants = ArrayList(grants + acquired.map { it.toString() })
        sources = ArrayList(sources + newSources)
    }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else app.messages.tryEmit("允许存储权限后才能复制媒体")
    }
    BackHandler(active && (choosing || saving || title != initial?.title.orEmpty() || body != initial?.body.orEmpty() ||
        creator != initial?.creator || sources != original.keys.toList())) { close() }

    AnimatedContent(choosing, transitionSpec = {
        val direction = if (targetState) 1 else -1
        slideInHorizontally(PawMotion.page()) { it * direction } togetherWith
            slideOutHorizontally(PawMotion.page()) { -it * direction / 4 }
    }, label = "选择关联作者") { showAuthors ->
        if (showAuthors) PickActivityAuthor(app, creator, { close() }) { author ->
            selected = author?.let { wireJson.encodeToString(it) }
            close()
        }
        else Page(if (destination.editing) "编辑动态" else "发动态", { close() }, actions = {
            val enabled = !saving && (title.isNotBlank() || body.isNotBlank() || sources.isNotEmpty())
            TextButton(enabled = enabled, modifier = Modifier.padding(end = 8.dp).testTag("save_local_activity"), onClick = {
                if (Build.VERSION.SDK_INT <= 28 && sources.any { it !in original } &&
                    context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else save()
            }) { Text(if (saving) "保存中…" else if (destination.editing) "保存" else "发布") }
        }) {
            val square = Modifier.fillMaxWidth().aspectRatio(1f)
            LazyVerticalGrid(
                columns = GridCells.Fixed(3), modifier = Modifier.fillMaxSize(), state = mediaGrid,
                contentPadding = PaddingValues(14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(sources, key = { it }, contentType = { "attachment" }) { source ->
                    val media by produceState(original[source], source) {
                        if (value == null) value = withContext(Dispatchers.IO) {
                            val mime = runCatching { resolver.getType(Uri.parse(source)) }.getOrNull().orEmpty()
                            LocalActivityMedia(source, if (mime.startsWith("video/")) "视频" else "图片", mime)
                        }
                    }
                    ActivityMediaTile(media ?: LocalActivityMedia("", "正在读取媒体", ""), square) {
                        IconButton(enabled = !saving, onClick = {
                            if (source in grants) { release(listOf(source)); grants = ArrayList(grants - source) }
                            sources = ArrayList(sources - source)
                        }, modifier = Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Outlined.Close, "移除此媒体", Modifier.size(23.dp)
                                .background(Color.Black.copy(alpha = .55f), CircleShape).padding(3.dp), tint = Color.White)
                        }
                    }
                }
                item(key = "add-attachment", contentType = "add-attachment") {
                    Box(square.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = !saving, role = Role.Button) { files.launch(arrayOf("image/*", "video/*")) },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Add, "添加图片或视频", Modifier.size(29.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item(key = "activity-fields", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        TextField(title, { title = it }, Modifier.fillMaxWidth().testTag("local_activity_title"),
                            enabled = !saving, singleLine = true, placeholder = { Text("标题（选填）") }, colors = activityFieldColors())
                        TextField(body, { body = it }, Modifier.fillMaxWidth().testTag("local_activity_body"),
                            enabled = !saving, minLines = 4, maxLines = 8, placeholder = { Text("分享我的动态") }, colors = activityFieldColors())
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val pickAuthor = {
                            focus.clearFocus()
                            keyboard?.hide()
                            choosing = true
                        }
                        if (creator == null) {
                            TextButton(enabled = !saving, onClick = pickAuthor) { Text("关联作者（选填）") }
                        } else {
                            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(MaterialTheme.shapes.small)
                                .clickable(enabled = !saving, role = Role.Button, onClickLabel = "重选关联作者", onClick = pickAuthor)
                                .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Avatar(creator, Modifier.size(36.dp))
                                Text(creator.name.ifBlank { creator.id }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
    if (discard) PawConfirmationDialog("放弃这次编辑？", "放弃", { discard = false }, {
        discard = false
        release(grants)
        back()
    }, cancelLabel = "继续编辑")
}

private data class ActivityEditorValues(val title: String, val body: String, val creator: Creator?, val sources: List<String>)
private data class ActivityEditorWork(val running: Boolean = false, val result: Result<Unit>? = null)

private class LocalActivityEditorModel : ViewModel() {
    val work = MutableStateFlow(ActivityEditorWork())

    fun save(commit: suspend () -> Unit) {
        if (work.value.running || work.value.result != null) return
        work.value = ActivityEditorWork(running = true)
        viewModelScope.launch {
            val result = try {
                commit()
                Result.success(Unit)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            }
            work.value = ActivityEditorWork(result = result)
        }
    }

    fun clear() { work.value = ActivityEditorWork() }
}

@Composable
private fun activityFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
)

@Composable
private fun PickActivityAuthor(app: AppViewModel, selected: Creator?, back: () -> Unit, pick: (Creator?) -> Unit) {
    val vm: HomeViewModel = viewModel(key = "local-activity-author", factory = vmFactory { HomeViewModel(app.repo, it, 0) })
    val query by vm.query.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val grid = rememberLazyGridState()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val nearEnd by remember(grid, state.creators.size) {
        derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= state.creators.size - 5 }
    }
    LaunchedEffect(query) { grid.scrollToItem(0) }
    LaunchedEffect(nearEnd, state.creators.size, state.loading, state.error) {
        if (nearEnd && state.creators.isNotEmpty() && state.error == null) vm.load(true)
    }
    Page("选择关联作者", back, actions = {
        if (selected != null) TextButton(onClick = { pick(null) }) { Text("取消关联") }
    }) {
        SearchInput(query, vm::query, "搜索作者", Modifier.fillMaxWidth().padding(12.dp).height(48.dp)
            .testTag("local_activity_author_search"), onSubmit = {
            focus.clearFocus()
            keyboard?.hide()
            vm.load(false, force = true)
        })
        BrowseGrid(HomeWorkLayout.TWO_COLUMNS, grid, Modifier.fillMaxSize(), works = false) {
            items(state.creators, key = { it.key }) { author ->
                val checked = selected?.key == author.key
                val select = { pick(author) }
                BrowseAuthorCard(author, select) {
                    Box(Modifier.align(Alignment.BottomEnd).size(26.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .selectable(checked, role = Role.RadioButton, onClick = select), contentAlignment = Alignment.Center) {
                        Icon(if (checked) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
                            "选择 ${author.name.ifBlank { author.id }}", Modifier.size(20.dp),
                            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    state.loading -> StatusContent(true)
                    state.error != null -> StatusContent(false, state.error) { vm.load(false, force = true) }
                    state.creators.isEmpty() -> StatusContent(false, "没有匹配结果")
                }
            }
        }
    }
}
