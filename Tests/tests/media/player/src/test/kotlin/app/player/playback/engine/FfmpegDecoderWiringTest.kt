package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.common.C
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.decoder.av1.Libdav1dVideoRenderer
import androidx.test.core.app.ApplicationProvider
import dev.nextplayer.ffmpeg.FfmpegAudioRenderer
import dev.nextplayer.ffmpeg.FfmpegVideoRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * nextffmpeg wiring (L2/Robolectric). The FFmpeg renderers are built without touching the
 * native library (they report nothing as supported until libnextffmpeg.so is packaged), so
 * their order relative to the platform renderers is observable here: after them in
 * EXTENSION_RENDERER_MODE_ON, before them for the track type the fallback path prefers, and
 * absent in EXTENSION_RENDERER_MODE_OFF. The fallback gates of PlayerFactory answer false
 * while the library is missing. FFmpeg decoding itself is NOT TESTED here (it needs
 * libnextffmpeg.so and a device).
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

    private fun createRenderers(
        preferFfmpegAudio: Boolean,
        preferFfmpegVideo: Boolean,
        extensionRendererMode: Int = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
    ): Array<Renderer> {
        val factory = PitchRenderersFactory(
            context, app.player.media.dsp.PitchShiftAudioProcessor(),
            preferFfmpegAudio = preferFfmpegAudio, preferFfmpegVideo = preferFfmpegVideo
        ).setExtensionRendererMode(extensionRendererMode)
        return factory.createRenderers(
            Handler(Looper.getMainLooper()), noopVideoListener, noopAudioListener,
            TextOutput { }, MetadataOutput { }
        )
    }

    @Test
    fun `fallback gates stay closed while the native library is missing`() {
        assertFalse(PlayerFactory.isFfmpegAudioAvailable())
        assertFalse(PlayerFactory.isFfmpegVideoAvailable())
    }

    @Test
    fun `extension mode ON - FFmpeg renderers follow the platform renderers`() {
        val renderers = createRenderers(preferFfmpegAudio = false, preferFfmpegVideo = false)
        assertPlacedAfter(renderers, MediaCodecVideoRenderer::class.java, FfmpegVideoRenderer::class.java)
        assertPlacedAfter(renderers, MediaCodecAudioRenderer::class.java, FfmpegAudioRenderer::class.java)
        assertEquals("dav1d stays registered exactly once", 1, renderers.count { it is Libdav1dVideoRenderer })
    }

    @Test
    fun `audio fallback path - FFmpeg audio comes first, video stays on the platform`() {
        val renderers = createRenderers(preferFfmpegAudio = true, preferFfmpegVideo = false)
        assertPlacedBefore(renderers, MediaCodecAudioRenderer::class.java, FfmpegAudioRenderer::class.java)
        assertPlacedAfter(renderers, MediaCodecVideoRenderer::class.java, FfmpegVideoRenderer::class.java)
    }

    @Test
    fun `video fallback path - FFmpeg video comes first, audio stays on the platform`() {
        val renderers = createRenderers(preferFfmpegAudio = false, preferFfmpegVideo = true)
        assertPlacedBefore(renderers, MediaCodecVideoRenderer::class.java, FfmpegVideoRenderer::class.java)
        assertPlacedAfter(renderers, MediaCodecAudioRenderer::class.java, FfmpegAudioRenderer::class.java)
    }

    @Test
    fun `extension mode OFF - no FFmpeg renderer and no dav1d`() {
        val renderers = createRenderers(
            preferFfmpegAudio = true, preferFfmpegVideo = true,
            extensionRendererMode = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
        )
        assertTrue(renderers.any { it is MediaCodecVideoRenderer })
        assertTrue(renderers.none { it is FfmpegVideoRenderer || it is FfmpegAudioRenderer })
        assertTrue(renderers.none { it is Libdav1dVideoRenderer })
        // The subtitle offset wraps text renderers only, never the decoders.
        assertTrue(renderers.none { it is OffsetTextRenderer && it.trackType != C.TRACK_TYPE_TEXT })
    }

    @Test
    fun `renderer names stay compatible with the fallback attribution`() {
        // PlaybackFallbackCoordinator tells track types apart by the renderer name.
        val renderers = createRenderers(preferFfmpegAudio = true, preferFfmpegVideo = true)
        assertEquals("FfmpegVideoRenderer", renderers.filterIsInstance<FfmpegVideoRenderer>().single().name)
        assertEquals("FfmpegAudioRenderer", renderers.filterIsInstance<FfmpegAudioRenderer>().single().name)
    }

    private fun assertPlacedAfter(
        renderers: Array<Renderer>,
        platform: Class<out Renderer>,
        ffmpeg: Class<out Renderer>
    ) {
        val platformIndex = renderers.indexOfFirst { platform.isInstance(it) }
        val ffmpegIndex = renderers.indexOfFirst { ffmpeg.isInstance(it) }
        assertTrue("$platform expected", platformIndex >= 0)
        assertTrue(
            "$ffmpeg expected after $platform (platform=$platformIndex ffmpeg=$ffmpegIndex)",
            ffmpegIndex > platformIndex
        )
    }

    private fun assertPlacedBefore(
        renderers: Array<Renderer>,
        platform: Class<out Renderer>,
        ffmpeg: Class<out Renderer>
    ) {
        val platformIndex = renderers.indexOfFirst { platform.isInstance(it) }
        val ffmpegIndex = renderers.indexOfFirst { ffmpeg.isInstance(it) }
        assertTrue("$platform expected", platformIndex >= 0)
        assertTrue(
            "$ffmpeg expected before $platform (platform=$platformIndex ffmpeg=$ffmpegIndex)",
            ffmpegIndex >= 0 && ffmpegIndex < platformIndex
        )
    }
}
