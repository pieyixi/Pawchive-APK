package pw.pawchive.app

import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Scalable contours measured from the supplied screenshot, including the enclosed holes. */
@Composable
internal fun ProfileGlyph(name: String, color: Color, modifier: Modifier) {
    val context = LocalContext.current
    val cache = remember(context) { (context.applicationContext as PawApplication).container.profileIcons }
    val images by cache.images.collectAsStateWithLifecycle()
    val pixels = with(LocalDensity.current) { 26.dp.roundToPx() }
    val settingPixels = with(LocalDensity.current) { 22.dp.roundToPx() }
    LaunchedEffect(pixels, settingPixels) { cache.request(pixels, settingPixels) }
    val drawable = when (name) {
        "download" -> R.drawable.ic_profile_download
        "history" -> R.drawable.ic_profile_history
        "favorite" -> R.drawable.ic_profile_favorite
        "later" -> R.drawable.ic_profile_later
        else -> R.drawable.ic_profile_settings
    }
    val bitmap = images?.takeIf { it.pixels == pixels }?.let { if (name == "settings") it.settings else it.shortcuts[name] }
    val painter = if (bitmap != null) remember(bitmap) { BitmapPainter(bitmap, filterQuality = FilterQuality.High) } else painterResource(drawable)
    Icon(painter, null, modifier, tint = color)
}
