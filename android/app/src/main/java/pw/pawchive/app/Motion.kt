package pw.pawchive.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset

/** Shared parent/child motion; NavDisplay owns interruption and predictive progress. */
internal object PawMotion {
    fun page() = tween<IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)
    // Calibrated against the moving edge in the reference screen recording.
    private val searchEnterEasing = CubicBezierEasing(.215f, .61f, .355f, 1f)
    fun searchEnter() = tween<IntOffset>(durationMillis = 400, easing = searchEnterEasing)
    fun searchExit() = tween<IntOffset>(durationMillis = 440, easing = FastOutSlowInEasing)
    fun <T> section() = tween<T>(durationMillis = 220, easing = FastOutSlowInEasing)
}
