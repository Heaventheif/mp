package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePresetsTest {

    @Test
    fun `resolve falls back to NORMAL for unknown ids`() {
        assertEquals("normal", VoicePresets.resolve("does-not-exist").id)
        assertEquals("normal", VoicePresets.resolve(null).id)
    }

    @Test
    fun `isKnown accepts manual and known presets only`() {
        assertTrue(VoicePresets.isKnown("manual"))
        assertTrue(VoicePresets.isKnown(VoicePresets.NORMAL))
        assertFalse(VoicePresets.isKnown("nope"))
        assertFalse(VoicePresets.isKnown(null))
    }

    @Test
    fun `paramsFor returns null for manual`() {
        assertNull(VoicePresets.paramsFor("manual", 100))
    }

    private fun assertNull(x: Any?) = org.junit.Assert.assertNull(x)

    @Test
    fun `paramsFor scales with intensity and deactivates at zero`() {
        val full = VoicePresets.paramsFor(VoicePresets.NORMAL, 100)
        if (full != null) {
            val half = VoicePresets.paramsFor(VoicePresets.NORMAL, 50)!!
            assertEquals(full.copy(pitchSemitones = full.pitchSemitones * 0.5f).pitchFactor, half.pitchFactor, 1e-4f)
        }
        // intensity 0 scales everything to zero -> no active DSP
        assertEquals(null, VoicePresets.paramsFor(VoicePresets.NORMAL, 0))
    }

    @Test
    fun `intensity is clamped to 0-100`() {
        // 150 behaves like 100, -5 like 0
        assertEquals(
            VoicePresets.paramsFor(VoicePresets.NORMAL, 100),
            VoicePresets.paramsFor(VoicePresets.NORMAL, 150),
        )
        assertEquals(
            VoicePresets.paramsFor(VoicePresets.NORMAL, 0),
            VoicePresets.paramsFor(VoicePresets.NORMAL, -5),
        )
    }

    @Test
    fun `effectivePitch manual path clamps through Pitch`() {
        assertEquals(Pitch.clamp(1.234f), VoicePresets.effectivePitch("manual", 1.234f, 50))
        assertEquals(Pitch.clamp(0.5f), VoicePresets.effectivePitch("manual", 0.5f))
    }

    @Test
    fun `effectivePitch preset path clamps to VoiceParams factors`() {
        val normal = VoicePresets.effectivePitch(VoicePresets.NORMAL, 1f, 100)
        // normal's unscaled pitchFactor, whatever it is, within [0.4, 1.85]
        assertTrue(normal in VoiceParams.MIN_FACTOR..VoiceParams.MAX_FACTOR)
        // intensity 0 gives factor 1 for the preset path
        assertEquals(1f, VoicePresets.effectivePitch(VoicePresets.NORMAL, 1f, 0), 1e-3f)
    }

    @Test
    fun `every shipped preset stays inside factor bounds at full intensity`() {
        for (p in VoicePresets.ALL) {
            val factor = p.pitchFactor
            assertTrue(
                "preset ${p.id} pitchFactor $factor outside [${VoiceParams.MIN_FACTOR}, ${VoiceParams.MAX_FACTOR}]",
                factor in VoiceParams.MIN_FACTOR..VoiceParams.MAX_FACTOR,
            )
        }
    }

    @Test
    fun `scaled keeps full intensity as identity`() {
        val p = VoicePresets.resolve("child_very")
        assertEquals(p, p.scaled(1f))
        assertEquals(p, p.scaled(1.5f)) // clamped to 1
    }
}

class AudioFxStateTest {

    @Test
    fun `default state is inactive`() {
        val s = AudioFxState()
        assertFalse(s.isActive)
        assertFalse(s.isActiveFor(isVideo = true))
    }

    @Test
    fun `pitch only counts for audio`() {
        val s = AudioFxState(pitch = 1.5f, voicePreset = "manual")
        assertTrue(s.isActiveFor(isVideo = false))
        assertFalse(s.isActiveFor(isVideo = true))
    }

    @Test
    fun `bass and virtualizer count for video too`() {
        val s = AudioFxState(bass = 1)
        assertTrue(s.isActiveFor(isVideo = true))
    }

    @Test
    fun `custom eq bands activate only when non-zero`() {
        assertFalse(AudioFxState(preset = "custom", customBands = listOf(0, 0)).isActive)
        assertTrue(AudioFxState(preset = "custom", customBands = listOf(0, 3)).isActive)
        // named, non-flat preset is always active even with zero bands
        assertTrue(AudioFxState(preset = "rock").isActive)
    }

    @Test
    fun `effectivePitch delegates to VoicePresets`() {
        val s = AudioFxState(pitch = 1.4f, voicePreset = "manual")
        assertEquals(Pitch.clamp(1.4f), s.effectivePitch)
    }

    @Test
    fun `flat preset with no dsp is not active`() {
        assertFalse(AudioFxState(preset = "flat").isActive)
    }
}
