package pw.pawchive.app

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.*
import androidx.core.text.HtmlCompat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import pw.pawchive.media.reader.ImageDownloadSheet
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import pw.pawchive.data.*
import pw.pawchive.media.PreviewImage
import pw.pawchive.media.ReferenceVideo

@Composable
fun DetailScreen(vm: DetailViewModel, app: AppViewModel, onBack: () -> Unit, onAuthor: () -> Unit, onImage: (Int) -> Unit, onVideo: (Int) -> Unit, onFiles: () -> Unit, onHome: () -> Unit = onBack,
    downloadFiles: (Post, List<RemoteFile>, Boolean) -> Unit = { _, _, _ -> onFiles() },
    videoUri: (RemoteFile) -> String = {it.original}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val post = state.post
    if (post == null) {
        StatusContent(state.error == null, state.error) { vm.load(force = true) }
        return
    }
    var pickFolder by rememberSaveable(vm.id) { mutableStateOf(false) }
    if (pickFolder) WorkFavoriteSheet(app, post) { pickFolder = false }
    val authorKey = state.creator?.key ?: post.authorKey
    val followed by remember(app, authorKey) {
        app.follows.map { list -> list.any { it.key == authorKey } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(app.follows.value.any { it.key == authorKey })
    val media = remember(post) {
        val all = post.files
        val imgs = all.filter { it.isImage }
        val vids = all.filter { it.isVideo }
        val others = all.filterNot { it.isImage || it.isVideo }
        Triple(imgs, vids, others)
    }
    WorkDetail(post, media.first, media.second, onBack, onImage, onVideo, onHome, videoUri,
        sourceLink = "$SITE/${post.service}/user/${post.user}/post/${post.id}", onLater = { app.later(post) }, onFiles = onFiles,
        info = {
            DetailInfo(post, state.creator, followed, onAuthor, { state.creator?.let(app::follow) })
            if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Pink, trackColor = Color.Transparent)
            if (state.error != null) StatusContent(false, state.error) { vm.load(force = true) }
        },
        actions = {
            val later by remember(app, post.key) {
                app.later.map { list -> list.any { it.key == post.key } }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(app.later.value.any { it.key == post.key })
            val favorite by remember(app, post.key) {
                app.favoriteLibrary.map { it.folderOf(post.key) != null }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(false)
            DetailActions(media.first, media.second, media.third, post.key, later, favorite,
                { app.later(post) }, { pickFolder = true }) { files, original -> downloadFiles(post, files, original) }
        })
}

@Composable
internal fun WorkDetail(
    post: Post, images: List<RemoteFile>, videos: List<RemoteFile>, onBack: () -> Unit, onImage: (Int) -> Unit,
    onVideo: (Int) -> Unit, onHome: () -> Unit, videoUri: (RemoteFile) -> String,
    sourceLink: String = "", privateMedia: Boolean = false, onLater: () -> Unit = {}, onFiles: () -> Unit = {},
    preview: DetailPreview = RemoteDetailPreview, info: @Composable ColumnScope.() -> Unit,
    toolbarActions: @Composable RowScope.() -> Unit = {}, actions: (@Composable RowScope.() -> Unit)? = null,
) {
    var video by rememberSaveable(post.key) { mutableIntStateOf(-1) }
    var expanded by rememberSaveable(post.key) { mutableStateOf(false) }
    var origin by remember { mutableStateOf<Rect?>(null) }
    var videoTabBounds by remember { mutableStateOf(Rect.Zero) }
    var rootTop by remember { mutableFloatStateOf(0f) }
    var slotBounds by remember { mutableStateOf(Rect.Zero) }
    var closingOrigin by remember { mutableStateOf<Rect?>(null) }
    var closingProgress by remember { mutableFloatStateOf(1f) }
    val progress = remember { Animatable(if(expanded) 1f else 0f) }
    var selectedPoster by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val moving by remember { derivedStateOf { video >= 0 && (progress.value < 1f || !expanded) } }
    fun collapsePreview() {
        if (!expanded) return
        closingProgress = progress.value.coerceAtLeast(.0001f)
        closingOrigin = interpolateRect(origin ?: slotBounds, slotBounds, progress.value)
        expanded = false
    }
    BackHandler(video >= 0) { collapsePreview() }
    LaunchedEffect(expanded, video) {
        if (video >= 0) {
            // Mount the destination once before moving the already decoded poster.
            withFrameNanos { }
            progress.animateTo(if (expanded) 1f else 0f, tween(260, easing = FastOutSlowInEasing))
            if (!expanded) { video = -1; origin = null; selectedPoster = null }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { rootTop = it.boundsInRoot().top }) {
        val playerHeight = (maxWidth * 9f / 16f).coerceAtLeast(200.dp)
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Box(Modifier.fillMaxWidth().height(playerHeight).testTag("detail_top_slot").onGloballyPositioned {slotBounds=it.boundsInRoot()}) {
                // Geometry never changes: gallery tabs keep the same Y throughout entry and exit.
                Column(Modifier.fillMaxSize().then(if (video >= 0 && !moving) Modifier.clearAndSetSemantics {} else Modifier)
                    .graphicsLayer { alpha = if (video >= 0 && !moving) 0f else 1f }
                    .verticalScroll(rememberScrollState())) {
                    DetailToolbar({ if(video >= 0) collapsePreview() else onBack() }, toolbarActions)
                    Column(Modifier.padding(horizontal=12.dp,vertical=8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = info)
                }

            }
            DetailMediaLayout(images, videos, onImage, onVideo, Modifier.weight(1f),
                onVideoOrigin = { index, bounds, bitmap ->
                    selectedPoster = bitmap; origin = bounds
                    video = index; expanded = true
                },
                onVideoTabBounds = { videoTabBounds = it }, preview = preview, hasHeader = false)
            if (actions != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp).heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
        videos.getOrNull(video)?.let { file -> key(file.path) {
            // One live composition carries the poster AND controls from the first frame.
            // Uniform layer transforms avoid resizing the surface or handing off a snapshot.
            ReferenceVideo(file, post.title, { collapsePreview() }, onHome,
                Modifier.fillMaxWidth().height(playerHeight).graphicsLayer {
                    val p = progress.value.coerceIn(0f,1f)
                    val fraction = if(expanded) p else (p/closingProgress).coerceIn(0f,1f)
                    val destination = slotBounds.takeIf {it!=Rect.Zero} ?: Rect(0f,rootTop,size.width,rootTop+size.height)
                    val start = if(expanded) origin ?: destination else videoTabBounds.takeIf {it!=Rect.Zero}?.let {Rect(it.center,it.center)} ?: destination
                    val end = if(expanded) destination else closingOrigin ?: destination
                    val frame = interpolateRect(start,end,fraction)
                    val scale = (frame.width/size.width).coerceAtLeast(.0001f)
                    transformOrigin=androidx.compose.ui.graphics.TransformOrigin(0f,0f)
                    scaleX=scale;scaleY=scale
                    translationX=frame.left
                    translationY=frame.top-rootTop+(frame.height-size.height*scale)/2
                    alpha=if(expanded) 1f else fraction
                    shape=RoundedCornerShape(3.dp*(1-p));clip=true
                },
                mediaUri=videoUri(file),onLater=onLater,onDownload=onFiles,sourceLink=sourceLink,
                onPreviewBack={collapsePreview()},suspended=!expanded,previewBitmap=selectedPoster, privateMedia=privateMedia)
        } }

    }
}

private enum class DownloadKind(val label: String, val unit: String) {
    Images("图片", "张"), Videos("视频", "个"), Attachments("附件", "个")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RowScope.DetailActions(
    images: List<RemoteFile>, videos: List<RemoteFile>, attachments: List<RemoteFile>, postKey: String,
    later: Boolean, favorite: Boolean, onLater: () -> Unit, onFavorite: () -> Unit,
    download: (List<RemoteFile>, Boolean) -> Unit,
) {
    val groups = remember(images, videos, attachments) {
        mapOf(DownloadKind.Images to images, DownloadKind.Videos to videos, DownloadKind.Attachments to attachments)
            .filterValues { it.isNotEmpty() }
    }
    var open by rememberSaveable(postKey) { mutableStateOf(false) }
    var kind by rememberSaveable(postKey) { mutableStateOf<DownloadKind?>(null) }
    val gray = MaterialTheme.colorScheme.onSurfaceVariant
    Text(groups.entries.joinToString(" · ") { (type, files) -> "${files.size}${type.unit}${type.label}" },
        Modifier.weight(1f), color = gray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Box(Modifier.size(48.dp).quietClick(onClick = onLater), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.WatchLater, if (later) "移出稍后再看" else "稍后再看", Modifier.size(23.dp), if (later) Pink else gray)
    }
    Box(Modifier.size(48.dp).quietClick(onClick = onFavorite), contentAlignment = Alignment.Center) {
        Icon(if (favorite) Icons.Filled.Star else Icons.Outlined.StarOutline, if (favorite) "已收藏" else "收藏",
            Modifier.size(24.dp), if (favorite) Color(0xFFE6A700) else gray)
    }
    Box(Modifier.size(48.dp).quietClick(groups.isNotEmpty()) {
        kind = groups.keys.singleOrNull()
        open = true
    }, contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.SaveAlt, "下载", Modifier.size(22.dp), if (groups.isEmpty()) gray.copy(alpha = .35f) else gray)
    }
    if (!open) return
    val dismiss = { open = false }
    val files = groups[kind]
    if (files != null && kind == DownloadKind.Images) {
        ImageDownloadSheet(files, dismiss, download)
    } else FavoriteBottomSheet(dismiss) {
        FavoriteSheetGroup(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            if (files == null) {
                groups.keys.forEachIndexed { index, type ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val icon = when (type) {
                        DownloadKind.Images -> Icons.Outlined.Image
                        DownloadKind.Videos -> Icons.Outlined.VideoFile
                        DownloadKind.Attachments -> Icons.Outlined.FolderZip
                    }
                    FavoriteSheetAction("下载${type.label}", icon) { kind = type }
                }
            } else {
                DownloadFileList(files, Modifier.heightIn(max = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * .7f)) {
                    download(listOf(it), true)
                }
            }
        }
    }
}

private fun interpolateRect(start:Rect,end:Rect,fraction:Float)=Rect(
    start.left+(end.left-start.left)*fraction,start.top+(end.top-start.top)*fraction,
    start.right+(end.right-start.right)*fraction,start.bottom+(end.bottom-start.bottom)*fraction)

@Composable private fun DetailToolbar(onBack: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, "返回") }
        Text("作品详情", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        actions()
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable private fun DetailInfo(post: Post, creator: Creator?, followed: Boolean, onAuthor: () -> Unit, onFollow: () -> Unit) {
    DetailTitle(post.title.ifBlank { "无标题" })
    DetailByline(creator?.name ?: post.user, "${post.service} · ${displayTime(post.timestamp)}", onAuthor,
        avatar = { Avatar(creator, it) }) {
        if (creator != null) DetailFollowButton(followed, onFollow)
    }
    if (post.content.isNotBlank()) FoldedContent(post.content)
}

@Composable
internal fun DetailByline(name: String, subtitle: String, onAuthor: (() -> Unit)? = null,
    nameLabel: String? = null, avatar: @Composable (Modifier) -> Unit, action: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).then(if (onAuthor != null) Modifier.clickable(onClick = onAuthor) else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            avatar(Modifier.size(42.dp))
            Column(Modifier.padding(start = 10.dp)) {
                if (nameLabel == null) Text(name, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f, fill = false), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(with(LocalDensity.current) { 14.sp.toDp() }))
                    Text(nameLabel, fontSize = 12.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        action()
    }
}

internal typealias DetailPreview = @Composable (RemoteFile, Boolean, String, (android.graphics.Bitmap) -> Unit) -> Unit

private val RemoteDetailPreview: DetailPreview = { file, _, label, decoded ->
    PreviewImage(file, Modifier.fillMaxSize(), label, onBitmap = decoded)
}

@Composable
internal fun DetailMediaLayout(post: Post, onImage: (Int) -> Unit, onVideo: (Int) -> Unit, header: LazyListScope.() -> Unit = {}) {
    DetailMediaLayout(post.images, post.videos, onImage, onVideo, header = header)
}

/** Shared collapsing header, sticky media tabs and independently saved lazy grids. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DetailMediaLayout(images: List<RemoteFile>, videos: List<RemoteFile>, onImage: (Int) -> Unit, onVideo: (Int) -> Unit,
    modifier: Modifier = Modifier, onVideoOrigin: ((Int, Rect, android.graphics.Bitmap?) -> Unit)? = null,
    onVideoTabBounds:(Rect)->Unit={}, preview: DetailPreview = RemoteDetailPreview, hasHeader: Boolean = true, header: LazyListScope.() -> Unit = {}) {
    val pager = rememberPagerState(initialPage = if (images.isEmpty() && videos.isNotEmpty()) 1 else 0, pageCount = { 2 })
    val tabs: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background), verticalAlignment = Alignment.CenterVertically) {
            PagerTabStrip(listOf("图片", "视频"), pager, tabWidth = 64.dp, onTabBounds = { index, bounds -> if (index == 1) onVideoTabBounds(bounds) })
            Spacer(Modifier.weight(1f))
            Text(if (pager.currentPage == 0) "${images.size} 张" else "${videos.size} 个", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    @Composable
    fun MediaPager(pagerModifier: Modifier, scrollConnection: NestedScrollConnection? = null) {
        HorizontalPager(state = pager, modifier = pagerModifier.let { if (scrollConnection != null) it.nestedScroll(scrollConnection) else it }.testTag("detail_media_pager"), key = { it }) { page ->
            val files = if (page == 0) images else videos
            LazyVerticalGrid(GridCells.Fixed(3), state = rememberLazyGridState(), modifier = Modifier.fillMaxSize().testTag("detail_media_grid_$page"),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(files, key = { _, file -> file.path }, contentType = { _, _ -> page }) { index, file ->
                    var bounds by remember { mutableStateOf(Rect.Zero) }
                    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
                    Column(Modifier.fillMaxWidth().clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { if (page == 0) onImage(index) else if (onVideoOrigin != null) onVideoOrigin(index, bounds, bitmap) else onVideo(index) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3)
                            .then(if (page == 1) Modifier.onGloballyPositioned { bounds = it.boundsInRoot() } else Modifier)
                            .clip(RoundedCornerShape(3.dp))) {
                            preview(file, page == 1, "${if (page == 0) "图片" else "视频"} ${index + 1}") { if (page == 1) bitmap = it }
                            if (page == 1) Icon(Icons.Outlined.PlayCircle, null, Modifier.size(28.dp).align(Alignment.Center), tint = Color.White)
                        }
                        Text("${index + 1}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
    if (!hasHeader) {
        // Skip nested BoxWithConstraints + LazyColumn + stickyHeader when WorkDetail owns the fixed top slot.
        Column(modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            tabs()
            MediaPager(Modifier.fillMaxWidth().weight(1f))
        }
        return
    }
    val outer = rememberLazyListState()
    val collapseHeader = remember(outer) { object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0) Offset(0f, -outer.dispatchRawDelta(-available.y)) else Offset.Zero
    } }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 51dp tabs + 24dp content padding + 14dp item gap; the pager has finite bounds.
        val pagerHeight = (maxHeight - 89.dp).coerceAtLeast(100.dp)
        LazyColumn(state = outer, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            header()
            stickyHeader(key = "media_tabs") { tabs() }
            item(key = "media_pages") { MediaPager(Modifier.fillMaxWidth().height(pagerHeight), collapseHeader) }
        }
    }
}

@Composable
private fun FoldedContent(html: String) {
    val linkColor = MaterialTheme.colorScheme.primary
    val plain = remember(html) { '<' !in html && '&' !in html }
    val annotated by produceState<AnnotatedString?>(
        initialValue = if (plain) AnnotatedString(html.trimEnd()) else null,
        html,
        linkColor,
    ) {
        if (plain) {
            value = AnnotatedString(html.trimEnd())
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val document = Jsoup.parseBodyFragment(html)
            document.select("script,style,iframe,object,embed,img,video,audio").remove()
            val spanned = HtmlCompat.fromHtml(document.body().html(), HtmlCompat.FROM_HTML_MODE_COMPACT) as Spanned
            buildAnnotatedString {
                append(spanned.toString().trimEnd())
                spanned.getSpans(0, spanned.length, URLSpan::class.java).forEach { span ->
                    val start = spanned.getSpanStart(span).coerceIn(0, length); val end = spanned.getSpanEnd(span).coerceIn(start, length)
                    if (span.url.startsWith("https://") || span.url.startsWith("http://")) addLink(LinkAnnotation.Url(span.url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))), start, end)
                }
                spanned.getSpans(0, spanned.length, StyleSpan::class.java).forEach { span -> if (span.style == Typeface.BOLD) {
                    val start = spanned.getSpanStart(span).coerceIn(0, length); val end = spanned.getSpanEnd(span).coerceIn(start, length)
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
                } }
            }
        }
    }
    annotated?.let { DetailBody(it) }
}

@Composable
internal fun DetailTitle(title: String) =
    ExpandableText(AnnotatedString(title), "detail_title", 19.sp, 27.sp, FontWeight.SemiBold, selectablePreview = true)

@Composable
internal fun DetailBody(text: AnnotatedString) = ExpandableText(text, "detail_content", 14.sp, 22.sp, maxLines = 2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ExpandableText(text:AnnotatedString,tag:String,fontSize:TextUnit,lineHeight:TextUnit,weight:FontWeight?=null,selectablePreview:Boolean=false,maxLines:Int=1) {
    var overflows by remember(text) {mutableStateOf(false)}
    var expanded by rememberSaveable(text.hashCode()) {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=if(maxLines==1) Alignment.CenterVertically else Alignment.Bottom) {
        val preview: @Composable () -> Unit = {
            Text(text,Modifier.fillMaxWidth().testTag("${tag}_line"),fontSize=fontSize,lineHeight=lineHeight,fontWeight=weight,
                maxLines=maxLines,overflow=TextOverflow.Ellipsis,onTextLayout={overflows=it.hasVisualOverflow})
        }
        if (selectablePreview) {
            SelectionContainer(Modifier.weight(1f).filterTextContextMenuComponents { it.key == TextContextMenuKeys.CopyKey }, content = preview)
        } else Box(Modifier.weight(1f)) { preview() }
        if(overflows) Text("展开",Modifier.padding(start=8.dp).heightIn(min=24.dp).testTag("${tag}_expand").clickable {expanded=true},
            color=Pink,fontSize=14.sp,lineHeight=24.sp)
    }
    if(expanded) ExpandedContentSheet(onDismiss = { expanded = false }) {
        SelectionContainer(Modifier.filterTextContextMenuComponents {it.key==TextContextMenuKeys.CopyKey}) {
            Text(text,Modifier.testTag("${tag}_full"),fontSize=fontSize,lineHeight=lineHeight,fontWeight=weight)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpandedContentSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(max = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * .75f)
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp), content = content)
    }
}

@Composable
fun FilesScreen(post: Post, download: (RemoteFile) -> Unit) {
    val files = post.files.filterNot { it.isImage }
    DownloadFileList(files, Modifier.fillMaxSize(), download)
}

@Composable
private fun DownloadFileList(files: List<RemoteFile>, modifier: Modifier, download: (RemoteFile) -> Unit) {
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
        if (files.isEmpty()) item { StatusContent(false, "没有可下载的附件") }
        items(files, key = { it.path }) { file ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (file.isVideo) PreviewImage(file, Modifier.padding(end = 12.dp).size(86.dp, 50.dp))
                else Icon(Icons.Outlined.FolderZip, null, Modifier.padding(end = 12.dp))
                Text(file.name.ifBlank { file.path.substringAfterLast('/') }, fontSize = 14.sp, modifier = Modifier.weight(1f), overflow = TextOverflow.Ellipsis, maxLines = 3)
                TextButton(onClick = { download(file) }) { Text("下载") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
