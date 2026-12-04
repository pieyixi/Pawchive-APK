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
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.*
import pw.pawchive.data.*
import pw.pawchive.media.*

@Serializable data object HomeKey : NavKey
@Serializable data class WorkSearchKey(val filters: String) : NavKey
@Serializable data object FeedKey : NavKey
@Serializable data object MineKey : NavKey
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

internal const val AuthorNameCopied = "作者名已复制到剪贴板"

@Composable
fun PawApp(container: AppContainer, dark: Boolean, incoming: String? = null, consumeIncoming: () -> Unit = {}) {
    val repo = container.repository
    val app: AppViewModel = viewModel(factory = vmFactory { AppViewModel(repo) })
    val homeStack = rememberNavBackStack(HomeKey)
    val feedStack = rememberNavBackStack(FeedKey)
    val mineStack = rememberNavBackStack(MineKey)
    var tab by rememberSaveable { mutableIntStateOf(0) }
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
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    fun open(key: NavKey) { focus.clearFocus(); if (stack.lastOrNull() != key) stack.add(key) }
    fun back() { focus.clearFocus(); if (stack.size > 1) stack.removeLastOrNull() }
    val download = rememberWorkDownload(container.downloads) { app.messages.tryEmit(it) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(app, accessibility) { app.messages.collectLatest { message ->
        snackbar.currentSnackbarData?.dismiss()
        val baseDuration = if (message == "已取消屏蔽") 1600L else 4000L
        val duration = if (message == AuthorNameCopied) 725L else
            accessibility?.calculateRecommendedTimeoutMillis(baseDuration, containsIcons = false, containsText = true, containsControls = false) ?: baseDuration
        try { kotlinx.coroutines.withTimeoutOrNull(duration) { snackbar.showSnackbar(message, duration = SnackbarDuration.Indefinite) } }
        finally { snackbar.currentSnackbarData?.dismiss() }
    } }
    val holder = rememberSaveableStateHolder()
    val viewModelDecorator = rememberViewModelStoreNavEntryDecorator<NavKey>()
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
            entry<FeedKey> { RootDestination(1, selectTab, container.navigationIcons) { FeedScreen(app, { latestOpen(AuthorKey(it.service, it.id)) }, { latestOpen(PostKey(it.service, it.user, it.id)) }) } }
            entry<MineKey> { RootDestination(2, selectTab, container.navigationIcons) { MineScreen(app, latestDark, { app.action { repo.setDark(!latestDark) } }, { latestOpen(it) }) } }
            entry<AuthorKey> { key ->
                val vm: AuthorViewModel = viewModel(factory = vmFactory { AuthorViewModel(repo, key.service, key.user) })
                AuthorScreen(vm, app, { latestBack() }, { latestOpen(PostKey(it.service, it.user, it.id, it.cover)) },
                    { latestOpen(AuthorKey(it.service, it.id)) })
            }
            entry<PostKey> { key ->
                val vm: DetailViewModel = viewModel(factory = vmFactory { DetailViewModel(repo, key.service, key.user, key.post) })
                DetailScreen(vm, app, { latestBack() }, { latestOpen(AuthorKey(key.service, key.user)) },
                    { context.startActivity(ReaderActivity.intent(context, key.service, key.user, key.post, it)) },
                    { latestOpen(VideoKey(key.service, key.user, key.post, it, key.cover)) },
                    { latestOpen(FilesKey(key.service, key.user, key.post, key.cover)) }, { latestHome() })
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
                openVideo = { latestOpen(DownloadedVideoKey(it)) }, back = { latestBack() }) }
            entry<DownloadedWorkKey> { key -> DownloadedWorkScreen(key.key, app, container.downloads,
                openVideo = { latestOpen(DownloadedVideoKey(it)) }, back = { latestBack() }) }
            entry<DownloadedVideoKey> { key ->
                val result by produceState<Result<DownloadRow>?>(null, key.id) {
                    value = runCatching { repo.dao.download(key.id) ?: error("文件暂不可用") }
                }
                if (result == null) StatusContent(true)
                else result?.getOrNull()?.let {
                    ReferenceVideo(RemoteFile(it.name, it.id), it.name, { latestBack() }, { latestBack() },
                        Modifier.fillMaxSize(), mediaUri = it.destination, sourceLink = "", localPlayback = true)
                } ?: StatusContent(false, "文件暂不可用")
            }
            entry<LoginKey> { LoginScreen(app) { latestBack() } }
            entry<SettingsKey> { SettingsScreen(app, back = { latestBack() }) { latestOpen(SettingsSectionKey(it)) } }
            entry<SettingsSectionKey> { key -> SettingsSectionScreen(key.section, app, latestDark, { app.action { repo.setDark(!latestDark) } }, { latestBack() }) }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Scaffold(modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.waterfall)), contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(snackbar, modifier = Modifier.imePadding()) { data ->
                    if (data.visuals.message == AuthorNameCopied) {
                        Surface(Modifier.padding(bottom = 68.dp), shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = .64f), contentColor = Color.White) {
                            Box(Modifier.heightIn(min = 38.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center) {
                                Text(data.visuals.message, fontSize = 14.sp, lineHeight = 20.sp)
                            }
                        }
                    } else Snackbar(data)
                }
            }) { padding ->
            holder.SaveableStateProvider(tab) {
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
                    entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), viewModelDecorator),
                    entryProvider = provider)
            }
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
    val imeBottom = WindowInsets.ime.getBottom(density)
    val barPixels = with(density) { ReferenceMetrics.BottomBarHeight.roundToPx() } + 1
    // Resolve both insets during layout, on the same frame as the system IME animation.
    // The outer Scaffold consumes system bars only; this root exclusively owns its IME inset.
    val contentInsets = WindowInsets.ime.union(WindowInsets.navigationBars.add(WindowInsets(bottom = barPixels)))
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("root_destination_$tab")) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(contentInsets)) { content() }
        if (imeBottom == 0) Box(Modifier.align(Alignment.BottomCenter)) { BottomTabs(tab, images?.takeIf { it.pixels == pixels }, onSelect) }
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
        runCatching { repo.cachedPosts("post:$service:$user:$id").firstOrNull() ?: repo.post(service, user, id) }
            .onSuccess { post = it }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = it.message }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        post?.let { content(it) } ?: StatusContent(post == null && error == null, error) { attempt++ }
    }
}
