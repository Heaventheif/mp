package dev.nextplayer.ffmpeg

import android.graphics.Bitmap
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.VideoDecoderOutputBuffer
import java.nio.ByteBuffer

/**
 * Thin JNI surface for `libnextffmpeg.so`. Every method is implemented in
 * `src/main/cpp`. Keep the method names and signatures in sync with that file.
 */
/**
 * The native library is loaded by [FfmpegLibrary], so a custom library name
 * given to [FfmpegLibrary.setLibraries] applies to every entry point here.
 * Call [FfmpegLibrary.isAvailable] before using this object.
 */
@UnstableApi
internal object FfmpegNative {

    // Library information.
    external fun nativeGetVersion(): String
    external fun nativeGetInputBufferPaddingSize(): Int
    external fun nativeHasDecoder(codecName: String): Boolean

    // Names of every decoder compiled into the loaded pack, sorted.
    external fun nativeListDecoders(): Array<String>

    // Audio decoding. A negative result of -(required + 100) asks the caller to
    // grow its output buffer. inputSize == -1 drains the decoder at end of stream.
    external fun nativeAudioCreate(
        codecName: String,
        extraData: ByteArray?,
        outputFloat: Boolean,
        sampleRate: Int,
        channelCount: Int,
    ): Long
    external fun nativeAudioDecode(
        handle: Long,
        input: ByteBuffer?,
        inputPosition: Int,
        inputSize: Int,
        output: ByteBuffer,
        outputCapacity: Int,
    ): Int
    external fun nativeAudioGetChannelCount(handle: Long): Int
    external fun nativeAudioGetSampleRate(handle: Long): Int
    external fun nativeAudioReset(handle: Long): Boolean
    external fun nativeAudioRelease(handle: Long)

    // Video decoding. Output is either a private frame rendered to a Surface or
    // planar YUV420 frames for a VideoDecoderOutputBufferRenderer.
    external fun nativeVideoCreate(
        codecName: String,
        extraData: ByteArray?,
        threads: Int,
        width: Int,
        height: Int,
        hdr10: Boolean,
    ): Long
    external fun nativeVideoSendPacket(
        handle: Long,
        data: ByteBuffer?,
        position: Int,
        size: Int,
        timeUs: Long,
        endOfStream: Boolean,
    ): Int
    external fun nativeVideoReceiveFrame(
        handle: Long,
        outputMode: Int,
        outputBuffer: VideoDecoderOutputBuffer,
        rotationDegrees: Int,
        minPtsUs: Long,
    ): Int
    external fun nativeVideoSetSkip(handle: Long, skipLoopFilter: Boolean, skipNonRef: Boolean)
    external fun nativeVideoRenderFrame(handle: Long, surface: Surface, outputBuffer: VideoDecoderOutputBuffer): Int
    external fun nativeVideoReleaseOutputBuffer(handle: Long, outputBuffer: VideoDecoderOutputBuffer)
    external fun nativeVideoFlush(handle: Long)
    external fun nativeVideoReleaseSurface(handle: Long)
    external fun nativeVideoRelease(handle: Long)

    // One-open media inspection and thumbnails.
    external fun nativeMediaOpenPath(path: String): Long
    external fun nativeMediaOpenFd(fd: Int, offset: Long, length: Long): Long
    external fun nativeMediaGetFormatInfo(handle: Long): Array<String>
    external fun nativeMediaGetStreamCount(handle: Long): Int
    external fun nativeMediaGetStreamInfo(handle: Long, streamIndex: Int): Array<String>
    external fun nativeMediaGetChapterCount(handle: Long): Int
    external fun nativeMediaGetChapterInfo(handle: Long, chapterIndex: Int): Array<String>
    external fun nativeMediaGetThumbnail(handle: Long, timeMs: Long, maxWidth: Int, maxHeight: Int): Bitmap?
    external fun nativeMediaRelease(handle: Long)

    // Lean 4 verified bitstream parsers. Packed 64-bit results; zero means the
    // input was rejected. See FfmpegVerified and verification/lean.
    external fun nativeH264ParseNalHeader(data: ByteArray): Long
    external fun nativeH264ParseSpsHeader(data: ByteArray): Long
    external fun nativeAacParseAdtsHeader(data: ByteArray): Long
    external fun nativeH264UnescapeRbsp(data: ByteArray): ByteArray?
}
