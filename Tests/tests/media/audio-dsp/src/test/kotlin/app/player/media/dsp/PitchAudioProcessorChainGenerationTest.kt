package app.player.media.dsp

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `reloaded native library keeps sonic on pitch until the path is configured`() {
        val oldAvailable = PitchShiftNative.available
        try {
            PitchShiftNative.available = false
            val shifter = PitchShiftAudioProcessor()
            val chain = PitchAudioProcessorChain(shifter)
            val sonic = chain.audioProcessors.first { it.javaClass.simpleName == "SonicAudioProcessor" }
            sonic.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))

            // Native missing at configure time: fallback "native", Sonic owns pitch.
            shifter.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            chain.applyPlaybackParameters(PlaybackParameters(1f, 1.5f))
            assertEquals("native", shifter.fallback)
            assertTrue(sonic.isActive)

            // The library loads again at runtime; the banner refreshes, but the
            // current audio path still has no native handle.
            PitchShiftNative.available = true
            shifter.clearStaleFallback()
            assertNull(shifter.fallback)
            assertFalse(shifter.active)

            // A speed/pitch change must not hand pitch to an unconfigured engine.
            chain.applyPlaybackParameters(PlaybackParameters(1f, 1.5f))
            assertTrue("Sonic must keep pitch until the native path is configured", sonic.isActive)
            assertFalse(shifter.shiftingPitchNow)
        } finally {
            PitchShiftNative.available = oldAvailable
        }
    }

    @Test
    fun `format recovery never leaves sonic and native pitch active together`() {
        val oldAvailable = PitchShiftNative.available
        val oldOps = PitchShiftAudioProcessor.nativeOps
        PitchShiftNative.available = true
        PitchShiftAudioProcessor.nativeOps = object : PitchShiftAudioProcessor.PitchNativeOps {
            override fun create(channels: Int, sampleRate: Int): Long = 1L
            override fun destroy(handle: Long) {}
            override fun setPitch(handle: Long, pitch: Float) {}
            override fun setVoice(handle: Long, formantSemitones: Float, tonalityHz: Float, gainDb: Float, eq: FloatArray) {}
            override fun reset(handle: Long) {}
            override fun flushFrames(handle: Long): Int = 0
            override fun process(handle: Long, input: java.nio.ByteBuffer, inOffset: Int, output: java.nio.ByteBuffer, outOffset: Int, frames: Int): Boolean = true
            override fun flush(handle: Long, output: java.nio.ByteBuffer, outOffset: Int, frames: Int): Boolean = true
        }
        try {
            val shifter = PitchShiftAudioProcessor()
            val chain = PitchAudioProcessorChain(shifter)
            val sonic = chain.audioProcessors.first { it.javaClass.simpleName == "SonicAudioProcessor" }
            // DefaultAudioSink configures every processor in the chain first.
            sonic.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))

            // 1) Unsupported (6-channel) format: fallback "format", Sonic owns pitch.
            shifter.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT))
            chain.applyPlaybackParameters(PlaybackParameters(1f, 1.5f))
            assertTrue(sonic.isActive)

            // 2) Real DefaultAudioSink order: configure stereo PCM16 (native takes
            //    pitch), then drain old buffers before re-applying playback params.
            //    Sonic must not still multiply pitch while native is active.
            shifter.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            assertFalse(
                "Sonic and native pitch active at the same time",
                sonic.isActive && shifter.shiftingPitchNow
            )

            // 3) Sink re-applies parameters: Sonic resets, native applies pitch.
            chain.applyPlaybackParameters(PlaybackParameters(1f, 1.5f))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(shifter.shiftingPitchNow)
            assertFalse(sonic.isActive)
        } finally {
            PitchShiftAudioProcessor.nativeOps = oldOps
            PitchShiftNative.available = oldAvailable
        }
    }
}
