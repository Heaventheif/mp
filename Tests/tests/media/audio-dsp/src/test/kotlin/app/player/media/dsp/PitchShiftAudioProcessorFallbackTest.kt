package app.player.media.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3 (§8) regression tests: the processor must report the REAL fallback
 * state through [PitchShiftAudioProcessor.fallback] for the cases that can be
 * observed before any native library exists on the JVM:
 *  - native unavailable  -> fallback "native" (Sonic fallback is certain);
 *  - native available but an unsupported format -> fallback "format".
 */
class PitchShiftAudioProcessorFallbackTest {

    @After
    fun resetNativeState() {
        PitchShiftNative.resetForTest()
    }

    private fun pcm16(rate: Int, channels: Int) =
        AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT)

    @Test
    fun `native unavailable reports native fallback before configure`() {
        assertFalse(PitchShiftNative.available)
        val p = PitchShiftAudioProcessor()

        // The fallback reason is already correct before any configure call.
        // (Reporting of this state to clients is AudioFx.equalizerInfo's job.)
        // BaseAudioProcessor.configure() returns NOT_SET for a rejected format.
        val result = p.configure(pcm16(48_000, 2))
        assertSame(AudioProcessor.AudioFormat.NOT_SET, result)
        assertEquals("native", p.fallback)
        assertFalse(p.active)
    }

    @Test
    fun `native available but non-pcm16 encoding reports format fallback`() {
        PitchShiftNative.available = true
        val p = PitchShiftAudioProcessor()
        var ownerChanges = mutableListOf<Boolean>()
        p.onPitchOwnerChanged = { ownerChanges.add(it) }

        val result = p.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_8BIT))
        assertSame(AudioProcessor.AudioFormat.NOT_SET, result)
        assertEquals("format", p.fallback)
        assertFalse(p.active)
        assertEquals(listOf(false), ownerChanges)
    }

    @Test
    fun `native available but too many channels reports format fallback`() {
        PitchShiftNative.available = true
        val p = PitchShiftAudioProcessor()

        val result = p.configure(pcm16(48_000, 6))
        assertSame(AudioProcessor.AudioFormat.NOT_SET, result)
        assertEquals("format", p.fallback)
    }

    @Test
    fun `rejectsFormat classification is pure and stable`() {
        // native unavailable: any PCM format is rejected because of "native"
        assertTrue(
            PitchShiftAudioProcessor.rejectsFormat(
                nativeAvailable = false, encoding = C.ENCODING_PCM_16BIT, channelCount = 2
            )
        )
        // native available: PCM16 mono/stereo accepted, other encodings rejected
        assertFalse(
            PitchShiftAudioProcessor.rejectsFormat(true, C.ENCODING_PCM_16BIT, 1)
        )
        assertFalse(
            PitchShiftAudioProcessor.rejectsFormat(true, C.ENCODING_PCM_16BIT, 2)
        )
        assertTrue(
            PitchShiftAudioProcessor.rejectsFormat(true, C.ENCODING_PCM_FLOAT, 2)
        )
        assertTrue(
            PitchShiftAudioProcessor.rejectsFormat(true, C.ENCODING_PCM_16BIT, 0)
        )
    }
}
