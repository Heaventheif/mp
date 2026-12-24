package app.player.feature.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H7: an unknown (not yet loaded) background-audio preference must never pause
 * or stop playback — only an explicit false does.
 */
class ScreenOffPauseDecisionsTest {

    @Test
    fun `null preference never pauses on screen off`() {
        assertFalse(shouldPauseOnScreenOff(isVideo = true, backgroundAudioEnabled = null))
    }

    @Test
    fun `explicit false pauses videos only`() {
        assertTrue(shouldPauseOnScreenOff(isVideo = true, backgroundAudioEnabled = false))
        assertFalse(shouldPauseOnScreenOff(isVideo = false, backgroundAudioEnabled = false))
    }

    @Test
    fun `explicit true never pauses`() {
        assertFalse(shouldPauseOnScreenOff(isVideo = true, backgroundAudioEnabled = true))
        assertFalse(shouldPauseOnScreenOff(isVideo = false, backgroundAudioEnabled = true))
    }
}
