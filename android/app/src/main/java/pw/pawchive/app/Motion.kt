package pw.pawchive.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.IntOffset

/** Shared parent/child motion; NavDisplay owns interruption and predictive progress. */
internal object PawMotion {
    // Measured from the reference's foreground edge: critical damping, angular frequency ~16.7/s.
    fun page() = spring<IntOffset>(dampingRatio = 1f, stiffness = 280f, visibilityThreshold = IntOffset(1, 1))
    fun pageDim() = spring<Float>(dampingRatio = 1f, stiffness = 280f, visibilityThreshold = .001f)
    // Calibrated against the moving edge in the reference screen recording.
    private val searchEnterEasing = CubicBezierEasing(.215f, .61f, .355f, 1f)
    fun searchEnter() = tween<IntOffset>(durationMillis = 400, easing = searchEnterEasing)
    fun searchExit() = tween<IntOffset>(durationMillis = 440, easing = FastOutSlowInEasing)
    fun <T> section() = tween<T>(durationMillis = 220, easing = FastOutSlowInEasing)
}
