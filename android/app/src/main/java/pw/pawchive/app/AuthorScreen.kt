package pw.pawchive.app

import android.app.Activity
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import pw.pawchive.data.*
import pw.pawchive.media.PreviewImage

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun AuthorScreen(vm: AuthorViewModel, app: AppViewModel, onBack: () -> Unit, onPost: (Post) -> Unit, onAuthor: (Creator) -> Unit, active: Boolean = true) {
    val state by vm.state.collectAsStateWithLifecycle()
    val follows by app.follows.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val similar by vm.similarCreators.collectAsStateWithLifecycle()
    val visibleSimilar = remember(similar, blocked) { val keys = blocked.mapTo(HashSet(), Creator::key); similar.filterNot { it.key in keys } }
    val grid = rememberLazyGridState()
    val similarRow = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val focusOnSearchOpen = remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf(state.query) }
    val savedSideCover by app.authorSideCover.collectAsStateWithLifecycle()
    val sideCover = savedSideCover == true
    var resizing by remember { mutableStateOf(emptySet<String>()) }
    var bannerFailed by remember { mutableStateOf(false) }
    val layout = if (sideCover) HomeWorkLayout.SIDE_COVER else HomeWorkLayout.TWO_COLUMNS
    val transition = updateTransition(expanded && visibleSimilar.isNotEmpty(), label = "Similar creators")
    val angle by transition.animateFloat(transitionSpec = { PawMotion.section() }, label = "Chevron") { if (it) 180f else 0f }
    val name = state.creator?.name?.ifBlank { vm.user } ?: vm.user
    val controlTint = if (MaterialTheme.colorScheme.surface.luminance() < .5f) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF999B9E)
    val lead = paginationLeadCount(layout)
    val nearEnd by remember(lead) { derivedStateOf {
        val count = grid.layoutInfo.totalItemsCount
        count > 3 && (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= count - lead
    } }
    if (active && state.posts.isNotEmpty()) PrefetchWorkCovers(state.posts, grid, indexOffset = 2)
    LaunchedEffect(nearEnd, state.posts.size, state.loading, state.more, state.error) {
        if (nearEnd && state.posts.isNotEmpty() && !state.loading && state.more && state.error == null) vm.load(true)
    }
    LaunchedEffect(query) { if (query != vm.state.value.query) { vm.search(query); grid.scrollToItem(0) } }
    LaunchedEffect(sideCover) { kotlinx.coroutines.delay(230); resizing = emptySet() }
    fun closeSearch() {
        focus.clearFocus()
        keyboard?.hide()
        searching = false
        query = ""
    }
    BackHandler(active && searching) { closeSearch() }
    val currentClose by rememberUpdatedState { closeSearch() }
    val context = LocalContext.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val imeVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    if (active && searching && imeVisible && Build.VERSION.SDK_INT >= 33) {
        DisposableEffect(context) {
            val dispatcher = (context as Activity).onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { currentClose() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            onDispose { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // A single lazy surface owns both the profile and works. There is no competing scroll container.
        LazyVerticalGrid(GridCells.Fixed(if (sideCover) 1 else 2), state = grid,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("author_works_grid")
                .pointerInput(searching) { if (searching) detectTapGestures(onTap = { currentClose() }) },
            contentPadding = PaddingValues(bottom = 12.dp)) {
            item(key = "author_header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                    Box(Modifier.fillMaxWidth().height(156.dp).testTag("author_banner")) {
                        Box(Modifier.fillMaxSize().background(Color(0xFF303034)), contentAlignment = Alignment.Center) {
                            Image(painterResource(R.drawable.paw_logo), null, Modifier.size(66.dp).graphicsLayer { alpha = .5f })
                        }
                        if (!bannerFailed) AsyncImage("$SITE/banners/${segment(vm.service)}/${segment(vm.user)}", null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { bannerFailed = true })
                    }
                    Box(Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 20.dp)) {
                        Avatar(state.creator, Modifier.offset(y = (-26).dp).requiredSize(78.dp).clip(CircleShape).testTag("author_top_avatar"))
                        state.creator?.let { creator ->
                            Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp)) {
                                ProfileFollowButton(follows.any { it.key == creator.key }, { app.follow(creator) })
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        AuthorName(name, canCopy = state.creator != null) { app.messages.tryEmit(AuthorNameCopied) }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(vm.service, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            if (visibleSimilar.isNotEmpty()) Row(Modifier.heightIn(min = 48.dp).testTag("similar_creators_toggle")
                                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                                .clickable(interactionSource = null, indication = null, role = Role.Button) { expanded = !expanded }
                                .padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("相似作者", fontSize = 13.sp)
                                Icon(Icons.Outlined.ExpandMore, null, Modifier.padding(start = 4.dp).size(18.dp).graphicsLayer { rotationZ = angle })
                            }
                        }
                    }
                    transition.AnimatedVisibility(visible = { it }, enter = expandVertically(PawMotion.section(), expandFrom = Alignment.Top),
                        exit = shrinkVertically(PawMotion.section(), shrinkTowards = Alignment.Top)) {
                        LazyRow(state = similarRow, modifier = Modifier.fillMaxWidth().testTag("similar_creators_row"),
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(visibleSimilar, key = Creator::key) { creator ->
                                Column(Modifier.width(76.dp).clickable { onAuthor(creator) }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Avatar(creator, Modifier.size(48.dp))
                                    Text(creator.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                        }
                    }
                    HorizontalDivider(Modifier.testTag("author_works_divider"), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            if (savedSideCover != null) item(key = "author_controls", span = { GridItemSpan(maxLineSpan) }, contentType = "controls") {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).height(34.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AuthorLayoutButton(layout) {
                        resizing = grid.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
                        app.setAuthorSideCover(!sideCover)
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.height(32.dp).testTag("author_work_order")
                        .semantics { stateDescription = if (state.oldest) "升序" else "降序" }
                        .clickable(interactionSource = null, indication = null) { scope.launch { grid.scrollToItem(0) }; vm.order(!state.oldest) }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Menu, null, Modifier.size(14.dp), tint = controlTint)
                        Text(if (state.oldest) "升序" else "降序", Modifier.padding(start = 4.dp), fontSize = 12.sp, color = controlTint)
                    }
                }
            }
            if (savedSideCover != null) itemsIndexed(state.posts, key = { _, post -> post.key }, contentType = { _, _ -> "work" }) { index, post ->
                val base = Modifier.animateItem(fadeInSpec = null, placementSpec = PawMotion.section(), fadeOutSpec = null)
                val sized = if (resizing.isNotEmpty() && post.key in resizing) base.animateContentSize(PawMotion.section()) else base
                Box(sized
                    .padding(horizontal = if (sideCover) 0.dp else 3.dp).padding(top = if (sideCover || index < 2) 0.dp else 10.dp)) {
                    WorkCard(post, app, layout = layout, knownAuthor = name, sectionStart = index == 0) {
                        focus.clearFocus(); keyboard?.hide()
                        app.repo.seedPostPreview(post, state.creator)
                        onPost(post)
                    }
                }
            }
            item(key = "author_status", span = { GridItemSpan(maxLineSpan) }) {
                if (state.loading || state.error != null || state.posts.isEmpty()) {
                    StatusContent(state.loading, state.error ?: "没有匹配作品".takeIf { !state.loading }) { vm.load(state.posts.isNotEmpty()) }
                } else if (!state.more && savedSideCover != null) {
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val halfCoverHeight = if (sideCover) 33.dp else (maxWidth / 2 - 6.dp).coerceAtLeast(0.dp) / (1.37f * 2)
                        Box(Modifier.fillMaxWidth().height(halfCoverHeight), contentAlignment = Alignment.Center) {
                            Text("滑到底部了哦～", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        AuthorToolbar(name, grid, searching, query, { query = it }, focusOnSearchOpen, active, {
            if (searching) closeSearch() else onBack()
        }, {
            focusOnSearchOpen.value = true
            searching = true
        }, { focus.clearFocus(); keyboard?.hide() }, { scope.launch { grid.animateScrollToItem(0) } })
    }
}

@Composable
private fun AuthorLayoutButton(layout: HomeWorkLayout, click: () -> Unit) {
    val tint = if (MaterialTheme.colorScheme.surface.luminance() < .5f) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF999B9E)
    Box(Modifier.size(32.dp).testTag("author_work_layout").semantics {
        contentDescription = "切换作品布局"
        stateDescription = if (layout == HomeWorkLayout.TWO_COLUMNS) "双列" else "单列左封面"
    }.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        Crossfade(layout, animationSpec = PawMotion.section(), label = "作者作品布局") { style ->
            Canvas(Modifier.size(17.dp)) {
                val u = size.width / 20
                val pen = androidx.compose.ui.graphics.drawscope.Stroke(1.2f * u)
                fun rect(x: Float, y: Float, w: Float, h: Float) = drawRoundRect(tint,
                    androidx.compose.ui.geometry.Offset(x * u, y * u), androidx.compose.ui.geometry.Size(w * u, h * u),
                    androidx.compose.ui.geometry.CornerRadius(u), style = pen)
                for (y in listOf(2f, 11f)) {
                    if (style == HomeWorkLayout.TWO_COLUMNS) { rect(2f, y, 6f, 6f); rect(11f, y, 6f, 6f) }
                    else { rect(2f, y, 6f, 6f)
                        drawLine(tint, androidx.compose.ui.geometry.Offset(11f * u, (y+1)*u), androidx.compose.ui.geometry.Offset(18f*u,(y+1)*u), 1.2f*u)
                        drawLine(tint, androidx.compose.ui.geometry.Offset(11f * u, (y+5)*u), androidx.compose.ui.geometry.Offset(16f*u,(y+5)*u), 1.2f*u)
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun AuthorToolbar(name: String, grid: LazyGridState, searching: Boolean, query: String, onQuery: (String) -> Unit,
    focusOnSearchOpen: MutableState<Boolean>, active: Boolean, back: () -> Unit, search: () -> Unit, submit: () -> Unit, top: () -> Unit) {
    val distance = with(LocalDensity.current) { 200.dp.toPx() }
    fun progress(): Float = if (searching || grid.firstVisibleItemIndex > 0) 1f else (grid.firstVisibleItemScrollOffset / distance).coerceIn(0f, 1f)
    val background = MaterialTheme.colorScheme.background
    val foreground = MaterialTheme.colorScheme.onSurface
    // Cross-fade two static icon layers in the draw phase so header scrolling causes zero recompositions.
    Row(Modifier.fillMaxWidth().height(56.dp).drawBehind { drawRect(background.copy(alpha = progress())) }
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.testTag("author_back")) {
            Box {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", Modifier.graphicsLayer { alpha = 1f - progress() }, tint = Color.White)
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, Modifier.graphicsLayer { alpha = progress() }, tint = foreground)
            }
        }
        if (searching) {
            SearchInput(query, onQuery, "搜索该作者的作品",
                Modifier.weight(1f).height(48.dp).testTag("author_search_input")
                .onPreInterceptKeyBeforeSoftKeyboard { event ->
                    if (!active || event.key != Key.Back) false else {
                        if (event.type == KeyEventType.KeyUp) back()
                        true
                    }
                },
                focusOnSearchOpen, active, onSubmit = submit)
            Spacer(Modifier.width(8.dp))
        } else {
            Box(Modifier.weight(1f).fillMaxHeight().testTag("author_toolbar_top").quietClick(onClick = top), contentAlignment = Alignment.Center) {
                Text(name, Modifier.graphicsLayer { alpha = progress() }.testTag("author_collapsed_name"), fontSize = 17.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = foreground, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            IconButton(onClick = search, modifier = Modifier.testTag("author_search")) {
                Box {
                    Icon(Icons.Outlined.Search, "搜索作者作品", Modifier.graphicsLayer { alpha = 1f - progress() }, tint = Color.White)
                    Icon(Icons.Outlined.Search, null, Modifier.graphicsLayer { alpha = progress() }, tint = foreground)
                }
            }
        }
    }
}
