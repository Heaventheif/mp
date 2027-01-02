package dev.nextplayer.ffmpeg

import android.graphics.Bitmap
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import sun.misc.Unsafe

@UnstableApi
class AssCueTest {

    @Test
    fun cueKeepsTheLibassPositionAsCanvasFractions() {
        // left, top, width, height, canvas width, canvas height
        val cue = assCueBuilder(intArrayOf(192, 54, 384, 108, 1920, 1080)).setBitmap(uninitializedBitmap()).build()

        assertEquals(0.1f, cue.position, 1e-6f)
        assertEquals(0.05f, cue.line, 1e-6f)
        assertEquals(0.2f, cue.size, 1e-6f)
        assertEquals(0.1f, cue.bitmapHeight, 1e-6f)
        assertEquals(Cue.ANCHOR_TYPE_START, cue.positionAnchor)
        assertEquals(Cue.ANCHOR_TYPE_START, cue.lineAnchor)
        assertEquals(Cue.LINE_TYPE_FRACTION, cue.lineType)
    }

    @Test
    fun zeroCanvasDoesNotDivideByZero() {
        val cue = assCueBuilder(intArrayOf(0, 0, 1, 1, 0, 0)).setBitmap(uninitializedBitmap()).build()

        assertEquals(0f, cue.position, 0f)
        assertEquals(0f, cue.line, 0f)
        assertEquals(1f, cue.size, 0f)
        assertEquals(1f, cue.bitmapHeight, 0f)
    }

    @Test
    fun tooFewBoundsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { assCueBuilder(IntArray(5)) }
    }

    /**
     * A Cue needs a text or a bitmap. The android.jar stubs cannot create a
     * Bitmap, so the test uses an instance that was allocated without running
     * a constructor; the cue only stores the reference.
     */
    private fun uninitializedBitmap(): Bitmap {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        return (field.get(null) as Unsafe).allocateInstance(Bitmap::class.java) as Bitmap
    }
}
