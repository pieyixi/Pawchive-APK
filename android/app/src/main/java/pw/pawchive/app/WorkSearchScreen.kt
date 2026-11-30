package pw.pawchive.app

import android.app.Activity
import android.content.Context
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.json.JSONArray
import pw.pawchive.data.Post

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun WorkSearchScreen(vm: HomeViewModel, app: AppViewModel, active: Boolean, close: () -> Unit, openPost: (Post) -> Unit) {
    val preferences = LocalContext.current.getSharedPreferences("work_search", Context.MODE_PRIVATE)
    var history by remember { mutableStateOf(runCatching {
        val array = JSONArray(preferences.getString("history", "[]"))
        List(array.length()) { array.getString(it) }.filterNot { it.startsWith("tag:") }
    }.getOrDefault(emptyList())) }
    val query by vm.query.collectAsStateWithLifecycle()
    val filters by vm.filters.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf(query) }
    var firstOpen by rememberSaveable { mutableStateOf(true) }
    var editingText by rememberSaveable { mutableStateOf(query.isEmpty()) }
    var refocus by remember { mutableStateOf(false) }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var editingHistory by rememberSaveable { mutableStateOf(false) }
    var clearFocusAfterIme by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val imeHidden by remember(ime, density) { derivedStateOf { ime.getBottom(density) == 0 } }
    val grid = rememberLazyGridState()
    val needsResults = query.isNotEmpty()
    fun hideKeyboard() {
        clearFocusAfterIme = true
        keyboard?.hide()
    }
    fun saveHistory(terms: List<String>) {
        history = terms
        preferences.edit().putString("history", JSONArray(terms).toString()).apply()
    }
    fun search(value: String) {
        val term = value.trim()
        if (term.isEmpty()) return
        saveHistory((listOf(term) + history).distinct().take(30))
        editingHistory = false
        draft = term
        editingText = false
        keyboard?.hide()
        focus.clearFocus(force = true)
        if (term != query) {
            grid.requestScrollToItem(0)
            vm.query(term)
        }
    }
    fun back() {
        when {
            filtering -> filtering = false
            editingHistory -> editingHistory = false
            needsResults -> {
                editingText = false
                keyboard?.hide()
                focus.clearFocus(force = true)
                draft = ""
                vm.query("")
            }
            else -> {
                keyboard?.hide()
                close()
            }
        }
    }
    val currentBack by rememberUpdatedState { back() }
    // Let Navigation 3 own predictive Back when the keyboard is closed.
    BackHandler(active && (filtering || editingHistory || needsResults)) { back() }
    if (active && !imeHidden && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val activity = LocalContext.current as Activity
        DisposableEffect(activity) {
            val dispatcher = activity.onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { currentBack() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            onDispose { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }
    LaunchedEffect(active, imeHidden, clearFocusAfterIme) {
        if (active && imeHidden && clearFocusAfterIme) {
            focus.clearFocus()
            clearFocusAfterIme = false
        }
    }
    LaunchedEffect(active, firstOpen, refocus, editingText) {
        if (active && editingText && (firstOpen || refocus)) {
            focusRequester.requestFocus()
            firstOpen = false
            refocus = false
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("work_search_page")) {
        val style = searchTextStyle()
        BasicTextField(draft, { draft = it },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).height(48.dp)
                .testTag("work_search_input").focusProperties { canFocus = editingText }.focusRequester(focusRequester)
                .pointerInput(editingText) {
                    if (!editingText) awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        editingText = true
                        refocus = true
                    }
                }
                .onPreviewKeyEvent { event ->
                    if (!active || event.key != Key.Enter && event.key != Key.NumPadEnter) false else {
                        if (event.type == KeyEventType.KeyUp) search(draft)
                        true
                    }
                }
                .onPreInterceptKeyBeforeSoftKeyboard { event ->
                    if (event.key != Key.Back || !active || imeHidden) false else {
                        if (event.type == KeyEventType.KeyUp) currentBack()
                        true
                    }
                },
            singleLine = true, readOnly = !editingText, textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search(draft) }),
            decorationBox = { input -> HomeSearchOutline(draft, "搜索作品", style, { draft = "" }, input) })
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            if (!needsResults) {
                SearchHistory(
                    history, editingHistory, ::search,
                    onEdit = {
                        if (it) {
                            editingText = false
                            keyboard?.hide()
                            focus.clearFocus(force = true)
                        }
                        editingHistory = it
                    },
                    onRemove = {
                        saveHistory(history - it)
                        if (history.isEmpty()) editingHistory = false
                    },
                    clear = { saveHistory(emptyList()); editingHistory = false },
                    modifier = Modifier.imePadding(),
                )
            } else {
                val blockedKeys = remember(blocked) { blocked.mapTo(HashSet()) { it.key } }
                val posts = remember(state.posts, blockedKeys) { state.posts.filterNot { it.authorKey in blockedKeys } }
                val ready = !state.loading || posts.isNotEmpty()
                var hasShownResults by rememberSaveable(query) { mutableStateOf(false) }
                LaunchedEffect(ready) { if (ready) hasShownResults = true }
                val nearEnd by remember(posts.size) { derivedStateOf {
                    (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= posts.size - 6
                } }
                LaunchedEffect(active, nearEnd, posts.size, state.loading, state.more, state.error) {
                    if (active && posts.isNotEmpty() && nearEnd && !state.loading && state.more && state.error == null) vm.load(true)
                }
                Column(Modifier.fillMaxSize()) {
                    if (ready || hasShownResults) {
                        Box(Modifier.fillMaxWidth().height(44.dp)) {
                            Text("作品", Modifier.align(Alignment.CenterStart).padding(start = 12.dp), fontSize = 14.sp)
                            Box(Modifier.align(Alignment.CenterEnd).size(44.dp).quietClick {
                                filtering = !filtering
                                if (filtering) hideKeyboard()
                            }, contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_search_filter), "高级搜索", Modifier.size(22.dp),
                                    tint = if (filters.isDefault) MaterialTheme.colorScheme.onSurfaceVariant else Pink)
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    if (posts.isEmpty()) {
                        Box(Modifier.fillMaxSize().testTag("work_search_status"), contentAlignment = Alignment.Center) {
                            when {
                                state.loading -> StatusContent(true)
                                state.error != null -> StatusContent(false, state.error) { vm.load(false, force = true) }
                                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    StatusContent(false, "没有匹配结果")
                                    if (state.more) TextButton(onClick = { vm.load(true) }) { Text("继续查找") }
                                }
                            }
                        }
                    } else LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize().imePadding()
                        .background(MaterialTheme.colorScheme.surfaceVariant).testTag("work_search_results"),
                        state = grid, contentPadding = PaddingValues(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(posts, key = { it.key }) { post -> WorkCard(post, app) { openPost(post) } }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            when {
                                state.loading -> StatusContent(true)
                                state.error != null -> StatusContent(false, state.error) { vm.load(true) }
                            }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(visible = filtering && imeHidden, enter = fadeIn(), exit = fadeOut()) {
                    AdvancedSearchPanel(false, filters, maxWidth, maxHeight, dismiss = { filtering = false }) {
                        filtering = false
                        grid.requestScrollToItem(0)
                        vm.filters(it)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchHistory(
    history: List<String>,
    editing: Boolean,
    select: (String) -> Unit,
    onEdit: (Boolean) -> Unit,
    onRemove: (String) -> Unit,
    clear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (history.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val angle by animateFloatAsState(if (expanded) 180f else 0f, PawMotion.section(), label = "History chevron")
    val colors = MaterialTheme.colorScheme
    val textStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.SansSerif)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        val available = with(density) { maxWidth.roundToPx() }
        val maximumChip = with(density) { minOf(maxWidth, 240.dp).roundToPx() }
        val spacing = with(density) { 8.dp.roundToPx() }
        val canExpand = remember(history, available, maximumChip, spacing, measurer) {
            var rows = 1
            var width = 0
            for (term in history) {
                val chip = measurer.measure(term, textStyle, maxLines = 1, softWrap = false,
                    constraints = Constraints(maxWidth = (maximumChip - 2 * spacing).coerceAtLeast(0))).size.width + 2 * spacing
                if (width > 0 && width + spacing + chip > available) {
                    rows++
                    width = 0
                }
                width += if (width > 0) spacing + chip else chip
                if (rows > 2) break
            }
            rows > 2
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("搜索历史", Modifier.weight(1f), fontSize = 14.sp, fontFamily = FontFamily.SansSerif)
                if (editing) {
                    TextButton(onClick = { confirmClear = true }) { Text("全部删除", style = textStyle, color = colors.onSurfaceVariant) }
                    TextButton(onClick = { onEdit(false) }) { Text("完成", style = textStyle, color = colors.onSurface) }
                } else {
                    IconButton(onClick = { onEdit(true) }, modifier = Modifier.size(42.dp).semantics {
                        contentDescription = "编辑搜索历史"
                    }) { HistoryTrashIcon() }
                    if (canExpand) IconButton(onClick = { expanded = !expanded },
                        modifier = Modifier.size(42.dp).semantics { stateDescription = if (expanded) "已展开" else "已收起" }) {
                        Icon(Icons.Outlined.ExpandMore, if (expanded) "收起历史" else "展开历史",
                            Modifier.size(18.dp).graphicsLayer { rotationZ = angle }, tint = colors.onSurfaceVariant)
                    }
                }
            }
            FlowRow(Modifier.animateContentSize(PawMotion.section()), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), maxLines = if (expanded || editing) Int.MAX_VALUE else 2) {
                history.forEach { term ->
                    Row(Modifier.widthIn(max = 240.dp).height(30.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant)
                        .clickable(role = Role.Button, onClickLabel = if (editing) "删除这条历史" else null) {
                            if (editing) onRemove(term) else select(term)
                        }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(term, Modifier.weight(1f, fill = false), style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (editing) Icon(Icons.Outlined.Close, null, Modifier.padding(start = 8.dp).size(12.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (confirmClear) {
        PawConfirmationDialog(
            title = "删除全部搜索历史？",
            confirmLabel = "全部删除",
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                clear()
            },
        )
    }
}

@Composable
private fun HistoryTrashIcon() {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(15.dp)) {
        val stroke = 1.dp.toPx()
        val unit = size.width / 15f
        val cap = StrokeCap.Round
        drawLine(tint, Offset(1.5f * unit, 4.5f * unit), Offset(13.5f * unit, 4.5f * unit), stroke, cap)
        drawLine(tint, Offset(6f * unit, 1.8f * unit), Offset(9f * unit, 1.8f * unit), stroke, cap)
        drawRoundRect(tint, Offset(2.8f * unit, 5.1f * unit), Size(9.4f * unit, 8.4f * unit),
            CornerRadius(1.6f * unit), style = Stroke(stroke))
        for (x in listOf(5.8f, 9.2f)) {
            drawLine(tint, Offset(x * unit, 7.5f * unit), Offset(x * unit, 11.4f * unit), stroke, cap)
        }
    }
}

@Composable
internal fun searchTextStyle() = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFamily = FontFamily.SansSerif,
    color = MaterialTheme.colorScheme.onSurface, platformStyle = PlatformTextStyle(includeFontPadding = false))

@Composable
internal fun HomeSearchOutline(value: String, placeholder: String, style: TextStyle,
    onClear: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().height(36.dp).testTag("home_search_outline")
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp)).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).height(36.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                content()
            }
            if (value.isNotEmpty() && onClear != null) {
                Box(
                    Modifier.size(36.dp).clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClear),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Close, "清空搜索", Modifier.size(18.dp))
                }
            }
        }
    }
}
