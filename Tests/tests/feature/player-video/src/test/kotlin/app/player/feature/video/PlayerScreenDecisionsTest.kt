package app.player.feature.video

import app.player.core.model.SubtitleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * P1.3 regressions: the in-video style sheet save must carry
 * backgroundOpacity into the global style (it previously snapped back to 0%),
 * and the gesture hit-test band must exclude anchored {\an8} blocks so a top
 * cue cannot stretch the drag band across the whole screen.
 */
class PlayerScreenDecisionsTest {

    @Test
    fun `style sheet save preserves background opacity`() {
        val global = SubtitleStyle()
        val edited = global.copy(
            outlineFraction = 0.02f,
            backgroundOpacity = 0.6f,
            ignoreEmbedded = true
        )
        val merged = mergeGlobalSubtitleStyle(global, edited)
        assertEquals(0.6f, merged.backgroundOpacity, 0.0001f)
        assertEquals(0.02f, merged.outlineFraction, 0.0001f)
        assertEquals(true, merged.ignoreEmbedded)
    }

    @Test
    fun `style sheet save keeps unrelated global fields untouched`() {
        val global = SubtitleStyle(sizeFraction = 0.05f, bottomMarginFraction = 0.08f)
        val edited = global.copy(backgroundOpacity = 0.4f)
        val merged = mergeGlobalSubtitleStyle(global, edited)
        assertEquals(0.05f, merged.sizeFraction, 0.0001f)
        assertEquals(0.08f, merged.bottomMarginFraction, 0.0001f)
    }

    @Test
    fun `hit band covers only bottom-flow blocks`() {
        val band = subtitleHitBand(
            listOf(
                // \an8 top cue at the very top of the screen.
                SubtitleBlockBounds(top = 0f, bottom = 80f, anchored = true),
                // Bottom dialogue flow.
                SubtitleBlockBounds(top = 800f, bottom = 860f, anchored = false),
                SubtitleBlockBounds(top = 860f, bottom = 920f, anchored = false)
            )
        )
        assertEquals(800 to 920, band)
    }

    @Test
    fun `anchored-only content yields no hit band`() {
        val band = subtitleHitBand(
            listOf(SubtitleBlockBounds(top = 0f, bottom = 80f, anchored = true))
        )
        assertNull(band)
    }

    @Test
    fun `seek gesture delta is clamped to the media bounds`() {
        // At 5 s a -40 s swipe shows -5 s, not -40 s.
        assertEquals(-5f, clampSeekDeltaSeconds(-40f, positionMs = 5_000L, durationMs = 60_000L), 0.001f)
        // At 50 s a +40 s swipe shows +10 s.
        assertEquals(10f, clampSeekDeltaSeconds(40f, positionMs = 50_000L, durationMs = 60_000L), 0.001f)
        // Within bounds the delta is unchanged; unknown duration leaves it unchanged.
        assertEquals(-20f, clampSeekDeltaSeconds(-20f, positionMs = 30_000L, durationMs = 60_000L), 0.001f)
        assertEquals(40f, clampSeekDeltaSeconds(40f, positionMs = 5_000L, durationMs = 0L), 0.001f)
    }

    @Test
    fun `empty content yields no hit band`() {
        assertNull(subtitleHitBand(emptyList()))
    }
}
