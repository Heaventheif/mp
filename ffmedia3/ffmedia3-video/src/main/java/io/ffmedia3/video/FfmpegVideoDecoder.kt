package io.ffmedia3.video

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import io.ffmedia3.video.internal.VideoNative
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import io.ffmedia3.decoder.CodecSpecificData
import io.ffmedia3.common.AVERROR_EAGAIN
import io.ffmedia3.common.AVERROR_INVALIDDATA
import io.ffmedia3.common.AVERROR_EOF

/** Thrown when the FFmpeg video decoder cannot be initialised or fails while decoding. */
@UnstableApi
class FfmpegDecoderException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

/**
 * Software video decoder backed by FFmpeg.
 *
 * Decoding runs on a dedicated thread. Decoded frames stay in native memory (referenced by
 * [VideoDecoderOutputBuffer.decoderPrivate]) until the renderer has drawn them, so no pixel data
 * crosses JNI. [FfmpegVideoRenderer] draws the frames to the player's surface with OpenGL.
 *
 * Threading and lifetime. The playback thread calls the [Decoder] methods; the decode thread
 * runs [decodeLoop]. The two share state only through thread-safe queues plus [lock], which the
 * decode thread holds while it calls into FFmpeg and which [flush] and [release] take to wait
 * for a decode in progress. The decode thread waits for free output buffers while it holds
 * [lock], so the playback thread must never need [lock] to release an output buffer;
 * [releaseOutputBuffer] therefore runs without it. Instead, [pendingFlush] and [released] are set
 * *before* the playback thread blocks on [lock], and the decode thread checks them while it waits,
 * which always ends its wait. This protocol is modelled and checked with TLA+ (see
 * verify/DecoderLifecycle.tla).
 *
 * Every native frame is released exactly once: by the renderer releasing its output buffer, by a
 * flush discarding queued output, or by [release] reclaiming the frames of buffers the renderer
 * still holds. Native frame handles are validated on the native side, so a late or repeated
 * release cannot free memory twice.
 */
@UnstableApi
internal class FfmpegVideoDecoder(
    private val native: VideoNative,
    private val name: String,
    decoderName: String,
    format: Format,
) : Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {

    override fun getName(): String = name

    private val lock = Any()
    private val inputPool: BlockingQueue<DecoderInputBuffer> = ArrayBlockingQueue(MAX_INPUT_BUFFERS)
    private val outputPool: BlockingQueue<PoolBuffer> = ArrayBlockingQueue(MAX_OUTPUT_BUFFERS)
    private val queuedInputs = LinkedBlockingQueue<DecoderInputBuffer>()
    private val queuedOutputs = LinkedBlockingQueue<PoolBuffer>()

    /**
     * An output buffer with a pool membership flag. Releasing a buffer that is already in the pool
     * is ignored, so the pool never contains a buffer twice (which would hand one buffer to two
     * frames). It also carries the rotation that the container announced when the frame's
     * input was queued, so that frames still in flight when the rotation changes are drawn with
     * their own rotation.
     */
    internal class PoolBuffer(release: (PoolBuffer) -> Unit) : VideoDecoderOutputBuffer({ release(it as PoolBuffer) }) {
        val inPool = AtomicBoolean(false)
        var rotationDegrees: Int = 0
    }

    // Every output buffer this decoder created, whether queued, pooled or held by the renderer.
    private val allOutputs = ArrayList<PoolBuffer>(MAX_OUTPUT_BUFFERS)
    private val released = AtomicBoolean(false)
    /** Held only around the native calls that run outside [lock]: the decoder's deletion and a hint to it. */
    private val nativeLock = Any()
    private val pendingFlush = AtomicBoolean(false)
    private val pendingError = AtomicReference<FfmpegDecoderException?>()
    /**
     * Scratch for frame info read on the decode thread (under [lock]). The playback thread has
     * its own ([dequeueFrameInfo]): one shared array would be a data race whenever the decode
     * thread fills in a new frame while the playback thread reads an older one.
     */
    private val frameInfo = LongArray(FRAME_INFO_SIZE)
    /** Scratch for frame info read on the playback thread; never touched by the decode thread. */
    private val dequeueFrameInfo = LongArray(FRAME_INFO_SIZE)
    /** Consecutive packets FFmpeg rejected as invalid data; see [decodeInput]. */
    private var consecutiveDataErrors = 0
    private var callback: Decoder.Callback? = null
    private var executor: Executor? = null

    private val handle: Long = native.videoCreate(
        decoderName,
        CodecSpecificData.forVideo(format),
        format.width,
        format.height,
        signalledTransfer(format),
        // Frame-threaded decoding for playback; thumbnails and other one-frame reads use the
        // low-latency mode of the same decoder through VideoNative.
        lowLatency = false,
    )

    /** Rotation announced by the container for the inputs queued most recently. */
    private var currentRotationDegrees: Int = format.rotationDegrees

    /**
     * Rotation of every input whose frame FFmpeg has not handed out yet, by input timestamp,
     * oldest first. Decoding with frame threads delays output by several frames, so the rotation
     * of a frame is the one of its input (matched through the timestamp), not the current one.
     */
    private val pendingRotations = LinkedHashMap<Long, Int>()

    private val decodeThread: Thread

    init {
        repeat(MAX_INPUT_BUFFERS) { inputPool.add(newInputBuffer()) }
        repeat(MAX_OUTPUT_BUFFERS) {
            val buffer = PoolBuffer(::releaseOutputBuffer)
            buffer.inPool.set(true)
            allOutputs.add(buffer)
            outputPool.add(buffer)
        }
        // Started last: the pools are complete before the decode thread can observe them.
        decodeThread = Thread(::decodeLoop, "ffmedia3-video-decoder").apply {
            isDaemon = true
            start()
        }
    }

    override fun setOutputStartTimeUs(outputStartTimeUs: Long) = Unit

    override fun setCallback(callback: Decoder.Callback, executor: Executor) {
        synchronized(lock) {
            this.callback = callback
            this.executor = executor
        }
    }

    override fun dequeueInputBuffer(): DecoderInputBuffer? = inputPool.poll()

    override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
        if (released.get()) {
            // The input is not recycled: the pools are being torn down.
            return
        }
        queuedInputs.add(inputBuffer)
    }

    @Throws(FfmpegDecoderException::class)
    override fun dequeueOutputBuffer(): VideoDecoderOutputBuffer? {
        pendingError.getAndSet(null)?.let { throw it }
        val buffer = queuedOutputs.poll() ?: return null
        own(buffer)
        val frameHandle = buffer.decoderPrivate
        if (frameHandle != 0L) {
            val info = dequeueFrameInfo
            native.videoFrameInfo(frameHandle, info)
            val width = info[INDEX_WIDTH].toInt()
            val height = info[INDEX_HEIGHT].toInt()
            val sarNum = info[INDEX_SAR_NUM].toInt()
            val sarDen = info[INDEX_SAR_DEN].toInt()
            // Report a width that accounts for the sample aspect ratio so that the player sizes
            // the surface with the correct display aspect ratio; the renderer then stretches the
            // frame to fill it.
            val displayWidth =
                if (sarNum > 0 && sarDen > 0) (width.toLong() * sarNum / sarDen).coerceIn(1, Int.MAX_VALUE.toLong()).toInt() else width
            // The renderer rotates frames by the container's rotation inside the surface, and
            // reports the size as unrotated; a 90/270 frame therefore needs a surface with the
            // swapped aspect ratio, or the rotated picture is stretched.
            val rotated = buffer.rotationDegrees == 90 || buffer.rotationDegrees == 270
            if (rotated) buffer.initForPrivateFrame(height, displayWidth) else buffer.initForPrivateFrame(displayWidth, height)
        }
        return buffer
    }

    override fun flush() {
        if (released.get()) return
        // Set before waiting for the lock: it ends the decode thread's wait for an output buffer,
        // so the lock is always released.
        pendingFlush.set(true)
        synchronized(lock) {
            returnInputs()
            releaseQueuedOutputs()
            pendingRotations.clear()
            // Data from before the seek says nothing about the new position.
            consecutiveDataErrors = 0
            native.videoFlush(handle)
            pendingFlush.set(false)
        }
    }

    /**
     * Frames shown before [timeUs] are not handed out any more: the renderer is past them (it is
     * catching up after a seek or a stall) and would drop them. The native decoder then spares
     * the work on the packets before that time; see [io.ffmedia3.video.internal.VideoNative.videoDiscardBefore].
     * May be called from the playback thread while the decoder works.
     */
    fun discardFramesBefore(timeUs: Long) {
        if (timeUs == C.TIME_UNSET) return
        // Under nativeLock, which release() holds while it deletes the decoder: without it this
        // could pass the handle just after `released` was seen false and just before the delete.
        synchronized(nativeLock) {
            if (released.get()) return
            native.videoDiscardBefore(handle, timeUs)
        }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        // Set before waiting for the lock, for the same reason as pendingFlush above.
        decodeThread.interrupt()
        try {
            decodeThread.join(RELEASE_JOIN_TIMEOUT_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(lock) {
            returnInputs()
            releaseQueuedOutputs()
            // Media3 drops its reference to the output buffer the renderer is holding without
            // releasing it, so reclaim the native frames of every buffer here.
            for (buffer in allOutputs) releaseNativeFrame(buffer)
            synchronized(nativeLock) { native.videoRelease(handle) }
            callback = null
            executor = null
        }
    }

    private fun returnInputs() {
        while (true) {
            val input = queuedInputs.poll() ?: break
            recycleInput(input)
        }
    }

    private fun recycleInput(input: DecoderInputBuffer) {
        input.clear()
        inputPool.offer(input)
    }

    private fun releaseQueuedOutputs() {
        while (true) {
            val output = queuedOutputs.poll() ?: break
            releaseOutputBuffer(output)
        }
    }

    /** Takes a buffer out of the pool (it is now owned by the decoder queue or the renderer). */
    private fun own(buffer: PoolBuffer) {
        buffer.inPool.set(false)
    }

    /**
     * Returns an output buffer to the pool. Called on the playback thread only, and deliberately
     * without [lock] (see the class comment). Clearing the handle first makes a repeated release of
     * the same buffer harmless.
     */
    private fun releaseOutputBuffer(buffer: PoolBuffer) {
        if (!buffer.inPool.compareAndSet(false, true)) return
        releaseNativeFrame(buffer)
        buffer.clear()
        outputPool.offer(buffer)
    }

    private fun releaseNativeFrame(buffer: VideoDecoderOutputBuffer) {
        val frameHandle = buffer.decoderPrivate
        buffer.decoderPrivate = 0L
        if (frameHandle != 0L) native.videoFrameRelease(frameHandle)
    }

    private fun decodeLoop() {
        while (!released.get()) {
            val input =
                try {
                    queuedInputs.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    continue
                } ?: continue
            synchronized(lock) {
                if (released.get() || pendingFlush.get()) {
                    recycleInput(input)
                } else {
                    try {
                        decodeInput(input)
                    } finally {
                        recycleInput(input)
                    }
                }
            }
            dispatch { it.onInputBufferAvailable() }
        }
    }

    /** Sends one packet to FFmpeg and collects every frame it produces. Runs under [lock]. */
    private fun decodeInput(input: DecoderInputBuffer) {
        val endOfStream = input.isEndOfStream()
        val data: ByteBuffer? = input.data
        if ((data == null || !data.hasRemaining()) && !endOfStream) return
        // Media3 attaches the format to the first buffer after a format change; the rotation is
        // the one the container announced for the input, and frames keep it until they are out.
        input.format?.let { currentRotationDegrees = it.rotationDegrees }
        if (!endOfStream) {
            pendingRotations.remove(input.timeUs)
            pendingRotations[input.timeUs] = currentRotationDegrees
            // Frames FFmpeg drops (decode errors) never consume their entry; keep the map bounded.
            while (pendingRotations.size > MAX_PENDING_ROTATIONS) pendingRotations.remove(pendingRotations.keys.first())
        }
        var result = native.videoSendPacket(handle, data ?: EMPTY_BUFFER, data?.remaining() ?: 0, input.timeUs, endOfStream)
        if (result == AVERROR_EAGAIN) {
            // The decoder could not take the packet: frames of earlier packets are still waiting
            // in it. Moving them into the output queue makes room — the pool waits for the
            // renderer to hand buffers back, so this always ends — and the packet goes again.
            drainFrames()
            result = native.videoSendPacket(handle, data ?: EMPTY_BUFFER, data?.remaining() ?: 0, input.timeUs, endOfStream)
        }
        when {
            result >= 0 || result == AVERROR_EOF -> consecutiveDataErrors = 0
            // Still no room after draining (the renderer holds every output buffer): the frames
            // queued for it are what playback continues with; failing it over one packet would
            // stop a stream that only needs the renderer to catch up.
            result == AVERROR_EAGAIN -> Unit
            // Damaged packets are common in captured broadcasts. FFmpeg reports them (often one
            // call late, from the next send) and keeps decoding; the decoder is opened with
            // AV_CODEC_FLAG_OUTPUT_CORRUPT to render through them. Only a long run of them means
            // the stream is not decodable at all.
            result == AVERROR_INVALIDDATA && consecutiveDataErrors < MAX_CONSECUTIVE_DATA_ERRORS ->
                consecutiveDataErrors++
            result == AVERROR_INVALIDDATA ->
                pendingError.set(FfmpegDecoderException("FFmpeg video decoder rejected $MAX_CONSECUTIVE_DATA_ERRORS consecutive inputs ($result)"))
            else -> pendingError.set(FfmpegDecoderException("FFmpeg video decoder failed to decode input ($result)"))
        }
        drainFrames()
    }

    /**
     * Moves every frame FFmpeg has produced into the output queue, waiting while the output pool
     * is exhausted so that memory stays bounded by [MAX_OUTPUT_BUFFERS] frames. The wait ends when
     * the renderer releases buffers, or when a flush or release is pending. Runs under [lock].
     */
    private fun drainFrames() {
        while (true) {
            val frameHandle = native.videoReceiveFrame(handle)
            if (frameHandle == 0L) return
            if (frameHandle < 0) {
                if (frameHandle == AVERROR_EOF.toLong()) queueEndOfStream()
                return
            }
            val buffer = takeOutputBuffer()
            if (buffer == null) {
                native.videoFrameRelease(frameHandle)
                return
            }
            native.videoFrameInfo(frameHandle, frameInfo)
            buffer.init(
                frameInfo[INDEX_PTS_US],
                C.VIDEO_OUTPUT_MODE_SURFACE_YUV,
                /* supplementalData= */ null,
            )
            buffer.rotationDegrees = rotationForFrame(frameInfo[INDEX_PTS_US])
            buffer.decoderPrivate = frameHandle
            queuedOutputs.offer(buffer)
            dispatch { it.onOutputBufferAvailable() }
        }
    }

    /**
     * Rotation of the frame decoded from the input with timestamp `ptsUs`. Frames carry the
     * timestamp of their input, so the entry is looked up and consumed; a frame without a
     * matching entry (no timestamp, or a duplicate) takes the rotation of the oldest input still
     * pending, which is the closest past, and the current one when nothing is pending.
     */
    private fun rotationForFrame(ptsUs: Long): Int {
        pendingRotations.remove(ptsUs)?.let { return it }
        val oldest = pendingRotations.entries.firstOrNull() ?: return currentRotationDegrees
        // Keep the entry: its own frame may still be to come (duplicate timestamps).
        return oldest.value
    }

    private fun queueEndOfStream() {
        val buffer = takeOutputBuffer() ?: return
        buffer.init(/* timeUs= */ 0, C.VIDEO_OUTPUT_MODE_NONE, /* supplementalData= */ null)
        buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
        buffer.decoderPrivate = 0L
        queuedOutputs.offer(buffer)
        dispatch { it.onOutputBufferAvailable() }
    }

    /**
     * Takes a buffer from the pool, or returns null when a flush or release is pending. The buffer
     * is then owned by the caller until it is released back.
     */
    private fun takeOutputBuffer(): PoolBuffer? {
        while (true) {
            if (pendingFlush.get() || released.get()) return null
            try {
                val buffer = outputPool.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: continue
                own(buffer)
                return buffer
            } catch (e: InterruptedException) {
                if (released.get()) return null
            }
        }
    }

    private fun dispatch(event: (Decoder.Callback) -> Unit) {
        val cb: Decoder.Callback?
        val ex: Executor?
        synchronized(lock) {
            cb = callback
            ex = executor
        }
        if (cb == null) return
        if (ex != null) ex.execute { event(cb) } else event(cb)
    }

    companion object {
        /**
         * An input buffer for a packet. The buffers must be *direct*: the native layer reads
         * packet bytes through JNI's GetDirectBufferAddress(), which is null for heap buffers
         * such as those of BUFFER_REPLACEMENT_MODE_NORMAL (ByteBuffer.allocate), so every packet
         * would be rejected with EINVAL and playback would never start. Direct buffers also
         * keep the packet bytes out of the garbage-collected heap.
         */
        internal fun newInputBuffer(): DecoderInputBuffer =
            DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

        private const val MAX_INPUT_BUFFERS = 6
        private const val MAX_OUTPUT_BUFFERS = 12
        private const val MAX_PENDING_ROTATIONS = 256
        private const val POLL_TIMEOUT_MS = 50L
        private const val RELEASE_JOIN_TIMEOUT_MS = 500L


        /** AVERROR_INVALIDDATA from libavutil/error.h: the packet could not be decoded. */

        /** Corrupt packets tolerated in a row before playback fails. */
        private const val MAX_CONSECUTIVE_DATA_ERRORS = 32

        private const val FRAME_INFO_SIZE = 12
        private const val INDEX_WIDTH = 0
        private const val INDEX_HEIGHT = 1
        private const val INDEX_SAR_NUM = 4
        private const val INDEX_SAR_DEN = 5
        private const val INDEX_PTS_US = 11

        /** AVCOL_TRC_SMPTE2084 and AVCOL_TRC_ARIB_STD_B67 from libavutil/codec_par.h. */
        private const val AVCOL_TRC_SMPTE2084 = 16
        private const val AVCOL_TRC_ARIB_STD_B67 = 18
        private const val AVCOL_TRC_UNSPECIFIED = 0

        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0)

        /** The transfer characteristic the container announces, as an FFmpeg constant. */
        private fun signalledTransfer(format: Format): Int {
            val colorTransfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
            return when (colorTransfer) {
                C.COLOR_TRANSFER_ST2084 -> AVCOL_TRC_SMPTE2084
                C.COLOR_TRANSFER_HLG -> AVCOL_TRC_ARIB_STD_B67
                else -> AVCOL_TRC_UNSPECIFIED
            }
        }
    }
}
