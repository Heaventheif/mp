package dev.nextplayer.ffmpeg

import android.content.Context
import android.os.Handler
import androidx.annotation.Nullable
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.TraceUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Media3 audio renderer backed by FFmpeg. It decodes into PCM and outputs
 * through the same [AudioSink] as Media3's built-in renderers.
 *
 * A stream can change its sample rate or channel count in the middle of
 * playback. The decoder records the output shape of every PCM buffer. When
 * the next buffer has a new shape, this renderer reconfigures the sink before
 * that buffer is written, so new PCM never goes to an old sink format.
 */
@UnstableApi
class FfmpegAudioRenderer private constructor(
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    private val sink: ShapeAwareAudioSink,
) : DecoderAudioRenderer<FfmpegAudioDecoder>(eventHandler, eventListener, sink) {

    @Volatile private var decoder: FfmpegAudioDecoder? = null
    @Volatile private var inputFormat: Format? = null
    private var outputChannelCount = 0
    private var outputSampleRate = 0

    init {
        sink.onBeforeHandleBuffer = ::onBeforeHandleBuffer
    }

    /** Creates a renderer with a default [DefaultAudioSink]. */
    constructor(context: Context) : this(null, null, ShapeAwareAudioSink(buildSink(context, emptyArray())))

    /** Creates a renderer that writes to [audioSink]. */
    constructor(
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        audioSink: AudioSink,
    ) : this(eventHandler, eventListener, ShapeAwareAudioSink(audioSink))

    /** Creates a renderer with a default sink and optional audio processors. */
    constructor(
        context: Context,
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        vararg audioProcessors: AudioProcessor,
    ) : this(
        eventHandler,
        eventListener,
        ShapeAwareAudioSink(buildSink(context, Array(audioProcessors.size) { audioProcessors[it] })),
    )

    override fun getName(): String = TAG

    override fun supportsFormatInternal(format: Format): Int {
        val mimeType = format.sampleMimeType ?: return C.FORMAT_UNSUPPORTED_TYPE
        if (!FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (!FfmpegLibrary.supportsFormat(mimeType) ||
            (!sinkSupportsFormat(format, C.ENCODING_PCM_16BIT) && !sinkSupportsFormat(format, C.ENCODING_PCM_FLOAT))
        ) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        return C.FORMAT_HANDLED
    }

    override fun supportsMixedMimeTypeAdaptation(): Int = ADAPTIVE_NOT_SEAMLESS

    @Nullable
    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): FfmpegAudioDecoder {
        TraceUtil.beginSection("createFfmpegAudioDecoder")
        try {
            val initialInputBufferSize =
                if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else DEFAULT_INPUT_BUFFER_SIZE
            val newDecoder = FfmpegAudioDecoder(
                format,
                NUM_BUFFERS,
                NUM_BUFFERS,
                initialInputBufferSize,
                shouldOutputFloat(format),
            )
            inputFormat = format
            outputChannelCount = 0
            outputSampleRate = 0
            decoder = newDecoder
            return newDecoder
        } finally {
            TraceUtil.endSection()
        }
    }

    override fun getOutputFormat(decoder: FfmpegAudioDecoder): Format {
        return Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(decoder.getChannelCount())
            .setSampleRate(decoder.getSampleRate())
            .setPcmEncoding(decoder.getEncoding())
            .build()
    }

    /**
     * Runs on the playback thread just before the sink takes one PCM buffer.
     * The first buffer is configured by Media3. Later buffers with a new
     * sample rate or channel count reconfigure the sink first.
     */
    private fun onBeforeHandleBuffer(buffer: ByteBuffer) {
        val activeDecoder = decoder ?: return
        val shape = activeDecoder.consumeOutputFormat(buffer) ?: return
        val channels = shape[0]
        val rate = shape[1]
        if (channels <= 0 || rate <= 0) return
        if (outputChannelCount == 0 || outputSampleRate == 0) {
            outputChannelCount = channels
            outputSampleRate = rate
            return
        }
        if (channels == outputChannelCount && rate == outputSampleRate) return
        outputChannelCount = channels
        outputSampleRate = rate

        val builder = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(channels)
            .setSampleRate(rate)
            .setPcmEncoding(activeDecoder.getEncoding())
        inputFormat?.let { input ->
            builder.setEncoderDelay(input.encoderDelay)
                .setEncoderPadding(input.encoderPadding)
                .setMetadata(input.metadata)
                .setCustomData(input.customData)
                .setId(input.id)
                .setLabel(input.label)
                .setLanguage(input.language)
                .setSelectionFlags(input.selectionFlags)
                .setRoleFlags(input.roleFlags)
        }
        val outputFormat = builder.build()
        val config = AudioSink.AudioSinkConfig.Builder(outputFormat)
            .setOutputChannelMapping(getChannelMapping(activeDecoder))
            .setTimeline(timeline)
            .setMediaPeriodId(mediaPeriodId)
            .build()
        sink.configure(config)
        sink.handleDiscontinuity()
    }

    private fun pcmFormat(inputFormat: Format, pcmEncoding: Int): Format {
        // Channel count and sample rate can still be NO_VALUE before decode.
        // The sink checks need concrete values; the decoder reports the real
        // ones after the first frame.
        val channelCount = if (inputFormat.channelCount != Format.NO_VALUE) inputFormat.channelCount else 2
        val sampleRate = if (inputFormat.sampleRate != Format.NO_VALUE) inputFormat.sampleRate else 48_000
        return Util.getPcmFormat(pcmEncoding, channelCount, sampleRate)
    }

    private fun sinkSupportsFormat(inputFormat: Format, pcmEncoding: Int): Boolean {
        return sinkSupportsFormat(pcmFormat(inputFormat, pcmEncoding))
    }

    private fun shouldOutputFloat(inputFormat: Format): Boolean {
        if (!sinkSupportsFormat(inputFormat, C.ENCODING_PCM_16BIT)) {
            return true
        }
        val support = getSinkFormatSupport(pcmFormat(inputFormat, C.ENCODING_PCM_FLOAT))
        return when (support) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY -> !MimeTypes.AUDIO_AC3.equals(inputFormat.sampleMimeType)
            else -> false
        }
    }

    private companion object {
        const val TAG = "FfmpegAudioRenderer"
        const val NUM_BUFFERS = 16
        const val DEFAULT_INPUT_BUFFER_SIZE = 960 * 6

        fun buildSink(context: Context, processors: Array<AudioProcessor>): AudioSink {
            val builder = DefaultAudioSink.Builder(context)
            if (processors.isNotEmpty()) {
                builder.setAudioProcessors(processors)
            }
            return builder.build()
        }
    }
}

/**
 * Audio sink that reports every PCM buffer to [onBeforeHandleBuffer] right
 * before the real sink writes it.
 *
 * It extends [ForwardingAudioSink] rather than using Kotlin's `by` delegation:
 * Kotlin only forwards the abstract members of an interface, so its default
 * methods keep running on the wrapper. `AudioSink` has two default `configure`
 * methods that call each other, and `DecoderAudioRenderer` configures the sink
 * on the first output buffer. On a wrapper that inherits them, the two
 * methods recurse until the stack overflows. The default `release` would
 * also never reach the real sink, leaking its AudioTrack.
 */
@UnstableApi
internal class ShapeAwareAudioSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {

    /** Called on the playback thread before the delegate consumes a PCM buffer. */
    var onBeforeHandleBuffer: ((ByteBuffer) -> Unit)? = null

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        onBeforeHandleBuffer?.invoke(buffer)
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }
}
