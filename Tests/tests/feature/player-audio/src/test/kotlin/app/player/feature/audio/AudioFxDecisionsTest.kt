package app.player.feature.audio

import android.os.Bundle
import app.player.core.model.AudioFxState
import app.player.core.model.EqualizerInfo
import app.player.core.model.VoicePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M5/M19 + H3: the equalizer info Bundle converts to the immutable snapshot,
 * the custom preset keeps its seeded band curve, and the master enable gates
 * the whole effects chain.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioFxDecisionsTest {

    @Test
    fun `full eq bundle maps to an equalizer info snapshot`() {
        val b = Bundle().apply {
            putFloatArray("freqs", floatArrayOf(60f, 3600f, 14000f))
            putIntArray("range", intArrayOf(-1500, 1500))
            putBoolean("bassSupported", true)
            putBoolean("virtSupported", false)
            putBoolean("preampSupported", true)
            putBoolean("voiceFallback", false)
        }
        val info = parseEqualizerInfo(b)!!
        assertEquals(listOf(60f, 3600f, 14000f), info.freqs)
        assertEquals(-1500, info.rangeMin)
        assertEquals(1500, info.rangeMax)
        assertTrue(info.bassSupported)
        assertFalse(info.virtSupported)
        assertTrue(info.preampSupported)
        assertFalse(info.voiceFallback)
        assertEquals(info, EqualizerInfo(freqs = listOf(60f, 3600f, 14000f), rangeMin = -1500, rangeMax = 1500, bassSupported = true, virtSupported = false, preampSupported = true))
    }

    @Test
    fun `base bundle without an equalizer keeps capability flags only`() {
        val b = Bundle().apply {
            putBoolean("voiceFallback", true)
            putString("voiceFallbackReason", "native")
        }
        val info = parseEqualizerInfo(b)!!
        assertNull(info.freqs)
        assertTrue(info.voiceFallback)
        assertEquals("native", info.voiceFallbackReason)
    }

    @Test
    fun `null bundle parses to null`() {
        assertNull(parseEqualizerInfo(null))
    }

    @Test
    fun `custom preset band curve is kept and interpolated curves follow presets`() {
        val freqs = floatArrayOf(60f, 250f, 1000f, 4000f, 16000f)
        // H3: seeding custom bands from the active curve keeps the levels.
        val seed = audioFxBands(AudioFxState(preset = "bass"), freqs)
        val custom = audioFxBands(AudioFxState(preset = "custom", customBands = seed), freqs)
        assertEquals(seed, custom)
        // Flat has zero gain on every band.
        audioFxBands(AudioFxState(preset = "flat"), freqs).forEach { assertEquals(0, it) }
    }

    @Test
    fun `master enable gates the whole effects chain`() {
        val active = AudioFxState(preset = "bass", bass = 500, preamp = 1000)
        assertTrue(active.isActiveFor(isVideo = false))

        val bypassed = active.copy(enabled = false)
        assertFalse(bypassed.isActiveFor(isVideo = false))
        assertEquals(1f, bypassed.effectivePitch, 0.0001f)
        assertNull(bypassed.voiceParams())
        // The pitch of a preset is neutralized while bypassed.
        val pitched = AudioFxState(voicePreset = "child", enabled = false)
        assertEquals(1f, pitched.effectivePitch, 0.0001f)
        // Enabled: the preset pitch applies again.
        assertTrue(
            AudioFxState(voicePreset = "child", enabled = true).effectivePitch > 1f
        )
        assertEquals(VoicePresets.MANUAL, VoicePresets.MANUAL)
    }

    @Test
    fun `preamp ceiling is plus six decibels in millibels`() {
        assertEquals(600, app.player.core.model.PREAMP_MAX_MB)
        assertEquals("+6.0 dB", String.format(java.util.Locale.US, "+%.1f dB", app.player.core.model.PREAMP_MAX_MB / 100f))
    }

    @Test
    fun `preamp alone activates the chain`() {
        assertTrue(AudioFxState(preamp = 600).isActiveFor(isVideo = false))
        assertFalse(AudioFxState(preamp = 0).isActiveFor(isVideo = false))
    }

    @Test
    fun `band frequencies in Hz are formatted with kHz above 1000 Hz`() {
        assertEquals("60 Hz", formatBandFrequency(60f))
        assertEquals("250 Hz", formatBandFrequency(250f))
        assertEquals("3.6 kHz", formatBandFrequency(3600f))
        assertEquals("14 kHz", formatBandFrequency(14000f))
        assertNotNull(formatBandFrequency(16000f))
    }

    @Test
    fun `merge keeps concurrent external enabled and preamp changes`() {
        // H4: enabled/preamp were added to AudioFxState but never merged, so a
        // persist() from this screen clobbered concurrent changes from elsewhere.
        val base = AudioFxState(enabled = true, preamp = 0)
        val local = base.copy(bass = 500) // this screen only touched bass
        val fresh = base.copy(enabled = false, preamp = 3000) // external write
        val merged = mergeExternalAudioFx(local, base, fresh)
        assertFalse(merged.enabled)
        assertEquals(3000, merged.preamp)
        assertEquals(500, merged.bass)
    }

    @Test
    fun `merge preserves local enabled and preamp when this screen owns them`() {
        val base = AudioFxState(enabled = true, preamp = 0)
        val local = base.copy(enabled = false, preamp = 2000)
        val fresh = base // no external change
        val merged = mergeExternalAudioFx(local, base, fresh)
        assertFalse(merged.enabled)
        assertEquals(2000, merged.preamp)
    }

    @Test
    fun `merge falls back to local for every other untouched field`() {
        val base = AudioFxState(preset = "flat", bass = 0)
        val local = base.copy(preset = "custom", bass = 300)
        val fresh = base
        val merged = mergeExternalAudioFx(local, base, fresh)
        assertEquals("custom", merged.preset)
        assertEquals(300, merged.bass)
    }
}
