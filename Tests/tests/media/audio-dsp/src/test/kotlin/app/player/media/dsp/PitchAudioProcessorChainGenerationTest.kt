package app.player.media.dsp

import android.os.Looper
import androidx.media3.common.PlaybackParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * H8-3 regression: a posted ownership change must be DROPPED when any newer
 * applyPlaybackParameters superseded it — the old pitch-only guard let a stale
 * runnable silently revert playback speed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PitchAudioProcessorChainGenerationTest {

    @Test
    fun `stale ownership post is dropped instead of reverting newer speed`() {
        val shifter = PitchShiftAudioProcessor()
        val chain = PitchAudioProcessorChain(shifter)

        // 1) First params call captures the (Robolectric) main looper; gen = 1.
        chain.applyPlaybackParameters(PlaybackParameters(1f, 1.2f))

        // 2) Ownership change posts a runnable carrying gen = 2 — not run yet.
        shifter.onPitchOwnerChanged?.invoke(true)

        // 3) A newer speed change bumps the generation to 3 before it runs.
        chain.applyPlaybackParameters(PlaybackParameters(2f, 1.2f))

        // 4) Run the pending main-looper messages: gen-2 runnable must drop.
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, chain.postedOwnershipDropped)
        assertEquals(0, chain.postedOwnershipApplied)
    }

    @Test
    fun `fresh ownership post runs through to the sink`() {
        val shifter = PitchShiftAudioProcessor()
        val chain = PitchAudioProcessorChain(shifter)

        chain.applyPlaybackParameters(PlaybackParameters(1f, 1.5f))
        // Native takes over pitch: wanted drops to 1f != 1.5f, so a runnable is
        // posted and nothing newer supersedes it — it must run through.
        shifter.onPitchOwnerChanged?.invoke(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, chain.postedOwnershipDropped)
        assertEquals(1, chain.postedOwnershipApplied)
    }

    @Test
    fun `ownership notification before any params call is a safe no-op`() {
        val shifter = PitchShiftAudioProcessor()
        val chain = PitchAudioProcessorChain(shifter)

        // Before the first applyPlaybackParameters the looper is unknown and
        // sonic pitch is still 1x, so nothing is posted and nothing crashes.
        shifter.onPitchOwnerChanged?.invoke(true)
        shifter.onPitchOwnerChanged?.invoke(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, chain.postedOwnershipDropped)
        assertEquals(0, chain.postedOwnershipApplied)
        // And the chain still works afterwards.
        val out = chain.applyPlaybackParameters(PlaybackParameters(2f, 1f))
        assertTrue(out.speed > 0f)
    }
}
