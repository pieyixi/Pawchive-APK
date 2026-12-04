package pw.pawchive.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.res.ResourcesCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

@Immutable
internal data class ProfileBitmaps(val pixels: Int, val shortcuts: Map<String, ImageBitmap>, val settings: ImageBitmap)

/** Draw once at four times the actual device pixel size; high-quality sampling is used at display. */
internal class ProfileIconCache(private val context: Context, private val scope: CoroutineScope) {
    val images = MutableStateFlow<ProfileBitmaps?>(null)
    private var job: Job? = null
    private var requested = 0
    init { request((context.resources.displayMetrics.density * 26).roundToInt(), (context.resources.displayMetrics.density * 22).roundToInt()) }
    fun request(pixels: Int, settingPixels: Int) {
        if (images.value?.pixels == pixels || requested == pixels && job?.isActive == true) return
        requested = pixels
        job?.cancel()
        job = scope.launch(Dispatchers.Default) {
            val resources = mapOf("download" to R.drawable.ic_profile_download, "history" to R.drawable.ic_profile_history,
                "favorite" to R.drawable.ic_profile_favorite, "later" to R.drawable.ic_profile_later)
            val ready = ProfileBitmaps(pixels, resources.mapValues { render(it.value, pixels) }, render(R.drawable.ic_profile_settings, settingPixels))
            ensureActive()
            images.value = ready
        }
    }
    private fun render(resource: Int, pixels: Int): ImageBitmap {
        val vector = requireNotNull(ResourcesCompat.getDrawable(context.resources, resource, null)).mutate()
        val raster = pixels * 4
        val bitmap = Bitmap.createBitmap(raster, raster, Bitmap.Config.ARGB_8888)
        vector.setBounds(0, 0, raster, raster)
        vector.draw(Canvas(bitmap))
        return bitmap.asImageBitmap()
    }
}
