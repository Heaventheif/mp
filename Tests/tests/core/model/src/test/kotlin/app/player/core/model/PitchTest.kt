package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contracts of the pitch model: 0.50..1.60 in 0.05 steps. */
class PitchTest {

    @Test
    fun `clamp keeps values inside the current bounds`() {
        assertEquals(0.5f, Pitch.clamp(0.1f))
        assertEquals(Pitch.MAX, Pitch.clamp(2.0f))
        assertEquals(1.6f, Pitch.clamp(2.0f))
        assertEquals(1.0f, Pitch.clamp(1.0f))
        assertEquals(1.6f, Pitch.clamp(1.6f))
    }

    @Test
    fun `clamp maps non-finite input to DEFAULT`() {
        assertEquals(Pitch.DEFAULT, Pitch.clamp(Float.NaN))
        assertEquals(Pitch.DEFAULT, Pitch.clamp(Float.POSITIVE_INFINITY))
        assertEquals(Pitch.DEFAULT, Pitch.clamp(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `clamp quantizes to the 005 grid`() {
        // 1.017 -> Math.round(20.34)=20 -> 1.0
        assertEquals(1.0f, Pitch.clamp(1.017f))
        // 1.03 -> Math.round(20.6)=21 -> 1.05
        assertEquals(1.05f, Pitch.clamp(1.03f))
        // 0.526 -> Math.round(10.52)=11 -> 0.55
        assertEquals(0.55f, Pitch.clamp(0.526f))
        // exact grid value is untouched
        assertEquals(1.6f, Pitch.clamp(1.6f))
        assertEquals(0.5f, Pitch.clamp(0.4f))
    }

    @Test
    fun `fraction conversion is bounded and round-trips on grid points`() {
        assertEquals(0f, Pitch.toFraction(Pitch.MIN), 1e-6f)
        assertEquals(1f, Pitch.toFraction(Pitch.MAX), 1e-6f)
        // out-of-range fractions are clamped before conversion
        assertEquals(Pitch.MIN, Pitch.fromFraction(-1f))
        assertEquals(Pitch.MAX, Pitch.fromFraction(2f))
        // The 0.05 value grid maps to fractions k/22 (range 1.1 = 22 grid steps);
        // those points are exact fixed points of the round trip.
        for (k in 0..22) {
            val f = k / 22f
            val back = Pitch.toFraction(Pitch.fromFraction(f))
            assertEquals("round trip must preserve grid fraction $f", f, back, 1e-4f)
        }
        // arbitrary fractions land on the grid: error is bounded by half a grid step
        // in value space (0.025) which is 1/44 in fraction space
        for (i in 0..100) {
            val f = i / 100f
            val back = Pitch.toFraction(Pitch.fromFraction(f))
            assertTrue("|round-trip($f) = $back| must be within 1/44", kotlin.math.abs(back - f) <= 1f / 44f + 1e-4f)
        }
    }

    @Test
    fun `toFraction clamps raw input first`() {
        // toFraction clamps through Pitch.clamp, so 5f -> MAX -> 1f
        assertEquals(1f, Pitch.toFraction(5f), 1e-6f)
        assertEquals(0f, Pitch.toFraction(0.01f), 1e-6f)
    }

    @Test
    fun `slider steps derive from bounds and the grid`() {
        // (1.6 - 0.5) * 20 - 1 = 21
        assertEquals(21, Pitch.SLIDER_STEPS)
        // grid step is exactly 0.05: STEPS_PER_UNIT = 20
        assertEquals(0.05f, 1f / 20f, 1e-9f)
    }

    @Test
    fun `DEFAULT is inside bounds and on the grid`() {
        assertTrue(Pitch.DEFAULT in Pitch.MIN..Pitch.MAX)
        assertEquals(1f, Pitch.clamp(Pitch.DEFAULT))
    }
}
