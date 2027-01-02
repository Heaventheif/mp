package io.ffmedia3.audio.internal

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** JNI bindings for `ffmedia3_audio` (libffmedia3_audio.so). All methods take opaque native handles. */
@UnstableApi
internal class AudioNative {
    init {
        System.loadLibrary("ffmedia3_audio")
    }

    /** The FFmpeg version this library was built against, e.g. "9.0.3". */
    external fun ffmpegVersion(): String
    /** A multi-line description of the FFmpeg build in this library (version, licence, configuration). */
    external fun buildInfo(): String
    /** Name of the FFmpeg audio decoder that handles [mimeType], or `null` when this build has none for it. */
    external fun audioDecoderName(mimeType: String): String?
    /** Names of the audio decoders compiled into this library. */
    external fun availableAudioDecoders(): Array<String>

    // ------------------------------------------------------------------ audio decoder
    /** Creates a decoder. Returns a handle or throws [IllegalStateException] with the FFmpeg error. */
    /**
     * [blockAlign] is required by some decoders (WMA); 0 when unknown. [pcmEncoding] is the
     * Media3 `C.ENCODING_PCM_*` constant of the output: `ENCODING_PCM_16BIT` or
     * `ENCODING_PCM_FLOAT` (which keeps the resolution of 24-bit sources).
     */
    external fun audioCreate(decoderName: String, extradata: ByteArray?, sampleRate: Int, channels: Int, blockAlign: Int, pcmEncoding: Int): Long
    /** Sends one packet. Returns an FFmpeg error code (negative) or 0. */
    external fun audioSendPacket(handle: Long, data: ByteBuffer, size: Int, ptsUs: Long, endOfStream: Boolean): Int
    /**
     * Receives one decoded frame as a direct byte buffer of PCM (16-bit integers, or 32-bit floats
     * when the decoder was created for float output), or `null` if none is ready. Call
     * [audioFrameInfo] first: this consumes the frame.
     */
    external fun audioReceiveFrame(handle: Long): ByteBuffer?
    /**
     * Fills [out] (6 values) with `{presentationTimeUs, sizeInBytes, sampleRate, channelCount,
     * endOfStream, pcmEncoding}` of the next frame; the encoding is also reported when no frame
     * is pending (the other values are `0` then).
     */
    external fun audioFrameInfo(handle: Long, out: LongArray)
    /** Releases the oldest frame returned by [audioReceiveFrame]. */
    external fun audioFrameRelease(handle: Long)
    external fun audioFlush(handle: Long)
    external fun audioRelease(handle: Long)

}
