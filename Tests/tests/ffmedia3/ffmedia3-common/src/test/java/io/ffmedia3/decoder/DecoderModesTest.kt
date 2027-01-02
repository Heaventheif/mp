package io.ffmedia3.decoder

import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test


class DecoderModesTest {

    @Test
    fun `the platform video renderers stand back only when FFmpeg is preferred and can decode the format`() {
        val modes = DecoderModes()
        // A format FFmpeg has a decoder for.
        assertTrue(modes.platformVideoMayClaim("video/avc", "h264"))
        modes.video = DecoderMode.PREFER_FFMPEG
        assertEquals(false, modes.platformVideoMayClaim("video/avc", "h264"))
        // A format FFmpeg cannot decode stays with the platform, whatever the mode.
        assertTrue(modes.platformVideoMayClaim("video/dolby-vision", null))
        modes.video = DecoderMode.AUTO
        assertTrue(modes.platformVideoMayClaim("video/avc", "h264"))
        modes.video = DecoderMode.OFF
        assertTrue(modes.platformVideoMayClaim("video/avc", "h264"))
    }

    @Test
    fun `applyTo prepares the current item again where it is`() {
        val calls = ArrayList<String>()
        val player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItemIndex" -> 3
                "getCurrentPosition" -> 12_345L
                "getMediaItemCount" -> 2
                // The items themselves are not looked at; a stand-in is enough.
                "getMediaItemAt" -> null
                else -> {
                    calls += method.name + " " + args!![1] + " " + args[2] + " (" + (args[0] as List<*>).size + " items)"
                    null
                }
            }
        } as Player
        DecoderModes().applyTo(player)
        assertEquals(listOf("setMediaItems 3 12345 (2 items)"), calls)
    }

    @Test
    fun `applyTo on a player without items clears the playlist instead of failing`() {
        val calls = ArrayList<String>()
        val player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, _ ->
            calls += method.name
            when (method.returnType) {
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as Player
        DecoderModes().applyTo(player)
        assertEquals(listOf("getCurrentMediaItemIndex", "getCurrentPosition", "getMediaItemCount", "setMediaItems"), calls)
    }

    @Test
    fun `the modes start as AUTO and are independent`() {
        val modes = DecoderModes()
        assertEquals(DecoderMode.AUTO, modes.video)
        assertEquals(DecoderMode.AUTO, modes.audio)
        modes.video = DecoderMode.OFF
        assertEquals(DecoderMode.AUTO, modes.audio)
    }
}
