package app.player.feature.video.floating

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure window math for the floating player. */
class FloatingGeometryTest {

    private val area = SafeArea(0, 100, 1080, 2000)

    @Test
    fun `window ratio follows the aspect mode`() {
        assertEquals(9f / 16f, FloatingGeometry.windowAspect(1, 2f, 9f / 16f), 1e-6f)
        assertEquals(4f / 3f, FloatingGeometry.windowAspect(3, 2f, 9f / 16f), 1e-6f)
        assertEquals(2f, FloatingGeometry.windowAspect(0, 2f, 9f / 16f), 1e-6f)
    }

    @Test
    fun `size never exceeds the safe area and falls back for a bad ratio`() {
        val (w, h) = FloatingGeometry.size(5000, 1f, area, 200)
        assertEquals(1080, w)
        assertEquals(1080, h)
        assertEquals(16f / 9f, FloatingGeometry.size(100, Float.NaN, area, 10).let { it.first.toFloat() / it.second }, 0.01f)
    }

    @Test
    fun `clamp keeps the window inside and snap sticks to a near edge`() {
        val clamped = FloatingGeometry.clamp(WindowBounds(-50, 1990, 300, 200), area)
        assertEquals(0, clamped.x)
        assertEquals(1800, clamped.y)
        assertEquals(0, FloatingGeometry.snap(WindowBounds(10, 1500, 300, 200), area, 24).x)
        assertEquals(1080 - 300, FloatingGeometry.snap(WindowBounds(760, 1500, 300, 200), area, 24).x)
        assertEquals(700, FloatingGeometry.snap(WindowBounds(700, 1500, 300, 200), area, 24).x)
    }

    @Test
    fun `resize follows the dominant axis and keeps the minimum`() {
        val start = WindowBounds(100, 100, 400, 225)
        val byX = FloatingGeometry.resize(start, dx = 100, dy = 0, aspect = 16f / 9f, area = area, minWidth = 200)
        assertEquals(500, byX.width)
        val shrunk = FloatingGeometry.resize(start, dx = -1000, dy = 0, aspect = 16f / 9f, area = area, minWidth = 200)
        assertEquals(200, shrunk.width)
    }

    @Test
    fun `reposition keeps the relative placement after rotation`() {
        val portrait = SafeArea(0, 100, 1080, 2000)
        val landscape = SafeArea(0, 0, 2000, 1080)
        val before = WindowBounds(0, 100, 400, 225) // top-left corner
        val after = FloatingGeometry.reposition(before, portrait, landscape, 16f / 9f, 200)
        assertEquals(0, after.x)
        assertEquals(0, after.y)
    }

    @Test
    fun `seek target stays inside the media`() {
        assertEquals(0L, FloatingGeometry.seekTarget(2_000, -5_000, 60_000))
        assertEquals(60_000L, FloatingGeometry.seekTarget(58_000, 5_000, 60_000))
        assertEquals(70_000L, FloatingGeometry.seekTarget(60_000, 10_000, 0L))
    }
}
