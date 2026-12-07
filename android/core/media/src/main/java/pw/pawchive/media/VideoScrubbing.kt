package pw.pawchive.media

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToLong

private class ScrubActions(
    val start: () -> Long?, val duration: () -> Long,
    val preview: (Long) -> Unit, val finish: () -> Unit,
    val cancel: () -> Unit, val tap: (Offset) -> Unit,
)

/** Surface: relative 100s per viewport, measured on device; track: absolute full duration. */
@Composable
internal fun Modifier.videoScrubInput(
    enabled: Boolean, track: Boolean = false, onStart: () -> Long?, duration: () -> Long,
    onPreview: (Long) -> Unit, onFinish: () -> Unit, onCancel: () -> Unit,
    onTap: (Offset) -> Unit = {},
    onDoubleTap: (() -> Unit)? = null,
    onVerticalStart: (Offset, Int) -> Boolean = { _, _ -> false },
    onVerticalDrag: (Float) -> Unit = {},
    onVerticalEnd: () -> Unit = {},
    pinchEnabled: Boolean = false,
    onPinch: (scale: Float, pan: Offset, center: Offset, viewport: IntSize) -> Unit = { _, _, _, _ -> },
): Modifier {
    val actions by rememberUpdatedState(ScrubActions(onStart, duration, onPreview, onFinish, onCancel, onTap))
    val verticalStart by rememberUpdatedState(onVerticalStart)
    val verticalDrag by rememberUpdatedState(onVerticalDrag)
    val verticalEnd by rememberUpdatedState(onVerticalEnd)
    val transform by rememberUpdatedState(onPinch)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    return pointerInput(enabled, track, pinchEnabled) { coroutineScope {
        var pendingTap: Job? = null
        var firstTapAt = 0L
        var firstTapPosition = Offset.Zero
        val tapTimeout = viewConfiguration.doubleTapTimeoutMillis
        fun dispatchTap(position: Offset, uptime: Long) {
            val onDouble = doubleTap
            val interval = uptime - firstTapAt
            if (onDouble == null) actions.tap(position)
            else if (pendingTap?.isActive == true &&
                interval in viewConfiguration.doubleTapMinTimeMillis..tapTimeout &&
                (position - firstTapPosition).getDistance() <= viewConfiguration.touchSlop * 2f) {
                pendingTap?.cancel()
                onDouble()
            } else {
                pendingTap?.cancel()
                firstTapAt = uptime
                firstTapPosition = position
                pendingTap = launch {
                    delay(tapTimeout)
                    actions.tap(position)
                }
            }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // A child button or the track owns its gesture before the surrounding surface.
            if (down.isConsumed) {
                pendingTap?.cancel()
                return@awaitEachGesture
            }
            if (track && enabled) down.consume()
            var active = false
            var vertical = false
            var finished = false
            var pinching = false
            var base = 0L
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (pinching || fingers >= 2 && pinchEnabled) {
                        if (!pinching) {
                            if (event.changes.any { it.isConsumed }) break
                            pendingTap?.cancel()
                            if (active) { actions.cancel(); active = false }
                            if (vertical) { verticalEnd(); vertical = false }
                            pinching = true
                        }
                        if (fingers >= 2) {
                            val factor = event.calculateZoom()
                            val pan = event.calculatePan()
                            val center = event.calculateCentroid(useCurrent = false)
                            if (center.isSpecified && factor.isFinite() && factor > 0f &&
                                (factor != 1f || pan != Offset.Zero)) transform(factor, pan, center, size)
                        }
                        event.changes.forEach { it.consume() }
                        if (fingers == 0) break
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || fingers >= 2) break
                    val delta = change.position - down.position
                    if (!change.pressed) {
                        if (vertical) {
                            change.consume()
                        } else if (active) {
                            change.consume(); finished = true; actions.finish()
                        } else if (delta.getDistance() <= viewConfiguration.touchSlop) {
                            if (track && enabled) {
                                if (actions.start() != null) {
                                    actions.preview((change.position.x / size.width.coerceAtLeast(1) * actions.duration()).roundToLong())
                                    actions.finish()
                                }
                                change.consume()
                            } else if (!track) { change.consume(); dispatchTap(change.position, change.uptimeMillis) }
                        }
                        break
                    }
                    if (!active && !vertical) {
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) {
                            pendingTap?.cancel()
                            if (track || !verticalStart(down.position, size.width)) break
                            vertical = true
                        }
                    }
                    if (vertical) {
                        change.consume()
                        // Slop decides ownership. Once claimed, count the entire drag.
                        verticalDrag(-delta.y / size.height.coerceAtLeast(1))
                        continue
                    }
                    if (!active) {
                        if (abs(delta.x) <= viewConfiguration.touchSlop) continue
                        pendingTap?.cancel()
                        if (!enabled) break
                        base = actions.start() ?: break
                        active = true
                    }
                    change.consume()
                    val width = size.width.coerceAtLeast(1).toFloat()
                    val target = if (track) (change.position.x / width * actions.duration()).roundToLong()
                        else ((base + delta.x / width * 100_000.0) / 1000).roundToLong() * 1000
                    actions.preview(target)
                }
            } finally {
                if (vertical) verticalEnd()
                if (active && !finished) actions.cancel()
            }
        }
    } }
}

internal fun clampVideoOffset(offset: Offset, videoWidth: Float, videoHeight: Float, viewport: IntSize, scale: Float): Offset {
    val maxX = ((videoWidth * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val maxY = ((videoHeight * scale - viewport.height) / 2f).coerceAtLeast(0f)
    return Offset(
        if (maxX > 0f) offset.x.coerceIn(-maxX, maxX) else 0f,
        if (maxY > 0f) offset.y.coerceIn(-maxY, maxY) else 0f,
    )
}

internal fun videoZoomLimit(source: IntSize, fittedWidth: Float, fittedHeight: Float): Float {
    if (source.width <= 0 || source.height <= 0 || fittedWidth <= 0f || fittedHeight <= 0f) return 2f
    // A low-resolution clip still needs a usable range for inspecting details.
    val pixelScale = minOf(source.width / fittedWidth, source.height / fittedHeight)
    return (pixelScale * 1.5f).coerceIn(2f, 4f)
}
