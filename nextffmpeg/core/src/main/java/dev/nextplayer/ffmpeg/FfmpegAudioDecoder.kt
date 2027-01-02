package dev.nextplayer.ffmpeg

import androidx.annotation.Nullable
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer
import java.util.IdentityHashMap

/**
 * Audio decoder that feeds compressed samples to FFmpeg and returns PCM.
 * The renderer owns the PCM encoding choice (16-bit integer or float).
 *
 * Uses [DrainingDecoder] so an end-of-stream input drains every frame that
 * FFmpeg still holds before the end-of-stream marker is emitted.
 */
@UnstableApi
class FfmpegAudioDecoder(
    format: Format,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    initialInputBufferSize: Int,
    outputFloat: Boolean,
) : DrainingDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
    "NextFFmpeg-audio-decoder",
) {
    private val codecName: String
    private val extraData: ByteArray?
    private val encoding: Int
    private var outputBufferSize: Int

    private var nativeContext: Long = 0L
    // Shape of the most recent decoded PCM. Updated on the decode thread.
    @Volatile private var channelCount = 0
    @Volatile private var sampleRate = 0
    // Shape of the output buffer most recently handed to the renderer. The
    // renderer configures the AudioSink while it holds that buffer, and the
    // decode thread may already have produced PCM with a different shape by
    // then. [channelCount] and [sampleRate] alone would describe that newer
    // PCM instead of the buffer about to be written.
    @Volatile private var dequeuedShape: IntArray? = null
    // Output shape of each PCM buffer that is still queued or held by the
    // renderer. Keyed by the buffer's data object so the renderer can ask for
    // the format of the exact buffer it is about to write to the sink.
    private val outputFormats = IdentityHashMap<ByteBuffer, IntArray>()

    init {
        try {
            if (!FfmpegLibrary.isAvailable()) {
                throw FfmpegDecoderException("Failed to load the FFmpeg native library.")
            }
            val mimeType = checkNotNull(format.sampleMimeType) { "Audio format has no MIME type" }
            codecName = checkNotNull(FfmpegLibrary.getCodecName(mimeType)) { "Unsupported audio MIME type: $mimeType" }
            extraData = getExtraData(mimeType, format.initializationData)
            encoding = if (outputFloat) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            outputBufferSize = if (outputFloat) INITIAL_OUTPUT_BUFFER_SIZE_FLOAT else INITIAL_OUTPUT_BUFFER_SIZE_16BIT
            nativeContext = FfmpegNative.nativeAudioCreate(
                codecName,
                extraData,
                outputFloat,
                format.sampleRate,
                format.channelCount,
            )
            if (nativeContext == 0L) {
                throw FfmpegDecoderException("Failed to initialize FFmpeg decoder for $codecName.")
            }
            setInitialInputBufferSize(initialInputBufferSize)
        } catch (e: Throwable) {
            // The decode thread already runs. Stop it before the exception
            // leaves the constructor, because the caller gets no instance.
            runCatching { release() }
            throw e
        }
    }

    override fun getName(): String = "ffmpeg${FfmpegLibrary.getVersion()}-$codecName"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT, FfmpegLibrary.getInputBufferPaddingSize())

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): FfmpegDecoderException =
        FfmpegDecoderException("Unexpected FFmpeg audio decode error", error)

    override fun onFlush() {
        val context = nativeContext
        if (context != 0L && !FfmpegNative.nativeAudioReset(context)) {
            throw FfmpegDecoderException("Failed to reset the FFmpeg audio decoder.")
        }
        // Drop shapes of buffers discarded by the flush. A held old buffer must
        // not reconfigure the sink after a seek.
        synchronized(outputFormats) { outputFormats.clear() }
        dequeuedShape = null
    }

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
    ): DecodeResult {
        val context = nativeContext
        if (context == 0L) {
            throw FfmpegDecoderException("FFmpeg audio decoder is already released.")
        }
        val draining = inputBuffer.isEndOfStream
        val inputData: ByteBuffer? = if (draining) null else inputBuffer.data
        if (!draining && inputData == null) {
            throw FfmpegDecoderException("FFmpeg audio input buffer has no data.")
        }
        val inputPosition = if (draining) 0 else inputData!!.position()
        val inputSize = if (draining) -1 else inputData!!.remaining()
        if (!draining && inputSize == 0) return DecodeResult.NO_OUTPUT

        var outputData = outputBuffer.init(inputBuffer.timeUs, outputBufferSize)
        var result = FfmpegNative.nativeAudioDecode(
            context,
            inputData,
            inputPosition,
            inputSize,
            outputData,
            outputBufferSize,
        )
        // The native layer keeps pending PCM and reports how much space it needs.
        var retries = 0
        while (result <= OUTPUT_TOO_SMALL_LIMIT && retries++ < MAX_GROW_RETRIES) {
            val required = (-result - 100).toLong()
            val grown = maxOf(required, outputBufferSize.toLong() * 2L)
            if (grown > MAX_OUTPUT_BUFFER_SIZE) {
                throw FfmpegDecoderException("FFmpeg audio output buffer is too large.")
            }
            outputBufferSize = grown.toInt()
            outputData = outputBuffer.grow(outputBufferSize)
            result = FfmpegNative.nativeAudioDecode(context, null, 0, PENDING_ONLY, outputData, outputBufferSize)
        }
        if (result <= OUTPUT_TOO_SMALL_LIMIT) {
            throw FfmpegDecoderException("FFmpeg audio output buffer did not grow enough.")
        }
        if (result == AUDIO_ERROR_OTHER) {
            throw FfmpegDecoderException("FFmpeg audio decoding failed (see logcat).")
        }
        if (result <= 0) {
            // Invalid packets and empty drain results are non-fatal and produce no output.
            // At end of stream a zero result means all delayed PCM was delivered.
            return if (draining) DecodeResult.END_OF_STREAM else DecodeResult.NO_OUTPUT
        }
        // Refresh on every output: a stream can change its sample rate or
        // channel layout in the middle of playback.
        val decodedChannels = FfmpegNative.nativeAudioGetChannelCount(context)
        var decodedRate = FfmpegNative.nativeAudioGetSampleRate(context)
        if (decodedRate == 0 && codecName == "alac" && extraData != null && extraData.size >= 4) {
            val offset = extraData.size - 4
            val value = ((extraData[offset].toLong() and 0xFF) shl 24) or
                ((extraData[offset + 1].toLong() and 0xFF) shl 16) or
                ((extraData[offset + 2].toLong() and 0xFF) shl 8) or
                (extraData[offset + 3].toLong() and 0xFF)
            if (value in 1..MAX_SAMPLE_RATE) decodedRate = value.toInt()
        }
        if (decodedChannels > 0) channelCount = decodedChannels
        if (decodedRate > 0) sampleRate = decodedRate
        outputData = checkNotNull(outputBuffer.data)
        outputData.position(0)
        outputData.limit(result)
        synchronized(outputFormats) {
            outputFormats[outputData] = intArrayOf(channelCount, sampleRate)
        }
        return DecodeResult.OUTPUT
    }

    /**
     * Removes and returns [channelCount, sampleRate] for a PCM buffer handed
     * to the renderer. Returns null for stale or already consumed buffers.
     */
    fun consumeOutputFormat(buffer: ByteBuffer): IntArray? =
        synchronized(outputFormats) { outputFormats.remove(buffer) }

    override fun onOutputBufferDequeued(outputBuffer: SimpleDecoderOutputBuffer) {
        val data = outputBuffer.data ?: return
        dequeuedShape = synchronized(outputFormats) { outputFormats[data]?.copyOf() }
    }

    override fun releaseOutputBuffer(outputBuffer: SimpleDecoderOutputBuffer) {
        outputBuffer.data?.let { data ->
            synchronized(outputFormats) { outputFormats.remove(data) }
        }
        super.releaseOutputBuffer(outputBuffer)
    }

    @Nullable
    override fun release() {
        super.release()
        val context = nativeContext
        nativeContext = 0L
        if (context != 0L) {
            FfmpegNative.nativeAudioRelease(context)
        }
    }

    /**
     * Channel count for the AudioSink: the shape of the buffer the renderer
     * holds, when it holds one, otherwise the latest decoded shape.
     */
    fun getChannelCount(): Int = dequeuedShape?.get(0) ?: channelCount

    /**
     * Sample rate in Hz for the AudioSink: the shape of the buffer the
     * renderer holds, when it holds one, otherwise the latest decoded shape.
     */
    fun getSampleRate(): Int = dequeuedShape?.get(1) ?: sampleRate

    /** PCM encoding of decoded output. */
    fun getEncoding(): Int = encoding

    private fun getExtraData(mimeType: String, initializationData: List<ByteArray>): ByteArray? {
        if (initializationData.isEmpty()) return null
        return when (mimeType) {
            MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS -> initializationData[0]
            MimeTypes.AUDIO_ALAC -> wrapAlacMagicCookie(initializationData[0])
            // Media3's extractors hand over the three Vorbis headers
            // separately; the FFmpeg extractor one Xiph-laced block.
            MimeTypes.AUDIO_VORBIS ->
                if (initializationData.size == 1) initializationData[0] else buildVorbisExtradata(initializationData)
            MimeTypes.AUDIO_FLAC -> findFlacStreamInfo(initializationData)
            // The FFmpeg extractor passes the codec's extradata unchanged
            // (WMA and TTA need it to open their decoder).
            else -> initializationData.getOrNull(0)
        }
    }

    private fun wrapAlacMagicCookie(magicCookie: ByteArray): ByteArray {
        // Some extractors already pass a full ALAC atom; do not wrap it twice.
        if (magicCookie.size >= 12 &&
            magicCookie[4] == 'a'.code.toByte() && magicCookie[5] == 'l'.code.toByte() &&
            magicCookie[6] == 'a'.code.toByte() && magicCookie[7] == 'c'.code.toByte()
        ) {
            return magicCookie
        }
        // FFmpeg's ALAC decoder expects the cookie inside an ALAC atom.
        val atom = ByteBuffer.allocate(12 + magicCookie.size)
        atom.putInt(atom.capacity())
        atom.putInt(0x616C6163) // "alac"
        atom.putInt(0)
        atom.put(magicCookie)
        return atom.array()
    }

    private fun buildVorbisExtradata(initializationData: List<ByteArray>): ByteArray? {
        if (initializationData.size < 2) return null
        val header0 = initializationData[0]
        val header1 = initializationData[1]
        // The Xiph extradata stores both sizes as 16-bit values.
        if (header0.size > 0xFFFF || header1.size > 0xFFFF) return null
        val extra = ByteArray(header0.size + header1.size + 6)
        extra[0] = (header0.size shr 8).toByte()
        extra[1] = (header0.size and 0xFF).toByte()
        header0.copyInto(extra, 2)
        extra[header0.size + 2] = 0
        extra[header0.size + 3] = 0
        extra[header0.size + 4] = (header1.size shr 8).toByte()
        extra[header0.size + 5] = (header1.size and 0xFF).toByte()
        header1.copyInto(extra, header0.size + 6)
        return extra
    }

    private fun findFlacStreamInfo(initializationData: List<ByteArray>): ByteArray? {
        for (data in initializationData) {
            extractFlacStreamInfo(data)?.let { return it }
        }
        return null
    }

    private fun extractFlacStreamInfo(data: ByteArray): ByteArray? {
        var offset = 0
        if (data.size >= 4 && data[0] == 'f'.code.toByte() && data[1] == 'L'.code.toByte() &&
            data[2] == 'a'.code.toByte() && data[3] == 'C'.code.toByte()
        ) {
            offset = 4
        }
        if (data.size - offset == FLAC_STREAM_INFO_DATA_SIZE) {
            return data.copyOfRange(offset, offset + FLAC_STREAM_INFO_DATA_SIZE)
        }
        if (data.size < offset + 4) return null
        val type = data[offset].toInt() and 0x7F
        val length = ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)
        if (type != 0 || length != FLAC_STREAM_INFO_DATA_SIZE || data.size < offset + 4 + FLAC_STREAM_INFO_DATA_SIZE) {
            return null
        }
        return data.copyOfRange(offset + 4, offset + 4 + FLAC_STREAM_INFO_DATA_SIZE)
    }

    private companion object {
        const val INITIAL_OUTPUT_BUFFER_SIZE_16BIT = 65_535
        const val INITIAL_OUTPUT_BUFFER_SIZE_FLOAT = INITIAL_OUTPUT_BUFFER_SIZE_16BIT * 2
        const val MAX_OUTPUT_BUFFER_SIZE = 16 * 1024 * 1024
        const val MAX_SAMPLE_RATE = 1_000_000
        const val OUTPUT_TOO_SMALL_LIMIT = -100
        const val MAX_GROW_RETRIES = 8
        const val AUDIO_ERROR_OTHER = -2
        const val PENDING_ONLY = -2
        const val FLAC_STREAM_INFO_DATA_SIZE = 34
    }
}
