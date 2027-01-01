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
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.text.SubtitleParser
import app.player.media.dsp.PitchAudioProcessorChain
import app.player.media.dsp.PitchShiftAudioProcessor
import app.player.media.dsp.PitchShiftNative
import dev.nextplayer.ffmpeg.FfmpegAudioRenderer
import dev.nextplayer.ffmpeg.FfmpegLibrary
import dev.nextplayer.ffmpeg.FfmpegVideoRenderer

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {

    /**
     * Whether the nextffmpeg pack loaded. One native library (libnextffmpeg.so) carries the
     * audio and the video decoders, and it is packaged only after
     * `./gradlew nativeBuild -PnextffmpegProfile=full`; until then both answers are false and
     * playback stays on the platform decoders.
     */
    fun isFfmpegAudioAvailable(): Boolean = FfmpegLibrary.isAvailable()

    /** [isFfmpegAudioAvailable]: both track types share the one native library. */
    fun isFfmpegVideoAvailable(): Boolean = FfmpegLibrary.isAvailable()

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

/**
 * Media3's renderers with nextffmpeg's FFmpeg audio and video renderers behind the platform
 * ones (EXTENSION_RENDERER_MODE_ON): a track goes to FFmpeg when no platform decoder handles
 * it, so hardware decoding stays in use for H.264/AAC and the like. When a platform decoder
 * failed on the current item, PlaybackFallbackCoordinator rebuilds the player with the prefer
 * flag of that track type and FFmpeg is then asked first for that track. The FFmpeg renderers
 * report nothing as supported until libnextffmpeg.so is packaged (after `./gradlew nativeBuild`),
 * so playback goes on without them meanwhile.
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
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out
        )
        placeFfmpegRenderer(
            out, preferFfmpegAudio, extensionRendererMode,
            isPlatformRenderer = { it is MediaCodecAudioRenderer },
            create = { FfmpegAudioRenderer(eventHandler, eventListener, audioSink) }
        )
    }

    // Public override (DEBT-6): widens the protected DefaultRenderersFactory method so
    // the renderer registration and ordering are unit-testable. dav1d (the AV1 decoder
    // AAR) is registered reflectively by DefaultRenderersFactory in super; see
    // Dav1dRegistrationTest.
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
        placeFfmpegRenderer(
            out, preferFfmpegVideo, extensionRendererMode,
            isPlatformRenderer = { it is MediaCodecVideoRenderer },
            create = { FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener) }
        )
    }

    /**
     * Adds one FFmpeg renderer at the end of [out] (platform decoders first), or in front of
     * the first platform renderer of its track type when [preferFfmpeg] holds for this rebuild
     * or the extension mode is PREFER. EXTENSION_RENDERER_MODE_OFF adds nothing, so the
     * inherited switch keeps disabling FFmpeg as a whole.
     */
    private fun placeFfmpegRenderer(
        out: ArrayList<Renderer>,
        preferFfmpeg: Boolean,
        extensionRendererMode: Int,
        isPlatformRenderer: (Renderer) -> Boolean,
        create: () -> Renderer
    ) {
        if (extensionRendererMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF) return
        val first = preferFfmpeg ||
            extensionRendererMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        val index = if (first) out.indexOfFirst(isPlatformRenderer) else out.size
        out.add(index.coerceAtLeast(0), create())
    }
}
