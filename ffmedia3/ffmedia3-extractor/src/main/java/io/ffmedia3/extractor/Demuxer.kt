package io.ffmedia3.extractor

import androidx.media3.common.util.UnstableApi
import io.ffmedia3.extractor.internal.ExtractorNative
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** What a track of a container carries, for display and for deciding how to play it. */
@UnstableApi
data class TrackInfo(
    /** One of [TrackInfo.TYPE_AUDIO], [TYPE_VIDEO], [TYPE_SUBTITLE] or [TYPE_UNKNOWN]. */
    val type: Int,
    /** Width and height in pixels (video), 0 otherwise. Cover art is not a track. */
    val width: Int,
    val height: Int,
    /** Frame rate as a fraction; `0` when the container does not say. */
    val frameRateNum: Long,
    val frameRateDen: Long,
    /** Sample (pixel) aspect ratio; 1:1 when the container does not say. */
    val sarNum: Int,
    val sarDen: Int,
    /** Clockwise rotation to apply, in degrees (0, 90, 180 or 270). */
    val rotationDegrees: Int,
    /** Average bit rate in bits per second, or `0` when unknown. */
    val bitRate: Long,
    val sampleRate: Int,
    val channelCount: Int,
    /** HDR is recognised by the transfer characteristic: 16 is PQ, 18 is HLG. */
    val colorTransfer: Int,
    /**
     * Where the track's timestamps start, in microseconds from the start of the file (0 for most
     * files). A time "n seconds into this track" is this plus n seconds.
     */
    val startTimeUs: Long,
) {
    companion object {
        const val TYPE_AUDIO = 0
        const val TYPE_VIDEO = 1
        const val TYPE_SUBTITLE = 2
        const val TYPE_UNKNOWN = 3
    }
}

/** A file attached to the container. */
@UnstableApi
data class MediaAttachment(
    /** File name as stored in the container, e.g. `Arial.ttf`; empty when there is none. */
    val name: String,
    /** MIME type, e.g. `application/x-truetype-font` or `image/jpeg`; may be empty. */
    val mimeType: String,
    /** Whether this is a font (TrueType/OpenType) that subtitle renderers can register. */
    val isFont: Boolean,
    /** The file's bytes. */
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is MediaAttachment && name == other.name && mimeType == other.mimeType && isFont == other.isFont && data.contentEquals(other.data)

    override fun hashCode(): Int = name.hashCode() * 31 + mimeType.hashCode()
}

/** A chapter of the container, with its extent in microseconds from the start of the media. */
@UnstableApi
data class DemuxedChapter(val title: String, val startUs: Long, /** `-1` when the container does not give it. */ val endUs: Long)

/**
 * One packet read from a [Demuxer]. Its bytes stay valid until [close]; a packet must be closed
 * once the caller is done with it.
 */
@UnstableApi
class DemuxedPacket internal constructor(
    private val native: ExtractorNative,
    private val handle: Long,
    /** Index of the track the packet belongs to. */
    val trackIndex: Int,
    val ptsUs: Long,
    val dtsUs: Long,
    val durationUs: Long,
    val isKeyFrame: Boolean,
    /** Whether the container marked the packet as damaged. */
    val isCorrupt: Boolean,
    /** The packet's bytes, a direct buffer of [size] bytes. */
    val data: ByteBuffer,
    val size: Int,
) : Closeable {
    private var closed = false

    override fun close() {
        if (!closed) {
            closed = true
            native.demuxerPacketRelease(handle)
        }
    }
}

/**
 * One open container read with FFmpeg's demuxers: its tracks, chapters, attachments and packets.
 *
 * This is the interface the other modules use to read a file with the extractor's native
 * library: [io.ffmedia3.media.MediaInfoReader] for information, attachments and cover art, and
 * the thumbnail module for the packets it decodes. [FfmpegExtractor] has its own, threading-aware
 * use of the same library for playback.
 *
 * Not thread-safe: a demuxer is used from one thread at a time (its owner serialises access).
 * A demuxer that [isSeekable] can be [seekTo] a time; packets are then read from the key frame at
 * or before it.
 */
@UnstableApi
class Demuxer private constructor(private val native: ExtractorNative, private val handle: Long) : Closeable {
    /** Number of tracks (cover art and other non-media streams are not tracks). */
    val trackCount: Int = native.demuxerTrackCount(handle)

    /** Information about track [index]; throws [IndexOutOfBoundsException] for a bad index. */
    fun trackInfo(index: Int): TrackInfo {
        val info = LongArray(TRACK_INFO_SIZE)
        native.demuxerTrackInfo(handle, index, info)
        return TrackInfo(
            type = info[INDEX_TYPE].toInt(),
            width = info[INDEX_WIDTH].toInt(),
            height = info[INDEX_HEIGHT].toInt(),
            frameRateNum = info[INDEX_FPS_NUM],
            frameRateDen = info[INDEX_FPS_DEN],
            sarNum = info[INDEX_SAR_NUM].toInt(),
            sarDen = info[INDEX_SAR_DEN].toInt(),
            rotationDegrees = info[INDEX_ROTATION].toInt(),
            bitRate = info[INDEX_BIT_RATE],
            sampleRate = info[INDEX_SAMPLE_RATE].toInt(),
            channelCount = info[INDEX_CHANNELS].toInt(),
            colorTransfer = info[INDEX_COLOR_TRANSFER].toInt(),
            startTimeUs = native.demuxerTrackStartTimeUs(handle, index),
        )
    }

    /** The track's Media3 MIME type, or `null`. */
    fun trackMimeType(index: Int): String? = native.demuxerTrackMimeType(handle, index)

    /** The FFmpeg name of the track's codec, e.g. "h264"; `null` for a stream FFmpeg cannot name. */
    fun trackCodecName(index: Int): String? = native.demuxerTrackCodecName(handle, index)

    /** RFC 6381 codecs string of the track when it has one (profile and level of H.264 and HEVC). */
    fun trackCodecs(index: Int): String? = native.demuxerTrackCodecs(handle, index)

    fun trackLanguage(index: Int): String? = native.demuxerTrackLanguage(handle, index)

    fun trackTitle(index: Int): String? = native.demuxerTrackTitle(handle, index)

    /** Codec private data of the track in the layout Media3 expects, or `null`. */
    fun trackExtradata(index: Int): ByteArray? = native.demuxerTrackExtradata(handle, index)

    /** The container's metadata as key-value pairs (title, artist, ...), in file order. */
    val metadata: List<Pair<String, String>> by lazy {
        val pairs = native.demuxerMetadata(handle) ?: return@lazy emptyList()
        pairs.asList().chunked(2).filter { it.size == 2 }.map { it[0] to it[1] }
    }

    /** Duration in microseconds, or `-1` when unknown (a live stream, for instance). */
    val durationUs: Long get() = native.demuxerDurationUs(handle)

    /** Whether [seekTo] can be relied on. */
    val isSeekable: Boolean get() = native.demuxerIsSeekable(handle)

    /** The container's name for display, e.g. "mov,mp4,m4a,3gp,3g2,mj2" without FFmpeg's prefix. */
    val containerName: String get() = native.demuxerContainerName(handle).substringAfter('|', "")

    /** FFmpeg's short name of the container's format, e.g. "mov". */
    val containerFormat: String get() = native.demuxerContainerName(handle).substringBefore('|')

    /** Overall bit rate in bits per second, or `0` when unknown. */
    val bitRate: Long get() = native.demuxerBitRate(handle)

    /** Number of chapters, or 0 when the container has none. */
    val chapterCount: Int get() = native.demuxerChapterCount(handle)

    /** Chapter [index] (counting from 0); throws [IndexOutOfBoundsException] for a bad index. */
    fun chapter(index: Int): DemuxedChapter {
        val times = LongArray(2)
        native.demuxerChapterTimes(handle, index, times)
        return DemuxedChapter(native.demuxerChapterTitle(handle, index).orEmpty(), times[0], times[1])
    }

    /** Number of files attached to the container (fonts, cover art). */
    val attachmentCount: Int get() = native.demuxerAttachmentCount(handle)

    /**
     * The attachment [index], or `null` while the container has not handed its bytes over yet
     * (some containers stream an attachment over several packets: read on, then ask again), and
     * for one that is larger than the demuxer keeps.
     */
    fun attachment(index: Int): MediaAttachment? {
        val data = native.demuxerAttachmentData(handle, index) ?: return null
        return MediaAttachment(
            name = native.demuxerAttachmentName(handle, index).orEmpty(),
            mimeType = native.demuxerAttachmentMimeType(handle, index).orEmpty(),
            isFont = native.demuxerAttachmentIsFont(handle, index),
            data = data,
        )
    }

    /**
     * Positions the demuxer so that reading continues at [timeUs] (the key frame at or before
     * it). Returns `false` when the source cannot reach that time; the demuxer is then still
     * where it was.
     */
    fun seekTo(timeUs: Long): Boolean {
        val position = native.demuxerSeek(handle, timeUs)
        return position >= 0
    }

    /**
     * The next packet of any track, or `null` at the end of the input. The packet's bytes belong
     * to the demuxer until the next packet is read; [Closeable.close] releases it early. A read
     * error is an [IOException] — reporting it as the end of the input would make a transient
     * network failure look like the file ending (playback stops, thumbnails come back empty).
     */
    @Throws(IOException::class)
    fun readPacket(): DemuxedPacket? {
        val packet = native.demuxerReadPacket(handle)
        if (packet == 0L) return null
        if (packet < 0) throw IOException("FFmpeg demuxer error $packet")
        val info = LongArray(PACKET_INFO_SIZE)
        native.demuxerPacketInfo(packet, info)
        return DemuxedPacket(
            native, packet, info[PACKET_INDEX].toInt(), info[PACKET_PTS], info[PACKET_DTS], info[PACKET_DURATION],
            info[PACKET_FLAGS] and ExtractorNative.PACKET_FLAG_KEY_FRAME != 0L,
            info[PACKET_FLAGS] and ExtractorNative.PACKET_FLAG_CORRUPT != 0L,
            native.demuxerPacketData(packet), info[PACKET_SIZE].toInt(),
        )
    }

    private val closed = AtomicBoolean(false)

    /** Releases the demuxer; a second call does nothing (the handle is gone after the first). */
    override fun close() {
        if (closed.compareAndSet(false, true)) native.demuxerRelease(handle)
    }

    companion object {
        private const val TRACK_INFO_SIZE = 17
        private const val PACKET_INFO_SIZE = 6
        private const val INDEX_TYPE = 0
        private const val INDEX_WIDTH = 1
        private const val INDEX_HEIGHT = 2
        private const val INDEX_FPS_NUM = 3
        private const val INDEX_FPS_DEN = 4
        private const val INDEX_SAR_NUM = 5
        private const val INDEX_SAR_DEN = 6
        private const val INDEX_ROTATION = 7
        private const val INDEX_BIT_RATE = 8
        private const val INDEX_SAMPLE_RATE = 9
        private const val INDEX_CHANNELS = 10
        private const val INDEX_COLOR_TRANSFER = 15
        private const val PACKET_INDEX = 0
        private const val PACKET_PTS = 1
        private const val PACKET_DTS = 2
        private const val PACKET_DURATION = 3
        private const val PACKET_FLAGS = 4
        private const val PACKET_SIZE = 5

        /**
         * Opens `reader` as a container. The reader belongs to the demuxer from now on and must
         * stay open until the demuxer is closed. Throws [IOException] when the extractor's native
         * library did not load or the input is not a container FFmpeg knows; the reader is left
         * open for the caller to close.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun open(reader: NativeReader): Demuxer {
            val native = FfmpegExtractors.native()
                ?: throw IOException(nativeUnavailable())
            val handle = native.demuxerCreate(reader)
            try {
                val error = native.demuxerOpen(handle)
                if (error < 0) throw IOException("FFmpeg could not open the input (error $error)")
            } catch (e: Exception) {
                native.demuxerRelease(handle)
                throw e
            }
            return Demuxer(native, handle)
        }

        /**
         * The name of the container FFmpeg recognises in the first bytes of an input, or `null`
         * when it is none of those the extractor was built with (or its native library did not
         * load).
         */
        @JvmStatic
        fun probe(data: ByteArray, size: Int): String? = FfmpegExtractors.native()?.demuxerProbe(data, size)

        /** The message thrown when the extractor's native library is not available. */
        @JvmStatic
        fun nativeUnavailable(): String =
            "FFMedia3's extractor native library is not available: ${FfmpegExtractors.buildInfo}"
    }
}
