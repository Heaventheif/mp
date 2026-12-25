package app.player.media.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import app.player.core.model.VoiceParams
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/**
 * BUG-25 / M2 / M5 regression tests with a fake native bridge:
 *  - passthrough must return the input bytes (the old path emptied the output);
 *  - a split PCM frame is carried across buffers in order;
 *  - non-direct input is copied into scratch instead of silently bypassing;
 *  - voice parameters and pitch are read from one snapshot and applied in the
 *    same queueInput pass.
 */
class PitchShiftAudioProcessorBufferTest {

    private class FakeOps : PitchShiftAudioProcessor.PitchNativeOps {
        val events = mutableListOf<String>()
        override fun create(channels: Int, sampleRate: Int): Long = 1L
        override fun destroy(handle: Long) {}
        override fun setPitch(handle: Long, pitch: Float) {
            events += "pitch:$pitch"
        }
        override fun setVoice(
            handle: Long,
            formantSemitones: Float,
            tonalityHz: Float,
            gainDb: Float,
            eq: FloatArray
        ) {
            events += "voice:$formantSemitones"
        }
        override fun reset(handle: Long) {
            events += "reset"
        }
        override fun flushFrames(handle: Long): Int = 0
        override fun process(
            handle: Long,
            input: ByteBuffer,
            inOffset: Int,
            output: ByteBuffer,
            outOffset: Int,
            frames: Int
        ): Boolean {
            events += "process"
            return true
        }
        override fun flush(handle: Long, output: ByteBuffer, outOffset: Int, frames: Int): Boolean = true
    }

    private val defaultOps = PitchShiftAudioProcessor.nativeOps
    private lateinit var ops: FakeOps

    @Before
    fun setUp() {
        PitchShiftNative.available = true
        ops = FakeOps()
        PitchShiftAudioProcessor.nativeOps = ops
    }

    @After
    fun tearDown() {
        PitchShiftAudioProcessor.nativeOps = defaultOps
        PitchShiftNative.resetForTest()
    }

    private fun configured(): PitchShiftAudioProcessor {
        val p = PitchShiftAudioProcessor()
        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertSame(fmt, p.configure(fmt))
        return p
    }

    private fun readAll(buffer: ByteBuffer): ByteArray {
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    @Test
    fun `direct whole-buffer passthrough returns the input bytes`() {
        val p = configured()
        val data = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val input = ByteBuffer.allocateDirect(data.size).also {
            it.put(data)
            it.flip()
        }

        p.queueInput(input)

        assertArrayEquals(data, readAll(p.getOutput()))
        p.reset()
    }

    @Test
    fun `split PCM frame is carried and joined in order`() {
        val p = configured()
        val first = ByteBuffer.allocateDirect(3).also {
            it.put(byteArrayOf(11, 12, 13))
            it.flip()
        }
        val second = ByteBuffer.allocateDirect(5).also {
            it.put(byteArrayOf(14, 15, 16, 17, 18))
            it.flip()
        }

        p.queueInput(first)
        assertEquals(0, p.getOutput().remaining())
        p.queueInput(second)

        assertArrayEquals(
            byteArrayOf(11, 12, 13, 14, 15, 16, 17, 18),
            readAll(p.getOutput())
        )
        p.reset()
    }

    @Test
    fun `non-direct buffer is copied instead of bypassing the native path`() {
        val p = configured()
        val data = byteArrayOf(21, 22, 23, 24)
        val input = ByteBuffer.allocate(data.size).also {
            it.put(data)
            it.flip()
        }

        p.queueInput(input)

        assertArrayEquals(data, readAll(p.getOutput()))
        p.reset()
    }

    @Test
    fun `voice preset and pitch are applied in one snapshot on the playback thread`() {
        val p = configured()
        val voice = VoiceParams(
            id = "monster",
            pitchSemitones = -4f,
            formantSemitones = -2f,
            tonalityHz = 0f,
            gainDb = 0f,
            bands = emptyList()
        )
        p.setVoiceAndPitch(voice, 1.5f)
        val input = ByteBuffer.allocateDirect(8).also {
            it.put(ByteArray(8))
            it.flip()
        }

        p.queueInput(input)

        assertEquals(
            listOf("reset", "voice:-2.0", "pitch:1.5", "process"),
            ops.events
        )
        p.reset()
    }
}
