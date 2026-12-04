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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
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
import pw.pawchive.data.*
import pw.pawchive.media.PreviewImage

private val WorkSizeAnimation = tween<IntSize>(210)
private val OffscreenWorkSize = snap<IntSize>()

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
            Box(Modifier.size(48.dp).clickable { filtering = false; onMine() }, contentAlignment = Alignment.Center) { Avatar(null) }
            if (category == 1) {
                Box(Modifier.weight(1f).height(48.dp).quietClick { filtering = false; onWorkSearch(filters) },
                    contentAlignment = Alignment.Center) {
                    HomeSearchOutline("", "搜索作品", inputStyle) {}
                }
            } else BasicTextField(value = query, onValueChange = vm::query, modifier = Modifier.weight(1f).height(48.dp).testTag("home_search_input")
                    .pointerInput(Unit) {
                        awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); filtering = false; clearAfterIme = false }
                    }
                    .onFocusChanged { searchFocused = it.isFocused; if (it.isFocused) filtering = false }, singleLine = true,
                textStyle = inputStyle, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { clearAfterIme = true; keyboard?.hide(); vm.load(false, force = true) }),
                decorationBox = { input ->
                    HomeSearchOutline(query, "搜索作者", inputStyle, { vm.query("") }, input)
                })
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
            val nearEnd by remember(grid, count) { derivedStateOf {
                (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= count - 6
            } }
            val deferPaging = page == 1 && layoutTransitionActive
            LaunchedEffect(nearEnd, count, loadedCount, state.loading, state.more, state.error, deferPaging) {
                if (!deferPaging && count > 0 && loadedCount > 0 && nearEnd && state.more && !state.loading && state.error == null) pageVm.load(true)
            }
            val layout = if (page == 0) HomeWorkLayout.TWO_COLUMNS else homeWorkLayout
            if (layout == null) return@HorizontalPager
            BrowseGrid(layout, grid, Modifier.fillMaxSize().testTag("home_grid_$page"), works = page == 1) {
                if (page == 0) items(visibleCreators, key = { it.key }) { author ->
                    Column(Modifier.fillMaxWidth().testTag("home_author_card").clip(RoundedCornerShape(6.dp)).clickable { onAuthor(author) }.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Avatar(author, Modifier.size(76.dp))
                            AvatarFollowBadge(follows.any { it.key == author.key }, author.name.ifBlank { author.id },
                                { app.follow(author) }, Modifier.align(Alignment.BottomEnd))
                        }
                        Text(author.name.ifBlank { author.id }, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 10.dp).testTag("home_author_name"))
                        Text(author.service, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
                    }
                } else items(visiblePosts, key = { it.key }, contentType = { "work" }) {
                    val placement = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                    val sizeAnimation = if (it.key in resizingWorkKeys) WorkSizeAnimation else OffscreenWorkSize
                    Box(placement.animateContentSize(sizeAnimation)) {
                        WorkCard(it, app, layout = layout) { onPost(it) }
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
fun AuthorScreen(vm: AuthorViewModel, app: AppViewModel, onBack: () -> Unit, onPost: (Post) -> Unit, onAuthor: (Creator) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val follows by app.follows.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val similar by vm.similarCreators.collectAsStateWithLifecycle()
    val visibleSimilar = remember(similar, blocked) {
        val blockedKeys = blocked.mapTo(HashSet()) { it.key }
        similar.filterNot { it.key in blockedKeys }
    }
    val grid = rememberLazyGridState()
    val similarRow = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val transition = updateTransition(expanded && visibleSimilar.isNotEmpty(), label = "Similar creators")
    val angle by transition.animateFloat(transitionSpec = { PawMotion.section() }, label = "Chevron") { if (it) 180f else 0f }
    val postCount = state.posts.size
    val nearEnd by remember(grid, postCount) {
        derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= postCount - 6 }
    }
    LaunchedEffect(nearEnd, postCount, state.loading, state.more, state.error) {
        if (postCount > 0 && nearEnd && !state.loading && state.more && state.error == null) vm.load(true)
    }
    Page(state.creator?.name ?: "作者", onBack) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Avatar(state.creator, Modifier.size(64.dp).clip(CircleShape).testTag("author_top_avatar")
                    .clickable(onClickLabel = "作品回到顶部", role = Role.Button) {
                        if (grid.canScrollBackward) scope.launch { grid.animateScrollToItem(0) }
                    })
                Spacer(Modifier.weight(1f))
                state.creator?.let { creator -> ProfileFollowButton(follows.any { it.key == creator.key }, { app.follow(creator) }) }
            }
            AuthorName(state.creator?.name?.ifBlank { vm.user } ?: vm.user, canCopy = state.creator != null) {
                app.messages.tryEmit(AuthorNameCopied)
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(vm.service, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (visibleSimilar.isNotEmpty()) {
                    Row(Modifier.heightIn(min = 48.dp)
                        .testTag("similar_creators_toggle")
                        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                        .clickable(interactionSource = null, indication = null, role = Role.Button) { expanded = !expanded }
                        .padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("相似作者", fontSize = 13.sp)
                        Icon(Icons.Outlined.ExpandMore, null, Modifier.padding(start = 4.dp).size(18.dp)
                            .graphicsLayer { rotationZ = angle })
                    }
                }
            }
        }
        transition.AnimatedVisibility(visible = { it }, enter = expandVertically(PawMotion.section(), expandFrom = Alignment.Top),
            exit = shrinkVertically(PawMotion.section(), shrinkTowards = Alignment.Top)) {
            LazyRow(state = similarRow, modifier = Modifier.fillMaxWidth().testTag("similar_creators_row"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(visibleSimilar, key = { it.key }) { creator ->
                    Column(Modifier.width(76.dp).clip(RoundedCornerShape(6.dp)).clickable { onAuthor(creator) }
                        .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Avatar(creator, Modifier.size(48.dp))
                        Text(creator.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        HorizontalDivider(Modifier.testTag("author_works_divider"), color = MaterialTheme.colorScheme.outlineVariant)
        LazyVerticalGrid(GridCells.Fixed(2), state = grid, modifier = Modifier.weight(1f).testTag("author_works_grid"),
            contentPadding = PaddingValues(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.posts, key = { it.key }) { post -> WorkCard(post, app) { onPost(post) } }
            item(span = { GridItemSpan(maxLineSpan) }) { if (state.loading || state.error != null || state.posts.isEmpty()) StatusContent(state.loading, state.error) { vm.load(false) } }
        }
    }
}

@Composable
private fun AuthorName(name: String, canCopy: Boolean, onCopied: () -> Unit) {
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
fun FeedScreen(app: AppViewModel, onAuthor: (Creator) -> Unit, onPost: (Post) -> Unit) {
    val rawPosts by app.feed.collectAsStateWithLifecycle()
    val compactFeed by app.compactFeed.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val blockedKeys = remember(blocked) { blocked.mapTo(HashSet(blocked.size)) { it.key } }
    val posts = remember(rawPosts, blockedKeys) { rawPosts.filterNot { it.authorKey in blockedKeys } }
    val follows by app.follows.collectAsStateWithLifecycle()
    val authorsByKey = remember(follows) { follows.associateBy { it.key } }
    val status by app.repo.feedStatus.collectAsStateWithLifecycle()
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
        Text("动态", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
        if (ordered.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(ordered, key = { it.key }) { creator -> Column(Modifier.width(64.dp).clickable { onAuthor(creator) }.padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(creator, Modifier.size(50.dp)); Text(creator.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            } }
        }
        PullToRefreshBox(isRefreshing = status.running, onRefresh = { app.refreshFeed() }, state = refresh, modifier = Modifier.weight(1f).clipToBounds(), indicator = {
            FeedRefreshIndicator(status.running, { refresh.distanceFraction }, Modifier.align(Alignment.TopCenter))
        }) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("feed_list")) {
                item(key = "heading") { Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("最近更新", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (status.running && status.total > 0) Text("${status.checked}/${status.total}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } }
                if (status.error != null) item(key = "error") { StatusContent(false, status.error) { app.refreshFeed() } }
                val compact = compactFeed
                if (posts.isEmpty() || compact == null) item(key = "empty") {
                    StatusContent(status.running || compact == null, if (follows.isEmpty()) "关注作者后在这里查看动态" else "暂无动态")
                } else items(posts, key = { it.key }) { post ->
                    val author = authorsByKey[post.authorKey]
                    val name = author?.name?.ifBlank { post.user } ?: post.user
                    val time = displayTime(post.feedTimestamp)
                    if (compact) {
                        val byline = if (time.isBlank()) name else "$name · $time"
                        SideWorkCard(post, byline, { onPost(post) }, onAuthor = author?.let { creator -> { onAuthor(creator) } }) {
                            WorkMenuButton(post, app)
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().clickable { onPost(post) }.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Box(Modifier.size(48.dp).clickable(enabled = author != null) { author?.let(onAuthor) },
                                    contentAlignment = Alignment.Center) { Avatar(author, Modifier.size(40.dp)) }
                                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                    Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                }
                                WorkMenuButton(post, app)
                            }
                            Text(post.title.ifBlank { "无标题" }, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                                modifier = Modifier.padding(vertical = 10.dp))
                            post.cover?.let { cover ->
                                var ratio by rememberSaveable(cover.path) { mutableFloatStateOf(1.6f) }
                                AsyncImage(cover.thumbnail, "作品封面", Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(5.dp)),
                                    contentScale = ContentScale.Fit, onSuccess = { result ->
                                        val size = result.painter.intrinsicSize
                                        if (size.width > 0 && size.height > 0) ratio = size.width / size.height
                                    })
                            }
                        }
                        HorizontalDivider(thickness = 7.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeLayoutButton(layout: HomeWorkLayout, modifier: Modifier, cycle: () -> Unit) {
    val label = when (layout) {
        HomeWorkLayout.TWO_COLUMNS -> "双列"
        HomeWorkLayout.LARGE_COVER -> "单列大封面"
        HomeWorkLayout.SIDE_COVER -> "单列左封面"
    }
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.size(44.dp).testTag("home_work_layout").semantics {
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
