package app.player.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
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
import dev.nextplayer.ffmpeg.FfmpegExtractorsFactory
import dev.nextplayer.ffmpeg.FfmpegLibrary
import dev.nextplayer.ffmpeg.FfmpegMediaSourceFactory
import dev.nextplayer.ffmpeg.FfmpegRenderersFactory

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {

    // Decoders every NextFFmpeg pack contains; their presence tells the two
    // availability checks below that the native library loaded with decoders.
    private val AUDIO_DECODER_PROBES = listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG)
    private val VIDEO_DECODER_PROBES = listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265)

    /**
     * Whether FFmpeg can decode audio: the native pack is packaged and loaded.
     * False in builds made without `./gradlew nativeBuild`; the fallback
     * coordinator then skips the FFmpeg step and goes to transcoding directly.
     */
    fun isFfmpegAudioAvailable(): Boolean = hasFfmpegDecoder(AUDIO_DECODER_PROBES)

    fun isFfmpegVideoAvailable(): Boolean = hasFfmpegDecoder(VIDEO_DECODER_PROBES)

    private fun hasFfmpegDecoder(mimeTypes: List<String>): Boolean {
        if (!FfmpegLibrary.isAvailable()) return false
        return mimeTypes.any { FfmpegLibrary.supportsFormat(it) }
    }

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
        // Media3's extractors sniff every file first; the FFmpeg extractor only
        // reads the containers they reject (WMA, AIFF, MXF, RealMedia, ...).
        val mediaSourceFactory = FfmpegMediaSourceFactory(
            dataSourceFactory,
            extractorsFactory = FfmpegExtractorsFactory(),
            subtitleParserFactory = subtitleFactory
        )
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))

        // Platform decoders stay first (EXTENSION_RENDERER_MODE_ON) and FFmpeg
        // is the fallback when a track has no platform decoder or that decoder
        // fails to initialise; the player is rebuilt with FFmpeg ahead for a
        // track type when its platform decoder fails at run time.
        val renderersFactory: DefaultRenderersFactory =
            PitchRenderersFactory(context, pitchProcessor, subtitleOffsetUs, preferFfmpegAudio, preferFfmpegVideo)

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
 * Media3's renderers with the pitch audio sink and the subtitle offset, plus
 * the FFmpeg audio and video renderers from [FfmpegRenderersFactory] behind
 * the platform decoders.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PitchRenderersFactory(
    context: Context,
    private val pitchProcessor: PitchShiftAudioProcessor,
    private val subtitleOffsetUs: () -> Long = { 0L },
    // FFmpeg renders that track type before the platform decoders. The player
    // is rebuilt this way by PlayerEngineHost when a platform decoder fails at
    // run time; the other track type keeps its normal order.
    private val preferFfmpegAudio: Boolean = false,
    private val preferFfmpegVideo: Boolean = false
) : FfmpegRenderersFactory(context) {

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

    // Public for the same reason as buildVideoRenderers (renderer order is unit-testable).
    public override fun buildAudioRenderers(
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
            context, placementMode(extensionRendererMode, preferFfmpegAudio), mediaCodecSelector,
            enableDecoderFallback, audioSink, eventHandler, eventListener, out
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
        super.buildVideoRenderers(
            context, placementMode(extensionRendererMode, preferFfmpegVideo), mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out
        )
    }

    /**
     * The mode handed to the track type's builder: PREFER puts the FFmpeg
     * renderer of a preferred type ahead of the platform renderers, while OFF
     * keeps it out whatever the preference says.
     */
    private fun placementMode(extensionRendererMode: Int, prefer: Boolean): Int =
        if (prefer && extensionRendererMode != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF) {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        } else {
            extensionRendererMode
        }
}
