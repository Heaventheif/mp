package io.ffmedia3.video.internal

import android.graphics.Bitmap
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** JNI bindings for `ffmedia3_video` (libffmedia3_video.so). All methods take opaque native handles. */
@UnstableApi
internal class VideoNative {
    init {
        System.loadLibrary("ffmedia3_video")
    }

    /** The FFmpeg version this library was built against, e.g. "9.0.3". */
    external fun ffmpegVersion(): String
    /** A multi-line description of the FFmpeg build in this library (version, licence, configuration). */
    external fun buildInfo(): String
    /**
     * Name of the FFmpeg video decoder to open for [mimeType] (`libdav1d` for AV1 when this build
     * has it, otherwise FFmpeg's own), or `null` when this build has none for it.
     */
    external fun videoDecoderName(mimeType: String): String?
    /** Names of the video decoders compiled into this library. */
    external fun availableVideoDecoders(): Array<String>

    // ------------------------------------------------------------------ video decoder
    /**
     * Opens a decoder. [signalledTransfer] is the transfer characteristic announced by the
     * container (16 = PQ, 18 = HLG, 0 = unspecified); it completes colour metadata that the
     * decoder leaves unspecified.
     */
    external fun videoCreate(
        decoderName: String,
        extradata: ByteArray?,
        width: Int,
        height: Int,
        signalledTransfer: Int,
        lowLatency: Boolean,
    ): Long
    external fun videoSendPacket(handle: Long, data: ByteBuffer, size: Int, ptsUs: Long, endOfStream: Boolean): Int
    /** Returns a frame handle, `0` when more input is needed, or a negative error code. */
    external fun videoReceiveFrame(handle: Long): Long
    /**
     * Fills [out] with
     * `{width, height, cropLeft, cropTop, sarNum, sarDen, pixelFormat, colorRange, colorSpace,
     * colorPrimaries, colorTransfer, presentationTimeUs}`.
     */
    /** Fills [out] (12 values) for a frame; throws when the frame was already released. */
    external fun videoFrameInfo(frameHandle: Long, out: LongArray)
    /** Releases a frame. Repeated releases of the same frame are ignored. */
    external fun videoFrameRelease(frameHandle: Long)

    /**
     * Scales the frame `frameHandle` into a new bitmap: down to fit within `maxWidth` x
     * `maxHeight` (the sample aspect ratio is honoured, a frame is never scaled up, the edges
     * come out even), turned clockwise by [rotationDegrees] (0, 90, 180 or 270). The frame stays
     * valid; release it with [videoFrameRelease]. Returns `null` when the frame cannot be scaled
     * (a released handle, a pixel format without a scaler, edges that would shrink below 2 pixels).
     */
    external fun videoFrameToBitmap(frameHandle: Long, maxWidth: Int, maxHeight: Int, rotationDegrees: Int): Bitmap?
    external fun videoFlush(handle: Long)

    /**
     * Frames shown before [timeUs] are not handed out any more, and the packets before it are
     * decoded cheaply (see [io.ffmedia3.video.FfmpegVideoDecoder.discardFramesBefore]).
     */
    external fun videoDiscardBefore(handle: Long, timeUs: Long)
    external fun videoRelease(handle: Long)
    /** Renders the frame to [surface] through OpenGL. The frame must not be released before this returns. */
    external fun videoRenderFrame(frameHandle: Long, surface: Surface, presentationTimeNs: Long, rotationDegrees: Int): Boolean
    /** Releases the OpenGL resources of the calling thread. */
    external fun videoGlRelease()

}
