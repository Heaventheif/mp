package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer as NextFfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary as NextFfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer as NextFfmpegVideoRenderer
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.text.SubtitleParser
import app.player.media.dsp.PitchAudioProcessorChain
import app.player.media.dsp.PitchShiftAudioProcessor
import app.player.media.dsp.PitchShiftNative

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {

    /** True when the NextLib FFmpeg natives loaded; without them no software renderer is registered. */
    fun isFfmpegAvailable(): Boolean = NextFfmpegLibrary.isAvailable()

    fun create(
        context: Context,
        subtitleFactory: SubtitleParser.Factory,
        pitchProcessor: PitchShiftAudioProcessor,
        log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger,
        preferFfmpegAudio: Boolean = false,
        preferFfmpegVideo: Boolean = false,

        subtitleOffsetUs: () -> Long = { 0L }
    ): ExoPlayer {

        PitchShiftNative.ensureLoaded(context, log)

        val dataSourceFactory = LocalOnlyDataSource.factory(context)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
            .setSubtitleParserFactory(subtitleFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
            .experimentalParseSubtitlesDuringExtraction(true)

        val renderersFactory: DefaultRenderersFactory =
            PitchRenderersFactory(context, pitchProcessor, preferFfmpegAudio, preferFfmpegVideo, subtitleOffsetUs)

                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .forceEnableMediaCodecAsynchronousQueueing()

        return ExoPlayer.Builder(context, mediaSourceFactory)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(25_000, 50_000, 2_500, 5_000)
                    .setTargetBufferBytes(64 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildPitchAudioSink(
    context: Context,
    enableFloatOutput: Boolean,
    enableAudioTrackPlaybackParams: Boolean,
    pitchProcessor: PitchShiftAudioProcessor
): AudioSink =
    DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessorChain(PitchAudioProcessorChain(pitchProcessor))
        .build()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PitchRenderersFactory(
    context: Context,
    private val pitchProcessor: PitchShiftAudioProcessor,
    private val preferFfmpegAudio: Boolean = false,
    private val preferFfmpegVideo: Boolean = false,
    private val subtitleOffsetUs: () -> Long = { 0L }
) : DefaultRenderersFactory(context) {

    private companion object {

        const val MAX_DROPPED_VIDEO_FRAMES_TO_NOTIFY = 50
    }

    override fun buildTextRenderers(
        context: Context,
        textOutput: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        super.buildTextRenderers(context, textOutput, outputLooper, extensionRendererMode, out)
        for (i in out.indices) out[i] = OffsetTextRenderer(out[i], subtitleOffsetUs)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? =
        buildPitchAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams, pitchProcessor)

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector,
            enableDecoderFallback, audioSink, eventHandler, eventListener, out
        )
        // NextLib is the only FFmpeg audio decoder; it ships no armeabi-v7a libs.
        if (!NextFfmpegLibrary.isAvailable()) return
        val ffmpegAudio: Renderer = NextFfmpegAudioRenderer(eventHandler, eventListener, audioSink)
        out.add(ffmpegAudio)
        if (!preferFfmpegAudio) return
        out.remove(ffmpegAudio)
        val codecIndex = out.indexOfFirst { it is MediaCodecAudioRenderer }
        out.add(if (codecIndex >= 0) codecIndex else 0, ffmpegAudio)
    }

    // Public override (DEBT-6): widens the protected DefaultRenderersFactory
    // method so the renderer registration/ordering behaviour is unit-testable.
    // NOTE: no manual dav1d registration here. Media3's DefaultRenderersFactory
    // already registers androidx.media3.decoder.av1.Libdav1dVideoRenderer via
    // Class.forName reflection whenever extensionRendererMode != OFF and the
    // decoder-av1 AAR is on the classpath (it is, via :app). The earlier
    // "packaged but unregistered" finding (DEBT-6) was wrong about runtime
    // behaviour; see Dav1dRegistrationTest and ISSUES.md.
    public override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        super.buildVideoRenderers(
            context, extensionRendererMode, mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener,
            allowedVideoJoiningTimeMs, out
        )
        // Software video decoding (HEVC Main 10, VP8/VP9) comes from NextLib only; it ships no armeabi-v7a libs.
        if (!NextFfmpegLibrary.isAvailable()) return
        val ffmpegVideo: Renderer = NextFfmpegVideoRenderer(
            allowedVideoJoiningTimeMs, eventHandler, eventListener,
            MAX_DROPPED_VIDEO_FRAMES_TO_NOTIFY
        )
        out.add(ffmpegVideo)
        if (!preferFfmpegVideo) return
        out.remove(ffmpegVideo)
        val codecIndex = out.indexOfFirst { it is MediaCodecVideoRenderer }
        out.add(if (codecIndex >= 0) codecIndex else 0, ffmpegVideo)
    }
}
