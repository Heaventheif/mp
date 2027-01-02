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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.text.SubtitleParser
import app.player.media.dsp.PitchAudioProcessorChain
import app.player.media.dsp.PitchShiftAudioProcessor
import app.player.media.dsp.PitchShiftNative
import io.ffmedia3.audio.FfmpegAudio
import io.ffmedia3.audio.FfmpegAudioRenderers
import io.ffmedia3.decoder.DecoderMode
import io.ffmedia3.extractor.FfmpegExtractorsFactory
import io.ffmedia3.video.FfmpegVideo
import io.ffmedia3.video.FfmpegVideoRenderers

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {

    /**
     * Whether FFMedia3's FFmpeg audio decoders loaded. They live in their own native library
     * (libffmedia3_audio.so), packaged only after ffmedia3/scripts/build-native.sh ran; the
     * video decoders are a separate library and are asked separately.
     */
    fun isFfmpegAudioAvailable(): Boolean = FfmpegAudio.isAvailable

    /** [isFfmpegAudioAvailable] for the video decoders (libffmedia3_video.so). */
    fun isFfmpegVideoAvailable(): Boolean = FfmpegVideo.isAvailable

    fun create(
        context: Context,
        subtitleFactory: SubtitleParser.Factory,
        pitchProcessor: PitchShiftAudioProcessor,
        log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger,
        preferFfmpegAudio: Boolean = false,
        preferFfmpegVideo: Boolean = false,

        subtitleOffsetUs: () -> Long = { 0L }
    ): ExoPlayer {

        PitchShiftNative.startLoading(context, log)

        val dataSourceFactory = LocalOnlyDataSource.factory(context)
        // Media3's extractors keep first refusal on every file; FFmpeg's demuxers take the
        // containers they cannot sniff (AVI, WMV, RealMedia, ...). Subtitles keep Media3's
        // parsers with the app's timing offset, set through the extractors factory.
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, FfmpegExtractorsFactory())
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

/**
 * Media3's renderers with FFMedia3's FFmpeg decoders in front of or behind the platform ones.
 *
 * Normally (DecoderMode.AUTO) the platform decoders are asked first and FFmpeg handles what
 * they cannot, which keeps hardware decoding for H.264/AAC and the like. When a platform
 * decoder failed on the current item, PlaybackFallbackCoordinator rebuilds the player with the
 * prefer flag of that track type, and FFmpeg then decodes that track first. Without the native
 * libraries (an app built before ffmedia3/scripts/build-native.sh ran, or a device ABI they
 * were not built for) FFMedia3 builds the platform renderers alone and playback goes on.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PitchRenderersFactory(
    context: Context,
    private val pitchProcessor: PitchShiftAudioProcessor,
    private val preferFfmpegAudio: Boolean = false,
    private val preferFfmpegVideo: Boolean = false,
    private val subtitleOffsetUs: () -> Long = { 0L }
) : DefaultRenderersFactory(context) {

    // Media3 hands every build*Renderers method the same list, which already holds the video
    // and audio renderers here: only the text renderers added by super take the subtitle
    // offset, otherwise the delay would shift the render position of video and audio as well.
    override fun buildTextRenderers(
        context: Context,
        textOutput: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        val firstTextRenderer = out.size
        super.buildTextRenderers(context, textOutput, outputLooper, extensionRendererMode, out)
        for (i in firstTextRenderer until out.size) out[i] = OffsetTextRenderer(out[i], subtitleOffsetUs)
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
        FfmpegAudioRenderers.build(
            context, mediaCodecSelector, enableDecoderFallback, audioSink,
            eventHandler, eventListener, out,
            platformRenderers = { platformRenderers ->
                super.buildAudioRenderers(
                    context, extensionRendererMode, platformRenderers, enableDecoderFallback,
                    audioSink, eventHandler, eventListener, out
                )
            },
            mode = if (preferFfmpegAudio) DecoderMode.PREFER_FFMPEG else DecoderMode.AUTO
        )
    }

    // Public override (DEBT-6): widens the protected DefaultRenderersFactory method so
    // the renderer registration and ordering are unit-testable. dav1d (the AV1 decoder
    // AAR) is registered reflectively by DefaultRenderersFactory, which runs inside
    // platformRenderers; see Dav1dRegistrationTest.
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
        FfmpegVideoRenderers.build(
            context, mediaCodecSelector, eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
            platformRenderers = { platformRenderers ->
                super.buildVideoRenderers(
                    context, extensionRendererMode, platformRenderers, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out
                )
            },
            mode = if (preferFfmpegVideo) DecoderMode.PREFER_FFMPEG else DecoderMode.AUTO
        )
    }
}
