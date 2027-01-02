package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.decoder.av1.Libdav1dVideoRenderer
import androidx.test.core.app.ApplicationProvider
import io.ffmedia3.audio.FfmpegAudioRenderer
import io.ffmedia3.video.FfmpegVideoRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FFMedia3 wiring (L2/Robolectric). A JVM test has no libffmedia3_audio.so or
 * libffmedia3_video.so, which is also the state of an app built before
 * ffmedia3/scripts/build-native.sh ran: FFMedia3 then reports nothing as supported and
 * PitchRenderersFactory builds Media3's own renderers in both decoder modes, and the
 * fallback gates of PlayerFactory answer false instead of rebuilding the player for
 * nothing. FFmpeg decoding itself is NOT TESTED here (it needs the native libraries and
 * a device).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FfmpegDecoderWiringTest {

    /** No-op listeners: Java multi-method interfaces, so a dynamic proxy avoids stubbing each. */
    @Suppress("UNCHECKED_CAST")
    private val noopVideoListener: VideoRendererEventListener =
        java.lang.reflect.Proxy.newProxyInstance(
            VideoRendererEventListener::class.java.classLoader,
            arrayOf(VideoRendererEventListener::class.java)
        ) { _, _, _ -> null } as VideoRendererEventListener

    @Suppress("UNCHECKED_CAST")
    private val noopAudioListener: AudioRendererEventListener =
        java.lang.reflect.Proxy.newProxyInstance(
            AudioRendererEventListener::class.java.classLoader,
            arrayOf(AudioRendererEventListener::class.java)
        ) { _, _, _ -> null } as AudioRendererEventListener

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun createRenderers(preferFfmpegAudio: Boolean, preferFfmpegVideo: Boolean): Array<Renderer> {
        val factory = PitchRenderersFactory(
            context, app.player.media.dsp.PitchShiftAudioProcessor(),
            preferFfmpegAudio = preferFfmpegAudio, preferFfmpegVideo = preferFfmpegVideo
        ).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        return factory.createRenderers(
            Handler(Looper.getMainLooper()), noopVideoListener, noopAudioListener,
            TextOutput { }, MetadataOutput { }
        )
    }

    @Test
    fun `fallback gates stay closed while the native libraries are missing`() {
        assertFalse(PlayerFactory.isFfmpegAudioAvailable())
        assertFalse(PlayerFactory.isFfmpegVideoAvailable())
    }

    @Test
    fun `AUTO without the native libraries keeps the platform renderers alone`() {
        assertPlatformOnly(createRenderers(preferFfmpegAudio = false, preferFfmpegVideo = false))
    }

    @Test
    fun `PREFER_FFMPEG without the native libraries keeps the platform renderers alone`() {
        assertPlatformOnly(createRenderers(preferFfmpegAudio = true, preferFfmpegVideo = true))
    }

    private fun assertPlatformOnly(renderers: Array<Renderer>) {
        assertTrue("platform audio renderers expected", renderers.any { it is MediaCodecAudioRenderer })
        assertTrue("platform video renderers expected", renderers.any { it is MediaCodecVideoRenderer })
        assertEquals("dav1d stays registered exactly once", 1, renderers.count { it is Libdav1dVideoRenderer })
        assertTrue(renderers.none { it is FfmpegAudioRenderer })
        assertTrue(renderers.none { it is FfmpegVideoRenderer })
        // The subtitle offset wraps text renderers only, never the decoders.
        assertTrue(renderers.none { it is OffsetTextRenderer && it.trackType != C.TRACK_TYPE_TEXT })
    }
}
