package pw.pawchive.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
    val focusOnSearchOpen = remember(owner, folderId) { mutableStateOf(false) }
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
    var deleting by remember(owner, folderId) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        keyboard?.hide()
        focus.clearFocus()
        query = ""
        searching = false
    }
    fun back() {
        if (deleting) return
        when {
            managing && !initialManaging -> { managing = false; selections = arrayListOf() }
            searching -> closeSearch()
            else -> onBack()
        }
    }
    BackHandler(searching || managing && !initialManaging, onBack = ::back)
    fun select(key: String) {
        if (deleting) return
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
    val matching by produceState(works, works, authorNames, query) {
        value = if (query.isBlank()) works else withContext(Dispatchers.Default) {
            val tokens = favoriteQueryTokens(query)
            if (tokens.isEmpty()) works else works.filter {
                favoriteMatchesTokens(tokens, it.post, authorNames[it.post.authorKey])
            }
        }
    }

    Page(folder?.name ?: "我的收藏", ::back, actions = {
        if (ready && !managing) {
            IconButton(onClick = {
                if (searching) closeSearch() else {
                    focusOnSearchOpen.value = true
                    searching = true
                }
            }) { Icon(Icons.Outlined.Search, "搜索收藏") }
            if (folderId == null) IconButton(onClick = { closeSearch(); creating = true }) {
                Icon(Icons.Outlined.Add, "创建收藏夹")
            } else BulkManageButton { closeSearch(); managing = true }
        }
    }) {
        if (!ready) {
            StatusContent(true)
        } else {
            if (searching) {
                ListSearchField(query, { query = it }, "搜索收藏", "favorites_search_input", focusOnSearchOpen)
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
                    onOpen = {
                        app.repo.seedPostPreview(it)
                        openPost(it)
                    },
                    onSelect = ::select,
                    onLongPress = if (folderId != null) ::select else null,
                    onOrder = { if (folderId != null) app.reorderFavorites(owner, folderId, it) },
                )
            }
            if (managing) {
                BulkSelectionBar(selectable.isNotEmpty() && selected.size == selectable.size, selectable.isNotEmpty() && !deleting,
                    { selections = if (it) ArrayList(selectable) else arrayListOf() }) {
                    if (folderId == null) {
                        TextButton(onClick = { renamingId = selected.singleOrNull() }, enabled = selected.size == 1 && !deleting) {
                            Text("重命名")
                        }
                        TextButton(onClick = { removing = true }, enabled = selected.isNotEmpty() && !deleting) { Text("删除收藏夹") }
                    } else {
                        TextButton(onClick = { removing = true }, enabled = selected.isNotEmpty() && !deleting) { Text("取消收藏") }
                        TextButton(onClick = { pickMoveFolder = true }, enabled = selected.isNotEmpty() && !deleting) { Text("移动到") }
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
    fun removeSelected() {
        removing = false
        deleting = true
        app.action {
            try {
                if (folderId == null) app.repo.deleteFavoriteFolders(owner, selected)
                else app.removeFavorites(owner, works.filter { it.post.key in selected }.map(FavoriteEntry::post))
                selections = arrayListOf()
                managing = false
            } finally { deleting = false }
        }
    }
    if (ready && removing && folderId == null) {
        PawConfirmationDialog("删除所选收藏夹？", "删除", { removing = false }, ::removeSelected) {
            Text("其中的作品会移入默认收藏夹。")
        }
    }
    if (ready && removing && folderId != null) {
        PawConfirmationDialog("取消收藏所选作品？", "取消收藏", { removing = false }, ::removeSelected, cancelLabel = "保留收藏")
    }
}

private fun normalizedFavoriteText(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

internal fun favoriteQueryTokens(query: String): List<String> =
    Normalizer.normalize(query, Normalizer.Form.NFKC).split(Regex("\\s+"))
        .map(::normalizedFavoriteText).filter(String::isNotBlank)

internal fun favoriteMatchesTokens(tokens: List<String>, post: Post, authorName: String?): Boolean {
    val title = normalizedFavoriteText(post.title)
    val author = normalizedFavoriteText(authorName.orEmpty() + " " + post.user)
    return tokens.all { token -> token in title || token in author || approximateFavoriteMatch(title, token) || approximateFavoriteMatch(author, token) }
}

internal fun favoriteMatches(query: String, post: Post, authorName: String?): Boolean =
    favoriteMatchesTokens(favoriteQueryTokens(query), post, authorName)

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
    val keys = remember(entries) { entries.map { it.post.key } }
    val byId = remember(entries) { entries.associateBy { it.post.key } }
    ReorderableWorkList(
        keys, managing, modifier, "favorite_work_list", "favorite_drag_handle",
        emptyMessage = emptyMessage, onOrder = onOrder,
    ) { key, handle ->
        val post = byId[key]?.post ?: return@ReorderableWorkList
        WorkCard(post, app, layout = HomeWorkLayout.SIDE_COVER, selected = (key in selected).takeIf { managing },
            onLongPress = onLongPress?.let { action -> { action(key) } }, dragHandle = { handle?.invoke() },
        ) { if (managing) onSelect(key) else onOpen(post) }
    }
}
