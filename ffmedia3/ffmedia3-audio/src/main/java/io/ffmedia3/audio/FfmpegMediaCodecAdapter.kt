package io.ffmedia3.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.PersistableBundle
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import io.ffmedia3.audio.internal.AudioNative
import java.nio.ByteBuffer
import io.ffmedia3.common.AVERROR_EOF
import io.ffmedia3.common.AVERROR_EAGAIN

/**
 * The parts of the audio output a renderer must be told about when they change. Kept free of
 * Android classes so the change detection can be unit-tested.
 */
internal data class OutputFormatKey(val sampleRate: Int, val channelCount: Int, val pcmEncoding: Int) {
    companion object {
        /** The key of a frame, or `null` when the frame carries no usable format. */
        fun of(sampleRate: Int, channelCount: Int, pcmEncoding: Int): OutputFormatKey? =
            if (sampleRate <= 0 || channelCount <= 0) null else OutputFormatKey(sampleRate, channelCount, pcmEncoding)
    }
}

/**
 * Remembers which output format was reported to the renderer. Every frame of one format carries
 * the same [MediaFormat] object, so the renderer sees one format change per real change and not
 * one per frame of the first batch.
 */
internal class OutputFormatTracker {
    private var reported: OutputFormatKey? = null

    /** Whether a frame with [key] must be preceded by a format change. `null` keys never are. */
    fun needsReport(key: OutputFormatKey?): Boolean = key != null && key != reported

    fun markReported(key: OutputFormatKey) {
        reported = key
    }

    fun reset() {
        reported = null
    }
}

/**
 * Presents an FFmpeg audio decoder through the [MediaCodecAdapter] interface, which lets the
 * stock `MediaCodecAudioRenderer` drive it exactly like a platform codec (including its
 * AudioTrack pipeline, speed adjustment and silence skipping).
 *
 * Must be used from a single thread.
 */
@UnstableApi
internal class FfmpegMediaCodecAdapter(
    private val decoder: FfmpegAudioDecoder,
    configuration: MediaCodecAdapter.Configuration,
) : MediaCodecAdapter {

    private class OutputBuffer(
        val data: ByteBuffer?,
        val presentationTimeUs: Long,
        val endOfStream: Boolean,
        /** `null` for a frame decoded before the output format is known (see [drainDecoder]). */
        val format: MediaFormat?,
    )

    /**
     * A packet the decoder could not accept yet (AVERROR_EAGAIN). It is kept in a *direct* byte
     * buffer: the native layer reads packet bytes through GetDirectBufferAddress(), which is
     * null for heap buffers such as ByteBuffer.wrap(), so a heap copy would be rejected forever
     * and the decoder would stall. The buffer is ready to send: position 0, limit = packet size.
     */
    private class PendingPacket(val data: ByteBuffer, val presentationTimeUs: Long)

    private val inputBuffer: ByteBuffer = ByteBuffer.allocateDirect(
        maxOf(DEFAULT_INPUT_BUFFER_SIZE, configuration.format.maxInputSize.takeIf { it > 0 } ?: 0),
    )
    // When Media3 reuses a codec for a new format it prepends all initialization data to the next
    // sample; the FFmpeg decoder is configured through extradata instead, so the prefix is removed.
    private val initializationPrefix: ByteArray = configuration.format.initializationData.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
    /**
     * Decoded frames waiting for the renderer, oldest first. The renderer feeds input as long as
     * it gets input buffers and writes output only as fast as the AudioTrack takes it, so this
     * queue is what bounds the decoder's run-ahead: while it holds [MAX_QUEUED_OUTPUT_BUFFERS]
     * frames no input buffer is offered. (The native decoder has a bound of its own, but draining
     * it into an unbounded queue here would defeat it: every buffered second of the stream would
     * be decoded long before it is played.)
     */
    private val outputBuffers = ArrayDeque<OutputBuffer>()
    private var currentOutput: OutputBuffer? = null
    private var pendingPacket: PendingPacket? = null
    private var inputEnded = false
    private var eosSent = false
    private var eosQueued = false
    private var outputFormat: MediaFormat? = null
    private var reportedFormat: MediaFormat? = null
    private val formatTracker = OutputFormatTracker()

    init {
        drainDecoder()
    }

    override fun dequeueInputBufferIndex(): Int {
        // The decoder accepts a new packet whenever no earlier packet is still waiting for the
        // decoder to drain its output, and enough of the decoded frames have been played.
        return if (pendingPacket == null && outputBuffers.size < MAX_QUEUED_OUTPUT_BUFFERS) 0 else -1
    }

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        // The end of stream could not be signalled while the decoder was full; try again now
        // that frames may have been released.
        maybeSendEos()
        maybeSendPendingPacket()
        drainDecoder()
        val next = outputBuffers.firstOrNull() ?: return MediaCodec.INFO_TRY_AGAIN_LATER
        if (next.format != null && next.format !== reportedFormat) {
            // The output format is known (or has changed, e.g. a channel-count change) once the
            // first frame in the new format reaches the head of the queue.
            reportedFormat = next.format
            outputFormat = next.format
            bufferInfo.set(/* offset= */ 0, /* size= */ 0, /* presentationTimeUs= */ 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
            return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        }
        val buffer = outputBuffers.removeFirst()
        bufferInfo.set(
            /* offset= */ 0,
            buffer.data?.remaining() ?: 0,
            buffer.presentationTimeUs,
            if (buffer.endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
        )
        currentOutput = buffer
        return 0
    }

    // The format Media3 was told of (INFO_OUTPUT_FORMAT_CHANGED), which is the one of the buffer
    // at the head of the queue; `outputFormat` may already describe a frame decoded later.
    override fun getOutputFormat(): MediaFormat =
        checkNotNull(reportedFormat) { "Output format requested before the first frame was decoded" }

    override fun getInputBuffer(index: Int): ByteBuffer {
        inputBuffer.clear()
        return inputBuffer
    }

    override fun getOutputBuffer(index: Int): ByteBuffer? = currentOutput?.data

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
            inputEnded = true
            maybeSendEos()
            return
        }
        drainDecoder()
        if (offset < 0 || size < 0 || offset > inputBuffer.capacity() - size) {
            throw IllegalArgumentException("Input range $offset+$size is outside the ${inputBuffer.capacity()} byte input buffer")
        }
        var sampleOffset = offset
        var sampleSize = size
        if (sampleSize > initializationPrefix.size && initializationPrefix.isNotEmpty() &&
            matchesInitializationPrefix(offset, initializationPrefix.size)
        ) {
            sampleOffset += initializationPrefix.size
            sampleSize -= initializationPrefix.size
        }
        val slice = inputBuffer.duplicate()
        slice.position(sampleOffset)
        slice.limit(sampleOffset + sampleSize)
        val result = decoder.sendPacket(slice, sampleSize, presentationTimeUs, endOfStream = false)
        if (result == AVERROR_EAGAIN) {
            // The decoder wants its output drained first. Keep a copy of the packet because the
            // renderer reuses the input buffer. The copy holds exactly the bytes of the packet
            // after the initialisation prefix (sampleSize of them, not the queued size).
            pendingPacket = PendingPacket(ByteBuffer.allocateDirect(sampleSize).also { it.put(slice); it.flip() }, presentationTimeUs)
        } else if (result < 0) {
            throw IllegalStateException("FFmpeg audio decoder failed to accept input: $result")
        }
    }

    private fun matchesInitializationPrefix(offset: Int, length: Int): Boolean {
        for (i in 0 until length) {
            if (inputBuffer.get(offset + i) != initializationPrefix[i]) return false
        }
        return true
    }

    private fun maybeSendPendingPacket() {
        val pending = pendingPacket ?: return
        val result = decoder.sendPacket(pending.data, pending.data.remaining(), pending.presentationTimeUs, false)
        if (result == 0) {
            pendingPacket = null
            maybeSendEos()
        } else if (result != AVERROR_EAGAIN) {
            // Anything but "try again" would never clear the packet, and the decoder would wait
            // for it forever; report it instead.
            throw IllegalStateException("FFmpeg audio decoder failed to accept the pending packet: $result")
        }
    }

    /** Some decoders hold samples back (e.g. AAC priming), so EOS is used to flush them out. */
    private fun maybeSendEos() {
        if (!inputEnded || pendingPacket != null || eosSent) return
        val result = decoder.sendPacket(EMPTY_BUFFER, 0, 0L, endOfStream = true)
        when {
            // The decoder is still full: the end of stream is sent once frames were released
            // (from the next dequeue). Giving up here would never end the stream.
            result == AVERROR_EAGAIN -> return
            result < 0 && result != AVERROR_EOF ->
                throw IllegalStateException("FFmpeg audio decoder rejected the end of stream: $result")
            else -> eosSent = true
        }
    }

    // The output format below sets MediaFormat.KEY_PCM_ENCODING, an API 24 constant that lint
    // flags for this module's minSdk of 23. It is a plain String: its value is compiled into
    // this class, so setting it needs nothing of a newer platform — the InlinedApi finding is
    // suppressed for exactly that reason (the MediaFormat is read by the renderer itself, not
    // handed to platform code that would assume the field exists on the device).
    @android.annotation.SuppressLint("InlinedApi")
    private fun drainDecoder() {
        if (eosQueued) return
        // After the end of stream was sent, the native decoder decodes the output it still holds
        // only when asked for it (see AudioDecoder::sendPacket); ask whenever it is called.
        if (eosSent) decoder.sendPacket(EMPTY_BUFFER, 0, 0L, endOfStream = true)
        while (outputBuffers.size < MAX_QUEUED_OUTPUT_BUFFERS) {
            val info = decoder.frameInfo()
            val frame = decoder.receiveFrame() ?: break
            // A stream that decoded nothing ends with a frame in no format at all (0 Hz, 0
            // channels); it is handed over as a bare end of stream rather than as a format.
            val key = OutputFormatKey.of(info[2].toInt(), info[3].toInt(), info[5].toInt())
            if (formatTracker.needsReport(key)) {
                val format = checkNotNull(key)
                outputFormat = MediaFormat().apply {
                    setString(MediaFormat.KEY_MIME, MimeTypes.AUDIO_RAW)
                    setInteger(MediaFormat.KEY_SAMPLE_RATE, format.sampleRate)
                    setInteger(MediaFormat.KEY_CHANNEL_COUNT, format.channelCount)
                    setInteger(MediaFormat.KEY_PCM_ENCODING, format.pcmEncoding)
                    // Platform audio decoders report the sample width the same way.
                    setInteger(MediaFormat.KEY_WIDTH, if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) 32 else 16)
                    setInteger(MediaFormat.KEY_HEIGHT, 0)
                }
                formatTracker.markReported(format)
            }
            val endOfStream = info[4] != 0L
            outputBuffers.addLast(OutputBuffer(frame, info[0], endOfStream, outputFormat))
            if (endOfStream) {
                eosQueued = true
                break
            }
        }
    }

    override fun queueSecureInputBuffer(index: Int, offset: Int, info: CryptoInfo, presentationTimeUs: Long, flags: Int) {
        throw UnsupportedOperationException("FFmpeg decoders do not support encrypted input")
    }

    override fun releaseOutputBuffer(index: Int, render: Boolean) = releaseCurrentOutput()

    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) = releaseCurrentOutput()

    private fun releaseCurrentOutput() {
        val buffer = currentOutput
        currentOutput = null
        if (buffer != null && buffer.data != null) decoder.releaseFrame()
    }

    override fun flush() {
        resetState()
        decoder.flush()
    }

    override fun release() {
        resetState()
        decoder.release()
    }

    private fun resetState() {
        // Frames still queued or held by the renderer are freed by the decoder itself.
        val queued = outputBuffers.size + if (currentOutput?.data != null) 1 else 0
        repeat(queued) { decoder.releaseFrame() }
        outputBuffers.clear()
        currentOutput = null
        pendingPacket = null
        inputEnded = false
        eosSent = false
        eosQueued = false
        outputFormat = null
        reportedFormat = null
        formatTracker.reset()
    }

    override fun setOnFrameRenderedListener(listener: MediaCodecAdapter.OnFrameRenderedListener, handler: Handler) = Unit

    override fun setOutputSurface(surface: Surface) = Unit

    override fun detachOutputSurface() = Unit

    override fun setParameters(params: Bundle) = Unit

    override fun setVideoScalingMode(scalingMode: Int) = Unit

    override fun needsReconfiguration(): Boolean = false

    override fun getMetrics(): PersistableBundle = PersistableBundle()

    override fun subscribeToVendorParameters(names: MutableList<String>) = Unit

    override fun unsubscribeFromVendorParameters(names: MutableList<String>) = Unit

    companion object {
        private const val DEFAULT_INPUT_BUFFER_SIZE = 1 shl 20

        /**
         * Decoded frames the adapter holds for the renderer. Eight frames of a typical 1024-sample
         * packet are about 185 ms of 44.1 kHz audio; beyond that the renderer gets no input buffer
         * until it has played some of them.
         */
        private const val MAX_QUEUED_OUTPUT_BUFFERS = 8
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0)

        /** Creates an adapter for the FFmpeg pseudo codec described by [configuration]. */
        @OptIn(UnstableApi::class)
        fun create(
            native: AudioNative,
            configuration: MediaCodecAdapter.Configuration,
            pcmEncoding: Int = C.ENCODING_PCM_16BIT,
        ): FfmpegMediaCodecAdapter {
            val decoder = FfmpegAudioDecoder(
                native,
                name = configuration.codecInfo.name,
                decoderName = FfmpegCodecInfo.decoderName(configuration.codecInfo.name),
                format = configuration.format,
                pcmEncoding = pcmEncoding,
            )
            return FfmpegMediaCodecAdapter(decoder, configuration)
        }
    }
}
