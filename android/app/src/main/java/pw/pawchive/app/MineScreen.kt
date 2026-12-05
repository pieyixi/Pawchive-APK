package pw.pawchive.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import pw.pawchive.data.*

@Composable
fun MineScreen(app: AppViewModel, dark: Boolean, toggleTheme: () -> Unit, open: (NavKey) -> Unit, activityCount: Int = 0) {
    val account by app.account.collectAsStateWithLifecycle()
    val profile = currentLocalProfile(app, account.owner)
    val follows by app.follows.collectAsStateWithLifecycle()
    val blocked by app.blocked.collectAsStateWithLifecycle()
    var expanded by rememberSaveable(account.owner) { mutableStateOf(false) }
    var editing by rememberSaveable(account.owner) { mutableStateOf(false) }
    val motion = animateFloatAsState(if (expanded) 1f else 0f, PawMotion.section(), label = "Profile expansion")
    val name = profile.nickname.ifBlank { account.username ?: if (account.restoring) "正在恢复账号" else "点击登录" }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
            Box(Modifier.size(48.dp).quietClick(onClick = toggleTheme), contentAlignment = Alignment.Center) {
                Icon(if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                    if (dark) "切换亮色" else "切换暗色", Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 22.dp).height(208.dp)) {
            val width = maxWidth
            val avatarSize = 68.dp + 84.dp * motion.value
            val side = 84.dp + 84.dp * motion.value
            ProfileAvatar(profile.avatar, Modifier
                .offset { IntOffset(0, (12.dp + 8.dp * motion.value).roundToPx()) }
                .size(avatarSize).clip(CircleShape).testTag("mine_avatar")
                .semantics { stateDescription = if (expanded) "已放大" else "已收起" }
                .clickable(interactionSource = null, indication = null, role = Role.Button,
                    onClickLabel = if (expanded) "收起头像" else "放大头像") { expanded = !expanded })
            Row(Modifier.offset { IntOffset(side.roundToPx(), (28.dp - 8.dp * motion.value).roundToPx()) }
                .width((width - side).coerceAtLeast(0.dp)), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp, BiasAlignment.Horizontal(motion.value * 2f - 1f))) {
                Text(name, Modifier.weight(1f, fill = false).testTag("mine_nickname")
                    .then(if (account.username == null && !account.restoring) Modifier.quietClick { open(LoginKey) } else Modifier),
                    fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.size(36.dp).testTag("edit_local_profile").quietClick(enabled = !account.restoring) { editing = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Edit, "修改本地昵称和头像", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            for (index in 1..2) {
                VerticalDivider(Modifier.offset(x = width * (index / 3f), y = 129.dp).height(24.dp)
                    .alpha(1f - motion.value), color = MaterialTheme.colorScheme.outlineVariant)
            }
            listOf(Triple("动态", activityCount, MyActivitiesKey(account.owner)),
                Triple("关注", follows.size, CollectionKey("author")),
                Triple("屏蔽", blocked.size, CollectionKey("blocked"))).forEachIndexed { index, (label, count, destination) ->
                val regularX = width * (index / 3f)
                val expandedX = side
                val x = regularX + (expandedX - regularX) * motion.value
                val y = 114.dp + (56.dp + 48.dp * index - 114.dp) * motion.value
                val regularWidth = width / 3
                val counterWidth = regularWidth + (width - side - regularWidth) * motion.value
                ProfileCounter(label, count, motion.value, Modifier.offset { IntOffset(x.roundToPx(), y.roundToPx()) }.width(counterWidth).height(56.dp)
                    .quietClick { if (destination !is MyActivitiesKey || !account.restoring) open(destination) })
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 24.dp)) {
            listOf(
                Triple("later", "稍后再看", CollectionKey("later")),
                Triple("history", "历史记录", CollectionKey("history")),
                Triple("favorite", "我的收藏", CollectionKey("favorite")),
                Triple("download", "下载管理", TransfersKey),
            ).forEach { (icon, label, destination) ->
                Column(Modifier.weight(1f).quietClick { open(destination) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ProfileGlyph(icon, Pink, Modifier.size(26.dp))
                    Text(label, Modifier.padding(top = 7.dp), fontSize = 12.sp, maxLines = 1)
                }
            }
        }
        Text("更多服务", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), fontSize = 14.sp)
        Row(Modifier.fillMaxWidth().height(58.dp).quietClick { open(SettingsKey) }.padding(horizontal = 26.dp), verticalAlignment = Alignment.CenterVertically) {
            ProfileGlyph("settings", Pink, Modifier.size(22.dp))
            Text("设置", Modifier.weight(1f).padding(start = 18.dp), fontSize = 15.sp)
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (editing) key(account.owner) {
        LocalProfileEditor(app, account.owner, profile, account.username.orEmpty()) { editing = false }
    }
}

@Composable
private fun ProfileCounter(label: String, count: Int, progress: Float, modifier: Modifier) {
    val textMeasurer = rememberTextMeasurer()
    val numberStyle = LocalTextStyle.current.copy(fontSize = 16.sp)
    val reservedWidth = remember(textMeasurer, numberStyle) { textMeasurer.measure("999+", numberStyle).size.width }
    Layout(content = {
        val key = when (label) { "动态" -> "activity"; "关注" -> "follow"; else -> "blocked" }
        Text(if (count > 999) "999+" else count.toString(), Modifier.testTag("mine_${key}_count"), fontSize = (21f - 5f * progress).sp)
        Text(label, Modifier.testTag("mine_${key}_label"), fontSize = (12f + progress).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, modifier = modifier) { measurables, constraints ->
        val number = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val caption = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = 8.dp.roundToPx()
        val slot = (reservedWidth * (21f - 5f * progress) / 16f).toInt()
        val horizontal = (progress * 2).coerceAtMost(1f)
        val vertical = ((progress - .5f) * 2).coerceIn(0f, 1f)
        fun interpolate(start: Int, end: Int, fraction: Float) = (start + (end - start) * fraction).toInt()
        layout(width, height) {
            number.placeRelative(interpolate((width - number.width) / 2, width - slot, horizontal),
                interpolate(5.dp.roundToPx(), (height - number.height) / 2, vertical))
            caption.placeRelative(interpolate((width - caption.width) / 2, width - slot - gap - caption.width, horizontal),
                interpolate(5.dp.roundToPx() + number.height + 3.dp.roundToPx(), (height - caption.height) / 2, vertical))
        }
    }
}

@Composable
internal fun ProfileAvatar(path: String?, modifier: Modifier) {
    if (path == null) Image(painterResource(R.drawable.paw_logo), "头像", modifier.background(Color(0xFF292A30)), contentScale = ContentScale.Fit)
    else AsyncImage(path, "头像", modifier, contentScale = ContentScale.Crop)
}

@Composable
internal fun currentLocalProfile(app: AppViewModel, owner: String): LocalProfile = key(owner) {
    val flow = remember(app, owner) { app.repo.localProfiles.profile(owner) }
    val profile by flow.collectAsStateWithLifecycle(LocalProfile())
    profile
}

@Composable
internal fun UserProfileAvatar(app: AppViewModel, modifier: Modifier = Modifier) {
    val account by app.account.collectAsStateWithLifecycle()
    ProfileAvatar(currentLocalProfile(app, account.owner).avatar, modifier.clip(CircleShape))
}

@Composable
private fun LocalProfileEditor(app: AppViewModel, owner: String, profile: LocalProfile, defaultName: String, dismiss: () -> Unit) {
    var nickname by rememberSaveable { mutableStateOf(profile.nickname.ifBlank { defaultName }) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) selected = uri.toString()
    }
    ExpandedContentSheet(onDismiss = { if (!saving) dismiss() }) {
        Text("编辑资料", fontSize = 18.sp, modifier = Modifier.padding(bottom = 18.dp))
        Column(Modifier.align(Alignment.CenterHorizontally).clickable(enabled = !saving) {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }, horizontalAlignment = Alignment.CenterHorizontally) {
            ProfileAvatar(selected ?: profile.avatar, Modifier.size(86.dp).clip(CircleShape))
            Text("更换头像", fontSize = 13.sp, color = Pink, modifier = Modifier.padding(10.dp))
        }
        OutlinedTextField(nickname, { if (it.length <= 64) nickname = it }, singleLine = true, enabled = !saving,
            label = { Text("本地昵称") }, modifier = Modifier.fillMaxWidth().testTag("local_nickname_input"))
        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Text("仅保存在本机", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp))
        Button(onClick = {
            saving = true
            scope.launch {
                try {
                    app.repo.localProfiles.save(owner, nickname, selected?.let(Uri::parse))
                    dismiss()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    error = "无法保存资料，请重新选择图片后重试"
                } finally { saving = false }
            }
        }, enabled = !saving, modifier = Modifier.fillMaxWidth().testTag("save_local_profile")) { Text(if (saving) "保存中" else "保存") }
    }
}
