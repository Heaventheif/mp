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

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {

    /** No FFmpeg decoder is bundled for now; true again once one is registered below. */
    fun isFfmpegAvailable(): Boolean = false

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

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PitchRenderersFactory(
    context: Context,
    private val pitchProcessor: PitchShiftAudioProcessor,
    // Kept for the FFmpeg fallback path; unused until a decoder is bundled again.
    @Suppress("UNUSED_PARAMETER") preferFfmpegAudio: Boolean = false,
    @Suppress("UNUSED_PARAMETER") preferFfmpegVideo: Boolean = false,
    private val subtitleOffsetUs: () -> Long = { 0L }
) : DefaultRenderersFactory(context) {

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
    }
}
