package pw.pawchive.app

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.Disposable
import coil3.request.ImageRequest
import pw.pawchive.data.*
import pw.pawchive.media.PreviewImage
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Tab clicks and direct drags share a pager; the underline follows finger progress. */
@Composable
fun PagerTabStrip(labels: List<String>, pager: PagerState, tabWidth: Dp = 88.dp, beforeChange: () -> Unit = {}, onTabBounds: (Int, androidx.compose.ui.geometry.Rect) -> Unit = {_,_->}) {
    val scope = rememberCoroutineScope()
    Box(Modifier.width(tabWidth * labels.size).height(51.dp)) {
        Row {
            labels.forEachIndexed { page, label ->
                Tab(selected = pager.currentPage == page,
                    onClick = { beforeChange(); scope.launch { pager.animateScrollToPage(page) } },
                    modifier = Modifier.width(tabWidth).height(48.dp),
                    selectedContentColor = Pink, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(label,modifier=Modifier.onGloballyPositioned {onTabBounds(page,it.boundsInRoot())}) })
            }
        }
        Box(Modifier.align(Alignment.BottomStart).offset {
            IntOffset(((tabWidth.toPx() - 22.dp.toPx()) / 2 + tabWidth.toPx() * (pager.currentPage + pager.currentPageOffsetFraction)).roundToInt(), 0)
        }.width(22.dp).height(3.dp).background(Pink))
    }
}

@Composable
fun Page(
    title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, showToolbarDivider: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageToolbar(title, onBack, showToolbarDivider, actions)
        content()
    }
}
@Composable
internal fun PageToolbar(title: String, onBack: () -> Unit, showDivider: Boolean, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 16.dp).testTag("page_title"))
        actions()
    }
    if (showDivider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
@Composable
fun StatusContent(loading: Boolean, message: String? = null, retry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (loading) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            else {
                Text(message ?: "暂无内容", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (retry != null) TextButton(onClick = retry) { Text("重试") }
            }
        }
    }
}
@Composable
fun Avatar(creator: Creator?, modifier: Modifier = Modifier) {
    Box(modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (creator == null) Image(painterResource(R.drawable.paw_logo), null, Modifier.fillMaxSize().padding(6.dp))
        else AsyncImage(creator.avatar, creator.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
@Composable
fun FollowButton(selected: Boolean, onClick: () -> Unit) {
    ConfirmedFollow(selected, onClick, ReferenceMetrics.DetailFollowWidth, ReferenceMetrics.DetailFollowHeight, ReferenceMetrics.DetailFollowRadius, 12.sp, "compact_follow")
}
@Composable
internal fun UnblockButton(onClick: () -> Unit) {
    ReferenceFollow(true, onClick, ReferenceMetrics.DetailFollowWidth, ReferenceMetrics.DetailFollowHeight,
        ReferenceMetrics.DetailFollowRadius, 12.sp, "unblock", label = "取消屏蔽", showSymbol = false)
}
@Composable
fun DetailFollowButton(selected: Boolean, onClick: () -> Unit) {
    ConfirmedFollow(selected, onClick, ReferenceMetrics.DetailFollowWidth, ReferenceMetrics.DetailFollowHeight, ReferenceMetrics.DetailFollowRadius, 12.sp, "detail_follow")
}
@Composable
fun ProfileFollowButton(selected: Boolean, onClick: () -> Unit) {
    ConfirmedFollow(selected, onClick, ReferenceMetrics.ProfileFollowWidth, ReferenceMetrics.ProfileFollowHeight, ReferenceMetrics.ProfileFollowRadius, 14.sp, "profile_follow")
}

@Composable
fun AvatarFollowBadge(selected: Boolean, creatorName: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var pending by rememberSaveable { mutableStateOf<Boolean?>(null) }
    Box(modifier.size(20.dp).clip(CircleShape)
        .background(if (selected) MaterialTheme.colorScheme.surface else Pink)
        .clickable(role = Role.Button) { pending = selected }
        .testTag("home_avatar_follow"),
        contentAlignment = Alignment.Center) {
        Icon(if (selected) Icons.Outlined.DoneAll else Icons.Outlined.Add,
            if (selected) "已关注" else "关注", Modifier.size(14.dp), tint = if (selected) Pink else Color.White)
    }
    pending?.let { wasSelected ->
        FollowConfirmation(wasSelected, creatorName, { pending = null }) {
            pending = null
            if (selected == wasSelected) onClick()
        }
    }
}

@Composable
private fun ConfirmedFollow(selected: Boolean, onClick: () -> Unit, width: Dp, height: Dp, radius: Dp, textSize: TextUnit, tag: String) {
    var confirm by remember { mutableStateOf(false) }
    ReferenceFollow(selected, { if (selected) confirm = true else onClick() }, width, height, radius, textSize, tag)
    if (confirm) FollowConfirmation(true, null, { confirm = false }) { confirm = false; onClick() }
}

@Composable
private fun FollowConfirmation(selected: Boolean, creatorName: String?, dismiss: () -> Unit, confirm: () -> Unit) {
    val action = if (selected) "取消关注" else "关注"
    PawConfirmationDialog(
        title = "$action？",
        confirmLabel = action,
        onDismiss = dismiss,
        onConfirm = confirm,
        cancelLabel = if (selected) "保留关注" else "取消",
    ) {
        Text(if (selected) "取消后，该作者将从我的关注中移除。" else "关注「$creatorName」后，可以在动态中查看更新。")
    }
}
@Composable
private fun ReferenceFollow(selected: Boolean, onClick: () -> Unit, width: Dp, height: Dp, radius: Dp, textSize: TextUnit, tag: String,
    label: String? = null, showSymbol: Boolean = true) {
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val background = if (selected) { if (dark) MaterialTheme.colorScheme.surfaceVariant else androidx.compose.ui.graphics.Color(0xFFE4E5E9) } else Pink
    val color = if (selected) { if (dark) MaterialTheme.colorScheme.onSurfaceVariant else androidx.compose.ui.graphics.Color(0xFF969AA0) } else androidx.compose.ui.graphics.Color.White
    val interaction = remember { MutableInteractionSource() }
    Box(Modifier.width(width).height(48.dp).clickable(interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).testTag("${tag}_touch"), contentAlignment = Alignment.Center) {
        Row(Modifier.width(width).height(height).clip(RoundedCornerShape(radius)).background(background).indication(interaction, ripple(bounded = true)).testTag("${tag}_visual"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (showSymbol) {
                if (selected) Icon(Icons.Outlined.Menu, null, Modifier.size(12.dp), tint = color)
                else Text("+", color = color, fontSize = textSize, maxLines = 1)
                Spacer(Modifier.width(4.dp))
            }
            Text(label ?: if (selected) "已关注" else "关注", color = color, fontSize = textSize, maxLines = 1, softWrap = false)
        }
    }
}
@Composable
internal fun BrowseGrid(
    layout: HomeWorkLayout,
    state: LazyGridState,
    modifier: Modifier = Modifier,
    works: Boolean = true,
    content: LazyGridScope.() -> Unit,
) {
    val twoColumns = layout == HomeWorkLayout.TWO_COLUMNS
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (twoColumns) 2 else 1),
        modifier = modifier.background(
            if (works && twoColumns) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.background,
        ),
        state = state,
        contentPadding = PaddingValues(if (twoColumns) 6.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(if (twoColumns) 12.dp else 0.dp),
        content = content,
    )
}

@Composable
fun WorkCard(
    post: Post,
    app: AppViewModel,
    showMenu: Boolean = true,
    layout: HomeWorkLayout = HomeWorkLayout.TWO_COLUMNS,
    selected: Boolean? = null,
    onLongPress: (() -> Unit)? = null,
    dragHandle: @Composable () -> Unit = {},
    knownAuthor: String? = null,
    sectionStart: Boolean = false,
    onClick: () -> Unit,
) {
    var resolvedAuthor by remember(post.authorKey) { mutableStateOf(post.user) }
    val author = knownAuthor ?: resolvedAuthor
    LaunchedEffect(post.authorKey, knownAuthor) {
        if (knownAuthor != null) return@LaunchedEffect
        // Local library pages supply cached names without starting one lookup per visible row.
        runCatching { app.repo.author(post.service, post.user) }.onSuccess { resolvedAuthor = it.name.ifBlank { post.user } }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }
    val trailing: @Composable () -> Unit = {
        when {
            selected != null -> dragHandle()
            showMenu -> WorkMenuButton(post, app)
        }
    }
    if (layout == HomeWorkLayout.SIDE_COVER) {
        SideWorkCard(post, author, onClick, selected = selected, onLongPress = onLongPress, sectionStart = sectionStart, trailing = trailing)
        return
    }
    if (layout == HomeWorkLayout.LARGE_COVER) {
        val creator = remember(post.authorKey, author) { Creator(id = post.user, service = post.service, name = author) }
        val subtitle = remember(author, post.timestamp) {
            listOf(author, displayTime(post.timestamp)).filter { it.isNotBlank() }.joinToString(" · ")
        }
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).testTag("work_large_cover")) {
            Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp)) {
                WorkCover(post, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Avatar(creator, Modifier.size(36.dp))
                    Column(Modifier.weight(1f)) {
                        Text(post.title.ifBlank { "无标题" }, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        Text(subtitle, Modifier.padding(top = 4.dp), fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    trailing()
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        return
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surface).clickable(onClick = onClick)) {
        WorkCover(post, Modifier.fillMaxWidth().aspectRatio(1.37f))
        // Reserve exactly two title lines; no text can bleed into the author/footer area.
        Text(post.title.ifBlank { "无标题" }, fontSize = 14.sp, lineHeight = 21.sp, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(start = 5.dp, end = 5.dp, top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.PersonOutline, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(author, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = 3.dp))
            if (showMenu) trailing() else Spacer(Modifier.height(48.dp))
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun SideWorkCard(
    post: Post,
    byline: String,
    onClick: () -> Unit,
    selected: Boolean? = null,
    onAuthor: (() -> Unit)? = null,
    localCover: java.io.File? = null,
    onLongPress: (() -> Unit)? = null,
    endByline: String? = null,
    endBylinePadding: Dp = 0.dp,
    onCoverClick: (() -> Unit)? = null,
    sectionStart: Boolean = false,
    coverContent: (@Composable (Modifier) -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val pressColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    val interaction = when {
        selected != null -> Modifier.toggleable(selected, interactions, indication = null, role = Role.Checkbox) { onClick() }
        onLongPress != null -> Modifier.combinedClickable(
            interactions, indication = null, onClickLabel = "打开下载文件".takeIf { onCoverClick != null },
            onLongClickLabel = "批量管理", onClick = onClick, onLongClick = onLongPress,
        )
        else -> Modifier.clickable(interactions, indication = null, onClick = onClick)
    }
    val coverInteraction = if (onCoverClick != null && selected == null) {
        Modifier.combinedClickable(
            interactions, indication = null, onClickLabel = "打开作品详情",
            onLongClickLabel = "批量管理".takeIf { onLongPress != null },
            onClick = onCoverClick, onLongClick = onLongPress,
        ).semantics { contentDescription = "作品封面" }
    } else Modifier
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).testTag("work_side_cover")) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (sectionStart) 74.dp else 88.dp).clipToBounds().drawWithContent {
            drawContent()
            if (pressed) drawRect(pressColor)
        }.then(interaction)
            .padding(start = 12.dp, top = if (sectionStart) 0.dp else 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                WorkCover(post, Modifier.size(116.dp, 66.dp).then(coverInteraction), selected, localCover, coverContent)
                Column(Modifier.weight(1f)) {
                    Text(post.title.ifBlank { "无标题" }, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(byline, modifier = Modifier.weight(1f, fill = endByline != null)
                            .then(if (onAuthor != null) Modifier.quietClick(onClick = onAuthor) else Modifier),
                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (endByline != null) Text(endByline, Modifier.padding(end = endBylinePadding), fontSize = 12.sp,
                            maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            trailing()
        }
        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun WorkCover(post: Post, modifier: Modifier, selected: Boolean? = null, localCover: java.io.File? = null,
    content: (@Composable (Modifier) -> Unit)? = null) {
    Box(modifier.clip(RoundedCornerShape(5.dp))) {
        val cover = remember(post) { post.cover }
        if (content != null) content(Modifier.fillMaxSize())
        else if (localCover != null) AsyncImage(localCover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (cover == null) PawCoverPlaceholder() else PreviewImage(cover, Modifier.fillMaxSize(), scale = ContentScale.Crop)
        if (selected != null) BulkCheckMark(selected, Modifier.align(Alignment.TopStart).padding(5.dp))
    }
}
internal fun paginationLeadCount(layout: HomeWorkLayout): Int = when (layout) {
    HomeWorkLayout.TWO_COLUMNS -> 16
    HomeWorkLayout.SIDE_COVER -> 12
    HomeWorkLayout.LARGE_COVER -> 8
}

/** Warm upcoming thumbnail URLs only (never originals) with cancellation for skipped items. */
@Composable
internal fun PrefetchWorkCovers(posts: List<Post>, grid: LazyGridState, count: Int = 8, indexOffset: Int = 0) {
    val context = LocalContext.current
    val range by remember(grid) {
        derivedStateOf {
            val info = grid.layoutInfo.visibleItemsInfo
            if (info.isEmpty()) -1 to -1 else info.first().index to info.last().index
        }
    }
    val active = remember(posts) { HashMap<Int, Disposable>() }
    DisposableEffect(posts) {
        onDispose {
            active.values.forEach(Disposable::dispose)
            active.clear()
        }
    }
    LaunchedEffect(posts, range, indexOffset) {
        val (firstVisible, lastVisible) = range
        if (lastVisible < 0 || posts.isEmpty()) return@LaunchedEffect
        val minKeep = (firstVisible - indexOffset - 2).coerceAtLeast(0)
        val maxKeep = (lastVisible - indexOffset + count + 2).coerceAtMost(posts.lastIndex)
        val iterator = active.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key < minKeep || entry.key > maxKeep) {
                entry.value.dispose()
                iterator.remove()
            }
        }
        // Small debounce avoids queueing wasted downloads during rapid flings.
        kotlinx.coroutines.delay(45)
        val loader = SingletonImageLoader.get(context)
        val itemSize = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.contentType == "work" }?.size
        val start = (lastVisible - indexOffset + 1).coerceAtLeast(0)
        val end = (start + count).coerceAtMost(posts.size)
        for (i in start until end) {
            if (i in active) continue
            val url = posts[i].cover?.thumbnail ?: continue
            val builder = ImageRequest.Builder(context).data(url)
            if (itemSize != null && itemSize.width > 0 && itemSize.height > 0) {
                builder.size(itemSize.width, minOf(itemSize.height, itemSize.width))
            }
            active[i] = loader.enqueue(builder.build())
        }
    }
}

@Composable
private fun PawCoverPlaceholder() {
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF303034)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawCircle(androidx.compose.ui.graphics.Color(0xFFCAA09B).copy(alpha = .08f), size.minDimension * .44f, androidx.compose.ui.geometry.Offset(size.width * .8f, size.height * .85f))
            drawCircle(androidx.compose.ui.graphics.Color(0xFFCAA09B).copy(alpha = .06f), size.minDimension * .32f, androidx.compose.ui.geometry.Offset(size.width * .15f, size.height * .12f))
        }
        Image(painterResource(R.drawable.paw_logo), "爪印封面", Modifier.fillMaxHeight(.48f).aspectRatio(1f))
    }
}
private val timeFormatter = java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(java.time.ZoneId.systemDefault())
fun displayTime(time: Long): String = if (time <= 0) "" else timeFormatter.format(java.time.Instant.ofEpochMilli(time))
