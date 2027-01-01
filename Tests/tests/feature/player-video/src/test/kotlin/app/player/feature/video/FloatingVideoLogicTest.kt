package app.player.feature.video

import app.player.feature.video.floating.FloatingGeometry
import app.player.feature.video.floating.FloatingVideoState
import app.player.feature.video.floating.SafeArea
import app.player.feature.video.floating.SharedResource
import app.player.feature.video.floating.WindowBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingVideoLogicTest {
    private val area = SafeArea(0, 100, 1080, 2300)
    private val aspect = 16f / 9f

    @Test fun moveStaysInsideSafeArea() {
        val b = FloatingGeometry.clamp(WindowBounds(-500, 5000, 640, 360), area)
        assertEquals(WindowBounds(0, 1940, 640, 360), b)
    }

    @Test fun snapsToAllFourEdges() {
        assertEquals(WindowBounds(0, 100, 640, 360), FloatingGeometry.snap(WindowBounds(30, 130, 640, 360), area, 48))
        assertEquals(WindowBounds(440, 1940, 640, 360), FloatingGeometry.snap(WindowBounds(420, 1900, 640, 360), area, 48))
        assertEquals(WindowBounds(200, 900, 640, 360), FloatingGeometry.snap(WindowBounds(200, 900, 640, 360), area, 48))
    }

    @Test fun resizeKeepsAspectAndLimits() {
        val start = WindowBounds(0, 100, 640, 360)
        for (d in listOf(-5000, -100, 100, 5000)) {
            val r = FloatingGeometry.resize(start, d, 0, aspect, area, 400)
            assertEquals(aspect, r.width.toFloat() / r.height, 0.02f)
            assertTrue(r.width in 400..1080)
        }
    }

    @Test fun portraitVideoNeverExceedsHeight() {
        val (w, h) = FloatingGeometry.size(1080, 0.42f, SafeArea(0, 0, 1080, 1000), 400)
        assertTrue(h <= 1000 && w <= 1080)
    }

    @Test fun rotationKeepsWindowOnScreen() {
        val to = SafeArea(100, 0, 2400, 1080)
        val r = FloatingGeometry.reposition(WindowBounds(440, 1940, 640, 360), area, to, aspect, 400)
        assertEquals(to.right, r.x + r.width)
        assertEquals(to.bottom, r.y + r.height)
    }

    @Test fun seekTenSecondsWithEnds() {
        assertEquals(0L, FloatingGeometry.seekTarget(4_000, -10_000, 60_000))
        assertEquals(30_000L, FloatingGeometry.seekTarget(20_000, 10_000, 60_000))
        assertEquals(60_000L, FloatingGeometry.seekTarget(55_000, 10_000, 60_000))
        assertEquals(65_000L, FloatingGeometry.seekTarget(55_000, 10_000, 0))
    }

    @Test fun subtitleBottomIsRelativeToVideoFrame() {
        // 1080x2000 box, 16:9 frame = 607.5 px tall.
        val gap = (2000 - 607.5f) / 2
        val box = (gap + 0.08f * 607.5f) / 2000
        assertEquals(0.08f, FloatingGeometry.frameBottom(box, 1080, 2000, aspect), 0.001f)
    }

    @Test fun connectionReleasedOnlyWhenBothSidesLetGo() {
        var created = 0
        var released = 0
        val r = SharedResource({ ++created }, { released++ })
        r.acquireUi()
        r.acquireFloating()
        r.releaseUi()
        assertEquals(0, released)
        r.acquireUi()
        r.releaseFloating()
        assertEquals(0, released)
        r.releaseUi()
        assertEquals(1 to 1, created to released)
    }

    @Test fun windowAspectFollowsPlayerMode() {
        assertEquals(1.5f, FloatingGeometry.windowAspect(0, 1.5f, 2f))
        assertEquals(2f, FloatingGeometry.windowAspect(1, 1.5f, 2f))
        assertEquals(2f, FloatingGeometry.windowAspect(2, 1.5f, 2f))
        assertEquals(4f / 3f, FloatingGeometry.windowAspect(3, 1.5f, 2f))
    }

    @Test fun stateOpenCloseAndReturn() {
        val s = FloatingVideoState()
        s.open(0.1f)
        assertTrue(s.active.value)
        s.requestReturn()
        s.closed()
        assertFalse(s.active.value)
        assertTrue(s.consumeReturnRequest())
        assertFalse(s.consumeReturnRequest())
    }
}
