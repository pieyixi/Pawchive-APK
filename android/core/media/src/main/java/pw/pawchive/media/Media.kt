package pw.pawchive.media

import android.content.Context
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import pw.pawchive.data.*
import okio.Path.Companion.toOkioPath

fun installImageLoader(context: Context) {
    SingletonImageLoader.setSafe {
        ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = { siteClient(readTimeoutSeconds = 30) }))
            if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
        }.memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.16).build() }
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("images").toOkioPath()).maxSizeBytes(256L * 1024 * 1024).build() }
            .build()
    }
}

/** Use the preview cache and the same video-frame fallback when keeping an offline cover. */
suspend fun loadArtworkPreview(context: Context, thumbnail: String?, file: RemoteFile?): android.graphics.Bitmap? {
    val loader = SingletonImageLoader.get(context)
    suspend fun load(model: Any): android.graphics.Bitmap? {
        val request = ImageRequest.Builder(context).data(model).size(480).scale(Scale.FIT)
            .allowHardware(false).build()
        val image = (loader.execute(request) as? SuccessResult)?.image ?: return null
        val longest = maxOf(image.width, image.height, 480)
        val width = (image.width.toLong() * 480 / longest).toInt().coerceAtLeast(1)
        val height = (image.height.toLong() * 480 / longest).toInt().coerceAtLeast(1)
        return image.toBitmap(width, height)
    }
    for (url in listOfNotNull(thumbnail, file?.thumbnail).distinct()) {
        load(url)?.let { return it }
    }
    return if (file?.isVideo == true) firstVideoFrame(context, file)?.let { load(it) } else null
}

@Composable
fun VideoCoverPlaceholder(modifier: Modifier = Modifier) {
    val brush = remember { Brush.linearGradient(listOf(Color(0xFF303038), Color(0xFF16161A))) }
    Box(modifier.background(brush)) {
        Icon(Icons.Outlined.Videocam, null, Modifier.align(Alignment.BottomStart).padding(6.dp).size(17.dp),
            tint = Color.White.copy(alpha = .55f))
    }
}

private val thumbnailMemoryKeys = object : LinkedHashMap<String, MemoryCache.Key>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemoryCache.Key>?): Boolean = size > 128
}

private fun rememberThumbnailMemoryKey(url: String, key: MemoryCache.Key?) {
    if (key == null) return
    synchronized(thumbnailMemoryKeys) { thumbnailMemoryKeys[url] = key }
}

private fun cachedThumbnailMemoryKey(url: String): MemoryCache.Key? =
    synchronized(thumbnailMemoryKeys) { thumbnailMemoryKeys[url] }

@Composable
private fun VideoFallbackFrame(file: RemoteFile, failed: Boolean, onFrame: (java.io.File?) -> Unit) {
    val context = LocalContext.current
    val frame by produceState<java.io.File?>(null, file.path, failed) {
        if (failed) value = firstVideoFrame(context.applicationContext, file)
    }
    LaunchedEffect(frame) { onFrame(frame) }
}

@Composable
fun PreviewImage(file: RemoteFile?, modifier: Modifier = Modifier, description: String? = null, scale: ContentScale = ContentScale.Fit, background: Color = MaterialTheme.colorScheme.background, videoPlaceholder: Boolean = true, onBitmap: ((android.graphics.Bitmap) -> Unit)? = null) {
    var failed by remember(file?.path) { mutableStateOf(false) }
    var coverReady by remember(file) { mutableStateOf(false) }
    var frame by remember(file?.path) { mutableStateOf<java.io.File?>(null) }
    val isVideo = file?.isVideo == true
    val context = LocalContext.current
    if (file != null && isVideo && failed) {
        VideoFallbackFrame(file, failed) { frame = it }
    }
    Box(modifier.background(background), contentAlignment = Alignment.Center) {
        if (isVideo) {
            if (videoPlaceholder && !coverReady) VideoCoverPlaceholder(Modifier.matchParentSize())
        } else if (file == null || failed) {
            Text(if (file == null) "暂无封面" else "预览暂不可用", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        if (file != null) {
            val thumbnailUrl = file.thumbnail
            val model: Any = frame ?: remember(context, thumbnailUrl) {
                val placeholder = cachedThumbnailMemoryKey(thumbnailUrl)
                ImageRequest.Builder(context)
                    .data(thumbnailUrl)
                    .apply { if (placeholder != null) placeholderMemoryCacheKey(placeholder) }
                    .build()
            }
            AsyncImage(model = model, contentDescription = description,
                modifier = Modifier.fillMaxSize(), contentScale = scale,
                onError = {
                    if (isVideo && coverReady) coverReady = false
                    if (frame == null && !failed) failed = true
                },
                onSuccess = {
                    if (frame == null) rememberThumbnailMemoryKey(thumbnailUrl, it.result.memoryCacheKey)
                    if (isVideo && !coverReady) coverReady = true
                    if (frame == null && failed) failed = false
                    if (onBitmap != null) (it.result.image as? coil3.BitmapImage)?.bitmap?.let(onBitmap)
                })
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPage(file: RemoteFile, onBack: () -> Unit) {
    var requested by remember { mutableStateOf(false) }
    var position by rememberSaveable(file.path) { mutableLongStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!requested) {
            PreviewImage(file, Modifier.fillMaxSize())
            Button(onClick = { requested = true }, modifier = Modifier.align(Alignment.Center).size(80.dp), shape = androidx.compose.foundation.shape.CircleShape) { Text("▶", fontSize = 28.sp) }
        } else {
            val player = remember(file.path) {
                ExoPlayer.Builder(context).build().apply {
                    addListener(object : Player.Listener { override fun onPlayerError(e: PlaybackException) { error = "播放失败，请重试" } })
                    setMediaItem(MediaItem.fromUri(file.original)); seekTo(position); prepare(); playWhenReady = true
                }
            }
            AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = true } }, modifier = Modifier.fillMaxSize(), onRelease = { it.player = null })
            DisposableEffect(player, lifecycle) {
                val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { position = player.currentPosition; player.pause() } }
                lifecycle.addObserver(observer)
                onDispose { position = player.currentPosition; lifecycle.removeObserver(observer); player.release() }
            }
        }
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).size(48.dp)) { Text("‹", color = Color.White, fontSize = 30.sp) }
        error?.let { message -> Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .8f)).padding(16.dp)) {
            Text(message, color = Color.White); TextButton(onClick = { requested = false; error = null }) { Text("重试") }
        } }
    }
}
