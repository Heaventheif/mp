package app.player.playback.engine

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * H8/U2.4 regression: the tracker records the exact attachment variant and
 * clears ONLY on a matching instance, for all four setVideo and clearVideo
 * forms. A mismatched detach must not leave a stale target, and a matching
 * one must not leave a dangling reference.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoOutputTrackerTest {

    private val tracker = VideoOutputTracker()

    private fun appContext() = RuntimeEnvironment.getApplication()

    @Test
    fun `all four attach forms are tracked by variant`() {
        tracker.set(Surface(android.graphics.SurfaceTexture(0)))
        assertEquals("surface", tracker.currentTargetVariant())
        assertNotNull(tracker.currentTargetVariant())

        val sv = SurfaceView(appContext())
        tracker.setView(sv)
        assertEquals("surfaceView", tracker.currentTargetVariant())

        tracker.setHolder(sv.holder)
        assertEquals("surfaceHolder", tracker.currentTargetVariant())

        val tv = TextureView(appContext())
        tracker.setTexture(tv)
        assertEquals("textureView", tracker.currentTargetVariant())
    }

    @Test
    fun `detach with a different instance never clears the tracked target`() {
        val tracked = SurfaceView(appContext())
        tracker.setView(tracked)
        tracker.clearView(SurfaceView(appContext()))
        assertEquals("surfaceView", tracker.currentTargetVariant())

        val trackedSurface = Surface(android.graphics.SurfaceTexture(0))
        tracker.set(trackedSurface)
        tracker.clearView(SurfaceView(appContext())) // wrong variant entirely
        assertEquals("surface", tracker.currentTargetVariant())
        tracker.clear(Surface(android.graphics.SurfaceTexture(0))) // wrong instance
        assertEquals("surface", tracker.currentTargetVariant())
    }

    @Test
    fun `detach with the matching instance clears exactly that target`() {
        val sv = SurfaceView(appContext())
        tracker.setView(sv)
        tracker.clearView(sv)
        assertNull(tracker.currentTargetVariant())

        val holder: SurfaceHolder = sv.holder
        tracker.setHolder(holder)
        tracker.clearHolder(holder)
        assertNull(tracker.currentTargetVariant())

        val tv = TextureView(appContext())
        tracker.setTexture(tv)
        tracker.clearTexture(tv)
        assertNull(tracker.currentTargetVariant())

        val s = Surface(android.graphics.SurfaceTexture(0))
        tracker.set(s)
        tracker.clear(s)
        assertNull(tracker.currentTargetVariant())
    }

    @Test
    fun `clearVideoSurface clears whichever variant is tracked`() {
        tracker.setView(SurfaceView(appContext()))
        tracker.clear()
        assertNull(tracker.currentTargetVariant())
    }

    @Test
    fun `set with null clears the target`() {
        tracker.setTexture(TextureView(appContext()))
        tracker.setTexture(null)
        assertNull(tracker.currentTargetVariant())
    }
}
