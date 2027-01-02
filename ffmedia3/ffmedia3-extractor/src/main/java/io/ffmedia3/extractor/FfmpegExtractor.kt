package io.ffmedia3.extractor

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.SubtitleTranscodingExtractorOutput
import io.ffmedia3.decoder.CodecSpecificData
import io.ffmedia3.extractor.internal.ExtractorNative
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import io.ffmedia3.common.AVERROR_EOF

/** Receives the files attached to a container as the extractor comes across them. */
@UnstableApi
fun interface AttachmentConsumer {
    /**
     * Called on the loading thread for every attachment whose bytes are complete, once. Fonts
     * (`isFont`) can be handed to a subtitle renderer such as libass.
     */
    fun onAttachment(attachment: MediaAttachment)
}

/**
 * Progressive media extractor backed by FFmpeg's libavformat, used as a fallback for containers
 * Media3 does not understand (ASF/WMV, RealMedia, MXF, Bink, WTV and others).
 *
 * [FfmpegExtractorsFactory] appends it after Media3's built-in extractors, so it only claims an
 * input when none of them recognises it. Tracks are reported with Media3 MIME types when an
 * equivalent exists and `audio/x-ffmpeg-*` / `video/x-ffmpeg-*` otherwise. Sample bytes are
 * copied through one buffer that grows as needed instead of an allocation per packet, and
 * attached files (fonts, covers) are passed to [attachmentConsumer] as they complete. A
 * [subtitleParserFactory] parses the subtitles it supports into cues while they are read (see
 * [FfmpegSubtitleParserFactory]); every other subtitle is a raw sample for the text renderer.
 *
 * Threading: Media3 calls [read] and [seek] on its loading thread, but the methods of the
 * [SeekMap] (which seek the demuxer to find the byte position of a key frame) on the playback
 * thread. libavformat must not be read from while a seek is in progress, so every access to the
 * native demuxer is serialised with [lock]; [read] takes it per packet, so a seek map call never
 * waits for more than one packet read (which, on a slow source, is as long as that read takes).
 * Attached files are handed to [attachmentConsumer] outside [lock], because a consumer may do
 * real work (registering a font re-creates a libass renderer).
 */
@UnstableApi
class FfmpegExtractor internal constructor(
    private val native: ExtractorNative,
    private val attachmentConsumer: AttachmentConsumer? = null,
    private val subtitleParserFactory: SubtitleParser.Factory? = null,
) : Extractor {

    constructor() : this(FfmpegExtractors.native() ?: error("FFmpeg native library is not available"))

    private var handle = 0L
    private var reader: ExtractorInputReader? = null
    private var extractorOutput: ExtractorOutput? = null
    /** [extractorOutput] when it parses subtitles; its parsers are reset at a seek. */
    private var transcodingOutput: SubtitleTranscodingExtractorOutput? = null
    private var trackOutputs = arrayOfNulls<TrackOutput>(0)
    /**
     * Written by the seek map (playback thread) and taken by [read] or [seek] (loading thread):
     * a byte position the source must be reopened at (see [FfmpegSeekMap]). Taken with
     * getAndSet, so that a position written between another one being read and being cleared is
     * not lost.
     */
    private val pendingSeekPosition = AtomicLong(-1L)
    private val packetInfo = LongArray(6)
    // Reused for every sample: one growing byte array instead of an allocation per packet.
    private var sampleBytes = ByteArray(64 * 1024)
    private val sampleData = ParsableByteArray()
    /** Attachment indices whose bytes have not been handed to [attachmentConsumer] yet. */
    private val pendingAttachments = ArrayDeque<Int>()
    /** Timestamp of the next sample of each track that carries none: the previous one plus its duration. */
    private var nextTimestampUs = LongArray(0)
    /** Tracks whose samples are ASS/SSA events and get a `Dialogue:` prefix (see [readPacket]). */
    private var ssaTracks = BooleanArray(0)
    /** A seek the demuxer could not perform; reported by the next read. */
    private var seekFailure: IOException? = null

    /** Serialises every access to the native demuxer (see the class comment). */
    private val lock = Any()

    @Throws(IOException::class)
    override fun sniff(input: ExtractorInput): Boolean {
        val probe = ByteArray(PROBE_SIZE)
        var total = 0
        while (total < PROBE_SIZE) {
            val n = input.peek(probe, total, PROBE_SIZE - total)
            if (n == C.RESULT_END_OF_INPUT || n == 0) break
            total += n
        }
        return total > 0 && native.demuxerProbe(probe, total) != null
    }

    override fun init(output: ExtractorOutput) {
        val factory = subtitleParserFactory
        if (factory == null) {
            extractorOutput = output
        } else {
            val transcoding = SubtitleTranscodingExtractorOutput(output, factory)
            transcodingOutput = transcoding
            extractorOutput = transcoding
        }
    }

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (handle == 0L) {
            open(input)
        }
        seekFailure?.let { throw it }
        val reopenAt = pendingSeekPosition.getAndSet(-1L)
        if (reopenAt >= 0) {
            seekPosition.position = reopenAt
            return Extractor.RESULT_SEEK
        }
        deliverAttachments()
        while (true) {
            val result = synchronized(lock) { readPacket() }
            if (result == Extractor.RESULT_END_OF_INPUT) {
                // What became complete with the last packets is still handed over; what never
                // did is not in the file. Outside the lock, like every other delivery.
                deliverAttachments(endOfInput = true)
            }
            if (result != PACKET_DROPPED) return result
        }
    }

    /**
     * Reads one packet and hands it to its track. Returns [Extractor.RESULT_CONTINUE] once a
     * sample was delivered, [Extractor.RESULT_END_OF_INPUT] at the end of the input (after the
     * attachments were handed over), or [PACKET_DROPPED] for a packet of no exposed track. Must
     * run under [lock]; throws an [IOException] for a demuxer error.
     */
    private fun readPacket(): Int {
        val packet = native.demuxerReadPacket(handle)
        // The native layer reports the end of the input as 0 (it maps FFmpeg's AVERROR_EOF
        // to 0 itself); the constant is checked as well so that an older native library,
        // which returned the raw code, ends playback instead of failing it.
        if (packet == 0L || packet == AVERROR_EOF.toLong()) return Extractor.RESULT_END_OF_INPUT
        if (packet < 0) throw IOException("FFmpeg demuxer error $packet")
        try {
            native.demuxerPacketInfo(packet, packetInfo)
            val track = packetInfo[0].toInt()
            val trackOutput = trackOutputs.getOrElse(track) { null } ?: return PACKET_DROPPED
            val data: ByteBuffer = native.demuxerPacketData(packet)
            val size = data.remaining()
            if (size > MAX_SAMPLE_BYTES) throw IOException("A sample of $size bytes is larger than the limit")
            // A packet without timestamps continues its track's timeline: FFmpeg's
            // AV_NOPTS_VALUE (Long.MIN_VALUE) is not a time Media3 can work with.
            val ptsUs = packetInfo[1]
            val dtsUs = packetInfo[2]
            val durationUs = packetInfo[3]
            // The size of the sample as Media3 is told it below: the packet, and for ASS/SSA
            // the `Dialogue:` line written in front of it (a sample is the last `size` bytes
            // written, so leaving the prefix out of the size would cut the prefix off).
            var sampleSize = size
            if (track < ssaTracks.size && ssaTracks[track]) {
                // FFmpeg hands ASS/SSA events out without their times (`ReadOrder,Layer,Style,...`);
                // Media3's decoders read them from a `Dialogue:` line whose times are relative to
                // the sample's own (the shape of Media3's Matroska extractor).
                val shownForUs = if (durationUs > 0) durationUs else DEFAULT_SUBTITLE_DURATION_US
                val prefix = ssaDialoguePrefix(0L, shownForUs)
                trackOutput.sampleData(ParsableByteArray(prefix), prefix.size)
                sampleSize += prefix.size
            }
            if (sampleBytes.size < size) sampleBytes = ByteArray(maxOf(size, sampleBytes.size * 2))
            data.get(sampleBytes, 0, size)
            sampleData.reset(sampleBytes)
            trackOutput.sampleData(sampleData, size)
            val timeUs = when {
                ptsUs != Long.MIN_VALUE -> ptsUs
                dtsUs != Long.MIN_VALUE -> dtsUs
                track < nextTimestampUs.size -> nextTimestampUs[track]
                else -> 0L
            }
            if (track < nextTimestampUs.size) {
                nextTimestampUs[track] = timeUs + if (durationUs > 0) durationUs else DEFAULT_SAMPLE_DURATION_US
            }
            val keyFrame = packetInfo[4] and ExtractorNative.PACKET_FLAG_KEY_FRAME != 0L
            val flags = if (keyFrame) C.BUFFER_FLAG_KEY_FRAME else 0
            trackOutput.sampleMetadata(timeUs, flags, sampleSize, /* offset= */ 0, /* cryptoData= */ null)
            return Extractor.RESULT_CONTINUE
        } finally {
            native.demuxerPacketRelease(packet)
        }
    }

    /**
     * Hands the attachments that became complete since the last call to the consumer. At the end
     * of the input nothing more will arrive, so an attachment that never completed is dropped
     * instead of holding back the ones after it.
     */
    private fun deliverAttachments(endOfInput: Boolean = false) {
        val consumer = attachmentConsumer ?: return
        val completed = ArrayList<MediaAttachment>(1)
        synchronized(lock) {
            while (true) {
                val index = pendingAttachments.firstOrNull() ?: break
                val data = native.demuxerAttachmentData(handle, index)
                if (data == null) {
                    // Not read yet; tried again after the next packets.
                    if (!endOfInput) break
                    pendingAttachments.removeFirst()
                    continue
                }
                pendingAttachments.removeFirst()
                completed += MediaAttachment(
                    name = native.demuxerAttachmentName(handle, index).orEmpty(),
                    mimeType = native.demuxerAttachmentMimeType(handle, index).orEmpty(),
                    isFont = native.demuxerAttachmentIsFont(handle, index),
                    data = data,
                )
            }
        }
        // Outside the lock, see the class comment.
        for (attachment in completed) consumer.onAttachment(attachment)
    }

    @Throws(IOException::class)
    private fun open(input: ExtractorInput) {
        val newReader = ExtractorInputReader(input)
        val newHandle = native.demuxerCreate(newReader)
        val error = native.demuxerOpen(newHandle)
        if (error < 0) {
            native.demuxerRelease(newHandle)
            throw IOException("FFmpeg could not open the input (error $error)")
        }
        handle = newHandle
        reader = newReader
        val output = checkNotNull(extractorOutput) { "Extractor not initialised" }
        val trackCount = native.demuxerTrackCount(handle)
        if (attachmentConsumer != null) repeat(native.demuxerAttachmentCount(handle)) { pendingAttachments.addLast(it) }
        trackOutputs = arrayOfNulls(trackCount)
        nextTimestampUs = LongArray(trackCount)
        ssaTracks = BooleanArray(trackCount)
        for (index in 0 until trackCount) {
            val mimeType = native.demuxerTrackMimeType(handle, index) ?: continue
            val trackType = trackTypeFor(mimeType)
            val trackOutput = output.track(index, trackType)
            trackOutputs[index] = trackOutput
            trackOutput.format(buildFormat(index, mimeType, trackType))
        }
        output.endTracks()
        output.seekMap(FfmpegSeekMap(native, handle, this))
    }

    private fun buildFormat(index: Int, mimeType: String, trackType: Int): Format {
        val info = LongArray(TRACK_INFO_SIZE)
        native.demuxerTrackInfo(handle, index, info)
        val extradata: ByteArray? = native.demuxerTrackExtradata(handle, index)?.takeIf { it.isNotEmpty() }
        val builder = Format.Builder()
            .setSampleMimeType(mimeType)
            .setId(index)
            .setLabel(native.demuxerTrackTitle(handle, index))
            // Clamped before the Int narrowing: a hostile header claiming more than 2^31-1 bits
            // per second must not wrap round into a negative bitrate.
            .setAverageBitrate(info[INDEX_BIT_RATE].coerceIn(0, Int.MAX_VALUE.toLong()).toInt().takeIf { it > 0 } ?: Format.NO_VALUE)
        native.demuxerTrackLanguage(handle, index)?.takeIf { it.isNotEmpty() && it != "und" }?.let {
            builder.setLanguage(it)
        }
        when (trackType) {
            C.TRACK_TYPE_VIDEO -> {
                val width = info[INDEX_WIDTH].toInt()
                val height = info[INDEX_HEIGHT].toInt()
                val fpsNum = info[INDEX_FPS_NUM]
                val fpsDen = info[INDEX_FPS_DEN]
                val sarNum = info[INDEX_SAR_NUM].toInt()
                val sarDen = info[INDEX_SAR_DEN].toInt()
                builder.setWidth(width)
                    .setHeight(height)
                    .setRotationDegrees(info[INDEX_ROTATION].toInt())
                if (fpsNum > 0 && fpsDen > 0) builder.setFrameRate(fpsNum.toFloat() / fpsDen)
                if (sarNum > 0 && sarDen > 0 && sarNum != sarDen) {
                    builder.setPixelWidthHeightRatio(sarNum.toFloat() / sarDen)
                }
                colorInfo(info)?.let { builder.setColorInfo(it) }
                // Profile and level let Media3 tell whether a platform decoder supports the exact
                // format (HEVC Main 10 in particular); without them it assumes that it does.
                native.demuxerTrackCodecs(handle, index)?.let { builder.setCodecs(it) }
                if (extradata != null) builder.setInitializationData(listOf(extradata))
            }
            C.TRACK_TYPE_AUDIO -> {
                builder.setChannelCount(info[INDEX_CHANNELS].toInt())
                    .setSampleRate(info[INDEX_SAMPLE_RATE].toInt())
                    .setMaxInputSize(maxOf(extradata?.size ?: 0, DEFAULT_AUDIO_MAX_INPUT_SIZE))
                if (mimeType == MimeTypes.AUDIO_RAW) {
                    // The native layer reports the Media3 PCM encoding constant directly.
                    builder.setPcmEncoding(info[INDEX_PCM_ENCODING].toInt())
                }
                val initializationData = ArrayList<ByteArray>(2)
                if (extradata != null) initializationData.add(extradata)
                val blockAlign = info[INDEX_BLOCK_ALIGN].toInt()
                if (blockAlign > 0) initializationData.add(CodecSpecificData.audioParams(blockAlign))
                if (initializationData.isNotEmpty()) builder.setInitializationData(initializationData)
            }
            C.TRACK_TYPE_TEXT -> {
                // The frame bitmap subtitles are placed in, when the container says (the XSUB
                // stream of an AVI file does); the parser of the track scales the pictures by it.
                val frameWidth = info[INDEX_WIDTH].toInt()
                val frameHeight = info[INDEX_HEIGHT].toInt()
                if (frameWidth > 0 && frameHeight > 0) builder.setWidth(frameWidth).setHeight(frameHeight)
                if (mimeType == MimeTypes.TEXT_SSA && extradata != null) {
                    // Media3's SSA decoders expect `[format line, script header]`; the native
                    // layer serialises both as "format line\nheader". The samples are prefixed
                    // to match (see readPacket).
                    ssaTracks[index] = true
                    val newline = extradata.indexOf('\n'.code.toByte())
                    if (newline >= 0) {
                        builder.setInitializationData(
                            listOf(
                                checkNotNull(extradata).copyOfRange(0, newline),
                                extradata.copyOfRange(newline + 1, extradata.size),
                            ),
                        )
                    } else {
                        builder.setInitializationData(listOf(extradata))
                    }
                } else if (extradata != null) {
                    builder.setInitializationData(listOf(extradata))
                }
            }
        }
        return builder.build()
    }

    /**
     * Colour signalling for the software decoder and the display: the container's own colour
     * space (or the one its primaries name — Media3 has no separate primaries field) and range,
     * and the HDR transfers above all. Nothing is signalled when the container says nothing
     * Media3 has a name for; an HDR transfer defaults to BT.2020 (as the native decoder does —
     * HDR is only defined with BT.2020 primaries, and the software renderer's tone mapping
     * expects them).
     */
    private fun colorInfo(info: LongArray): ColorInfo? {
        // libavutil/pixfmt.h: AVCOL_TRC_SMPTE2084 and AVCOL_TRC_ARIB_STD_B67.
        val hdrTransfer = when (info[INDEX_COLOR_TRANSFER].toInt()) {
            16 -> C.COLOR_TRANSFER_ST2084
            18 -> C.COLOR_TRANSFER_HLG
            else -> null
        }
        // libavcodec/codec_par.h: AVCOL_SPC_* / AVCOL_PRI_* values the container may carry.
        val colorSpace = when (info[INDEX_COLOR_SPACE].toInt()) {
            1 -> C.COLOR_SPACE_BT709
            5, 6 -> C.COLOR_SPACE_BT601
            9, 10 -> C.COLOR_SPACE_BT2020
            else -> when (info[INDEX_COLOR_PRIMARIES].toInt()) {
                1 -> C.COLOR_SPACE_BT709
                5, 6, 7 -> C.COLOR_SPACE_BT601
                9 -> C.COLOR_SPACE_BT2020
                else -> null
            }
        }
        if (hdrTransfer == null && colorSpace == null) return null
        val range = if (info[INDEX_COLOR_RANGE].toInt() == 2) C.COLOR_RANGE_FULL else C.COLOR_RANGE_LIMITED
        return ColorInfo.Builder()
            // An HDR transfer without a signalled space is BT.2020 (see the method comment).
            .setColorSpace(colorSpace ?: C.COLOR_SPACE_BT2020)
            .setColorRange(range)
            .apply { hdrTransfer?.let { setColorTransfer(it) } }
            .build()
    }

    private fun trackTypeFor(mimeType: String): Int = trackTypeForMimeType(mimeType)

    override fun seek(position: Long, timeUs: Long) {
        // A seek that only re-opens the source at a key frame position (see FfmpegSeekMap) needs
        // no demuxer seek; reading on from there is the fallback. Any other failed seek would
        // hand out samples from wherever the demuxer happens to be, so it is reported instead.
        val positionOnly = pendingSeekPosition.getAndSet(-1L) >= 0
        seekFailure = null
        transcodingOutput?.resetSubtitleParsers()
        if (handle == 0L) return
        synchronized(lock) {
            reader?.onRepositioned(position)
            val result = native.demuxerSeekAt(handle, position, timeUs)
            if (result < 0) {
                // Even a position-only seek may have failed: the demuxer then could not continue
                // at the re-opened position either (the source cannot reach the landing its key
                // frame search needs). It knows the position to re-open at next; asking Media3
                // for it is the same recovery the seek map started. Without one, a source that
                // cannot seek at all continues from where it now sits — the best available.
                val reopenAt = native.demuxerPendingSeekPosition(handle)
                if (reopenAt >= 0) {
                    pendingSeekPosition.set(reopenAt)
                } else if (!positionOnly) {
                    seekFailure = IOException("FFmpeg could not seek to ${timeUs / 1000} ms (error $result)")
                }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            if (handle != 0L) {
                native.demuxerRelease(handle)
                handle = 0L
            }
            reader = null
            trackOutputs = arrayOfNulls(0)
            transcodingOutput = null
        }
    }

    private class FfmpegSeekMap(
        private val native: ExtractorNative,
        private val handle: Long,
        private val extractor: FfmpegExtractor,
    ) : SeekMap {
        // The handle is the demuxer's address. Once the extractor released it (or opened
        // another) nothing may be passed to the native layer with it: the calls answer as a
        // map that cannot seek.
        private fun isLive(): Boolean = extractor.handle == handle

        override fun isSeekable(): Boolean = synchronized(extractor.lock) { isLive() && native.demuxerIsSeekable(handle) }

        override fun getDurationUs(): Long = synchronized(extractor.lock) {
            if (isLive()) native.demuxerDurationUs(handle) else C.TIME_UNSET
        }

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = synchronized(extractor.lock) {
            if (!isLive()) return@synchronized SeekMap.SeekPoints(SeekPoint(/* timeUs= */ 0, /* position= */ 0))
            // This seeks the demuxer; the source is only repositioned by seek(), which Media3
            // calls next (on the loading thread).
            val position = native.demuxerSeek(handle, timeUs)
            if (position >= 0) return@synchronized SeekMap.SeekPoints(SeekPoint(timeUs, position))
            // The demuxer knows the target byte position but the reader cannot reach it from
            // where it is; ask Media3 to re-open the source there.
            val target = native.demuxerPendingSeekPosition(handle)
            if (target >= 0) {
                extractor.pendingSeekPosition.set(target)
                SeekMap.SeekPoints(SeekPoint(timeUs, target))
            } else {
                SeekMap.SeekPoints(SeekPoint(/* timeUs= */ 0, /* position= */ 0))
            }
        }
    }

    companion object {
        private const val PROBE_SIZE = 512 * 1024
        /** Samples are copied through one buffer that grows to the largest sample; this bounds it. */
        private const val MAX_SAMPLE_BYTES = 64 * 1024 * 1024

        /**
         * The Media3 track type a track of MIME type `mimeType` belongs to. VobSub
         * (`application/vobsub`) is a subtitle: [MimeTypes.isText] does not know it, so it is
         * named here — a track of [C.TRACK_TYPE_UNKNOWN] would never be selected for playback.
         */
        internal fun trackTypeForMimeType(mimeType: String): Int = when {
            MimeTypes.isVideo(mimeType) -> C.TRACK_TYPE_VIDEO
            MimeTypes.isAudio(mimeType) -> C.TRACK_TYPE_AUDIO
            MimeTypes.isText(mimeType) ||
                mimeType == MimeTypes.APPLICATION_SUBRIP ||
                mimeType == MimeTypes.APPLICATION_PGS ||
                mimeType == MimeTypes.APPLICATION_DVBSUBS ||
                mimeType == MimeTypes.APPLICATION_VOBSUB -> C.TRACK_TYPE_TEXT
            else -> C.TRACK_TYPE_UNKNOWN
        }

        private const val TRACK_INFO_SIZE = 17
        private const val DEFAULT_AUDIO_MAX_INPUT_SIZE = 1 shl 20

        /** Advance assumed for a packet that carries neither timestamps nor a duration (1/30 s). */
        private const val DEFAULT_SAMPLE_DURATION_US = 33_333L
        /** How long a subtitle event without a duration in the container is shown. */
        private const val DEFAULT_SUBTITLE_DURATION_US = 2_000_000L

        /**
         * The line Media3's SSA decoders expect before each event: `Dialogue: <start>,<end>,` with
         * the times relative to the sample's own time, so the start is always zero.
         */
        internal fun ssaDialoguePrefix(startUs: Long, endUs: Long): ByteArray =
            "Dialogue: ${ssaTimecode(startUs)},${ssaTimecode(endUs)},".toByteArray(Charsets.UTF_8)

        /** `h:mm:ss:cc` (centiseconds), the timecode form of SSA — and of Media3's Matroska extractor. */
        internal fun ssaTimecode(us: Long): String {
            val total = us / 10_000
            return java.lang.String.format(
                Locale.ROOT,
                "%d:%02d:%02d:%02d",
                total / 360_000,
                total / 6_000 % 60,
                total / 100 % 60,
                total % 100,
            )
        }

        /** Result of [readPacket] for a packet that belongs to no exposed track. */
        private const val PACKET_DROPPED = Int.MIN_VALUE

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
        private const val INDEX_PCM_ENCODING = 11
        private const val INDEX_COLOR_RANGE = 12
        private const val INDEX_COLOR_SPACE = 13
        private const val INDEX_COLOR_PRIMARIES = 14
        private const val INDEX_COLOR_TRANSFER = 15
        private const val INDEX_BLOCK_ALIGN = 16
    }
}
