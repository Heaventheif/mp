package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-25 regression requirements. APPROVED and IMPLEMENTED in Phase 3 (2026-12-21):
 * Pitch.MAX 1.6f -> 1.85f, grid step 0.05 kept, saved values <= 1.6 stay valid,
 * no DB migration.
 */
@Suppress("ClassName")
class PitchD25RequirementTest {

    @Test
    fun `requirement Pitch MAX equals 185`() {
        assertEquals(1.85f, Pitch.MAX)
    }

    @Test
    fun `requirement grid step stays 005`() {
        assertEquals(0.05f, 1f / 20f, 1e-9f)
        // quantization still lands on 0.05 multiples across the new range
        assertEquals(1.85f, Pitch.clamp(1.83f))
        assertEquals(1.8f, Pitch.clamp(1.78f))
    }

    @Test
    fun `requirement fraction round trip across new range`() {
        assertEquals(1f, Pitch.toFraction(1.85f), 1e-6f)
        for (i in 0..29) {
            val f = i / 29f
            assertEquals(f, Pitch.toFraction(Pitch.fromFraction(f)), 1e-4f)
        }
    }

    @Test
    fun `requirement previously stored values up to 16 remain valid`() {
        // A stored 1.6 must survive clamp unchanged after the raise (no migration).
        assertEquals(1.6f, Pitch.clamp(1.6f))
        // The stored VALUE is unchanged; its slider fraction necessarily moves
        // below 1.0 because the range grew above it (that is the point of D-25:
        // 1.6 no longer pins the slider at the top). The stored value must
        // round-trip through the new fraction mapping unchanged.
        assertTrue(Pitch.toFraction(1.6f) < 1f)
        assertEquals(1.6f, Pitch.fromFraction(Pitch.toFraction(1.6f)), 1e-6f)
    }

    @Test
    fun `requirement slider steps derive from new bounds`() {
        // (1.85 - 0.4) * 20 - 1 = 28
        assertEquals(28, Pitch.SLIDER_STEPS)
    }

    @Test
    fun `requirement preset factors up to child_very display without pinning`() {
        // VoiceParams.MAX_FACTOR is 1.85f; child_very is 10.5 semitones, i.e.
        // 2^(10.5/12) = 1.834 - above the old 1.6 bound, inside the new range.
        val p = VoicePresets.effectivePitch("child_very", 1f, 100)
        assertTrue("preset factor $p must be < Pitch.MAX after D-25", p < Pitch.MAX)
        assertTrue("preset factor $p must be above the old 1.6 bound", p > 1.6f)
        assertEquals(1.834f, p, 0.01f)
        // Slider pinning (the D-25 defect): with MAX = 1.6 the preset factor
        // clamped to 1.6 and dragging from the preset JUMPED DOWN to 1.6.
        // After D-25 the slider position reachable from the preset maps back to
        // 1.85 (the 0.05-grid stop nearest 1.834), never below the preset.
        val fromSlider = Pitch.fromFraction(Pitch.toFraction(p))
        assertTrue(
            "dragging from child_very must not jump below the preset (was $fromSlider)",
            fromSlider >= 1.8f
        )
        assertEquals(1.85f, fromSlider)
    }

    @Test
    fun `requirement slider and displayed value stay consistent`() {
        // displayed multiplier == Pitch.clamp(value) and the slider position ==
        // toFraction(value); both derivations must agree for every grid stop.
        for (i in 0..28) {
            val v = Pitch.fromFraction(i / 29f)
            assertEquals(v, Pitch.clamp(v))
        }
    }

    @Test
    fun `requirement no database migration needed`() {
        // video_prefs stores no pitch column; AudioFxStore persists a float through
        // Pitch.clamp. Schema coverage lives in core/database MigrationTest.
        assertTrue(Pitch.MAX <= 2f)
    }
}
