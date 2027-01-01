package app.player.playback.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3 unit contracts for the pure playback-logic helpers.
 */
class PlaybackLogicTest {

    // ---- §8: voiceFallback reporting ----

    @Test
    fun `voiceFallback reports native immediately when the library is unavailable`() {
        // Before the first onConfigure the processor has no reason yet; without
        // the native library the Sonic fallback is certain and must be visible
        // from the first equalizerInfo() call.
        assertEquals("native", resolvedVoiceFallback(processorFallback = null, nativeAvailable = false))
    }

    @Test
    fun `voiceFallback keeps the processor reason once configured`() {
        assertEquals("format", resolvedVoiceFallback("format", nativeAvailable = false))
        assertEquals("format", resolvedVoiceFallback("format", nativeAvailable = true))
        assertEquals("native", resolvedVoiceFallback("native", nativeAvailable = true))
    }

    @Test
    fun `voiceFallback is null only when native is available and no processor fallback exists`() {
        assertNull(resolvedVoiceFallback(null, nativeAvailable = true))
    }

    // ---- §5: next-item speed behavior (established product behavior) ----

    @Test
    fun `next item retains the active queue speed by default`() {
        // Established behavior: per-item saved speeds are restored only when a
        // new queue is started (playItems/playSingle); an automatic transition
        // to the next item keeps the currently active speed.
        assertEquals(1.5f, resolveItemTransitionSpeed(requestedForItem = null, declaredSpeed = null, currentSpeed = 1.5f))
    }

    @Test
    fun `explicit per-item speed request wins over everything`() {
        assertEquals(2f, resolveItemTransitionSpeed(requestedForItem = 2f, declaredSpeed = 1.25f, currentSpeed = 1.5f))
    }

    @Test
    fun `declared item speed applies when in range and is ignored when out of range`() {
        assertEquals(1.25f, resolveItemTransitionSpeed(requestedForItem = null, declaredSpeed = 1.25f, currentSpeed = 1.5f))
        assertEquals(1.5f, resolveItemTransitionSpeed(requestedForItem = null, declaredSpeed = 5f, currentSpeed = 1.5f))
        assertEquals(1.5f, resolveItemTransitionSpeed(requestedForItem = null, declaredSpeed = 0f, currentSpeed = 1.5f))
    }

    // ---- §5: why startOver must persist zero explicitly ----

    @Test
    fun `positions below five seconds are never persisted by the tracker`() {
        // This documents the gap the Phase 3 startOver fix closes: after a
        // startOver play, positions 0..4999 ms are NOT written by ResumeTracker
        // (computeSavedPosition returns null), so the old resume position would
        // survive unless zero is persisted explicitly.
        assertNull(computeSavedPosition(0L, 600_000L))
        assertNull(computeSavedPosition(4_999L, 600_000L))
        assertEquals(5_000L, computeSavedPosition(5_000L, 600_000L))
    }
}

class ReloadSettleStateTest {

    @Test
    fun `a reload that ends the item is settled`() {
        assertTrue(isReloadSettled(androidx.media3.common.Player.STATE_ENDED))
        assertTrue(isReloadSettled(androidx.media3.common.Player.STATE_READY))
        assertTrue(isReloadSettled(androidx.media3.common.Player.STATE_IDLE))
        assertFalse(isReloadSettled(androidx.media3.common.Player.STATE_BUFFERING))
    }
}
