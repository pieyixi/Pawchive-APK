package pw.pawchive.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import pw.pawchive.data.FavoriteEntry
import pw.pawchive.data.DefaultFavoriteFolder
import pw.pawchive.data.HomeWorkLayout
import pw.pawchive.data.Post
import java.text.Normalizer
import java.util.Locale

@Composable
internal fun FavoritesScreen(
    app: AppViewModel,
    folderId: String?,
    initialManaging: Boolean,
    onBack: () -> Unit,
    openFolder: (String, Boolean) -> Unit,
    openPost: (Post) -> Unit,
) {
    val account by app.account.collectAsStateWithLifecycle()
    val library by app.favoriteLibrary.collectAsStateWithLifecycle()
    val owner = account.owner
    val ready = !account.restoring && owner == library.owner
    LaunchedEffect(owner, account.restoring) {
        if (!account.restoring && folderId == null) app.action("sync:favorite") { app.repo.syncFavorites() }
    }
    val folder = library.folders.firstOrNull { it.id == folderId }
    val works = remember(library.entries, ready, folderId) {
        if (!ready) emptyList() else library.entries.filter { folderId == null || it.folderId == folderId }
    }
    var query by rememberSaveable(owner, folderId) { mutableStateOf("") }
    var searching by rememberSaveable(owner, folderId) { mutableStateOf(false) }
    var managing by rememberSaveable(owner, folderId) { mutableStateOf(initialManaging && folderId != null) }
    var selections by rememberSaveable(owner, folderId) { mutableStateOf(arrayListOf<String>()) }
    val selectable = remember(works, library.folders, folderId) {
        if (folderId == null) library.folders.map { it.id }.filterNot { it == DefaultFavoriteFolder }.toSet()
        else works.map { it.post.key }.toSet()
    }
    val selected = remember(selections, selectable) { selections.toSet().intersect(selectable) }
    var pickMoveFolder by rememberSaveable(owner, folderId) { mutableStateOf(false) }
    var creating by rememberSaveable(owner) { mutableStateOf(false) }
    var renamingId by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var removing by rememberSaveable(owner, folderId) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        keyboard?.hide()
        focus.clearFocus()
        query = ""
        searching = false
    }
    fun back() {
        when {
            managing && !initialManaging -> { managing = false; selections = arrayListOf() }
            searching -> closeSearch()
            else -> onBack()
        }
    }
    BackHandler(searching || managing && !initialManaging, onBack = ::back)
    fun select(key: String) {
        if (!managing) {
            closeSearch()
            managing = true
        }
        selections = ArrayList(if (key in selected) selected - key else selected + key)
    }

    val authorPosts = remember(works) { works.map(FavoriteEntry::post).distinctBy(Post::authorKey) }
    val lookingUpNames = searching && query.isNotBlank()
    var authorNames by remember(owner, authorPosts) { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(owner, authorPosts, lookingUpNames) {
        val known = app.repo.favoriteAuthorNames(authorPosts.map(Post::authorKey))
        authorNames = known
        if (lookingUpNames) coroutineScope {
            authorPosts.filterNot { it.authorKey in known }.chunked(12).forEach { batch ->
                val resolved = batch.map { work ->
                    async {
                        try {
                            work.authorKey to app.repo.author(work.service, work.user).name
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
                authorNames = authorNames + resolved
            }
        }
    }
    val matching = remember(works, authorNames, query) {
        if (query.isBlank()) works else works.filter { favoriteMatches(query, it.post, authorNames[it.post.authorKey]) }
    }

    Page(folder?.name ?: "我的收藏", ::back, actions = {
        if (ready && !managing) {
            IconButton(onClick = { if (searching) closeSearch() else searching = true }) { Icon(Icons.Outlined.Search, "搜索收藏") }
            if (folderId == null) IconButton(onClick = { closeSearch(); creating = true }) {
                Icon(Icons.Outlined.Add, "创建收藏夹")
            } else BulkManageButton { closeSearch(); managing = true }
        }
    }) {
        if (!ready) {
            StatusContent(true)
        } else {
            if (searching) {
                ListSearchField(query, { query = it }, "搜索收藏", "favorites_search_input")
            }
            if (folderId == null && !searching) {
                val counts = remember(library.entries) { library.entries.groupingBy { it.folderId }.eachCount() }
                LazyColumn(Modifier.weight(1f)) {
                    items(library.folders, key = { it.id }) { item ->
                        val custom = item.id != DefaultFavoriteFolder
                        val interaction = if (managing) {
                            Modifier.toggleable(item.id in selected, enabled = custom, role = Role.Checkbox) { select(item.id) }
                        } else Modifier.combinedClickable(
                            onLongClickLabel = "选择收藏夹",
                            onLongClick = if (custom) ({ select(item.id) }) else null,
                            onClick = { openFolder(item.id, false) },
                        )
                        Row(Modifier.fillMaxWidth().heightIn(min = 70.dp).then(interaction).padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.Folder, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(item.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${counts[item.id] ?: 0} 个作品", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (managing) {
                                if (custom) BulkCheckMark(item.id in selected)
                            } else Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            } else {
                FavoriteWorkList(
                    app, matching, managing, selected, Modifier.weight(1f),
                    emptyMessage = if (query.isBlank()) "收藏夹还没有作品" else "没有匹配的收藏",
                    onOpen = openPost,
                    onSelect = ::select,
                    onLongPress = if (folderId != null) ::select else null,
                    onOrder = { if (folderId != null) app.reorderFavorites(owner, folderId, it) },
                )
            }
            if (managing) {
                BulkSelectionBar(selectable.isNotEmpty() && selected.size == selectable.size, selectable.isNotEmpty(),
                    { selections = if (it) ArrayList(selectable) else arrayListOf() }) {
                    if (folderId == null) {
                        TextButton(onClick = { renamingId = selected.singleOrNull() }, enabled = selected.size == 1) {
                            Text("重命名")
                        }
                        TextButton(onClick = { removing = true }, enabled = selected.isNotEmpty()) { Text("删除收藏夹") }
                    } else {
                        TextButton(onClick = { removing = true }, enabled = selected.isNotEmpty()) { Text("取消收藏") }
                        TextButton(onClick = { pickMoveFolder = true }, enabled = selected.isNotEmpty()) { Text("移动到") }
                    }
                }
            }
        }
    }
    if (ready && creating) FavoriteFolderNameDialog(app, owner, dismiss = { creating = false }) {
        creating = false
        openFolder(it.id, false)
    }
    if (ready && folderId == null && renamingId != null) {
        library.folders.firstOrNull { it.id == renamingId }?.let { selectedFolder ->
            FavoriteFolderNameDialog(app, owner, dismiss = { renamingId = null }, folder = selectedFolder) {
                renamingId = null
            }
        }
    }
    if (ready && pickMoveFolder && folderId != null) FavoriteDestinationSheet("移动到收藏夹", app, library, excluded = folderId, allowCreate = true,
        dismiss = { pickMoveFolder = false }, select = {
            app.moveFavorites(owner, folderId, it.id, selected)
            selections = arrayListOf()
        })
    if (ready && removing && folderId == null) PawConfirmationDialog("删除所选收藏夹？", "删除", { removing = false }, {
        removing = false
        app.action("remove-favorite-folders") { app.repo.deleteFavoriteFolders(owner, selected) }
        selections = arrayListOf()
        managing = false
    }) { Text("其中的作品会移入默认收藏夹。") }
    if (ready && removing && folderId != null) PawConfirmationDialog("取消收藏所选作品？", "取消收藏", { removing = false }, {
        removing = false
        app.removeFavorites(owner, works.filter { it.post.key in selected }.map(FavoriteEntry::post))
        selections = arrayListOf()
    }, cancelLabel = "保留收藏")
}

private fun normalizedFavoriteText(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

internal fun favoriteMatches(query: String, post: Post, authorName: String?): Boolean {
    val tokens = Normalizer.normalize(query, Normalizer.Form.NFKC).split(Regex("\\s+"))
        .map(::normalizedFavoriteText).filter(String::isNotBlank)
    val title = normalizedFavoriteText(post.title)
    val author = normalizedFavoriteText(authorName.orEmpty() + " " + post.user)
    return tokens.all { token -> token in title || token in author || approximateFavoriteMatch(title, token) || approximateFavoriteMatch(author, token) }
}

private fun approximateFavoriteMatch(text: String, query: String): Boolean {
    if (query.length < 3) return false
    return text.indices.any { start ->
        if (text[start] != query.first()) return@any false
        var index = start
        for (character in query.drop(1)) {
            val next = text.indexOf(character, startIndex = index + 1)
            if (next < 0 || next - start >= query.length + 3) return@any false
            index = next
        }
        true
    }
}

@Composable
private fun FavoriteWorkList(
    app: AppViewModel,
    entries: List<FavoriteEntry>,
    managing: Boolean,
    selected: Set<String>,
    modifier: Modifier,
    emptyMessage: String,
    onOpen: (Post) -> Unit,
    onSelect: (String) -> Unit,
    onLongPress: ((String) -> Unit)?,
    onOrder: (List<String>) -> Unit,
) {
    val listState = rememberLazyListState()
    val keys = remember(entries) { entries.map { it.post.key } }
    val byId = remember(entries) { entries.associateBy { it.post.key } }
    var order by remember { mutableStateOf<List<String>?>(null) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    val displayed = order ?: keys
    val displayedNow by rememberUpdatedState(displayed)
    val keysNow by rememberUpdatedState(keys)
    val orderCallback by rememberUpdatedState(onOrder)
    LaunchedEffect(keys) { if (dragged == null) order = null }

    fun moveAcross(direction: Float) {
        val key = dragged ?: return
        val working = order ?: return
        val from = working.indexOf(key)
        if (from < 0) return
        val candidates = listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
            val itemKey = item.key as? String ?: return@mapNotNull null
            val index = working.indexOf(itemKey)
            val center = item.offset + item.size / 2f
            index.takeIf { it >= 0 && (direction > 0 && it > from && fingerY > center || direction < 0 && it < from && fingerY < center) }
        }
        val target = (if (direction > 0) candidates.maxOrNull() else candidates.minOrNull()) ?: return
        if (minOf(from, target) <= listState.firstVisibleItemIndex) {
            // A stable key would otherwise pull the viewport along with the row being moved.
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        order = working.toMutableList().apply { add(target, removeAt(from)) }
    }

    val edge = with(LocalDensity.current) { 54.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 11.dp.toPx() }
    LaunchedEffect(dragged) {
        while (dragged != null) {
            withFrameNanos { }
            val info = listState.layoutInfo
            val start = info.viewportStartOffset + edge
            val end = info.viewportEndOffset - edge
            val step = when {
                fingerY < start -> -((start - fingerY) / edge).coerceAtMost(1f) * maxStep
                fingerY > end -> ((fingerY - end) / edge).coerceAtMost(1f) * maxStep
                else -> 0f
            }
            if (step != 0f && listState.scrollBy(step) != 0f) moveAcross(step)
        }
    }

    val handleWidth = 48.dp
    val handleWidthPx = with(LocalDensity.current) { handleWidth.toPx() }
    LazyColumn(modifier.fillMaxWidth().testTag("favorite_work_list").pointerInput(managing, handleWidthPx) {
        if (!managing) return@pointerInput
        // Keep the pointer on the list as rows exchange places under the finger.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x < size.width - handleWidthPx) return@awaitEachGesture
            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.y >= it.offset && down.position.y < it.offset + it.size
            } ?: return@awaitEachGesture
            val key = row.key as? String ?: return@awaitEachGesture
            val center = row.offset + row.size / 2f
            val grabOffset = down.position.y - center
            var committed = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if (!change.pressed) {
                        if (dragged != null) {
                            change.consume()
                            order?.takeIf { it != keysNow }?.let(orderCallback)
                            committed = true
                        }
                        break
                    }
                    val y = change.position.y
                    if (dragged == null) {
                        val distance = change.position - down.position
                        if (kotlin.math.abs(distance.y) <= viewConfiguration.touchSlop) continue
                        if (kotlin.math.abs(distance.x) > kotlin.math.abs(distance.y)) break
                        order = displayedNow
                        fingerY = center
                        dragged = key
                    }
                    change.consume()
                    val previousY = fingerY
                    fingerY = y - grabOffset
                    moveAcross(fingerY - previousY)
                }
            } finally {
                if (dragged != null) {
                    if (!committed) order = null
                    dragged = null
                }
            }
        }
    }, state = listState) {
        if (keys.isEmpty()) item { StatusContent(false, emptyMessage) }
        items(displayed.mapNotNull(byId::get), key = { it.post.key }) { entry ->
            val post = entry.post
            val key = post.key
            val active = dragged == key
            val position = displayed.indexOf(key)
            fun moveOne(offset: Int): Boolean {
                val target = position + offset
                if (target !in displayed.indices) return false
                val changed = displayed.toMutableList().apply { add(target, removeAt(position)) }
                order = changed
                orderCallback(changed)
                return true
            }
            Column(
                Modifier.fillMaxWidth().then(if (active) Modifier.zIndex(1f).graphicsLayer {
                    val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
                    translationY = if (row == null) 0f else fingerY - row.offset - row.size / 2f
                } else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                WorkCard(post, app, layout = HomeWorkLayout.SIDE_COVER, selected = (key in selected).takeIf { managing },
                    onLongPress = onLongPress?.let { action -> { action(key) } },
                    dragHandle = {
                    Box(Modifier.size(handleWidth).semantics {
                        customActions = buildList {
                            if (position > 0) add(CustomAccessibilityAction("上移") { moveOne(-1) })
                            if (position < displayed.lastIndex) add(CustomAccessibilityAction("下移") { moveOne(1) })
                        }
                    }.testTag("favorite_drag_handle"), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.DragHandle, "拖动排序", Modifier.size(21.dp), tint = MaterialTheme.colorScheme.outline)
                    }
                }) { if (managing) onSelect(key) else onOpen(post) }
            }
        }
    }
}
