package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

@UnstableApi
class DecoderRendererControllerTest {

    @Test
    fun platformDecodersWithoutMarksCountAsSystem() {
        assertEquals(DecoderMode.HARDWARE, platformDecoderMode(hardwareAccelerated = true, softwareOnly = false))
        assertEquals(DecoderMode.SOFTWARE, platformDecoderMode(hardwareAccelerated = false, softwareOnly = true))
        assertEquals(DecoderMode.SYSTEM, platformDecoderMode(hardwareAccelerated = false, softwareOnly = false))
    }

    @Test
    fun decoderNamesResolveToTheirMode() {
        val controller = DecoderRendererController(DecoderMode.AUTO, DecoderMode.AUTO)

        assertEquals(DecoderMode.FFMPEG, controller.activeMode("ffmpeg9.0.1-h264"))
        assertNull("A codec the selector never reported has no known mode", controller.activeMode("OMX.h264.decoder"))
    }

    @Test
    fun modesEnableOnlyTheMatchingRendererCategory() {
        val controller = DecoderRendererController(DecoderMode.AUTO, DecoderMode.AUTO)
        val platformVideo = FakeRenderer(C.TRACK_TYPE_VIDEO)
        val ffmpegVideo = FfmpegVideoRenderer()
        val renderers = arrayOf<Renderer>(platformVideo, ffmpegVideo)
        val wrapped = controller.wrapRenderers(renderers, renderers)
        val platform = wrapped[0] as ModeAwareRenderer
        val ffmpeg = wrapped[1] as ModeAwareRenderer
        assertTrue(controller.hasFfmpegRenderer(C.TRACK_TYPE_VIDEO))

        assertTrue(platform.isEnabled())
        assertTrue(ffmpeg.isEnabled())

        controller.videoMode = DecoderMode.FFMPEG
        assertFalse(platform.isEnabled())
        assertTrue(ffmpeg.isEnabled())

        controller.videoMode = DecoderMode.HARDWARE
        assertTrue(platform.isEnabled())
        assertFalse(ffmpeg.isEnabled())

        controller.videoMode = DecoderMode.AUTO
        assertTrue(platform.isEnabled())
        assertTrue(ffmpeg.isEnabled())
    }

    @Test
    fun rendererSetWithoutFfmpegAudioRendererKeepsPlatformAudioUnwrapped() {
        val controller = DecoderRendererController(DecoderMode.AUTO, DecoderMode.AUTO)
        val platformVideo = FakeRenderer(C.TRACK_TYPE_VIDEO)
        val platformAudio = FakeRenderer(C.TRACK_TYPE_AUDIO)
        val ffmpegVideo = FfmpegVideoRenderer()
        val renderers = arrayOf<Renderer>(platformVideo, platformAudio, ffmpegVideo)
        val wrapped = controller.wrapRenderers(renderers, renderers)

        assertTrue(controller.hasFfmpegRenderer(C.TRACK_TYPE_VIDEO))
        assertFalse(controller.hasFfmpegRenderer(C.TRACK_TYPE_AUDIO))
        // Without an FFmpeg renderer there is nothing to switch to, so the
        // platform renderer is not wrapped and can never be disabled by a mode.
        assertSame(platformAudio, wrapped[1])
        controller.audioMode = DecoderMode.FFMPEG
        assertSame(platformAudio, wrapped[1])
    }

    @Test
    fun factoryCanBuildSeveralRendererSets() {
        val controller = DecoderRendererController(DecoderMode.AUTO, DecoderMode.AUTO)
        val first = FakeRenderer(C.TRACK_TYPE_VIDEO)
        val second = FakeRenderer(C.TRACK_TYPE_VIDEO)
        val ffmpeg = FfmpegVideoRenderer()

        val firstSet = controller.wrapRenderers(arrayOf(first, ffmpeg), arrayOf(first, ffmpeg))
        val secondSet = controller.wrapRenderers(arrayOf(second, ffmpeg), arrayOf(second, ffmpeg))

        assertNotSame(firstSet[0], secondSet[0])
        controller.videoMode = DecoderMode.FFMPEG
        assertFalse((firstSet[0] as ModeAwareRenderer).isEnabled())
        assertFalse((secondSet[0] as ModeAwareRenderer).isEnabled())
    }

    private class FakeRenderer(trackType: Int) : BaseRenderer(trackType) {
        override fun getName(): String = "FakeRenderer"

        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(C.FORMAT_HANDLED)

        override fun isReady(): Boolean = true

        override fun isEnded(): Boolean = true

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
    }
}
