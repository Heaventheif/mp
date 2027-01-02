package io.ffmedia3.extractor.internal

import androidx.media3.common.util.UnstableApi
import io.ffmedia3.extractor.NativeReader
import java.nio.ByteBuffer

/** JNI bindings for `ffmedia3_extractor` (libffmedia3_extractor.so). All methods take opaque native handles. */
@UnstableApi
internal class ExtractorNative {
    init {
        System.loadLibrary("ffmedia3_extractor")
    }

    /** The FFmpeg version this library was built against, e.g. "9.0.3". */
    external fun ffmpegVersion(): String
    /** A multi-line description of the FFmpeg build in this library (version, licence, configuration). */
    external fun buildInfo(): String
    /** Names of all container demuxers compiled into this library, as `configure --list-demuxers` prints them. */
    external fun availableDemuxers(): Array<String>
    /** Names of the subtitle decoders compiled into this library (`dvdsub`, `xsub`). */
    external fun availableSubtitleDecoders(): Array<String>

    // --------------------------------------------------------------- bitmap subtitles
    /**
     * Decodes one subtitle packet with FFmpeg's decoder named [decoderName] ("xsub", "dvdsub")
     * and returns the handle of the cues it shows, or 0 when the packet is damaged (the decoder
     * itself cannot be opened either; that throws). [extradata] is the codec private data of the
     * stream (the index text of a VobSub track, with its palette), [frameWidth] x [frameHeight]
     * the frame the pictures are placed in (0 when unknown). Release the cues with
     * [subtitleCuesRelease].
     */
    external fun subtitleDecode(
        decoderName: String,
        extradata: ByteArray?,
        frameWidth: Int,
        frameHeight: Int,
        data: ByteArray,
        offset: Int,
        size: Int,
    ): Long
    /** Number of cues of a decoded packet. */
    external fun subtitleCueCount(cuesHandle: Long): Int
    /**
     * Fills [out] with one cue: start and duration in microseconds (the duration is negative when
     * the stream does not end the picture), x, y, width and height in pixels of the frame, then
     * the frame's width and height (0 when unknown). Eight values.
     */
    external fun subtitleCueInfo(cuesHandle: Long, index: Int, out: LongArray)
    /** One cue's picture as `width` x `height` pixels of 0xAARRGGBB, top row first. */
    external fun subtitleCuePixels(cuesHandle: Long, index: Int): IntArray
    /** Releases the cues of a decoded packet. */
    external fun subtitleCuesRelease(cuesHandle: Long)

    // ----------------------------------------------------------------------- demuxer
    /** Returns the name of a demuxer that recognises the bytes, or `null`. */
    external fun demuxerProbe(data: ByteArray, size: Int): String?
    external fun demuxerCreate(reader: NativeReader): Long
    /** Opens the container and reads stream information. Returns an FFmpeg error code (negative) or 0. */
    external fun demuxerOpen(handle: Long): Int
    external fun demuxerTrackCount(handle: Long): Int
    external fun demuxerTrackMimeType(handle: Long, index: Int): String?
    external fun demuxerTrackCodecName(handle: Long, index: Int): String?

    /** RFC 6381 codecs string (profile and level) for H.264/HEVC tracks, or null. */
    external fun demuxerTrackCodecs(handle: Long, index: Int): String?
    external fun demuxerTrackLanguage(handle: Long, index: Int): String?
    external fun demuxerTrackTitle(handle: Long, index: Int): String?
    external fun demuxerTrackExtradata(handle: Long, index: Int): ByteArray?
    /**
     * Fills [out] with `{type, width, height, fpsNum, fpsDen, sarNum, sarDen, rotationDegrees,
     * bitRate, sampleRate, channels, pcmEncoding, colorRange, colorSpace, colorPrimaries,
     * colorTransfer, blockAlign}` (17 values).
     */
    external fun demuxerTrackInfo(handle: Long, index: Int, out: LongArray)
    /** Container metadata (`title`, `artist`, ...) for the whole file. */
    external fun demuxerMetadata(handle: Long): Array<String>?
    external fun demuxerDurationUs(handle: Long): Long
    external fun demuxerIsSeekable(handle: Long): Boolean
    /** `"<short name>|<long name>"` of the container, e.g. `"asf|ASF (Advanced / Active Streaming Format)"`. */
    external fun demuxerContainerName(handle: Long): String
    /** Overall bit rate in bits per second, or -1. */
    external fun demuxerBitRate(handle: Long): Long
    /** Reads the next packet; returns a packet handle, `0` at end of input or a negative error. */
    external fun demuxerReadPacket(handle: Long): Long
    /** Number of chapters of the container, in container order. */
    external fun demuxerChapterCount(handle: Long): Int
    /** Title of a chapter, or `null` when the container gives none. */
    external fun demuxerChapterTitle(handle: Long, index: Int): String?
    /** Fills [out] (2 values) with `{startUs, endUs}` of a chapter; `endUs` is -1 when unknown. */
    external fun demuxerChapterTimes(handle: Long, index: Int, out: LongArray)
    /** Number of files attached to the container (fonts and pictures in Matroska). */
    external fun demuxerAttachmentCount(handle: Long): Int
    /** File name of an attachment as stored in the container, or `null`. */
    external fun demuxerAttachmentName(handle: Long, index: Int): String?
    /** MIME type of an attachment as stored in the container, or `null`. */
    external fun demuxerAttachmentMimeType(handle: Long, index: Int): String?
    /** Whether the attachment is a font that libass can register. */
    external fun demuxerAttachmentIsFont(handle: Long, index: Int): Boolean
    /** The attachment's bytes, or `null` until the container has handed them over. */
    external fun demuxerAttachmentData(handle: Long, index: Int): ByteArray?
    /** Fills [out] with `{streamIndex, ptsUs, dtsUs, durationUs, flags, size}`. */
    external fun demuxerPacketInfo(packetHandle: Long, out: LongArray)
    external fun demuxerPacketData(packetHandle: Long): ByteBuffer
    external fun demuxerPacketRelease(packetHandle: Long)
    /** Seeks to [timeUs]; returns the byte position the demuxer read from, or `-1`. */
    external fun demuxerSeek(handle: Long, timeUs: Long): Long
    /**
     * After [demuxerSeek] failed because the reader could not reach the target, returns that target
     * byte position, or `-1`.
     */
    external fun demuxerPendingSeekPosition(handle: Long): Long
    /** Re-aligns the demuxer after the owner re-opened the source at [position] and repeats the seek. */
    external fun demuxerSeekAt(handle: Long, position: Long, timeUs: Long): Int
    external fun demuxerRelease(handle: Long)

    /**
     * Where the timestamps of track [index] start, in microseconds from the start of the file (0
     * for most files), or `-1` when the file does not say. A time "n seconds into this track"
     * is this plus n seconds.
     */
    external fun demuxerTrackStartTimeUs(handle: Long, index: Int): Long


    companion object {
        const val TRACK_TYPE_AUDIO = 0L
        const val TRACK_TYPE_VIDEO = 1L
        const val TRACK_TYPE_SUBTITLE = 2L
        const val TRACK_TYPE_UNKNOWN = 3L
        const val PACKET_FLAG_KEY_FRAME = 1L
        const val PACKET_FLAG_CORRUPT = 2L
    }

}
