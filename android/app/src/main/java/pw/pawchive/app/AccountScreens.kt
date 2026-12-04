package pw.pawchive.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.*
import pw.pawchive.data.*
import pw.pawchive.download.DownloadGalleryVisibility


@Composable
fun MineScreen(app: AppViewModel, dark: Boolean, toggleTheme: () -> Unit, open: (NavKey) -> Unit) {
    val account by app.account.collectAsStateWithLifecycle()
    val follows by app.follows.collectAsStateWithLifecycle()
    val favorites by app.favorites.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = toggleTheme) { Icon(if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, if (dark) "切换亮色" else "切换暗色") }
        }
        Row(Modifier.fillMaxWidth().clickable(enabled = !account.restoring) { open(if (account.username == null) LoginKey else SettingsKey) }.padding(horizontal = 22.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(null, Modifier.size(64.dp))
            Text(account.username ?: if (account.restoring) "正在恢复账号" else "点击登录", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp))
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
            listOf("关注" to follows.size, "收藏" to favorites.size).forEachIndexed { i, pair ->
                Column(Modifier.weight(1f).clickable { open(CollectionKey(if (i == 0) "author" else "favorite")) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${pair.second}", fontSize = 22.sp); Text(pair.first, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
        MenuRow("我的关注", { open(CollectionKey("author")) }) { Icon(Icons.Outlined.PersonOutline, null) }
        MenuRow("我的收藏", { open(CollectionKey("favorite")) }) { Icon(Icons.Outlined.StarOutline, null) }
        MenuRow("浏览历史", { open(CollectionKey("history")) }) { Icon(Icons.Outlined.History, null) }
        MenuRow("稍后再看", { open(CollectionKey("later")) }) { Icon(Icons.Outlined.WatchLater, null) }
        MenuRow("屏蔽作者", { open(CollectionKey("blocked")) }) { Icon(Icons.Outlined.Block, null) }
        MenuRow("下载管理", { open(TransfersKey) }) { Icon(Icons.Outlined.Download, null) }
        MenuRow("设置", { open(SettingsKey) }) { Icon(Icons.Outlined.Settings, null) }
    }
}
@Composable
private fun MenuRow(label: String, click: () -> Unit, icon: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).clickable(onClick = click).padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        icon(); Text(label, modifier = Modifier.weight(1f).padding(start = 16.dp), fontSize = 15.sp); Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable
fun CollectionScreen(kind: String, app: AppViewModel, back: () -> Unit, author: (Creator) -> Unit, post: (Post) -> Unit) {
    val account by app.account.collectAsStateWithLifecycle()
    val follows by app.follows.collectAsStateWithLifecycle()
    val history by app.history.collectAsStateWithLifecycle()
    val later by app.later.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    val title = when (kind) {
        "author" -> "我的关注"
        "history" -> "浏览历史"
        "later" -> "稍后再看"
        else -> "屏蔽作者"
    }
    val workList = kind == "history" || kind == "later"
    val owner = account.owner
    var searching by rememberSaveable(owner, kind) { mutableStateOf(false) }
    var query by rememberSaveable(owner, kind) { mutableStateOf("") }
    var managing by rememberSaveable(owner, kind) { mutableStateOf(false) }
    var selections by rememberSaveable(owner, kind) { mutableStateOf(arrayListOf<String>()) }
    var confirming by rememberSaveable(owner, kind) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        focus.clearFocus()
        keyboard?.hide()
        searching = false
        query = ""
    }
    fun leave() {
        when {
            managing -> { managing = false; selections = arrayListOf() }
            searching -> closeSearch()
            else -> back()
        }
    }
    fun beginManaging() {
        focus.clearFocus()
        keyboard?.hide()
        managing = true
    }
    BackHandler(managing || searching, onBack = ::leave)

    val posts = if (kind == "history") history else later
    val authorsByKey = remember(follows) { follows.associateBy(Creator::key) }
    val authorKeys = remember(posts, workList) { if (workList) posts.map(Post::authorKey).distinct() else emptyList() }
    val authorNames by produceState(emptyMap<String, String>(), owner, authorKeys, searching) {
        if (searching && authorKeys.isNotEmpty()) value = app.repo.favoriteAuthorNames(authorKeys)
    }
    val matching = remember(posts, query, authorsByKey, authorNames) {
        if (query.isBlank()) posts else posts.filter { item ->
            favoriteMatches(query, item, authorsByKey[item.authorKey]?.name ?: authorNames[item.authorKey])
        }
    }
    val visible = remember(matching) { matching.mapTo(linkedSetOf(), Post::key) }
    val selected = remember(selections, visible) { selections.toSet().intersect(visible) }
    fun select(key: String) {
        if (!managing) beginManaging()
        selections = ArrayList(if (key in selected) selected - key else selected + key)
    }
    val searchLabel = when (kind) {
        "author" -> "搜索关注"
        "history" -> "搜索历史"
        else -> "搜索稍后再看"
    }
    Page(title, ::leave, actions = {
        if (!managing && kind != "blocked") IconButton(onClick = {
            if (searching) closeSearch() else searching = true
        }) { Icon(Icons.Outlined.Search, searchLabel) }
        if (!managing && workList) BulkManageButton(::beginManaging)
    }) {
        if (searching && !managing) ListSearchField(query, { query = it }, searchLabel, "${kind}_collection_search_input")
        LazyColumn(Modifier.weight(1f)) {
            if (workList) {
                if (matching.isEmpty()) item { StatusContent(false, if (query.isBlank()) "暂无内容" else "没有匹配的作品") }
                items(matching, key = { it.key }) { item ->
                    WorkCard(item, app, showMenu = !managing, layout = HomeWorkLayout.SIDE_COVER,
                        selected = (item.key in selected).takeIf { managing }, onLongPress = { select(item.key) }) {
                        if (managing) select(item.key) else post(item)
                    }
                }
            } else {
                val creators = if (kind == "blocked") blocked else follows
                val tokens = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
                val listed = if (tokens.isEmpty()) creators else creators.filter { creator ->
                    tokens.all { creator.name.contains(it, ignoreCase = true) || creator.id.contains(it, ignoreCase = true) ||
                        creator.service.contains(it, ignoreCase = true) }
                }
                if (listed.isEmpty()) item { StatusContent(false, if (query.isBlank()) "暂无内容" else "没有匹配的作者") }
                items(listed, key = { it.key }) { creator ->
                    Row(Modifier.fillMaxWidth().clickable { author(creator) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(creator)
                        if (kind == "blocked") {
                            Column(Modifier.weight(1f).padding(12.dp)) {
                                Text(creator.name.ifBlank { creator.id })
                                Text(creator.service, fontSize = 12.sp)
                            }
                            TextButton(onClick = { app.unblock(creator) }) { Text("取消屏蔽") }
                        } else {
                            Text(creator.name.ifBlank { creator.id }, Modifier.weight(1f).padding(12.dp), fontSize = 15.sp)
                            FollowButton(true, { app.follow(creator) })
                        }
                    }
                }
            }
        }
        if (managing) BulkSelectionBar(visible.isNotEmpty() && selected.size == visible.size, visible.isNotEmpty(),
            { selections = if (it) ArrayList(visible) else arrayListOf() }) {
            TextButton(onClick = { confirming = true }, enabled = selected.isNotEmpty()) {
                Text(if (kind == "history") "删除记录" else "移出")
            }
        }
    }
    if (confirming) PawConfirmationDialog(
        if (kind == "history") "删除所选浏览记录？" else "移出所选作品？",
        if (kind == "history") "删除" else "移出",
        { confirming = false },
        {
            confirming = false
            app.action("remove-$kind") { app.repo.removeLocalWorks(owner, kind, selected) }
            selections = arrayListOf()
        },
    )
}
@Composable
fun LoginScreen(app: AppViewModel, back: () -> Unit) {
    var username by rememberSaveable { mutableStateOf("") }
    // Password never enters SavedStateHandle, saved-instance state, preferences, or logs.
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope(); val focus = LocalFocusManager.current
    fun submit() {
        if (busy || username.isBlank() || password.isEmpty()) return
        focus.clearFocus(); busy = true; error = null
        scope.launch {
            try { app.repo.login(username, password); password = ""; back() }
            catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "登录未成功" }
            finally { busy = false }
        }
    }
    Page("账号登录", back) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(username, { username = it }, label = { Text("用户名") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
            OutlinedTextField(password, { password = it }, label = { Text("密码") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            Button(onClick = { submit() }, enabled = !busy && username.isNotBlank() && password.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("登录")
            }
        }
    }
}
private val settingTitles = mapOf(
    "display" to "展示设置", "search" to "搜索设置", "download" to "下载设置",
    "appearance" to "外观设置", "about" to "关于 Pawchive",
)

@Composable
internal fun SettingsScreen(app: AppViewModel, back: () -> Unit, open: (String) -> Unit) {
    val account by app.account.collectAsStateWithLifecycle()
    var logoutDialog by rememberSaveable { mutableStateOf(false) }
    SettingsPage("设置", back) {
        listOf(listOf("display", "search"), listOf("download", "appearance"), listOf("about"))
            .forEachIndexed { index, group ->
                if (index > 0) Spacer(Modifier.fillMaxWidth().height(12.dp))
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    group.forEachIndexed { row, section ->
                        if (row > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { open(section) }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(settingTitles.getValue(section), Modifier.weight(1f))
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        if (account.username != null) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { logoutDialog = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .background(MaterialTheme.colorScheme.surface)) { Text("退出登录") }
        }
    }
    if (logoutDialog) PawConfirmationDialog("退出登录？", "退出", { logoutDialog = false }, {
        logoutDialog = false
        app.action { app.repo.logout() }
    }) { Text("此设备上的登录会话将被清除。") }
}

@Composable
internal fun SettingsSectionScreen(section: String, app: AppViewModel, dark: Boolean, toggle: () -> Unit, back: () -> Unit) {
    SettingsPage(settingTitles[section] ?: "设置", back) {
        Spacer(Modifier.height(12.dp))
        Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            when (section) {
                "display" -> {
                    val homeLayout by app.homeWorkLayout.collectAsStateWithLifecycle()
                    val compactFeed by app.compactFeed.collectAsStateWithLifecycle()
                    WorkLayoutSetting("作品列表布局", homeLayout, homeLayoutChoices, "应用到首页和作品搜索结果", app::setWorkLayout)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    WorkLayoutSetting("动态布局", compactFeed, feedLayoutChoices) { app.action { app.repo.setCompactFeed(it) } }
                }
                "search" -> {
                    val hideMediaLess by app.hideMediaLessWorks.collectAsStateWithLifecycle()
                    val hideNovels by app.hideSuspectedNovels.collectAsStateWithLifecycle()
                    SettingsSwitch("过滤无图片和视频的作品", hideMediaLess, "settings_media_switch", "作品搜索中隐藏没有图片或视频的结果") {
                        app.action { app.repo.setHideMediaLessWorks(it) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsSwitch("屏蔽疑似小说", hideNovels, "settings_novel_switch", "仅用于作品搜索") {
                        app.action { app.repo.setHideSuspectedNovels(it) }
                    }
                }
                "download" -> {
                    val delete by app.deleteArchiveAfterExtract.collectAsStateWithLifecycle()
                    SettingsSwitch("解压后删除压缩包", delete, "settings_delete_archive", "解压成功后删除原压缩包") {
                        app.action { app.repo.setDeleteArchiveAfterExtract(it) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DownloadGallerySetting(app)
                }
                "appearance" -> SettingsSwitch("深色主题", dark, "settings_dark_switch") { toggle() }
                "about" -> {
                    Row(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text("当前版本", modifier = Modifier.weight(1f))
                        Text(BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    UpdateSetting()
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surface)) {
            IconButton(onClick = back, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Text(title, Modifier.align(Alignment.Center).testTag("page_title"), style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = content)
    }
}

@Composable
private fun SettingsSwitch(label: String, checked: Boolean, tag: String, subtitle: String? = null,
    enabled: Boolean = true, change: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, change, Modifier.testTag(tag).semantics { contentDescription = label }, enabled = enabled)
    }
}

@Composable
private fun DownloadGallerySetting(app: AppViewModel) {
    val context = LocalContext.current.applicationContext
    val visibility = remember(context) { DownloadGalleryVisibility(context) }
    var hidden by remember { mutableStateOf<Boolean?>(null) }
    var working by remember { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(visibility) { hidden = visibility.isHidden() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val desired = pending
        pending = null
        if (tree != null && desired != null) {
            working = true
            app.action {
                try {
                    if (visibility.setHidden(desired, tree)) hidden = desired
                } finally { working = false }
            }
        }
    }
    SettingsSwitch("在相册中隐藏下载内容", hidden == true, "settings_hide_gallery",
        "应用到 Pawchive 下载和解压的图片、视频", enabled = hidden != null && pending == null && !working) { desired ->
        working = true
        app.action {
            try {
                if (visibility.setHidden(desired)) hidden = desired
                else {
                    pending = desired
                    picker.launch(visibility.initialDirectory)
                }
            } catch (error: Exception) {
                pending = null
                throw error
            } finally { working = false }
        }
    }
}

private val homeLayoutChoices = listOf(
    HomeWorkLayout.TWO_COLUMNS to "双列",
    HomeWorkLayout.LARGE_COVER to "单列大封面",
    HomeWorkLayout.SIDE_COVER to "单列左封面",
)
private val feedLayoutChoices = listOf(false to "大封面", true to "左侧小封面")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T : Any> WorkLayoutSetting(
    title: String,
    selected: T?,
    choices: List<Pair<T, String>>,
    description: String? = null,
    choose: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(title)
        if (description != null) Text(description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            choices.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = selected == value,
                    onClick = { choose(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                    enabled = selected != null,
                    icon = {},
                ) { Text(label, fontSize = 13.sp) }
            }
        }
    }
}
