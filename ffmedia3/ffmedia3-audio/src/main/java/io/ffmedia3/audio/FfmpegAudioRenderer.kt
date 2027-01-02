package io.ffmedia3.audio

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException
import io.ffmedia3.decoder.DecoderMode
import io.ffmedia3.decoder.DecoderModes

/**
 * The stock [androidx.media3.exoplayer.audio.MediaCodecAudioRenderer] extended with FFmpeg audio
 * decoders.
 *
 * In [DecoderMode.AUTO] platform decoders are tried first and FFmpeg is used when the device has
 * no decoder for the format or every platform decoder fails to initialise. In
 * [DecoderMode.PREFER_FFMPEG] FFmpeg is tried first. Decoded audio flows through the regular
 * [AudioSink], so playback speed adjustment, silence skipping and audio capabilities behave exactly
 * as for platform decoders.
 */
@UnstableApi
class FfmpegAudioRenderer private constructor(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory?,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
    private val ownedAudioSink: AudioSink,
    private val mode: DecoderMode,
    /** Modes that may change while the player runs; they take precedence over [mode]. */
    private val modes: DecoderModes? = null,
) : androidx.media3.exoplayer.audio.MediaCodecAudioRenderer(
    context,
    codecAdapterFactory ?: MediaCodecAdapter.Factory.getDefault(context),
    mediaCodecSelector,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    audioSink,
) {

    /** The FFmpeg adapter factory when one is in use; it decides the PCM encoding of the output. */
    private val ffmpegAdapterFactory: FfmpegCodecAdapterFactory? = codecAdapterFactory as? FfmpegCodecAdapterFactory

    private val currentMode: DecoderMode get() = modes?.audio ?: mode

    constructor(
        context: Context,
        mediaCodecSelector: MediaCodecSelector = MediaCodecSelector.DEFAULT,
        enableDecoderFallback: Boolean = true,
        eventHandler: Handler? = null,
        eventListener: AudioRendererEventListener? = null,
        audioSink: AudioSink = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).build(),
        mode: DecoderMode = DecoderMode.AUTO,
        modes: DecoderModes? = null,
    ) : this(
        context.applicationContext,
        FfmpegCodecAdapterFactory.maybeCreate(context),
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
        audioSink,
        mode,
        modes,
    )

    /** Creates a renderer that reuses an adapter factory (so several renderers share one). */
    constructor(
        context: Context,
        codecAdapterFactory: MediaCodecAdapter.Factory?,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        audioSink: AudioSink,
        mode: DecoderMode,
        modes: DecoderModes? = null,
    ) : this(
        context.applicationContext,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
        audioSink,
        mode,
        modes,
    )

    override fun getName(): String = "FfmpegAudioRenderer"

    @Throws(DecoderQueryException::class)
    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int {
        val platformSupport = super.supportsFormat(mediaCodecSelector, format)
        if (currentMode == DecoderMode.OFF) return platformSupport
        val ffmpegOutputSupported = ffmpegOutputSupported(format)
        if (currentMode == DecoderMode.PREFER_FFMPEG && ffmpegDecoderName(format) != null && ffmpegOutputSupported) {
            return RendererCapabilities.create(
                C.FORMAT_HANDLED,
                RendererCapabilities.ADAPTIVE_NOT_SEAMLESS,
                RendererCapabilities.TUNNELING_NOT_SUPPORTED,
            )
        }
        if (RendererCapabilities.getFormatSupport(platformSupport) != C.FORMAT_UNSUPPORTED_SUBTYPE) {
            // Handled (or at least attempted) by a platform decoder, or unsupported for other
            // reasons (type, DRM, sink capabilities).
            return platformSupport
        }
        if (ffmpegDecoderName(format) == null || !ffmpegOutputSupported) return platformSupport
        return RendererCapabilities.create(
            C.FORMAT_HANDLED,
            RendererCapabilities.ADAPTIVE_NOT_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED,
        )
    }

    /**
     * Whether the audio sink plays what the FFmpeg decoder would produce for `format`: the
     * encoding configured on the adapter factory (16-bit, or float for high-resolution sources).
     * Formats that do not state their rate or channel count are judged by a common default: the
     * decoder reports the real values with its first frame.
     */
    private fun ffmpegOutputSupported(format: Format): Boolean {
        val outputEncoding = ffmpegAdapterFactory?.pcmEncoding ?: C.ENCODING_PCM_16BIT
        val channels = format.channelCount.takeIf { it > 0 } ?: DEFAULT_CHANNELS
        val sampleRate = format.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
        return ownedAudioSink.supportsFormat(Util.getPcmFormat(outputEncoding, channels, sampleRate))
    }

    @Throws(DecoderQueryException::class)
    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): MutableList<MediaCodecInfo> {
        val platformDecoders = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
        if (currentMode == DecoderMode.OFF || requiresSecureDecoder) return platformDecoders
        val decoderName = ffmpegDecoderName(format) ?: return platformDecoders
        // FFmpeg is preferred only when its output can be played; otherwise the platform decoders
        // stay first, whatever the mode says (a float-only build on a sink without float).
        val ffmpegCodec = FfmpegCodecInfo.create(checkNotNull(format.sampleMimeType), decoderName)
        return if (currentMode == DecoderMode.PREFER_FFMPEG && ffmpegOutputSupported(format)) {
            mutableListOf(ffmpegCodec).apply { addAll(platformDecoders) }
        } else {
            // A copy: super's list is not guaranteed to be mutable, and mutating it would leak
            // the FFmpeg decoder into every other caller of the same list.
            platformDecoders.toMutableList().apply { add(ffmpegCodec) }
        }
    }

    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isAdaptiveFormatChange: Boolean,
    ): DecoderReuseEvaluation {
        if (FfmpegCodecInfo.isFfmpegCodec(codecInfo)) {
            val sameConfig =
                oldFormat.sampleMimeType == newFormat.sampleMimeType &&
                    oldFormat.channelCount == newFormat.channelCount &&
                    oldFormat.sampleRate == newFormat.sampleRate &&
                    oldFormat.initializationDataEquals(newFormat)
            return DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                if (sameConfig) DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION
                else DecoderReuseEvaluation.REUSE_RESULT_NO,
                if (sameConfig) 0 else DecoderReuseEvaluation.DISCARD_REASON_REUSE_NOT_IMPLEMENTED,
            )
        }
        return super.canReuseCodec(codecInfo, oldFormat, newFormat, isAdaptiveFormatChange)
    }

    /** The FFmpeg decoder able to decode [format], or `null` if none is compiled in. */
    private fun ffmpegDecoderName(format: Format): String? {
        val mimeType = format.sampleMimeType ?: return null
        if (!MimeTypes.isAudio(mimeType)) return null
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return null
        return FfmpegAudio.audioDecoderName(mimeType)
    }

    private companion object {
        /** Assumed for a format whose channel count or sample rate is unknown. */
        private const val DEFAULT_CHANNELS = 2
        private const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
