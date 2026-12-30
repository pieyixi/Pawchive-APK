@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package pw.pawchive.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.activity.compose.BackHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.activity.compose.ReportDrawnWhen
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import pw.pawchive.data.*
import pw.pawchive.media.PreviewImage
import pw.pawchive.download.LocalActivity

private val WorkSizeAnimation = tween<IntSize>(210)

@Composable
fun HomeScreen(app: AppViewModel, onAuthor: (Creator) -> Unit, onPost: (Post) -> Unit, onMine: () -> Unit,
    onWorkSearch: (SearchFilters) -> Unit) {
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val homeWorkLayout by app.homeWorkLayout.collectAsStateWithLifecycle()
    val workGrid = rememberLazyGridState()
    var resizingWorkKeys by remember { mutableStateOf(emptySet<String>()) }
    var layoutTransitionActive by remember { mutableStateOf(false) }
    LaunchedEffect(homeWorkLayout, layoutTransitionActive) {
        if (layoutTransitionActive) {
            delay(230)
            layoutTransitionActive = false
        }
    }
    val pager = rememberPagerState(initialPage = 1, pageCount = { 2 })
    val category = pager.currentPage
    val vm: HomeViewModel = viewModel(key = "home-page-$category", factory = vmFactory { HomeViewModel(app.repo, it, category) })
    val query by key(category) { vm.query.collectAsStateWithLifecycle() }
    val filters by key(category) { vm.filters.collectAsStateWithLifecycle() }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var filterSession by remember { mutableIntStateOf(0) }
    var searchFocused by remember { mutableStateOf(false) }
    var clearAfterIme by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeHidden by remember(imeInsets, density) { derivedStateOf { imeInsets.getBottom(density) == 0 } }
    val panelOffset = with(density) { 12.dp.roundToPx() }
    val inputStyle = searchTextStyle()
    LaunchedEffect(vm) {
        if (category == 1 && vm.query.value.isNotBlank()) vm.query("")
    }
    BackHandler(filtering) { filtering = false }
    val follows by app.follows.collectAsStateWithLifecycle()
    val followedKeys = remember(follows) { follows.mapTo(HashSet(follows.size)) { it.key } }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Keep the input connection alive through the IME exit. Stopping it mid-animation
    // restarts this phone's IME surface and makes the keyboard jump back up.
    LaunchedEffect(filtering, clearAfterIme, imeHidden) {
        if ((filtering || clearAfterIme) && imeHidden) { focus.clearFocus(); clearAfterIme = false }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.filter { it }.collect { filtering = false; focus.clearFocus() }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).clickable { filtering = false; onMine() }, contentAlignment = Alignment.Center) { UserProfileAvatar(app, Modifier.size(44.dp)) }
            if (category == 1) {
                Box(Modifier.weight(1f).height(48.dp).quietClick { filtering = false; onWorkSearch(filters) },
                    contentAlignment = Alignment.Center) {
                    HomeSearchOutline("", "搜索作品", inputStyle) {}
                }
            } else SearchInput(query, vm::query, "搜索作者", Modifier.weight(1f).height(48.dp).testTag("home_search_input")
                    .pointerInput(Unit) {
                        awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); filtering = false; clearAfterIme = false }
                    }
                    .onFocusChanged { searchFocused = it.isFocused; if (it.isFocused) filtering = false },
                onSubmit = { clearAfterIme = true; keyboard?.hide(); vm.load(false, force = true) })
        }
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.align(Alignment.Center)) { PagerTabStrip(listOf("作者", "作品"), pager, beforeChange = { filtering = false; focus.clearFocus() }) }
            val end = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)
            if (category == 0) {
                Box(end.size(44.dp).testTag("advanced_search_button").quietClick {
                    if (filtering) filtering = false else { filterSession++; filtering = true; keyboard?.hide() }
                }, contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_search_filter), "高级搜索", Modifier.size(22.dp), tint = if (filters.isDefault) MaterialTheme.colorScheme.onSurfaceVariant else Pink)
                }
            } else homeWorkLayout?.let { layout ->
                HomeLayoutButton(layout, end) {
                    val choices = HomeWorkLayout.entries
                    val next = choices[(layout.ordinal + 1) % choices.size]
                    resizingWorkKeys = workGrid.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
                    layoutTransitionActive = true
                    app.setWorkLayout(next)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().testTag("home_pager"), key = { it }, userScrollEnabled = !filtering) { page ->
            val pageVm: HomeViewModel = viewModel(key = "home-page-$page", factory = vmFactory { HomeViewModel(app.repo, it, page) })
            val state by pageVm.state.collectAsStateWithLifecycle()
            ReportDrawnWhen {
                page != pager.currentPage || (page == 0 || homeWorkLayout != null) &&
                    (!state.loading || state.creators.isNotEmpty() || state.posts.isNotEmpty())
            }
            val pageQuery by pageVm.query.collectAsStateWithLifecycle()
            val grid = if (page == 1) workGrid else rememberLazyGridState()
            LaunchedEffect(app, grid, pager) {
                app.scrollToTop.filter { it == 0 }.collectLatest {
                    if (pager.currentPage == page) { filtering = false; grid.animateScrollToItem(0) }
                }
            }
            val pageFilters by pageVm.filters.collectAsStateWithLifecycle()
            // Re-entering this composition after a detail page is not a new search.
            // Save the criteria alongside the grid so restoration cannot reset its anchor.
            val encodedFilters = remember(pageFilters) { wireJson.encodeToString(pageFilters) }
            var positionedQuery by rememberSaveable { mutableStateOf(pageQuery) }
            var positionedFilters by rememberSaveable { mutableStateOf(encodedFilters) }
            LaunchedEffect(pageQuery, encodedFilters) {
                if (positionedQuery != pageQuery || positionedFilters != encodedFilters) {
                    grid.scrollToItem(0)
                    positionedQuery = pageQuery
                    positionedFilters = encodedFilters
                }
            }
            val blockedKeys = remember(blocked) { blocked.mapTo(HashSet()) { it.key } }
            val visibleCreators = remember(state.creators, blockedKeys) {
                if (blockedKeys.isEmpty()) state.creators else state.creators.filterNot { it.key in blockedKeys }
            }
            val visiblePosts = remember(state.posts, blockedKeys) {
                if (blockedKeys.isEmpty()) state.posts else state.posts.filterNot { it.authorKey in blockedKeys }
            }
            val count = if (page == 0) visibleCreators.size else visiblePosts.size
            val loadedCount = if (page == 0) state.creators.size else state.posts.size
            val layout = if (page == 0) HomeWorkLayout.TWO_COLUMNS else homeWorkLayout
            val lead = layout?.let(::paginationLeadCount) ?: 16
            val nearEnd by remember(grid, count, lead) { derivedStateOf {
                (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= count - lead
            } }
            val deferPaging = page == 1 && layoutTransitionActive
            LaunchedEffect(nearEnd, count, loadedCount, state.loading, state.more, state.error, deferPaging) {
                if (!deferPaging && count > 0 && loadedCount > 0 && nearEnd && state.more && !state.loading && state.error == null) pageVm.load(true)
            }
            if (layout == null) return@HorizontalPager
            if (page == 1 && visiblePosts.isNotEmpty()) PrefetchWorkCovers(visiblePosts, grid)
            BrowseGrid(layout, grid, Modifier.fillMaxSize().testTag("home_grid_$page"), works = page == 1) {
                if (page == 0) items(visibleCreators, key = { it.key }) { author ->
                    BrowseAuthorCard(author, { onAuthor(author) }, Modifier.testTag("home_author_card")) {
                        AvatarFollowBadge(author.key in followedKeys, author.name.ifBlank { author.id },
                            { app.follow(author) }, Modifier.align(Alignment.BottomEnd))
                    }
                } else items(visiblePosts, key = { it.key }, contentType = { "work" }) {
                    val placement = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                    val sizing = if (layoutTransitionActive && it.key in resizingWorkKeys) {
                        placement.animateContentSize(WorkSizeAnimation)
                    } else placement
                    Box(sizing) {
                        WorkCard(it, app, layout = layout, knownAuthor = state.authorNames[it.authorKey]) {
                            app.repo.seedPostPreview(it)
                            onPost(it)
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        state.loading -> StatusContent(true)
                        state.error != null -> StatusContent(false, state.error) { pageVm.load(false, force = true) }
                        count == 0 -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                            StatusContent(false, "没有匹配结果")
                            if (state.more && page == 1) TextButton(onClick = { pageVm.load(true) }) { Text("继续查找") }
                        }
                    }
                }
            }
        }
        // The keyboard owns the transition out. Open the panel only after its inset is zero.
        // Both are in the activity window, so header taps keep the original text-input connection.
        androidx.compose.animation.AnimatedVisibility(visible = filtering && imeHidden && !searchFocused,
            enter = fadeIn(tween(120)) + slideInVertically(tween(160)) { -panelOffset },
            exit = fadeOut(tween(100)) + slideOutVertically(tween(120)) { -panelOffset }) {
            key(filterSession, category) {
                AdvancedSearchPanel(category == 0, filters, maxWidth, maxHeight, dismiss = { filtering = false }) { value ->
                    filtering = false; vm.filters(value)
                }
            }
        }
        }
    }
}

@Composable
internal fun BrowseAuthorCard(
    author: Creator, onClick: () -> Unit, modifier: Modifier = Modifier,
    badge: @Composable BoxScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Avatar(author, Modifier.size(76.dp))
            badge()
        }
        Text(author.name.ifBlank { author.id }, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp).testTag("home_author_name"))
        Text(author.service, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
internal fun AuthorName(name: String, canCopy: Boolean, onCopied: () -> Unit) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val density = LocalDensity.current
    val nameGap = with(density) { 16.sp.toDp() }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
        Text(name, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f, fill = false).testTag("author_profile_name"))
        if (canCopy) {
            Box(Modifier.padding(start = nameGap).width(36.dp).height(with(density) { 24.sp.toDp() })
                .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.let { clipboard ->
                            clipboard.setPrimaryClip(ClipData.newPlainText("作者名", name))
                            onCopied()
                        }
                }.testTag("author_copy_name"),
                contentAlignment = Alignment.CenterStart) {
                Icon(Icons.Outlined.ContentCopy, "复制作者名", Modifier.size(11.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = .12f) else androidx.compose.ui.graphics.Color.Transparent),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .68f))
            }
        }
    }
}

@Composable
fun FeedScreen(
    app: AppViewModel, onAuthor: (Creator) -> Unit, onPost: (Post) -> Unit,
    localActivities: List<LocalActivity> = emptyList(), onCompose: () -> Unit = {},
    onLocalActivity: (LocalActivity) -> Unit = {}, localMenu: @Composable (LocalActivity) -> Unit = {},
) {
    val rawPosts by app.feed.collectAsStateWithLifecycle()
    val compactFeed by app.compactFeed.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val blockedKeys = remember(blocked) { blocked.mapTo(HashSet(blocked.size)) { it.key } }
    val posts = remember(rawPosts, blockedKeys) { rawPosts.filterNot { it.authorKey in blockedKeys } }
    val entries = remember(posts, localActivities) { mergeActivityFeed(posts, localActivities) }
    val follows by app.follows.collectAsStateWithLifecycle()
    val followedKeys = remember(follows) { follows.mapTo(HashSet(follows.size)) { it.key } }
    val authorsByKey = remember(follows) { follows.associateBy { it.key } }
    val statusRunning by remember(app.repo) {
        app.repo.feedStatus.map { it.running }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(app.repo.feedStatus.value.running)
    val statusError by remember(app.repo) {
        app.repo.feedStatus.map { it.error }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(app.repo.feedStatus.value.error)
    val list = rememberLazyListState()
    LaunchedEffect(app, list) {
        app.scrollToTop.filter { it == 1 }.collectLatest {
            if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && !list.isScrollInProgress) {
                app.refreshFeed()
            } else {
                list.animateScrollToItem(0)
            }
        }
    }
    val refresh = rememberPullToRefreshState()
    val ordered = remember(follows, posts, blockedKeys) {
        val times = HashMap<String, Long>()
        posts.forEach { post -> times.merge(post.authorKey, post.feedTimestamp, ::maxOf) }
        follows.filterNot { it.key in blockedKeys }.sortedByDescending { maxOf(times[it.key] ?: 0, it.timestamp) }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("动态", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            ComposeActivityButton(onCompose)
        }
        if (ordered.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(ordered, key = { it.key }) { creator -> Column(Modifier.width(64.dp).clickable { onAuthor(creator) }.padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(creator, Modifier.size(50.dp)); Text(creator.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            } }
        }
        PullToRefreshBox(isRefreshing = statusRunning, onRefresh = { app.refreshFeed() }, state = refresh, modifier = Modifier.weight(1f).clipToBounds(), indicator = {
            FeedRefreshIndicator(statusRunning, { refresh.distanceFraction }, Modifier.align(Alignment.TopCenter))
        }) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("feed_list")) {
                item(key = "heading") { Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("最近更新", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    FeedRefreshProgress(app)
                } }
                if (statusError != null) item(key = "error") { StatusContent(false, statusError) { app.refreshFeed() } }
                val compact = compactFeed ?: false
                if (entries.isEmpty()) item(key = "empty") {
                    StatusContent(statusRunning || compactFeed == null, if (follows.isEmpty()) "关注作者后在这里查看动态" else "暂无动态")
                } else items(entries, key = { it.key }, contentType = { it is ActivityFeedEntry.Local }) { entry ->
                    if (entry is ActivityFeedEntry.Local) {
                        LocalActivityCard(entry.activity, app, compact, { onLocalActivity(entry.activity) }) { localMenu(entry.activity) }
                        return@items
                    }
                    val post = (entry as ActivityFeedEntry.Remote).post
                    val author = authorsByKey[post.authorKey]
                    val name = author?.name?.ifBlank { post.user } ?: post.user
                    val time = displayTime(post.feedTimestamp)
                    FeedWorkCard(post, name, time, compact, {
                        app.repo.seedPostPreview(post, author)
                        onPost(post)
                    },
                        author?.let { creator -> { onAuthor(creator) } },
                        avatar = { Avatar(author, it) }) { WorkMenuButton(post, app) }
                }
            }
        }
    }
}

private val feedCoverRatios = android.util.LruCache<String, Float>(256)

@Composable
private fun FeedRefreshProgress(app: AppViewModel) {
    val status by app.repo.feedStatus.collectAsStateWithLifecycle()
    if (status.running && status.total > 0) {
        Text("${status.checked}/${status.total}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun FeedWorkCard(
    post: Post, name: String, time: String, compact: Boolean, open: () -> Unit,
    onAuthor: (() -> Unit)? = null, coverKey: String? = post.cover?.path,
    coverModel: Any? = post.cover?.thumbnail,
    fixedCoverRatio: Float? = null,
    avatar: @Composable (Modifier) -> Unit,
    sideCover: (@Composable (Modifier) -> Unit)? = null,
    menu: @Composable () -> Unit,
) {
    if (compact) {
        val byline = if (time.isBlank()) name else "$name · $time"
        SideWorkCard(post, byline, open, onAuthor = onAuthor, coverContent = sideCover, trailing = menu)
    } else {
        Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.size(48.dp).clickable(enabled = onAuthor != null) { onAuthor?.invoke() },
                    contentAlignment = Alignment.Center) { avatar(Modifier.size(40.dp)) }
                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                }
                menu()
            }
            Text(post.title.ifBlank { "无标题" }, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                modifier = Modifier.padding(vertical = 10.dp))
            if (coverModel != null || fixedCoverRatio != null && coverKey != null) {
                var ratio by rememberSaveable(coverKey) {
                    mutableFloatStateOf(coverKey?.let { feedCoverRatios.get(it) } ?: 1.6f)
                }
                val frame = Modifier.fillMaxWidth().aspectRatio(fixedCoverRatio ?: ratio).clip(RoundedCornerShape(5.dp))
                AsyncImage(coverModel, "作品封面",
                    if (coverModel == null) frame.background(MaterialTheme.colorScheme.surfaceVariant) else frame,
                    contentScale = if (fixedCoverRatio != null) ContentScale.Crop else ContentScale.Fit, onSuccess = { result ->
                        val size = result.painter.intrinsicSize
                        if (fixedCoverRatio == null && size.width > 0 && size.height > 0) {
                            val measured = size.width / size.height
                            if (coverKey != null) feedCoverRatios.put(coverKey, measured)
                            ratio = measured
                        }
                    })
            }
        }
        HorizontalDivider(thickness = 7.dp, color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

@Composable
internal fun HomeLayoutButton(layout: HomeWorkLayout, modifier: Modifier, tag: String = "home_work_layout", cycle: () -> Unit) {
    val label = when (layout) {
        HomeWorkLayout.TWO_COLUMNS -> "双列"
        HomeWorkLayout.LARGE_COVER -> "单列大封面"
        HomeWorkLayout.SIDE_COVER -> "单列左封面"
    }
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.size(44.dp).testTag(tag).semantics {
        contentDescription = "切换作品布局"
        stateDescription = label
    }.clickable(role = Role.Button, onClick = cycle), contentAlignment = Alignment.Center) {
        Crossfade(layout, animationSpec = tween(160), label = "作品布局") { style ->
            Canvas(Modifier.size(23.dp)) {
                val unit = size.width / 24
                fun block(x: Float, y: Float, w: Float, h: Float, filled: Boolean = false) {
                    drawRoundRect(tint, androidx.compose.ui.geometry.Offset(x * unit, y * unit),
                        androidx.compose.ui.geometry.Size(w * unit, h * unit),
                        androidx.compose.ui.geometry.CornerRadius(1.4f * unit),
                        style = if (filled) androidx.compose.ui.graphics.drawscope.Fill
                            else androidx.compose.ui.graphics.drawscope.Stroke(1.55f * unit))
                }
                when (style) {
                    HomeWorkLayout.TWO_COLUMNS -> {
                        for (x in listOf(3f, 13f)) for (y in listOf(3f, 13f)) block(x, y, 8f, 8f)
                    }
                    HomeWorkLayout.LARGE_COVER -> {
                        block(3f, 3f, 18f, 11f)
                        block(3f, 17f, 14f, 1.7f, true)
                        block(3f, 21f, 9f, 1.7f, true)
                    }
                    HomeWorkLayout.SIDE_COVER -> {
                        for (y in listOf(3f, 13f)) {
                            block(3f, y, 7f, 7f)
                            block(13f, y + 1f, 8f, 1.6f, true)
                            block(13f, y + 5f, 6f, 1.6f, true)
                        }
                    }
                }
            }
        }
    }
}
