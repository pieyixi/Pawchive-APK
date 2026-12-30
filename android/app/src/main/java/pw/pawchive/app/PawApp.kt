package pw.pawchive.app

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.navigationevent.NavigationEvent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.*
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.*
import pw.pawchive.data.*
import pw.pawchive.download.LocalActivityStore
import pw.pawchive.download.newLocalActivityId
import pw.pawchive.media.*

@Serializable data object HomeKey : NavKey
@Serializable data class WorkSearchKey(val filters: String) : NavKey
@Serializable data object FeedKey : NavKey
@Serializable data object MineKey : NavKey
@Serializable data class MyActivitiesKey(val owner: String) : NavKey
@Serializable data class LocalActivityKey(val owner: String, val id: String) : NavKey
@Serializable data class EditActivityKey(val owner: String, val id: String, val editing: Boolean = false) : NavKey
@Serializable data class LocalActivityVideoKey(val owner: String, val id: String, val uri: String) : NavKey
@Serializable data class AuthorKey(val service: String, val user: String) : NavKey
@Serializable data class PostKey(val service: String, val user: String, val post: String, val cover: RemoteFile? = null) : NavKey
@Serializable data class VideoKey(val service: String, val user: String, val post: String, val page: Int, val cover: RemoteFile? = null) : NavKey
@Serializable data class FilesKey(val service: String, val user: String, val post: String, val cover: RemoteFile? = null) : NavKey
@Serializable data class CollectionKey(val kind: String) : NavKey
@Serializable data class FavoriteFolderKey(val id: String, val managing: Boolean = false) : NavKey
@Serializable data object TransfersKey : NavKey
@Serializable data class DownloadedWorkKey(val key: String) : NavKey
@Serializable data class DownloadedVideoKey(val id: String) : NavKey
@Serializable data class SettingsSectionKey(val section: String) : NavKey
@Serializable data object LoginKey : NavKey
@Serializable data object SettingsKey : NavKey

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PawApp(container: AppContainer, dark: Boolean, incoming: String? = null,
    onVideoStatusBarChanged: (Boolean) -> Unit = {}, consumeIncoming: () -> Unit = {}) {
    val repo = container.repository
    val app: AppViewModel = viewModel(factory = vmFactory { AppViewModel(repo) })
    val homeStack = rememberNavBackStack(HomeKey)
    val feedStack = rememberNavBackStack(FeedKey)
    val mineStack = rememberNavBackStack(MineKey)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var returning by remember { mutableStateOf(false) }
    var searchReturn by remember { mutableStateOf(false) }
    val stack = when (tab) { 1 -> feedStack; 2 -> mineStack; else -> homeStack }
    BackHandler(enabled = stack.size == 1 && tab != 0) { tab = 0 }
    LaunchedEffect(incoming) {
        incoming?.let { raw ->
            val uri = Uri.parse(raw)
            if (uri.scheme == "pawchive" && uri.host == "downloads") {
                tab = 2; if (mineStack.lastOrNull() != TransfersKey) mineStack.add(TransfersKey)
            } else if (uri.scheme == "https" && uri.host == "pawchive.pw") {
                val parts = uri.pathSegments
                if (parts.size >= 3 && parts[1] == "user") {
                    val key: NavKey = if (parts.size >= 5 && parts[3] == "post") PostKey(parts[0], parts[2], parts[4]) else AuthorKey(parts[0], parts[2])
                    tab = 0; if (homeStack.lastOrNull() != key) homeStack.add(key)
                }
            }
            consumeIncoming()
        }
    }
    val context = LocalContext.current
    val activityStore = remember(container) { LocalActivityStore(context, repo.dao) }
    val account by app.account.collectAsStateWithLifecycle()
    val activityFlow = remember(activityStore, account.owner) { activityStore.watch(account.owner) }
    val activities by key(account.owner) { activityFlow.collectAsStateWithLifecycle(emptyList()) }
    val latestActivities by rememberUpdatedState(activities)
    val latestAccount by rememberUpdatedState(account)
    LaunchedEffect(account.owner, account.restoring) {
        if (!account.restoring) try {
            activityStore.retryCleanup(account.owner)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun open(key: NavKey) {
        if (stack.lastOrNull() == key) return
        focus.clearFocus(force = true)
        keyboard?.hide()
        returning = false
        searchReturn = false
        stack.add(key)
    }
    fun back() { focus.clearFocus(); if (stack.size > 1) { returning = true; searchReturn = stack.lastOrNull() is WorkSearchKey; stack.removeLastOrNull() } }
    val download = rememberWorkDownload(container.downloads) { app.messages.tryEmit(it) }
    val holder = rememberSaveableStateHolder()
    val viewModelDecorator = rememberViewModelStoreNavEntryDecorator<NavKey>()
    val pageLayerDecorator = rememberPageLayerDecorator(stack.toList(), returning, searchReturn)
    val latestOpen by rememberUpdatedState<(NavKey) -> Unit>({ open(it) })
    val latestBack by rememberUpdatedState<() -> Unit>({ back() })
    val currentDestination by rememberUpdatedState(stack.lastOrNull())
    val latestDownload by rememberUpdatedState(download)
    val latestDark by rememberUpdatedState(dark)
    val latestHome by rememberUpdatedState<() -> Unit>({ tab=0;homeStack.clear();homeStack.add(HomeKey) })
    val selectTab: (Int) -> Unit = remember(focus, app) { { next ->
        focus.clearFocus()
        if (next == tab && next < 2) {
            if (next == 0 || currentDestination == FeedKey) app.scrollToTop.tryEmit(next)
        } else tab = next
    } }
    // NavEntry equality includes the content lambda identity. Keep the provider stable so
    // recomposition cannot overwrite NavDisplay's pop decision with an unchanged stack.
    val provider = remember(app, container, context) {
        entryProvider<NavKey> {
            entry<HomeKey> {
                RootDestination(0, selectTab, container.navigationIcons) {
                    HomeScreen(app, { latestOpen(AuthorKey(it.service, it.id)) },
                        { latestOpen(PostKey(it.service, it.user, it.id)) }, { selectTab(2) },
                        { latestOpen(WorkSearchKey(wireJson.encodeToString(it))) })
                }
            }
            entry<WorkSearchKey>(metadata = NavDisplay.transitionSpec {
                slideInHorizontally(PawMotion.searchEnter()) { it } togetherWith androidx.compose.animation.ExitTransition.None
            } + NavDisplay.popTransitionSpec {
                androidx.compose.animation.EnterTransition.None togetherWith slideOutHorizontally(PawMotion.searchExit()) { it }
            } + NavDisplay.predictivePopTransitionSpec {
                androidx.compose.animation.EnterTransition.None togetherWith slideOutHorizontally(PawMotion.searchExit()) { it }
            }) { key ->
                val vm: HomeViewModel = viewModel(factory = vmFactory {
                    HomeViewModel(repo, it, workSearchOnly = true, initialFilters = wireJson.decodeFromString<SearchFilters>(key.filters))
                })
                WorkSearchScreen(vm, app, currentDestination == key, { latestBack() },
                    { latestOpen(PostKey(it.service, it.user, it.id)) })
            }
            entry<FeedKey> {
                RootDestination(1, selectTab, container.navigationIcons) {
                    FeedScreen(app, { latestOpen(AuthorKey(it.service, it.id)) },
                        { latestOpen(PostKey(it.service, it.user, it.id)) }, latestActivities,
                        onCompose = { if (!latestAccount.restoring) latestOpen(EditActivityKey(latestAccount.owner, newLocalActivityId())) },
                        onLocalActivity = { latestOpen(LocalActivityKey(latestAccount.owner, it.id)) },
                        localMenu = { entry ->
                            val owner = latestAccount.owner
                            LocalActivityMenu(app, activityStore, owner, entry.id,
                                edit = { latestOpen(EditActivityKey(owner, entry.id, editing = true)) })
                        })
                }
            }
            entry<MineKey> {
                RootDestination(2, selectTab, container.navigationIcons) {
                    MineScreen(app, latestDark, { app.action { repo.setDark(!latestDark) } }, { latestOpen(it) }, latestActivities.size)
                }
            }
            entry<MyActivitiesKey> { key ->
                val entries = latestActivities.takeIf { key.owner == latestAccount.owner }.orEmpty()
                MyActivitiesScreen(app, entries, { latestBack() },
                    { latestOpen(LocalActivityKey(key.owner, it.id)) },
                    { latestOpen(EditActivityKey(key.owner, newLocalActivityId())) }) { entry ->
                    LocalActivityMenu(app, activityStore, key.owner, entry.id,
                        edit = { latestOpen(EditActivityKey(key.owner, entry.id, editing = true)) })
                }
            }
            entry<LocalActivityKey> { key ->
                val activity = latestActivities.firstOrNull { key.owner == latestAccount.owner && it.id == key.id }
                LocalActivityDetail(activity, { latestBack() },
                    { creator -> latestOpen(AuthorKey(creator.service, creator.id)) },
                    { media ->
                        context.startActivity(ReaderActivity.localActivityIntent(context, key.owner, key.id, media.uri))
                    }) {
                    LocalActivityMenu(app, activityStore, key.owner, key.id,
                        edit = { latestOpen(EditActivityKey(key.owner, key.id, editing = true)) }, afterDelete = { latestBack() })
                }
            }
            entry<EditActivityKey> { key ->
                val activity = latestActivities.firstOrNull { key.owner == latestAccount.owner && it.id == key.id }
                if (latestAccount.restoring) Page("动态", { latestBack() }) { StatusContent(true) }
                else if (key.owner != latestAccount.owner) Page("动态", { latestBack() }) { StatusContent(false, "动态暂不可用") }
                else if (key.editing && activity == null) Page("编辑动态", { latestBack() }) { StatusContent(false, "动态暂不可用") }
                else LocalActivityEditor(app, activityStore, key, activity, currentDestination == key, { latestBack() })
            }
            entry<LocalActivityVideoKey> { key ->
                val activity = latestActivities.firstOrNull { key.owner == latestAccount.owner && it.id == key.id }
                val media = activity?.media?.firstOrNull { it.isVideo && it.uri == key.uri }
                if (media != null) ReferenceVideo(RemoteFile(media.name, media.uri), media.name,
                    { latestBack() }, { latestBack() }, Modifier.fillMaxSize(),
                    mediaUri = media.uri, sourceLink = "", localPlayback = true)
                else Page("视频", { latestBack() }) { StatusContent(false, "视频暂不可用") }
            }
            entry<AuthorKey> { key ->
                val vm: AuthorViewModel = viewModel(factory = vmFactory { AuthorViewModel(repo, key.service, key.user) })
                AuthorScreen(vm, app, { latestBack() }, { latestOpen(PostKey(it.service, it.user, it.id, it.cover)) },
                    { latestOpen(AuthorKey(it.service, it.id)) }, active = currentDestination == key)
            }
            entry<PostKey> { key ->
                val vm: DetailViewModel = viewModel(factory = vmFactory { DetailViewModel(repo, key.service, key.user, key.post) })
                DetailScreen(vm, app, { latestBack() }, { latestOpen(AuthorKey(key.service, key.user)) },
                    { context.startActivity(ReaderActivity.intent(context, key.service, key.user, key.post, it)) },
                    { latestOpen(VideoKey(key.service, key.user, key.post, it, key.cover)) },
                    { latestOpen(FilesKey(key.service, key.user, key.post, key.cover)) }, { latestHome() },
                    downloadFiles = { post, files, original -> latestDownload(post, files, original, key.cover) })
            }
            entry<VideoKey> { key -> MediaDestination(repo, key.service, key.user, key.post) { post -> post.videos.getOrNull(key.page)?.let { file -> ReferenceVideo(file,post.title,{latestBack()},{latestHome()},Modifier.fillMaxSize(),onLater={app.later(post)},onDownload={latestOpen(FilesKey(key.service,key.user,key.post,key.cover))}) } } }
            entry<FilesKey> { key -> Page("下载文件", { latestBack() }) { MediaDestination(repo, key.service, key.user, key.post) { FilesScreen(it) { file -> latestDownload(it, listOf(file), true, key.cover) } } } }
            entry<CollectionKey> { key ->
                if (key.kind == "favorite") FavoritesScreen(app, null, false, { latestBack() },
                    { id, manage -> latestOpen(FavoriteFolderKey(id, manage)) },
                    { latestOpen(PostKey(it.service, it.user, it.id)) })
                else CollectionScreen(key.kind, app, { latestBack() }, { latestOpen(AuthorKey(it.service, it.id)) }, { latestOpen(PostKey(it.service, it.user, it.id)) })
            }
            entry<FavoriteFolderKey> { key ->
                FavoritesScreen(app, key.id, key.managing, { latestBack() },
                    { id, manage -> latestOpen(FavoriteFolderKey(id, manage)) },
                    { latestOpen(PostKey(it.service, it.user, it.id)) })
            }
            entry<TransfersKey> { TransferScreen(app, container.downloads, openWork = { latestOpen(DownloadedWorkKey(it)) },
                openPost = { latestOpen(PostKey(it.service, it.user, it.id)) }, back = { latestBack() }) }
            entry<DownloadedWorkKey> { key -> DownloadedWorkScreen(key.key, app, container.downloads, back = { latestBack() }) }
            entry<DownloadedVideoKey>(metadata = NavDisplay.transitionSpec {
                androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            } + NavDisplay.popTransitionSpec {
                androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            } + NavDisplay.predictivePopTransitionSpec {
                androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            }) { key ->
                val result by produceState<Result<DownloadRow>?>(null, key.id) {
                    value = runCatching { repo.dao.download(key.id) ?: error("文件暂不可用") }
                }
                if (result == null) StatusContent(true)
                else result?.getOrNull()?.let {
                    val artwork = cachedLocalVideoPreview(it.destination, it.bytes)
                    ReferenceVideo(RemoteFile(it.name, it.id), it.name, { latestBack() }, { latestBack() },
                        Modifier.fillMaxSize(), mediaUri = it.destination, sourceLink = "", localPlayback = true,
                        previewBitmap = artwork?.frame, initialDisplayRatio = artwork?.displayRatio ?: 0f)
                } ?: StatusContent(false, "文件暂不可用")
            }
            entry<LoginKey> { LoginScreen(app) { latestBack() } }
            entry<SettingsKey> { SettingsScreen(app, back = { latestBack() }) { latestOpen(SettingsSectionKey(it)) } }
            entry<SettingsSectionKey> { key -> SettingsSectionScreen(key.section, app, latestDark, { app.action { repo.setDark(!latestDark) } }, { latestBack() }, { latestOpen(SettingsSectionKey(it)) }) }
        }
    }
    val top = stack.lastOrNull()
    val downloadPage = top == TransfersKey || top is DownloadedWorkKey
    val downloadFullscreen = remember(top) { mutableStateOf(false) }
    val immersive = (downloadPage && downloadFullscreen.value) || top is DownloadedVideoKey || top is LocalActivityVideoKey
    val bars = if (downloadPage) WindowInsets.systemBarsIgnoringVisibility else WindowInsets.systemBars
    val safeArea = if (immersive) Modifier else Modifier.windowInsetsPadding(bars.union(WindowInsets.displayCutout).union(WindowInsets.waterfall))
    val videoStatusBarRequests = remember { mutableIntStateOf(0) }
    val videoStatusBar = videoStatusBarRequests.intValue > 0 || top is VideoKey || top is DownloadedVideoKey || top is LocalActivityVideoKey
    SideEffect { onVideoStatusBarChanged(videoStatusBar) }
    val statusBarInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val statusBarBackground = if (videoStatusBar) Modifier.drawWithContent {
        drawContent()
        val height = statusBarInsets.getTop(this).toFloat()
        if (height > 0f) drawRect(Color.Black, size = Size(size.width, height))
    } else Modifier
    Surface(Modifier.fillMaxSize().then(statusBarBackground)) {
        Scaffold(modifier = safeArea, contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { PawNoticeHost(app.messages, Modifier.imePadding()) }) { padding ->
            CompositionLocalProvider(LocalDownloadVideoFullscreen provides downloadFullscreen,
                LocalVideoStatusBarRequests provides videoStatusBarRequests) { holder.SaveableStateProvider(tab) {
                NavDisplay(backStack = stack, modifier = Modifier.padding(padding)
                    .then(if (stack.size > 1 && stack.lastOrNull() !is WorkSearchKey) Modifier.imePadding() else Modifier)
                    .clipToBounds(), onBack = { back() },
                    transitionSpec = {
                        slideInHorizontally(PawMotion.page()) { it } togetherWith
                            slideOutHorizontally(PawMotion.page()) { -it / 4 }
                    },
                    popTransitionSpec = {
                        slideInHorizontally(PawMotion.page()) { -it / 4 } togetherWith
                            slideOutHorizontally(PawMotion.page()) { it }
                    },
                    predictivePopTransitionSpec = { edge ->
                        val sign = if (edge == NavigationEvent.EDGE_RIGHT) -1 else 1
                        slideInHorizontally(PawMotion.page()) { -sign * it / 4 } togetherWith
                            slideOutHorizontally(PawMotion.page()) { sign * it }
                    },
                    entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), viewModelDecorator, pageLayerDecorator),
                    entryProvider = provider)
            } }
        }
    }
}

/** Each scene keeps its own geometry throughout push/pop; no global bottom-bar reflow. */
@Composable
private fun RootDestination(tab: Int, onSelect: (Int) -> Unit, icons: NavigationIconCache, content: @Composable () -> Unit) {
    val images by icons.images.collectAsStateWithLifecycle()
    val pixels = with(LocalDensity.current) { ReferenceMetrics.BottomIconViewport.roundToPx() }
    LaunchedEffect(pixels) { icons.request(pixels) }
    ReportDrawnWhen { images?.pixels == pixels }
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeHidden by remember(imeInsets, density) { derivedStateOf { imeInsets.getBottom(density) == 0 } }
    val barPixels = with(density) { ReferenceMetrics.BottomBarHeight.roundToPx() } + 1
    // Resolve both insets during layout, on the same frame as the system IME animation.
    // The outer Scaffold consumes system bars only; this root exclusively owns its IME inset.
    val contentInsets = imeInsets.union(WindowInsets.navigationBars.add(WindowInsets(bottom = barPixels)))
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("root_destination_$tab")) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(contentInsets)) { content() }
        if (imeHidden) Box(Modifier.align(Alignment.BottomCenter)) { BottomTabs(tab, images?.takeIf { it.pixels == pixels }, onSelect) }
    }
}

@Composable
private fun BottomTabs(selected: Int, images: NavigationBitmaps?, onSelect: (Int) -> Unit) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = with(LocalDensity.current) { 1f.toDp() })
        Row(Modifier.fillMaxWidth().height(ReferenceMetrics.BottomBarHeight).testTag("bottom_navigation")) {
            listOf("首页", "动态", "我的").forEachIndexed { i, label ->
                val bitmap = images?.let { when(i) { 0 -> if(selected == 0) it.selectedHome else it.home; 1 -> it.feed; else -> if (selected == 2) it.selectedMine else it.mine } }
                val tint = if (selected == i) Pink else MaterialTheme.colorScheme.onSurfaceVariant
                Column(Modifier.weight(1f).fillMaxHeight().testTag("bottom_tab_$i").selectable(selected = selected == i, role = Role.Tab,
                    onClick = { onSelect(i) }),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top) {
                    Spacer(Modifier.height(2.5.dp))
                    Box(Modifier.size(ReferenceMetrics.BottomIconViewport).testTag("nav_icon_$i")) { bitmap?.let {
                        val painter = remember(it) { androidx.compose.ui.graphics.painter.BitmapPainter(it, filterQuality = androidx.compose.ui.graphics.FilterQuality.High) }
                        Icon(painter, null, Modifier.fillMaxSize(), tint = tint)
                    } }
                    Text(label, fontSize = 11.sp, lineHeight = 13.sp, color = tint, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun MediaDestination(repo: PawRepository, service: String, user: String, id: String, content: @Composable (Post) -> Unit) {
    var post by remember { mutableStateOf<Post?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(service, user, id, attempt) {
        runCatching { repo.cachedPost(service, user, id) ?: repo.post(service, user, id) }
            .onSuccess { post = it }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = it.message }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        post?.let { content(it) } ?: StatusContent(post == null && error == null, error) { attempt++ }
    }
}
