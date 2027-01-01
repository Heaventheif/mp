package dev.nextplayer.ffmpeg

import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import java.nio.ByteBuffer

/**
 * FFmpeg video decoder for Media3.
 *
 * Buffers come from fixed input and output pools managed by
 * [DrainingDecoder]. Decoded frames stay in native memory. In surface mode
 * the renderer paints them to the output [Surface]; in YUV mode the frames
 * are copied into a [VideoDecoderOutputBuffer].
 *
 * Frames before the output start time are rejected inside the native layer
 * before any color conversion or copy. While the decoder catches up to that
 * time, loop filtering and non-reference frames are skipped temporarily.
 */
@UnstableApi
class FfmpegVideoDecoder(
    private val format: Format,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    initialInputBufferSize: Int,
    threads: Int,
    rotationDegrees: Int,
) : DrainingDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
    "NextFFmpeg-video-decoder",
) {

    @Volatile
    private var nativeContext: Long = 0L
    // Serializes render and release JNI calls with nativeVideoRelease.
    private val nativeLock = Any()
    private val codecName: String
    private val normalizedRotation = normalizeRotation(rotationDegrees)
    private var draining = false
    private var drainRetries = 0
    private var skipEnabled = false
    // Presentation time of the last emitted frame. A frame whose decoder
    // output has no timestamp gets this value, so the renderer never sees
    // C.TIME_UNSET (it would overflow the early/late arithmetic and stall).
    private var lastOutputTimeUs = C.TIME_UNSET

    @Volatile
    private var outputMode = C.VIDEO_OUTPUT_MODE_SURFACE_YUV

    init {
        try {
            if (!FfmpegLibrary.isAvailable()) {
                throw FfmpegDecoderException("Failed to load the FFmpeg native library.")
            }
            val mimeType = checkNotNull(resolveDecoderMimeType(format)) { "Video format has no MIME type" }
            codecName = checkNotNull(preferredDecoderName(mimeType)) {
                "Unsupported video MIME type: $mimeType"
            }
            val width = format.width.takeIf { it > 0 } ?: 0
            val height = format.height.takeIf { it > 0 } ?: 0
            nativeContext = FfmpegNative.nativeVideoCreate(
                codecName,
                videoExtraData(mimeType, format.initializationData),
                threads.coerceAtLeast(1),
                width,
                height,
                hasHdr10ColorInfo(format.colorInfo),
            )
            if (nativeContext == 0L) {
                throw FfmpegDecoderException("Failed to initialize FFmpeg video decoder for $codecName.")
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

    override fun createOutputBuffer(): VideoDecoderOutputBuffer =
        VideoDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): FfmpegDecoderException =
        FfmpegDecoderException("Unexpected FFmpeg video decode error", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: VideoDecoderOutputBuffer): DecodeResult {
        val context = nativeContext
        if (context == 0L) throw FfmpegDecoderException("FFmpeg video decoder is already released.")
        val startTimeUs = getOutputStartTimeUs()

        if (inputBuffer.isEndOfStream) {
            if (!draining) {
                val sendResult = FfmpegNative.nativeVideoSendPacket(context, null, 0, 0, 0, true)
                if (sendResult != VIDEO_DECODER_SUCCESS) {
                    throw FfmpegDecoderException("FFmpeg rejected the end-of-stream signal.")
                }
                draining = true
                drainRetries = 0
            }
            val result = FfmpegNative.nativeVideoReceiveFrame(
                context,
                outputMode,
                outputBuffer,
                normalizedRotation,
                startTimeUs,
            )
            return when (result) {
                VIDEO_DECODER_SUCCESS -> {
                    outputBuffer.format = format
                    outputBuffer.timeUs = resolveOutputTimeUs(outputBuffer.timeUs, C.TIME_UNSET)
                    DecodeResult.OUTPUT
                }
                VIDEO_DECODER_FRAME_SKIPPED -> DecodeResult.NO_OUTPUT
                VIDEO_DECODER_TRY_AGAIN -> {
                    if (++drainRetries > MAX_DRAIN_RETRIES) {
                        throw FfmpegDecoderException("FFmpeg did not finish draining video frames at end of stream.")
                    }
                    DecodeResult.NO_OUTPUT
                }
                VIDEO_DECODER_END_OF_STREAM -> DecodeResult.END_OF_STREAM
                else -> {
                    outputBuffer.clear()
                    throw FfmpegDecoderException("FFmpeg failed to decode a video frame.")
                }
            }
        }

        val inputData: ByteBuffer = Util.castNonNull(inputBuffer.data)
        // An empty, non-EOS sample is not an end-of-stream signal.
        if (inputData.remaining() == 0) return DecodeResult.NO_OUTPUT
        val catchingUp = startTimeUs != C.TIME_UNSET && inputBuffer.timeUs < startTimeUs
        if (catchingUp != skipEnabled) {
            skipEnabled = catchingUp
            // Skip non-reference frames only. Skipping the loop filter leaves
            // artifacts in reference frames after a seek.
            FfmpegNative.nativeVideoSetSkip(context, false, catchingUp)
        }
        val sendResult = FfmpegNative.nativeVideoSendPacket(
            context,
            inputData,
            inputData.position(),
            inputData.remaining(),
            inputBuffer.timeUs,
            false,
        )
        if (sendResult == VIDEO_DECODER_ERROR_INVALID_DATA) {
            // Match MediaCodec: one corrupt packet is skipped, not fatal.
            return DecodeResult.NO_OUTPUT
        }
        if (sendResult != VIDEO_DECODER_SUCCESS) {
            throw FfmpegDecoderException("FFmpeg video decoder failed to accept a packet.")
        }
        val result = FfmpegNative.nativeVideoReceiveFrame(
            context,
            outputMode,
            outputBuffer,
            normalizedRotation,
            startTimeUs,
        )
        return when (result) {
            VIDEO_DECODER_SUCCESS -> {
                outputBuffer.format = format
                outputBuffer.timeUs = resolveOutputTimeUs(outputBuffer.timeUs, inputBuffer.timeUs)
                DecodeResult.OUTPUT
            }
            VIDEO_DECODER_FRAME_SKIPPED -> DecodeResult.NO_OUTPUT
            VIDEO_DECODER_TRY_AGAIN -> DecodeResult.NO_OUTPUT
            VIDEO_DECODER_END_OF_STREAM -> {
                throw FfmpegDecoderException("FFmpeg reported end of stream before the end-of-stream input.")
            }
            else -> {
                outputBuffer.clear()
                throw FfmpegDecoderException("FFmpeg failed to decode a video frame.")
            }
        }
    }

    /**
     * Returns the frame time to report to Media3. A timestamp from the decoder
     * is kept. Otherwise the time of the input packet that produced the frame
     * is used when it has one, else the previous frame time, else zero.
     */
    private fun resolveOutputTimeUs(frameTimeUs: Long, inputTimeUs: Long): Long {
        val resolved = when {
            frameTimeUs != C.TIME_UNSET -> frameTimeUs
            inputTimeUs != C.TIME_UNSET -> inputTimeUs
            lastOutputTimeUs != C.TIME_UNSET -> lastOutputTimeUs
            else -> 0L
        }
        lastOutputTimeUs = resolved
        return resolved
    }

    override fun onFlush() {
        draining = false
        drainRetries = 0
        skipEnabled = false
        lastOutputTimeUs = C.TIME_UNSET
        val context = nativeContext
        if (context != 0L) {
            FfmpegNative.nativeVideoFlush(context)
        }
    }

    override fun releaseOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        synchronized(nativeLock) {
            val context = nativeContext
            if (context != 0L) {
                FfmpegNative.nativeVideoReleaseOutputBuffer(context, outputBuffer)
            }
        }
        super.releaseOutputBuffer(outputBuffer)
    }

    override fun release() {
        super.release()
        synchronized(nativeLock) {
            val context = nativeContext
            nativeContext = 0L
            if (context != 0L) {
                FfmpegNative.nativeVideoRelease(context)
            }
        }
    }

    /** Selects surface or YUV output. Called by the renderer before decoding. */
    fun setOutputMode(outputMode: Int) {
        this.outputMode = outputMode
    }

    /** Paints [outputBuffer] to [surface]. The caller releases the buffer. */
    fun renderToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        if (outputBuffer.mode != C.VIDEO_OUTPUT_MODE_SURFACE_YUV) {
            throw FfmpegDecoderException("Invalid video output mode for surface rendering.")
        }
        synchronized(nativeLock) {
            val context = nativeContext
            if (context == 0L) throw FfmpegDecoderException("FFmpeg video decoder is released.")
            val result = FfmpegNative.nativeVideoRenderFrame(context, surface, outputBuffer)
            if (result != VIDEO_DECODER_SUCCESS) {
                throw FfmpegDecoderException("Failed to render the FFmpeg video frame to the surface.")
            }
        }
    }

    /**
     * Releases this decoder's producer connection to the video Surface, so
     * MediaCodec can use the same Surface after a decoder switch.
     */
    fun releaseSurface() {
        synchronized(nativeLock) {
            val context = nativeContext
            if (context != 0L) {
                FfmpegNative.nativeVideoReleaseSurface(context)
            }
        }
    }

    private fun normalizeRotation(degrees: Int): Int {
        val normalized = ((degrees % 360) + 360) % 360
        return ((normalized + 45) / 90 % 4) * 90
    }

    internal companion object {
        const val VIDEO_DECODER_SUCCESS = 0
        const val VIDEO_DECODER_ERROR_INVALID_DATA = -1
        const val VIDEO_DECODER_TRY_AGAIN = -3
        const val VIDEO_DECODER_END_OF_STREAM = -4
        const val VIDEO_DECODER_FRAME_SKIPPED = -5
        const val MAX_DRAIN_RETRIES = 64

        /** Picks dav1d for AV1 when the native build includes it, else the FFmpeg decoder. */
        fun preferredDecoderName(mimeType: String): String? {
            val fallback = FfmpegLibrary.getCodecName(mimeType) ?: return null
            if (mimeType == MimeTypes.VIDEO_AV1 && FfmpegNative.nativeHasDecoder("libdav1d")) {
                return "libdav1d"
            }
            return fallback
        }

        fun videoExtraData(mimeType: String, initializationData: List<ByteArray>): ByteArray? {
            if (initializationData.isEmpty()) return null
            return when (mimeType) {
                // H.264, HEVC and MPEG-4 can split in-band headers (VPS, SPS,
                // PPS) over several buffers. FFmpeg wants them in one block.
                MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_MP4V -> {
                    if (initializationData.size == 1) {
                        initializationData[0]
                    } else {
                        val combined = ByteArray(initializationData.sumOf { it.size })
                        var offset = 0
                        for (part in initializationData) {
                            part.copyInto(combined, offset)
                            offset += part.size
                        }
                        combined
                    }
                }
                else -> initializationData[0]
            }
        }
    }
}

/** Returns whether Media3 color information describes limited-range HDR10 (BT.2020 / PQ). */
internal fun hasHdr10ColorInfo(colorInfo: ColorInfo?): Boolean =
    colorInfo != null &&
        colorInfo.colorSpace == C.COLOR_SPACE_BT2020 &&
        colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 &&
        colorInfo.colorRange == C.COLOR_RANGE_LIMITED

/**
 * Returns the MIME type whose FFmpeg decoder can decode [format].
 *
 * Dolby Vision profile 7 streams carry a 10-bit HEVC base layer that is
 * HDR10-compatible. FFmpeg decodes that base layer as HEVC; the Dolby Vision
 * enhancement layer and dynamic metadata are not applied.
 */
internal fun resolveDecoderMimeType(format: Format): String? {
    if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION &&
        hasHdr10ColorInfo(format.colorInfo) &&
        isDolbyVisionProfile7(format.codecs)
    ) {
        return MimeTypes.VIDEO_H265
    }
    return format.sampleMimeType
}

/** Returns whether an RFC 6381 codec string names Dolby Vision profile 7 (dvhe.07.xx). */
internal fun isDolbyVisionProfile7(codecs: String?): Boolean {
    val parts = codecs?.split('.') ?: return false
    if (parts.size < 3 || !parts[0].startsWith("dvh")) return false
    return parts[1].toIntOrNull() == 7
}
