package io.ffmedia3.video

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.ffmedia3.decoder.DecoderMode
import io.ffmedia3.decoder.DecoderModes
import io.ffmedia3.decoder.FfmpegDecoderNames

/**
 * Software video renderer backed by FFmpeg, for formats a device has no usable decoder for
 * (for example HEVC Main 10 on devices without a 10-bit decoder, AV1 on older devices, VP9
 * profile 2, RealVideo, WMV, Theora or DV).
 *
 * Frames are rendered to the player's [Surface] through OpenGL ES 3, with presentation timestamps
 * handed to the compositor so frames are displayed in sync with playback. Pixel data never
 * leaves native memory: 8-bit frames are uploaded as R8/RG8 textures and 9-16 bit frames as
 * 16-bit textures, so 10-bit HEVC keeps its precision on the GPU. The shader converts YUV to RGB
 * with the colour matrix, range and rotation of the frame and maps HDR transfers (PQ, HLG) and
 * the BT.2020 gamut to SDR BT.709. In [DecoderMode.AUTO] the renderer only claims a format when
 * no platform decoder fully supports it; use [DecoderMode.PREFER_FFMPEG] to force software
 * decoding.
 *
 * Video effects (`VideoEffect`) are not supported on this path.
 */
@UnstableApi
class FfmpegVideoRenderer(
    context: Context,
    allowedJoiningTimeMs: Long = DEFAULT_ALLOWED_JOINING_TIME_MS,
    eventHandler: Handler? = null,
    eventListener: VideoRendererEventListener? = null,
    maxDroppedFramesToNotify: Int = DEFAULT_MAX_DROPPED_FRAMES_TO_NOTIFY,
    private val mode: DecoderMode = DecoderMode.AUTO,
    /** Modes that may change while the player runs; they take precedence over [mode]. */
    private val modes: DecoderModes? = null,
) : DecoderVideoRenderer(allowedJoiningTimeMs, eventHandler, eventListener, maxDroppedFramesToNotify) {

    private val appContext: Context = context.applicationContext

    private val currentMode: DecoderMode get() = modes?.video ?: mode
    private var rotationDegrees: Int = 0

    /**
     * Whether the device reports OpenGL ES 3.0, which this renderer's shaders and YUV textures
     * need. Read once from the device configuration (every device this library's `minSdk` covers
     * reports it there); a device without it gets its video from the platform renderer, which
     * claims the format only when it can really play it.
     */
    private val deviceSupportsGlEs3: Boolean by lazy {
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        (activityManager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= GL_ES_3_0
    }

    override fun getName(): String = "FfmpegVideoRenderer"

    override fun supportsFormat(format: Format): Int {
        val mimeType = format.sampleMimeType
            ?: return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        if (!MimeTypes.isVideo(mimeType)) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)
        }
        if (currentMode == DecoderMode.OFF || FfmpegVideo.videoDecoderName(mimeType) == null) {
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        }
        if (!deviceSupportsGlEs3) {
            // Frames are drawn through OpenGL ES 3; a device that cannot keeps the format
            // unclaimed so the platform renderer (or none) takes it.
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        }
        if (currentMode == DecoderMode.AUTO && platformSupports(format)) {
            // Let the hardware renderer take it.
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        }
        return RendererCapabilities.create(
            C.FORMAT_HANDLED,
            RendererCapabilities.ADAPTIVE_NOT_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED,
        )
    }

    /** Whether a platform decoder exists that fully supports [format]. */
    private fun platformSupports(format: Format): Boolean {
        // Media3 assumes a decoder supports a format when it cannot determine the format's profile
        // (a format without a codecs string gives no profile). Matroska omits the string for some
        // codecs, so derive it from the codec-specific data — the check then behaves exactly as it
        // does for containers that carry the string (MP4, MPEG-TS).
        val codecs = DerivedCodecs.codecsOf(format)
        val checkFormat = if (codecs != null && format.codecs == null) format.buildUpon().setCodecs(codecs).build() else format
        return try {
            MediaCodecUtil.getDecoderInfos(
                checkNotNull(format.sampleMimeType),
                /* requiresSecureDecoder= */ false,
                /* requiresTunnelingDecoder= */ false,
            ).any { it.isFormatSupported(appContext, checkFormat) }
        } catch (e: MediaCodecUtil.DecoderQueryException) {
            false
        }
    }

    @Throws(FfmpegDecoderException::class)
    override fun createDecoder(
        format: Format,
        cryptoConfig: CryptoConfig?,
    ): Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {
        val native = FfmpegVideo.native() ?: throw FfmpegDecoderException("FFmpeg native library is not available")
        val decoderName = FfmpegVideo.videoDecoderName(checkNotNull(format.sampleMimeType))
            ?: throw FfmpegDecoderException("No FFmpeg decoder for ${format.sampleMimeType}")
        return try {
            FfmpegVideoDecoder(native, FfmpegDecoderNames.of(decoderName), decoderName, format).also { ffmpegDecoder = it }
        } catch (e: IllegalStateException) {
            // The JNI layer signals decoder-open failures ("Failed to open FFmpeg video decoder …")
            // as IllegalStateException; surface them as decoder errors instead.
            throw FfmpegDecoderException(e.message ?: "Failed to create the FFmpeg video decoder", e)
        }
    }

    @Throws(FfmpegDecoderException::class)
    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        try {
            val native = FfmpegVideo.native() ?: throw FfmpegDecoderException("FFmpeg native library is not available")
            val frameHandle = outputBuffer.decoderPrivate
            if (frameHandle == 0L) throw FfmpegDecoderException("Frame has already been released")
            // A zero presentation time tells the compositor to present at the next eglSwapBuffers,
            // which is what DecoderVideoRenderer already scheduled this frame for. The frame's own
            // stream timestamp must not be passed here: eglPresentationTimeANDROID takes a
            // CLOCK_MONOTONIC time (System.nanoTime()), and a stream timestamp read as one is
            // billions of nanoseconds in the past or future, so the compositor would hold every
            // frame back (or drop it) and playback would stall or judder.
            val presentationTimeNs = 0L
            // The decoder attaches to every frame the rotation of its own input; the renderer's
            // current value is only the fallback (for frames the decoder could not attribute).
            val frameRotation = (outputBuffer as? FfmpegVideoDecoder.PoolBuffer)?.rotationDegrees ?: rotationDegrees
            if (!native.videoRenderFrame(frameHandle, surface, presentationTimeNs, frameRotation)) {
                throw FfmpegDecoderException("OpenGL rendering to the surface failed")
            }
        } finally {
            // DecoderVideoRenderer hands over ownership of the buffer here: this returns the
            // buffer (and its native frame) to the decoder's pool. Without it the pool runs dry
            // after its last buffer and decoding stalls forever.
            outputBuffer.release()
        }
    }

    /** The decoder this renderer created, for the catch-up hint of [render]; null while none is. */
    private var ffmpegDecoder: FfmpegVideoDecoder? = null

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // Frames before the playback position are dropped once decoded (catching up after a seek
        // or a stall); the decoder is told, so that it spares the work on them. A frame that is
        // only a little late is still shown by Media3 (as its own video renderer shows it), so
        // the decoder is told of a position that far behind.
        discardHintTimeUs(positionUs)?.let { ffmpegDecoder?.discardFramesBefore(it) }
        super.render(positionUs, elapsedRealtimeUs)
    }

    override fun setDecoderOutputMode(outputMode: Int) = Unit

    override fun releaseDecoder() {
        try {
            super.releaseDecoder()
        } finally {
            ffmpegDecoder = null
        }
    }

    override fun onDisabled() {
        try {
            super.onDisabled()
        } finally {
            // EGL resources belong to the playback thread; drop them now that nothing renders.
            FfmpegVideo.native()?.videoGlRelease()
        }
    }

    /**
     * The decoder is reconfigured through its constructor (FFmpeg extradata, the packet flavour it
     * implies and the signalled transfer), so it can only be reused when those would not change.
     * A MIME-only check would e.g. carry an `avcC`-configured decoder over to an Annex B stream
     * or an SDR transfer characteristic over to HDR content.
     */
    override fun canReuseDecoder(decoderName: String, oldFormat: Format, newFormat: Format): DecoderReuseEvaluation {
        val sameCodec = oldFormat.sampleMimeType == newFormat.sampleMimeType
        val sameInitializationData = oldFormat.initializationDataEquals(newFormat)
        val sameColorInfo = oldFormat.colorInfo == newFormat.colorInfo
        val discardReasons = (if (sameCodec) 0 else DecoderReuseEvaluation.DISCARD_REASON_MIME_TYPE_CHANGED) or
            (if (sameInitializationData) 0 else DecoderReuseEvaluation.DISCARD_REASON_INITIALIZATION_DATA_CHANGED) or
            (if (sameColorInfo) 0 else DecoderReuseEvaluation.DISCARD_REASON_VIDEO_COLOR_INFO_CHANGED)
        return DecoderReuseEvaluation(
            decoderName,
            oldFormat,
            newFormat,
            if (discardReasons == 0) DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_FLUSH
            else DecoderReuseEvaluation.REUSE_RESULT_NO,
            discardReasons,
        )
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        // The rotation comes from the container; the decoder emits frames in coded orientation.
        val format = buffer.format
        if (format != null) rotationDegrees = format.rotationDegrees
    }

    companion object {
        private const val DEFAULT_ALLOWED_JOINING_TIME_MS = 5000L
        private const val DEFAULT_MAX_DROPPED_FRAMES_TO_NOTIFY = 50

        /** How late a frame may be and still be presented rather than skipped (Media3's own limit). */
        internal const val LATE_FRAME_GRACE_US = 30_000L

        /** `ActivityManager.DeviceConfigurationInfo.reqGlEsVersion` value of OpenGL ES 3.0. */
        private const val GL_ES_3_0 = 0x30000
    }
}

/**
 * The position the decoder is told to discard frames before, or `null` when it must not be told
 * anything. `null` for [C.TIME_UNSET] (a position the renderer has none; a plain
 * `positionUs - LATE_FRAME_GRACE_US` would underflow `Long.MIN_VALUE + 1` to
 * `Long.MAX_VALUE - 29998`, so that the decoder, whose "unset" check no longer recognises the
 * value, would drop *every* frame), and for a position so far down the range that subtracting
 * the grace would wrap round the same way.
 */
@UnstableApi
internal fun discardHintTimeUs(positionUs: Long): Long? =
    if (positionUs == C.TIME_UNSET || positionUs <= Long.MIN_VALUE + FfmpegVideoRenderer.LATE_FRAME_GRACE_US) null
    else positionUs - FfmpegVideoRenderer.LATE_FRAME_GRACE_US
