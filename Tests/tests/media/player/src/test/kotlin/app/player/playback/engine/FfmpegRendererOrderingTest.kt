package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.test.core.app.ApplicationProvider
import app.player.media.dsp.PitchShiftAudioProcessor
import app.player.media.subtitle.OffsetSubtitleParserFactory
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
 * NextFFmpeg behind the platform decoders. The JVM cannot load the FFmpeg
 * native library, so these tests cover what does not need it: the renderer
 * order per track type, the graceful "no decoders" answer of the availability
 * checks, and that a player is built with the MediaCodec and FFmpeg renderers
 * together. Decoding itself is exercised on a device (see nextffmpeg/README.md).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FfmpegRendererOrderingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Suppress("UNCHECKED_CAST")
    private val videoListener: VideoRendererEventListener =
        java.lang.reflect.Proxy.newProxyInstance(
            VideoRendererEventListener::class.java.classLoader,
            arrayOf(VideoRendererEventListener::class.java)
        ) { _, _, _ -> null } as VideoRendererEventListener

    @Suppress("UNCHECKED_CAST")
    private val audioListener: AudioRendererEventListener =
        java.lang.reflect.Proxy.newProxyInstance(
            AudioRendererEventListener::class.java.classLoader,
            arrayOf(AudioRendererEventListener::class.java)
        ) { _, _, _ -> null } as AudioRendererEventListener

    /** The renderers only store the sink; a proxy keeps the test free of AudioTrack. */
    @Suppress("UNCHECKED_CAST")
    private val audioSink: AudioSink =
        java.lang.reflect.Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java)
        ) { _, _, _ -> null } as AudioSink

    private fun factory(preferAudio: Boolean = false, preferVideo: Boolean = false) =
        PitchRenderersFactory(
            context, PitchShiftAudioProcessor(), { 0L },
            preferFfmpegAudio = preferAudio, preferFfmpegVideo = preferVideo
        )

    private fun videoRenderers(
        factory: PitchRenderersFactory,
        mode: Int = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
    ): List<Renderer> {
        val out = ArrayList<Renderer>()
        factory.buildVideoRenderers(context, mode, MediaCodecSelector.DEFAULT, true, Handler(Looper.getMainLooper()),
            videoListener, 5_000L, out)
        return out
    }

    private fun audioRenderers(
        factory: PitchRenderersFactory,
        mode: Int = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
    ): List<Renderer> {
        val out = ArrayList<Renderer>()
        factory.buildAudioRenderers(context, mode, MediaCodecSelector.DEFAULT, true, audioSink,
            Handler(Looper.getMainLooper()), audioListener, out)
        return out
    }

    @Test
    fun `default order - FFmpeg video and audio renderers follow the platform renderers`() {
        val video = videoRenderers(factory())
        val audio = audioRenderers(factory())
        assertEquals(1, video.count { it is FfmpegVideoRenderer })
        assertEquals(1, audio.count { it is FfmpegAudioRenderer })
        assertTrue(video.indexOfFirst { it is FfmpegVideoRenderer } > video.indexOfLast { it is MediaCodecVideoRenderer })
        assertTrue(audio.indexOfFirst { it is FfmpegAudioRenderer } > audio.indexOfLast { it is MediaCodecAudioRenderer })
    }

    @Test
    fun `prefer video - only the video order changes`() {
        val factory = factory(preferVideo = true)
        val video = videoRenderers(factory)
        val audio = audioRenderers(factory)
        val ffmpegVideo = video.indexOfFirst { it is FfmpegVideoRenderer }
        assertTrue("FFmpeg video ahead of MediaCodec, got $video", ffmpegVideo in 0 until video.indexOfFirst { it is MediaCodecVideoRenderer })
        assertTrue(audio.indexOfFirst { it is FfmpegAudioRenderer } > audio.indexOfLast { it is MediaCodecAudioRenderer })
    }

    @Test
    fun `prefer audio - only the audio order changes`() {
        val factory = factory(preferAudio = true)
        val video = videoRenderers(factory)
        val audio = audioRenderers(factory)
        val ffmpegAudio = audio.indexOfFirst { it is FfmpegAudioRenderer }
        assertTrue("FFmpeg audio ahead of MediaCodec, got $audio", ffmpegAudio in 0 until audio.indexOfFirst { it is MediaCodecAudioRenderer })
        assertTrue(video.indexOfFirst { it is FfmpegVideoRenderer } > video.indexOfLast { it is MediaCodecVideoRenderer })
    }

    @Test
    fun `extension mode OFF - no FFmpeg renderer even when preferred`() {
        val factory = factory(preferAudio = true, preferVideo = true)
        val video = videoRenderers(factory, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        val audio = audioRenderers(factory, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        assertTrue(video.none { it is FfmpegVideoRenderer })
        assertTrue(audio.none { it is FfmpegAudioRenderer })
        assertTrue(video.any { it is MediaCodecVideoRenderer })
        assertTrue(audio.any { it is MediaCodecAudioRenderer })
    }

    @Test
    fun `without the native library the availability checks are false`() {
        // The JVM has no libnextffmpeg.so: the fallback coordinator must skip
        // FFmpeg instead of rebuilding the player for nothing.
        assertFalse(PlayerFactory.isFfmpegAudioAvailable())
        assertFalse(PlayerFactory.isFfmpegVideoAvailable())
    }

    @Test
    fun `a player is built with the MediaCodec and FFmpeg renderers together`() {
        val player: ExoPlayer = PlayerFactory.create(
            context,
            OffsetSubtitleParserFactory(DefaultSubtitleParserFactory()),
            PitchShiftAudioProcessor()
        )
        try {
            val renderers = (0 until player.rendererCount).map { player.getRenderer(it) }
            assertTrue(renderers.any { it is MediaCodecVideoRenderer })
            assertTrue(renderers.any { it is MediaCodecAudioRenderer })
            assertTrue(renderers.any { it is FfmpegVideoRenderer })
            assertTrue(renderers.any { it is FfmpegAudioRenderer })
        } finally {
            player.release()
        }
    }
}
