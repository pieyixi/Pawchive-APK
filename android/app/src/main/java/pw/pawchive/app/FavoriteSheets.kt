@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package pw.pawchive.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import pw.pawchive.data.DefaultFavoriteFolder
import pw.pawchive.data.FavoriteFolder
import pw.pawchive.data.FavoriteLibrary
import pw.pawchive.data.Post

@Composable
internal fun FavoriteBottomSheet(
    onDismiss: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = Color.Black.copy(alpha = .48f),
        dragHandle = {
            Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(30.dp, 3.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .42f), RoundedCornerShape(2.dp)))
            }
        },
        content = content,
    )
}

@Composable
internal fun FavoriteSheetGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface), content = content)
}

@Composable
internal fun FavoriteSheetAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).quietClick(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, fontSize = 15.sp)
    }
}

@Composable
internal fun CardMenuButton(
    description: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    actions: @Composable () -> List<CardMenuAction>,
) {
    var menu by remember { mutableStateOf(false) }
    IconButton(onClick = { menu = true }, modifier = modifier.size(48.dp), enabled = enabled) {
        Icon(Icons.Outlined.MoreVert, description, Modifier.size(17.dp))
    }
    if (menu) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetScope = rememberCoroutineScope()
        var closing by remember { mutableStateOf(false) }
        val items = actions()
        fun select(action: () -> Unit) {
            if (closing) return
            closing = true
            sheetScope.launch {
                try {
                    sheetState.hide()
                    menu = false
                    action()
                } finally { closing = false }
            }
        }
        FavoriteBottomSheet(onDismiss = { menu = false }, sheetState = sheetState) {
            FavoriteSheetGroup(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                val line = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f)
                val onePixel = with(LocalDensity.current) { 1f.toDp() }
                items.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = onePixel, color = line)
                    FavoriteSheetAction(item.label, item.icon) { select(item.onClick) }
                }
            }
        }
    }
}

internal data class CardMenuAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
internal fun WorkMenuButton(post: Post, app: AppViewModel, modifier: Modifier = Modifier) {
    var pickFolder by rememberSaveable(post.key) { mutableStateOf(false) }
    CardMenuButton("作品菜单", modifier) {
        val library by app.favoriteLibrary.collectAsStateWithLifecycle()
        val later by app.later.collectAsStateWithLifecycle()
        val blocked by app.blocked.collectAsStateWithLifecycle()
        val follows by app.follows.collectAsStateWithLifecycle()
        val isSaved = library.folderOf(post.key) != null
        buildList {
            add(CardMenuAction(if (later.any { it.key == post.key }) "移出稍后再看" else "稍后再看", Icons.Outlined.WatchLater) {
                app.later(post)
            })
            if (follows.none { it.key == post.authorKey }) {
                add(CardMenuAction(if (blocked.any { it.key == post.authorKey }) "取消屏蔽作者" else "屏蔽作者", Icons.Outlined.Block) {
                    app.block(post)
                })
            }
            add(CardMenuAction(if (isSaved) "管理收藏" else "收藏", if (isSaved) Icons.Outlined.Star else Icons.Outlined.StarOutline) {
                pickFolder = true
            })
        }
    }
    if (pickFolder) WorkFavoriteSheet(app, post) { pickFolder = false }
}

@Composable
internal fun WorkFavoriteSheet(app: AppViewModel, post: Post, dismiss: () -> Unit) {
    val account by app.account.collectAsStateWithLifecycle()
    val library by app.favoriteLibrary.collectAsStateWithLifecycle()
    val later by app.later.collectAsStateWithLifecycle()
    val owner = library.owner
    val ready = !account.restoring && account.owner == owner
    val current = library.folderOf(post.key)
    var draft by rememberSaveable(owner, post.key) { mutableStateOf<String?>(null) }
    val selected = draft ?: current ?: DefaultFavoriteFolder
    var create by rememberSaveable(owner) { mutableStateOf(false) }
    var unstar by rememberSaveable(owner) { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun finish(action: () -> Unit = {}) {
        scope.launch { state.hide(); dismiss(); action() }
    }

    FavoriteBottomSheet(dismiss, state) {
        if (!ready) {
            StatusContent(true)
        } else {
            FavoriteSheetGroup(Modifier.padding(horizontal = 16.dp)) {
                val savedForLater = later.any { it.key == post.key }
                FavoriteSheetAction(if (savedForLater) "移出稍后再看" else "添加到稍后再看", Icons.Outlined.WatchLater) {
                    app.later(post)
                }
            }
            FavoriteFolderHeader("选择收藏夹", onCreate = { create = true })
            FavoriteFolderChoices(library, selected = selected, onSelect = { draft = it.id })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).heightIn(min = 52.dp)) {
                if (current != null) Box(
                    Modifier.weight(1f).heightIn(min = 52.dp).quietClick { unstar = true },
                    contentAlignment = Alignment.Center,
                ) { Text("取消收藏", fontSize = 14.sp) }
                Box(
                    Modifier.weight(1f).heightIn(min = 52.dp).quietClick {
                        finish { app.saveFavorite(owner, post, selected) }
                    },
                    contentAlignment = Alignment.Center,
                ) { Text("完成", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
    if (create) FavoriteFolderNameDialog(app, owner, dismiss = { create = false }) {
        draft = it.id
        create = false
    }
    if (unstar) PawConfirmationDialog("取消收藏？", "取消收藏", { unstar = false }, {
        unstar = false
        finish { app.saveFavorite(owner, post, null) }
    }, cancelLabel = "保留收藏")
}

@Composable
internal fun FavoriteDestinationSheet(
    title: String,
    app: AppViewModel,
    library: FavoriteLibrary,
    excluded: String? = null,
    allowCreate: Boolean,
    dismiss: () -> Unit,
    select: (FavoriteFolder) -> Unit,
) {
    var create by rememberSaveable(library.owner) { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun choose(folder: FavoriteFolder) {
        scope.launch { state.hide(); dismiss(); select(folder) }
    }
    FavoriteBottomSheet(dismiss, state) {
        FavoriteFolderHeader(title, if (allowCreate) ({ create = true }) else null)
        FavoriteFolderChoices(library, selected = null, excluded = excluded, onSelect = ::choose)
    }
    if (create) FavoriteFolderNameDialog(app, library.owner, dismiss = { create = false }) {
        create = false
        choose(it)
    }
}

@Composable
private fun FavoriteFolderHeader(title: String, onCreate: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 49.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp)
        if (onCreate != null) Row(Modifier.heightIn(min = 44.dp).quietClick(onClick = onCreate), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Add, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(3.dp))
            Text("新建收藏夹", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FavoriteFolderChoices(
    library: FavoriteLibrary,
    selected: String?,
    excluded: String? = null,
    onSelect: (FavoriteFolder) -> Unit,
) {
    val counts = remember(library.entries) { library.entries.groupingBy { it.folderId }.eachCount() }
    FavoriteSheetGroup(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
        LazyColumn(Modifier.heightIn(max = 350.dp).then(if (selected != null) Modifier.selectableGroup() else Modifier)) {
            items(library.folders, key = FavoriteFolder::id) { folder ->
                val enabled = folder.id != excluded
                val checked = selected == folder.id
                val colors = MaterialTheme.colorScheme
                val interaction = if (selected == null) Modifier.quietClick(enabled) { onSelect(folder) }
                    else Modifier.selectable(checked, interactionSource = null, indication = null, enabled = enabled, role = Role.RadioButton) { onSelect(folder) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).then(interaction).padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(folder.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                        Spacer(Modifier.height(3.dp))
                        Text("${counts[folder.id] ?: 0} 个作品", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                    if (selected != null) Icon(
                        if (checked) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
                        null, Modifier.size(20.dp), tint = if (checked) colors.primary else colors.outline,
                    )
                }
                if (folder != library.folders.last()) HorizontalDivider(Modifier.padding(horizontal = 13.dp), color = colors.outlineVariant)
            }
        }
    }
}

@Composable
internal fun FavoriteFolderNameDialog(
    app: AppViewModel, owner: String, dismiss: () -> Unit, folder: FavoriteFolder? = null, saved: (FavoriteFolder) -> Unit,
) {
    var name by rememberSaveable(owner, folder?.id) { mutableStateOf(folder?.name.orEmpty()) }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    var busy by remember(owner) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PawConfirmationDialog(
        title = if (folder == null) "新建收藏夹" else "重命名收藏夹",
        confirmLabel = if (folder == null) "创建" else "保存",
        onDismiss = { if (!busy) dismiss() },
        onConfirm = {
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        val result = if (folder == null) app.repo.createFavoriteFolder(name, owner)
                            else app.repo.renameFavoriteFolder(owner, folder.id, name)
                        saved(result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: if (folder == null) "创建失败" else "重命名失败"
                    } finally {
                        busy = false
                    }
                }
            }
        },
        confirmEnabled = !busy && name.isNotBlank(),
    ) {
        OutlinedTextField(name, { if (it.length <= 40) { name = it; error = null } },
            modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("收藏夹名称") },
            isError = error != null, supportingText = error?.let { message -> { Text(message) } })
    }
}
