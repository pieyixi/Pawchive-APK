package pw.pawchive.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoGeometryTest {
    @Test fun lowResolutionAndUnknownVideoStillAllowZoom() {
        assertEquals(2f, videoZoomLimit(IntSize(640, 360), 1920f, 1080f), 0f)
        assertEquals(2f, videoZoomLimit(IntSize.Zero, 1920f, 1080f), 0f)
    }

    @Test fun higherResolutionGetsMoreRoomUpToFourTimes() {
        assertEquals(3f, videoZoomLimit(IntSize(3840, 2160), 1920f, 1080f), 0f)
        assertEquals(4f, videoZoomLimit(IntSize(7680, 4320), 1920f, 1080f), 0f)
    }

    @Test fun panStopsAtTheImageEdgeAndCentersTheLetterboxedAxis() {
        val viewport = IntSize(1920, 1080)
        val swipe = Offset(2000f, -2000f)
        assertEquals(Offset(0f, -540f), clampVideoOffset(swipe, 608f, 1080f, viewport, 2f))
        assertEquals(Offset.Zero, clampVideoOffset(swipe, 608f, 1080f, viewport, 1f))
    }
}
