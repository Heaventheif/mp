package io.ffmedia3.video

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The catch-up hint [FfmpegVideoRenderer.render] gives its decoder: a position the renderer has
 * none of must not be turned into a time at the far end of the range by the grace subtraction —
 * [FfmpegVideoDecoder.discardFramesBefore] would then drop *every* frame instead of none.
 */
@OptIn(UnstableApi::class)
class FfmpegVideoRendererTest {

    @Test
    fun `a normal position is moved back by the grace`() {
        assertEquals(970_000L, discardHintTimeUs(1_000_000L))
        assertEquals(30_000L - FfmpegVideoRenderer.LATE_FRAME_GRACE_US, discardHintTimeUs(30_000L))
    }

    @Test
    fun `an unset position gives no hint`() {
        // C.TIME_UNSET is Long.MIN_VALUE + 1: subtracting the grace would wrap it round to
        // Long.MAX_VALUE - 29998, a "time" the decoder would drop every frame before.
        assertNull(discardHintTimeUs(C.TIME_UNSET))
    }

    @Test
    fun `a position whose grace subtraction would underflow gives no hint`() {
        assertNull(discardHintTimeUs(Long.MIN_VALUE))
        assertNull(discardHintTimeUs(Long.MIN_VALUE + FfmpegVideoRenderer.LATE_FRAME_GRACE_US))
        // One above the edge is fine, and lands exactly on TIME_UNSET, which the decoder itself
        // recognises and ignores — no frame is dropped because of it.
        assertEquals(C.TIME_UNSET, discardHintTimeUs(Long.MIN_VALUE + FfmpegVideoRenderer.LATE_FRAME_GRACE_US + 1))
    }

    @Test
    fun `the hint never moves a position forwards`() {
        assertEquals(Long.MAX_VALUE - FfmpegVideoRenderer.LATE_FRAME_GRACE_US, discardHintTimeUs(Long.MAX_VALUE))
    }
}
