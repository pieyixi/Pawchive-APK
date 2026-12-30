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
    val focusOnSearchOpen = remember(owner, kind) { mutableStateOf(false) }
    var query by rememberSaveable(owner, kind) { mutableStateOf("") }
    var managing by rememberSaveable(owner, kind) { mutableStateOf(false) }
    var selections by rememberSaveable(owner, kind) { mutableStateOf(arrayListOf<String>()) }
    var confirming by rememberSaveable(owner, kind) { mutableStateOf(false) }
    var deleting by remember(owner, kind) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        focus.clearFocus()
        keyboard?.hide()
        searching = false
        query = ""
    }
    fun leave() {
        if (deleting) return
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
    val authorNames by app.localAuthorNames.collectAsStateWithLifecycle()
    val matching by produceState(posts, posts, query, authorsByKey, authorNames) {
        value = if (query.isBlank()) posts else withContext(Dispatchers.Default) {
            val tokens = favoriteQueryTokens(query)
            if (tokens.isEmpty()) posts else posts.filter { item ->
                favoriteMatchesTokens(tokens, item, authorsByKey[item.authorKey]?.name ?: authorNames[item.authorKey])
            }
        }
    }
    val visible = remember(matching) { matching.mapTo(linkedSetOf(), Post::key) }
    val selected = remember(selections, visible) { selections.toSet().intersect(visible) }
    fun select(key: String) {
        if (deleting) return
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
            if (searching) closeSearch() else {
                focusOnSearchOpen.value = true
                searching = true
            }
        }) { Icon(Icons.Outlined.Search, searchLabel) }
        if (!managing && workList) BulkManageButton(::beginManaging)
    }) {
        if (searching && !managing) ListSearchField(query, { query = it }, searchLabel, "${kind}_collection_search_input", focusOnSearchOpen)
        LazyColumn(Modifier.weight(1f)) {
            if (workList) {
                if (matching.isEmpty()) item { StatusContent(false, if (query.isBlank()) "暂无内容" else "没有匹配的作品") }
                items(matching, key = { it.key }, contentType = { "work-row" }) { item ->
                    WorkCard(item, app, showMenu = !managing, layout = HomeWorkLayout.SIDE_COVER,
                        knownAuthor = authorsByKey[item.authorKey]?.name ?: authorNames[item.authorKey],
                        selected = (item.key in selected).takeIf { managing }, onLongPress = { select(item.key) }) {
                        if (managing) select(item.key) else {
                            app.repo.seedPostPreview(item, authorsByKey[item.authorKey])
                            post(item)
                        }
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
                        Text(creator.name.ifBlank { creator.id }, Modifier.weight(1f).padding(12.dp), fontSize = 15.sp,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if (kind == "blocked") UnblockButton { app.unblock(creator) }
                        else FollowButton(true, { app.follow(creator) })
                    }
                }
            }
        }
        if (managing) BulkSelectionBar(visible.isNotEmpty() && selected.size == visible.size, visible.isNotEmpty() && !deleting,
            { selections = if (it) ArrayList(visible) else arrayListOf() }) {
            TextButton(onClick = { confirming = true }, enabled = selected.isNotEmpty() && !deleting) {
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
            deleting = true
            app.action {
                try {
                    app.repo.removeLocalWorks(owner, kind, selected)
                    selections = arrayListOf()
                    managing = false
                } finally { deleting = false }
            }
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
    "home_layout" to "作品列表布局", "feed_layout" to "动态布局", "author_layout" to "作者页作品布局",
)

private fun authorLayoutLabel(sideCover: Boolean) = if (sideCover) "单列左封面" else "双列"

@Composable
internal fun SettingsScreen(app: AppViewModel, back: () -> Unit, open: (String) -> Unit) {
    val account by app.account.collectAsStateWithLifecycle()
    var logoutDialog by rememberSaveable { mutableStateOf(false) }
    SettingsPage("设置", back) {
        listOf(listOf("display", "search"), listOf("download", "appearance"), listOf("about"))
            .forEachIndexed { index, group ->
                if (index > 0) Spacer(Modifier.fillMaxWidth().height(16.dp))
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    group.forEachIndexed { row, section ->
                        if (row > 0) SettingsDivider()
                        SettingsNavigationRow(settingTitles.getValue(section)) { open(section) }
                    }
                }
            }
        if (account.username != null) {
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().height(46.dp).background(MaterialTheme.colorScheme.surface)
                .clickable { logoutDialog = true }, contentAlignment = Alignment.Center) { Text("退出登录", fontSize = 16.sp) }
        }
    }
    if (logoutDialog) PawConfirmationDialog("退出登录？", "退出", { logoutDialog = false }, {
        logoutDialog = false
        app.action { app.repo.logout() }
    }) { Text("此设备上的登录会话将被清除。") }
}

@Composable
internal fun SettingsSectionScreen(section: String, app: AppViewModel, dark: Boolean, toggle: () -> Unit, back: () -> Unit, open: (String) -> Unit) {
    SettingsPage(settingTitles[section] ?: "设置", back) {
        Spacer(Modifier.height(16.dp))
        Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            when (section) {
                "display" -> {
                    val homeLayout by app.homeWorkLayout.collectAsStateWithLifecycle()
                    val compactFeed by app.compactFeed.collectAsStateWithLifecycle()
                    val authorSideCover by app.authorSideCover.collectAsStateWithLifecycle()
                    SettingsNavigationRow("作品列表布局", when (homeLayout) {
                        HomeWorkLayout.TWO_COLUMNS -> "双列"; HomeWorkLayout.LARGE_COVER -> "单列大封面"; HomeWorkLayout.SIDE_COVER -> "单列左封面"; null -> ""
                    }) { open("home_layout") }
                    SettingsDivider()
                    SettingsNavigationRow("动态布局", if (compactFeed == true) "左侧小封面" else "大封面") { open("feed_layout") }
                    SettingsDivider()
                    SettingsNavigationRow("作者页作品布局", authorSideCover?.let(::authorLayoutLabel)) { open("author_layout") }
                }
                "home_layout" -> {
                    val selected by app.homeWorkLayout.collectAsStateWithLifecycle()
                    listOf(Triple(HomeWorkLayout.TWO_COLUMNS, "双列", "两列展示作品封面"),
                        Triple(HomeWorkLayout.LARGE_COVER, "单列大封面", "大封面，上下浏览"),
                        Triple(HomeWorkLayout.SIDE_COVER, "单列左封面", "封面在左，标题在右")).forEachIndexed { index, (value, title, subtitle) ->
                        if (index > 0) SettingsDivider()
                        SettingsChoiceRow(title, subtitle, selected == value, selected != null) { app.setWorkLayout(value) }
                    }
                }
                "feed_layout" -> {
                    val selected by app.compactFeed.collectAsStateWithLifecycle()
                    listOf(Triple(false, "大封面", "按封面比例展示"), Triple(true, "左侧小封面", "封面在左，标题在右")).forEachIndexed { index, (value, title, subtitle) ->
                        if (index > 0) SettingsDivider()
                        SettingsChoiceRow(title, subtitle, selected == value, selected != null) { app.action { app.repo.setCompactFeed(value) } }
                    }
                }
                "author_layout" -> {
                    val selected by app.authorSideCover.collectAsStateWithLifecycle()
                    SettingsChoiceRow(authorLayoutLabel(false), "两列展示作品封面", selected == false, selected != null) {
                        app.setAuthorSideCover(false)
                    }
                    SettingsDivider()
                    SettingsChoiceRow(authorLayoutLabel(true), "封面在左，标题在右", selected == true, selected != null) {
                        app.setAuthorSideCover(true)
                    }
                }
                "search" -> {
                    val hideMediaLess by app.hideMediaLessWorks.collectAsStateWithLifecycle()
                    val hideNovels by app.hideSuspectedNovels.collectAsStateWithLifecycle()
                    SettingsSwitch("过滤无图片和视频的作品", hideMediaLess, "settings_media_switch", "作品搜索中隐藏没有图片或视频的结果") {
                        app.action { app.repo.setHideMediaLessWorks(it) }
                    }
                    SettingsDivider()
                    SettingsSwitch("屏蔽疑似小说", hideNovels, "settings_novel_switch", "仅用于作品搜索") {
                        app.action { app.repo.setHideSuspectedNovels(it) }
                    }
                }
                "download" -> {
                    val delete by app.deleteArchiveAfterExtract.collectAsStateWithLifecycle()
                    SettingsSwitch("解压后删除压缩包", delete, "settings_delete_archive", "解压成功后删除原压缩包") {
                        app.action { app.repo.setDeleteArchiveAfterExtract(it) }
                    }
                    SettingsDivider()
                    DownloadGallerySetting(app)
                }
                "appearance" -> SettingsSwitch("深色主题", dark, "settings_dark_switch") { toggle() }
                "about" -> UpdateSetting()
            }
        }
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
