package pw.pawchive.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

internal fun useLandscapeFullscreen(displayRatio: Float): Boolean =
    displayRatio.isFinite() && displayRatio >= 1.1f

fun displayVideoRatio(width: Int, height: Int, rotation: Int = 0, pixelRatio: Float = 1f): Float {
    if (width <= 0 || height <= 0 || !pixelRatio.isFinite() || pixelRatio <= 0f) return 0f
    val ratio = width.toFloat() / height * pixelRatio
    return if (rotation % 180 != 0) 1f / ratio else ratio
}

/** Read only local metadata before opening a downloaded video directly in fullscreen. */
internal fun localDisplayRatio(context: Context, uri: Uri): Float {
    if (uri.scheme != "content" && uri.scheme != "file") return 0f
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        displayVideoRatio(width, height, rotation)
    } catch (_: RuntimeException) {
        0f
    } finally {
        runCatching { retriever.release() }
    }
}
