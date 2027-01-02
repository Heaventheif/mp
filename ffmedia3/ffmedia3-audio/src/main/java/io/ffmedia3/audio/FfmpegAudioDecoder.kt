package io.ffmedia3.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import io.ffmedia3.decoder.CodecSpecificData
import io.ffmedia3.audio.internal.AudioNative
import java.nio.ByteBuffer

/**
 * Thin Kotlin wrapper around the native FFmpeg audio decoder. Decoded audio is 16-bit PCM
 * interleaved, which is what `MediaCodecAudioRenderer` expects from a non-float decoder.
 *
 * This class is not thread-safe; it is driven from the playback thread by
 * [FfmpegMediaCodecAdapter].
 */
@UnstableApi
internal class FfmpegAudioDecoder(
    private val native: AudioNative,
    val name: String,
    decoderName: String,
    format: Format,
    pcmEncoding: Int = C.ENCODING_PCM_16BIT,
) {
    private var handle: Long =
        native.audioCreate(
            decoderName,
            CodecSpecificData.forAudio(format.sampleMimeType, format.initializationData),
            format.sampleRate,
            format.channelCount,
            CodecSpecificData.blockAlignFrom(format.initializationData),
            pcmEncoding,
        )
    private val frameInfo = LongArray(6)

    /** Sends a packet. Returns an FFmpeg error code (negative) or 0. */
    fun sendPacket(data: ByteBuffer, size: Int, ptsUs: Long, endOfStream: Boolean): Int {
        return native.audioSendPacket(handle, data, size, ptsUs, endOfStream)
    }

    /** `{presentationTimeUs, sizeInBytes, sampleRate, channelCount, endOfStream, pcmEncoding}` of the next frame. */
    fun frameInfo(): LongArray {
        native.audioFrameInfo(handle, frameInfo)
        return frameInfo
    }

    /** Consumes the next frame and returns its PCM, or `null` if none is pending. */
    fun receiveFrame(): ByteBuffer? = native.audioReceiveFrame(handle)

    /** Frees the oldest frame handed out. */
    fun releaseFrame() = native.audioFrameRelease(handle)

    fun flush() = native.audioFlush(handle)

    fun release() {
        if (handle != 0L) {
            native.audioRelease(handle)
            handle = 0L
        }
    }
}
