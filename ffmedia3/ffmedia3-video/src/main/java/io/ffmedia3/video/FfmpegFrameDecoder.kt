package io.ffmedia3.video

import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import io.ffmedia3.video.internal.VideoNative
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import io.ffmedia3.common.AVERROR_EAGAIN
import io.ffmedia3.common.AVERROR_EOF

/**
 * A video decoder for single frames: thumbnails, previews, frame grabs. Packets come from
 * wherever they are read (the `Demuxer` of the `ffmedia3-extractor` module, typically) and each
 * decoded frame can be turned into a [Bitmap]. The `ffmedia3-thumbnail` module joins the two.
 *
 * The decoder runs without frame threading, so a frame is ready as soon as its packet was read
 * (the playback decoder of [FfmpegVideoRenderer] trades that for throughput). Use it from one
 * thread at a time.
 */
@UnstableApi
class FfmpegFrameDecoder private constructor(
    private val native: VideoNative,
    private val handle: Long,
    private val frameInfo: LongArray,
) : Closeable {

    /**
     * A decoded frame, owned by the decoder until [release] or [close]. [timeUs] is the
     * presentation time of the frame as the container announced it for its packet, in
     * microseconds from the start of the file, or [NO_TIME] when it did not.
     */
    @UnstableApi
    class Frame internal constructor(internal val handle: Long, val timeUs: Long)

    /** What [sendOutcome] did with a packet. */
    @UnstableApi
    enum class SendOutcome {
        /** The packet was taken. */
        TAKEN,

        /** The decoder has frames waiting that must be [receive]d first; it takes the same packet again afterwards. */
        FULL,

        /** The packet is damaged; the decoder did not take it, and it never will: decoding goes on with the next one. */
        DAMAGED,
    }

    /**
     * Offers one compressed packet: [size] bytes of [data], from its position, with the
     * presentation time [ptsUs] (or [NO_TIME]). Returns `false` when the decoder did not take
     * it: it has frames waiting that must be [receive]d first (offer the packet again
     * afterwards), or the packet is damaged (decoding goes on with the next one).
     */
    fun send(data: ByteBuffer, size: Int, ptsUs: Long): Boolean =
        sendOutcome(data, size, ptsUs) == SendOutcome.TAKEN

    /**
     * Offers one compressed packet and reports what became of it, telling *why* a refusal
     * happened: the decoder has frames waiting (receive them and offer the packet again), or
     * the packet is damaged (offering it again cannot work — decoding goes on with the next
     * one). The distinction spares callers re-offering a packet that is spent either way.
     */
    fun sendOutcome(data: ByteBuffer, size: Int, ptsUs: Long): SendOutcome {
        val result = native.videoSendPacket(handle, data, size, ptsUs, /* endOfStream= */ false)
        return when {
            result >= 0 || result == AVERROR_EOF -> SendOutcome.TAKEN
            result == AVERROR_EAGAIN -> SendOutcome.FULL
            else -> SendOutcome.DAMAGED
        }
    }

    /** Says that no more packets follow; the frames left in the decoder can then be received. */
    fun endOfStream(): Boolean = native.videoSendPacket(handle, EMPTY_BUFFER, 0, NO_TIME, /* endOfStream= */ true) >= 0

    /** The next frame, or `null` when the decoder needs more input (or has nothing left). */
    @OptIn(UnstableApi::class)
    fun receive(): Frame? {
        val frameHandle = native.videoReceiveFrame(handle)
        if (frameHandle <= 0) return null
        native.videoFrameInfo(frameHandle, frameInfo)
        return Frame(frameHandle, frameInfo[INDEX_PTS_US])
    }

    /**
     * Scales [frame] into a new bitmap: down to fit within `maxWidth` x `maxHeight` (a frame is
     * never scaled up, the sample aspect ratio is honoured, the edges come out even), turned
     * clockwise by [rotationDegrees] (0, 90, 180 or 270). Returns `null` when the frame cannot be
     * scaled. The frame stays valid until [release].
     */
    fun toBitmap(frame: Frame, maxWidth: Int, maxHeight: Int, rotationDegrees: Int = 0): Bitmap? =
        native.videoFrameToBitmap(frame.handle, maxWidth, maxHeight, rotationDegrees)

    /** Releases a frame. The frame must not be used afterwards. */
    fun release(frame: Frame) = native.videoFrameRelease(frame.handle)

    /** Discards every frame the decoder still holds, as is needed before decoding from a new position. */
    fun flush() = native.videoFlush(handle)

    private val closed = AtomicBoolean(false)

    /** Releases the decoder; a second call does nothing (the handle is gone after the first). */
    override fun close() {
        if (closed.compareAndSet(false, true)) native.videoRelease(handle)
    }

    companion object {
        /** A presentation time the container did not announce (FFmpeg's `AV_NOPTS_VALUE`). */
        const val NO_TIME: Long = Long.MIN_VALUE

        private const val FRAME_INFO_SIZE = 12
        private const val INDEX_PTS_US = 11
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0)

        /**
         * Opens the decoder for a video track. [mimeType] is the type the extractor announced
         * for it, [extradata] the codec's private data, [width] and [height] its size (0 when
         * unknown) and [signalledTransfer] the transfer characteristic the container announced
         * (16 = PQ, 18 = HLG, 0 = unspecified). Returns `null` when this build has no decoder
         * for the type or its native library is not packaged. Throws [IllegalStateException]
         * when FFmpeg refused to open the decoder.
         */
        @JvmStatic
        @JvmOverloads
        fun open(
            mimeType: String,
            extradata: ByteArray? = null,
            width: Int = 0,
            height: Int = 0,
            signalledTransfer: Int = 0,
        ): FfmpegFrameDecoder? {
            val native = FfmpegVideo.native() ?: return null
            val decoderName = FfmpegVideo.videoDecoderName(mimeType) ?: return null
            val handle = native.videoCreate(decoderName, extradata, width, height, signalledTransfer, /* lowLatency= */ true)
            if (handle == 0L) return null
            return FfmpegFrameDecoder(native, handle, LongArray(FRAME_INFO_SIZE))
        }
    }
}
