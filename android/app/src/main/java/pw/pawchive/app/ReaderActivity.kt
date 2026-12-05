package pw.pawchive.app

import android.content.*
import android.os.*
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import pw.pawchive.data.*
import pw.pawchive.download.downloadedWorkFiles
import pw.pawchive.download.LocalActivityStore
import pw.pawchive.media.reader.*

/** Hitomi-style full-screen reader window; parent navigation/insets remain intact. */
class ReaderActivity : ComponentActivity() {
    private val volume = VolumePageTurnDispatcher()
    private val handledKeys = mutableSetOf<Int>()

    companion object {
        fun intent(context: Context, service: String, user: String, post: String, page: Int) = Intent()
            .setComponent(ComponentName(BuildConfig.APPLICATION_ID, ReaderActivity::class.java.name))
            .putExtra("service", service).putExtra("user", user).putExtra("post", post).putExtra("page", page)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun downloadedIntent(context: Context, row: DownloadRow) = Intent(context, ReaderActivity::class.java)
            .putExtra("downloadId", row.id)
        fun localActivityIntent(context: Context, owner: String, activity: String, uri: String) =
            Intent(context, ReaderActivity::class.java).putExtra("activityOwner", owner)
                .putExtra("activityId", activity).putExtra("activityMedia", uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val container = (application as PawApplication).container
        val appearanceWindow = AppearanceWindow(this, container.repository.appearance.state.value)
        super.onCreate(savedInstanceState)
        appearanceWindow.awaitFirstComposition()
        val repository = container.repository
        val downloadId = intent.getStringExtra("downloadId")
        val activityId = intent.getStringExtra("activityId")
        val local = downloadId != null || activityId != null
        val service = intent.getStringExtra("service").orEmpty()
        val user = intent.getStringExtra("user").orEmpty()
        val postId = intent.getStringExtra("post").orEmpty()
        if (!local && (service.isEmpty() || user.isEmpty() || postId.isEmpty())) return finish()
        val initialPage = intent.getIntExtra("page", 0)
        setContent {
            val appearance by repository.appearance.state.collectAsStateWithLifecycle()
            val settings by repository.readerSettings.collectAsStateWithLifecycle<ReaderSettings?>(null)
            var post by remember { mutableStateOf<Post?>(null) }
            var localRows by remember { mutableStateOf(emptyList<DownloadRow>()) }
            val localPages = remember(localRows) { localRows.map { Uri.parse(it.destination) } }
            var localStart by remember { mutableIntStateOf(0) }
            var error by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(service, user, postId, downloadId, activityId) {
                try {
                    if (activityId != null) {
                        val owner = repository.account.first { !it.restoring }.owner
                        check(owner == intent.getStringExtra("activityOwner")) { "动态暂不可用" }
                        val entry = LocalActivityStore(this@ReaderActivity, repository.dao).load(owner, activityId)
                            ?: error("动态暂不可用")
                        val images = entry.media.filterNot { it.isVideo }
                        localStart = images.indexOfFirst { it.uri == intent.getStringExtra("activityMedia") }.coerceAtLeast(0)
                        localRows = images.mapIndexed { index, image ->
                            DownloadRow(index.toString(), image.name, "", image.uri, "complete", image.bytes, image.bytes)
                        }
                        post = Post(entry.id, "", "", entry.title.ifBlank { "本地动态" },
                            attachments = images.mapIndexed { index, _ -> RemoteFile("$index.jpg", "/$index.jpg") })
                    } else if (downloadId == null) {
                        post = repository.cachedPosts("post:$service:$user:$postId").firstOrNull() ?: repository.post(service, user, postId)
                    } else {
                        val selected = repository.dao.download(downloadId) ?: error("下载记录不存在")
                        val rows = selected.postKey?.let { key ->
                            downloadedWorkFiles(repository, key).first().images.flatMap { it.rows }.filter { it.status == "complete" }
                        } ?: listOf(selected)
                        localStart = rows.indexOfFirst { it.id == selected.id }.coerceAtLeast(0)
                        localRows = rows
                        val title = selected.postKey?.let { repository.dao.downloadWork(it)?.title } ?: selected.name
                        post = Post(selected.id, "", "", title, attachments = rows.map { RemoteFile(it.name, "/${it.id}") })
                    }
                }
                catch (e: Exception) { if (e is CancellationException) throw e; error = e.message }
            }
            val loaded = appearance ?: return@setContent
            val dark = loaded.dark ?: isSystemInDarkTheme()
            SideEffect {
                appearanceWindow.apply(dark, loaded.dark)
            }
            PawTheme(dark) {
                val notices = remember { MutableSharedFlow<String>(extraBufferCapacity = 8) }
                val download = rememberWorkDownload(container.downloads) { notices.tryEmit(it) }
                val ready = post
                Box(Modifier.fillMaxSize()) {
                    if (ready != null && settings != null && ready.images.isNotEmpty()) {
                        val initialSettings = remember { settings!! }
                        CompositionLocalProvider(LocalVolumePageTurn provides volume) {
                            ReaderScreen(ready.title, remember(ready) { ready.images }, if (local) localStart else initialPage, initialSettings,
                                onSettingsChange = { value -> lifecycleScope.launch { repository.setReaderSettings(value) } },
                                onProgress = { page ->
                                    if (!local) lifecycleScope.launch(Dispatchers.IO) {
                                        repository.dao.metadata(Metadata("reader:$service:$user:$postId", page.toString()))
                                    }
                                },
                                onBack = { finish() }, onDownload = { files, original -> download(ready, files, original, null) },
                                timerDialog = { initial, onConfirm, onDismiss ->
                                    ReaderTimerDialog("自动翻页间隔（秒）", 1..60, initial, onConfirm, onDismiss)
                                },
                                localPages = localPages,
                                pageInfo = if (!local) null else { page ->
                                    localRows.getOrNull(page)?.let { DownloadFileInformation(it, compact = true) }
                                })
                        }
                    } else if (error != null) Page("图片阅读", { finish() }) { StatusContent(false, error) }
                    else if (ready != null && ready.images.isEmpty()) Page("图片阅读", { finish() }) { StatusContent(false, "没有图片") }
                    else Box(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background).safeDrawingPadding()) { StatusContent(true) }
                    PawNoticeHost(notices, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val delta = when (keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> -1; KeyEvent.KEYCODE_VOLUME_DOWN -> 1; else -> 0 }
        if (delta != 0 && volume.turn(delta)) { handledKeys.add(keyCode); return true }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (handledKeys.remove(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }
}
