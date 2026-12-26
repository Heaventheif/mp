package app.player.feature.video

import androidx.compose.ui.unit.IntSize
import app.player.core.model.SubtitleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Size steps stay relative to 100%, and the gesture hit-test band excludes
 * anchored {\an8} blocks.
 */
class PlayerScreenDecisionsTest {

    @Test
    fun `percent steps snap to multiples and stay in range`() {
        val base = SubtitleStyle.DEFAULT_SIZE
        fun step(percent: Int, up: Boolean) = SubtitleStyle.percentOf(
            SubtitleStyle.stepFraction(
                base * percent / 100f, base, up,
                SubtitleStyle.SIZE_STEP, SubtitleStyle.SIZE_PERCENT
            ),
            base
        )
        assertEquals(110, step(100, up = true))
        assertEquals(90, step(100, up = false))
        assertEquals(130, step(127, up = true))
        assertEquals(120, step(127, up = false))
        assertEquals(220, step(220, up = true))
        assertEquals(50, step(50, up = false))
    }

    @Test
    fun `subtitle reference height follows the fitted video frame`() {
        // Portrait screen, landscape video: limited by width.
        assertEquals(607.5f, subtitleFrameHeight(IntSize(1080, 2400), 16f / 9f), 0.01f)
        // Picture-in-picture window with the video's ratio: the window height.
        assertEquals(180f, subtitleFrameHeight(IntSize(320, 180), 16f / 9f), 0.01f)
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
