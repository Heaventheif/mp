package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Log
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Demuxes a container with the FFmpeg demuxers of the loaded pack and hands
 * the packets to Media3 as they are stored, so platform decoders and the
 * FFmpeg renderers of this library both play the tracks.
 *
 * [FfmpegExtractorsFactory] places it behind Media3's own extractors, so it
 * only receives the files none of them recognize (AIFF, CAF, ASF, NUT, raw
 * DTS, GSM, WavPack, TrueAudio, IVF, Y4M, MXF, raw H.264/H.265 and others).
 *
 * Media3 reads an [ExtractorInput] forwards only, while a demuxer reads an
 * index at the end of a file and then returns to the middle. The demuxer
 * position is tracked separately from the input position: re-reads come from
 * a byte cache, and when a byte is needed that is neither next in the input
 * nor cached, [read] returns `RESULT_SEEK` so Media3 reopens the input there.
 *
 * Streams whose codec this library cannot map are skipped. Embedded text
 * subtitles (SubRip, WebVTT, ASS/SSA, tx3g) and PGS are published for
 * Media3's subtitle parsers.
 */
@UnstableApi
class FfmpegExtractor(
    /**
     * File name used for format detection, for example `video.264`. Demuxers
     * without a probe function, such as raw PCM, rely on the extension.
     */
    private val fileName: String? = null,
    /**
     * FFmpeg demuxer to open the input with (`av_find_input_format`), or null
     * to probe the data. Raw PCM has no header: open it with `s16le` and
     * [formatOptions] `sample_rate` and `ch_layout`.
     */
    private val forcedFormat: String? = null,
    /** Demuxer options passed to `avformat_open_input`. */
    private val formatOptions: Map<String, String> = emptyMap(),
    /** Size of the byte cache for index and header re-reads. */
    private val maxCacheBytes: Long = FfmpegExtractorInput.DEFAULT_CACHE_BYTES,
) : Extractor {

    private enum class State { UNOPENED, OPEN, ENDED }

    private class PublishedTrack(val streamIndex: Int, val output: TrackOutput, val isAss: Boolean)

    private val cache = FfmpegByteCache(maxCacheBytes)
    private val io = FfmpegExtractorInput(cache)
    /** Whether the extractor opens a fixed demuxer instead of probing. */
    internal val isForcedFormat: Boolean get() = forcedFormat != null

    private var handle = 0L
    private var state = State.UNOPENED
    private var formatName: String? = forcedFormat
    private val tracks = ArrayList<PublishedTrack>()
    private var output: ExtractorOutput? = null
    private var pendingSeekTimeUs = C.TIME_UNSET
    private var seekable = true
    private var durationUs = C.TIME_UNSET
    private var latestPacketTimeUs = C.TIME_UNSET
    private var latestPacketDurationUs = 0L
    private var seekTrips = 0
    private var nativeIoFailed = false
    private var packetBuffer = ByteArray(INITIAL_PACKET_BUFFER_BYTES)

    override fun sniff(input: ExtractorInput): Boolean {
        if (!FfmpegLibrary.isAvailable()) return false
        if (forcedFormat != null) return true
        ensureHandle()
        io.attach(input)
        io.alignToInput()
        // The prober's reads come from the peek buffer, so sniffing consumes
        // nothing; Media3 resets the peek position after sniffing.
        io.peekMode = true
        try {
            val probed = FfmpegNative.nativeExtractorSniff(handle, io, fileName)
            if (probed == null) return false
            if (!acceptsProbedFormat(probed, fileName)) return false
            formatName = probed
            return true
        } finally {
            io.peekMode = false
        }
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val repositioned = io.attach(input)
        if (repositioned) io.alignToInput()
        // The native AVIO buffer holds bytes of the previous position when
        // Media3 repositioned the input, or an error state when the previous
        // call failed. Either way the demuxer starts again from the input.
        if (handle != 0L && state != State.UNOPENED && (repositioned || nativeIoFailed)) {
            FfmpegNative.nativeExtractorResetIo(handle, io)
        }
        nativeIoFailed = false
        try {
            return when (state) {
                State.UNOPENED -> open(seekPosition)
                State.OPEN -> if (pendingSeekTimeUs != C.TIME_UNSET) seek(seekPosition) else readPacket(seekPosition)
                State.ENDED -> Extractor.RESULT_END_OF_INPUT
            }
        } catch (e: IOException) {
            // FFmpeg's AVIO keeps the failed state; the next read starts
            // from a fresh AVIOContext at the input position.
            nativeIoFailed = true
            if (Thread.currentThread().isInterrupted) {
                // The loader released the load while FFmpeg was reading.
                throw InterruptedIOException("FFmpeg extractor was interrupted.")
            }
            // Let Media3 retry from where the input is instead of from the
            // start of the file.
            input.setRetryPosition(input.position, e)
            throw e
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        // The seek runs in the next read(), once the input is attached. A
        // stream that reached its end resumes after a seek.
        if (state == State.ENDED) state = State.OPEN
        pendingSeekTimeUs = timeUs
    }

    override fun release() {
        if (handle != 0L) {
            FfmpegNative.nativeExtractorRelease(handle)
            handle = 0L
        }
        io.detach()
        cache.clear()
        tracks.clear()
        output = null
        state = State.UNOPENED
    }

    // ------------------------------------------------------------------

    private fun ensureHandle() {
        if (handle == 0L) handle = FfmpegNative.nativeExtractorCreate()
    }

    /** Asks Media3 to reopen the input at [position]; bounded to end ping-pong. */
    private fun requestSeek(seekPosition: PositionHolder, position: Long): Int {
        if (++seekTrips > MAX_SEEK_TRIPS) {
            throw FfmpegExtractorException("FFmpeg needed more than $MAX_SEEK_TRIPS repositions of the input.")
        }
        seekPosition.position = position
        return Extractor.RESULT_SEEK
    }

    private fun open(seekPosition: PositionHolder): Int {
        if (!FfmpegLibrary.isAvailable()) throw FfmpegExtractorException("FFmpeg native library is not available.")
        ensureHandle()
        val options = formatOptions.flatMap { (key, value) -> listOf(key, value) }.toTypedArray()
        val result = FfmpegNative.nativeExtractorOpen(handle, io, formatName, fileName, options)
        if (result == RESULT_SEEK_NEEDED) return requestSeek(seekPosition, io.pendingSeekPosition)
        if (result != RESULT_OK) {
            throw FfmpegExtractorException(
                "FFmpeg could not open the input as ${formatName ?: "(probed)"}. The container may be damaged, " +
                    "or the selected pack has no demuxer for it.",
            )
        }
        seekTrips = 0
        publishTracks()
        state = State.OPEN
        // The first load starts at the beginning of the file. A start
        // position, or a reopen with a pending seek, is applied with a real seek.
        if (pendingSeekTimeUs > 0L && seekable) return seek(seekPosition)
        pendingSeekTimeUs = C.TIME_UNSET
        return Extractor.RESULT_CONTINUE
    }

    private fun publishTracks() {
        val extractorOutput = Util.castNonNull(output)
        tracks.clear()
        val count = FfmpegNative.nativeExtractorTrackCount(handle)
        for (index in 0 until count) {
            val fields = FfmpegNative.nativeExtractorTrackInfo(handle, index) ?: continue
            val extradata = FfmpegNative.nativeExtractorTrackExtradata(handle, index)
            val track = parseTrack(fields, extradata) ?: continue
            val trackOutput = extractorOutput.track(track.streamIndex, track.trackType)
            trackOutput.format(track.format)
            tracks.add(PublishedTrack(track.streamIndex, trackOutput, track.format.sampleMimeType == MimeTypes.TEXT_SSA))
        }
        extractorOutput.endTracks()
        durationUs = FfmpegNative.nativeExtractorDurationUs(handle).takeIf { it > 0 } ?: C.TIME_UNSET
        seekable = FfmpegNative.nativeExtractorIsSeekable(handle)
        publishSeekMap()
    }

    private fun publishSeekMap() {
        val extractorOutput = output ?: return
        val canSeek = seekable && durationUs != C.TIME_UNSET && io.lengthKnown
        extractorOutput.seekMap(if (canSeek) FfmpegSeekMap(durationUs) else SeekMap.Unseekable(durationUs))
    }

    private fun seek(seekPosition: PositionHolder): Int {
        val target = pendingSeekTimeUs
        val result = FfmpegNative.nativeExtractorSeek(handle, io, target)
        if (result == RESULT_SEEK_NEEDED) return requestSeek(seekPosition, io.pendingSeekPosition)
        if (result != RESULT_OK) {
            // The demuxer cannot seek (some raw streams do). Reopen from the
            // start and let Media3 drop the samples before the target.
            Log.w(TAG, "FFmpeg cannot seek this stream to ${target / 1000} ms; restarting from the beginning.")
            seekable = false
            publishSeekMap()
            FfmpegNative.nativeExtractorRelease(handle)
            handle = 0L
            tracks.clear()
            state = State.UNOPENED
            return requestSeek(seekPosition, 0L)
        }
        seekTrips = 0
        pendingSeekTimeUs = C.TIME_UNSET
        latestPacketTimeUs = C.TIME_UNSET
        return Extractor.RESULT_CONTINUE
    }

    private fun readPacket(seekPosition: PositionHolder): Int {
        while (true) {
            val result = FfmpegNative.nativeExtractorReadPacket(handle, io, packetBuffer)
                ?: throw FfmpegExtractorException("FFmpeg returned no packet.")
            when (result[STATUS].toInt()) {
                RESULT_OK -> {
                    seekTrips = 0
                    val streamIndex = result[STREAM_INDEX].toInt()
                    val track = tracks.firstOrNull { it.streamIndex == streamIndex } ?: return Extractor.RESULT_CONTINUE
                    deliver(track, result)
                    return Extractor.RESULT_CONTINUE
                }
                RESULT_SEEK_NEEDED -> return requestSeek(seekPosition, io.pendingSeekPosition)
                RESULT_END_OF_INPUT -> {
                    state = State.ENDED
                    publishDurationAtEnd()
                    return Extractor.RESULT_END_OF_INPUT
                }
                RESULT_BUFFER_TOO_SMALL -> packetBuffer = ByteArray(maxOf(result[SIZE].toInt(), packetBuffer.size * 2))
                else -> throw FfmpegExtractorException("FFmpeg could not read the next packet of the input.")
            }
        }
    }

    private fun deliver(track: PublishedTrack, result: LongArray) {
        var size = result[SIZE].toInt()
        val timeUs = maxOf(0L, result[TIME_US])
        val keyFrame = result[FLAGS].toInt() and 1 == 1
        var sample = packetBuffer
        if (track.isAss && !hasDialoguePrefix(size)) {
            // Matroska stores ASS events without the "Dialogue:" prefix that
            // Media3's SSA parser expects; the .ass demuxer keeps it.
            val prefixed = ByteArray(DIALOGUE_PREFIX.size + size)
            DIALOGUE_PREFIX.copyInto(prefixed)
            System.arraycopy(packetBuffer, 0, prefixed, DIALOGUE_PREFIX.size, size)
            sample = prefixed
            size = prefixed.size
        }
        val flags = if (keyFrame || track.isAss) C.BUFFER_FLAG_KEY_FRAME else 0
        track.output.sampleData(ParsableByteArray(sample, size), size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        track.output.sampleMetadata(timeUs, flags, size, 0, null)
        latestPacketTimeUs = maxOf(latestPacketTimeUs, timeUs)
        latestPacketDurationUs = maxOf(latestPacketDurationUs, result[DURATION_US])
    }

    private fun hasDialoguePrefix(size: Int): Boolean {
        if (size < DIALOGUE_PREFIX.size) return false
        for (i in DIALOGUE_PREFIX.indices) {
            if (packetBuffer[i] != DIALOGUE_PREFIX[i]) return false
        }
        return true
    }

    // Raw streams have no duration in their header. After the whole input was
    // read, the end of the last packet is the duration.
    private fun publishDurationAtEnd() {
        if (latestPacketTimeUs == C.TIME_UNSET) return
        val endUs = latestPacketTimeUs + maxOf(latestPacketDurationUs, 0L)
        if (durationUs != C.TIME_UNSET && endUs <= durationUs) return
        durationUs = endUs
        publishSeekMap()
    }

    private class Track(val streamIndex: Int, val trackType: Int, val format: Format)

    /**
     * Builds the Media3 track from the field list of the native side, or
     * returns null for a stream this library cannot publish. Layout of
     * [fields] (see `TrackToStrings` in extractor_core.cpp):
     * 0 streamIndex, 1 kind, 2 codecName, 3 width, 4 height, 5 sampleRate,
     * 6 channels, 7 bitRate, 8 profile, 9 level, 10 timeBaseNum, 11 timeBaseDen,
     * 12 durationUs, 13 language, 14 title, 15 rotation, 16 frameRateNum,
     * 17 frameRateDen, 18 sarNum, 19 sarDen, 20 colorPrimaries, 21 colorSpace,
     * 22 colorTransfer, 23 colorRange, 24 initialPadding, 25 disposition,
     * 26 channelLayout, 27 sampleFormat, 28 pixelFormat, 29 bitsPerCodedSample,
     * 30 codecTag, 31 encoderDelay, 32 encoderPadding.
     */
    private fun parseTrack(fields: Array<String>, extradata: ByteArray?): Track? {
        if (fields.size < FIELD_COUNT) return null
        val streamIndex = fields[0].toInt()
        val codecName = fields[2]
        val trackType: Int
        val mimeType: String
        when (fields[1]) {
            "video" -> {
                mimeType = FfmpegCodecMapping.videoMimeType(codecName) ?: return null
                trackType = C.TRACK_TYPE_VIDEO
            }
            "audio" -> {
                mimeType = FfmpegCodecMapping.audioMimeType(codecName)
                trackType = C.TRACK_TYPE_AUDIO
            }
            "subtitle" -> {
                mimeType = FfmpegCodecMapping.subtitleMimeType(codecName) ?: return null
                trackType = C.TRACK_TYPE_TEXT
            }
            else -> return null
        }
        val disposition = fields[25].toLongOrNull() ?: 0L
        var selectionFlags = 0
        if (disposition and AV_DISPOSITION_DEFAULT != 0L) selectionFlags = selectionFlags or C.SELECTION_FLAG_DEFAULT
        if (disposition and AV_DISPOSITION_FORCED != 0L) selectionFlags = selectionFlags or C.SELECTION_FLAG_FORCED
        val bitRate = fields[7].toLongOrNull() ?: 0L
        val builder = Format.Builder()
            .setId(streamIndex.toString())
            .setSampleMimeType(mimeType)
            .setLabel(fields[14].ifEmpty { null })
            .setSelectionFlags(selectionFlags)
            .setAverageBitrate(if (bitRate > 0 && bitRate <= Int.MAX_VALUE) bitRate.toInt() else Format.NO_VALUE)
        normalizeLanguage(fields[13])?.let { builder.setLanguage(it) }
        if (extradata != null && extradata.isNotEmpty()) builder.setInitializationData(listOf<ByteArray>(extradata))

        when (trackType) {
            C.TRACK_TYPE_VIDEO -> {
                val width = fields[3].toIntOrNull() ?: 0
                val height = fields[4].toIntOrNull() ?: 0
                if (width > 0 && height > 0) builder.setWidth(width).setHeight(height)
                val rateNum = fields[16].toLongOrNull() ?: 0L
                val rateDen = fields[17].toLongOrNull() ?: 0L
                if (rateNum > 0 && rateDen > 0) builder.setFrameRate((rateNum.toDouble() / rateDen).toFloat())
                builder.setRotationDegrees(fields[15].toIntOrNull() ?: 0)
                colorInfo(fields)?.let { builder.setColorInfo(it) }
                builder.setMaxInputSize(maxInputSize(bitRate, isVideo = true))
                if (mimeType == MimeTypes.VIDEO_H264) h264Codecs(extradata)?.let { builder.setCodecs(it) }
            }
            C.TRACK_TYPE_AUDIO -> {
                val channels = fields[6].toIntOrNull() ?: 0
                val sampleRate = fields[5].toIntOrNull() ?: 0
                if (channels > 0) builder.setChannelCount(channels)
                if (sampleRate > 0) builder.setSampleRate(sampleRate)
                val pcmEncoding = FfmpegCodecMapping.pcmEncoding(codecName)
                if (pcmEncoding != C.ENCODING_INVALID) builder.setPcmEncoding(pcmEncoding)
                // Samples to drop at both ends of the stream: a skip-samples
                // side data on the first packet, else the pre-skip of Opus.
                val delay = fields[31].toLongOrNull() ?: 0L
                val padding = fields[32].toLongOrNull() ?: 0L
                val initialPadding = fields[24].toLongOrNull() ?: 0L
                if (delay in 1..MAX_TRIM_SAMPLES) builder.setEncoderDelay(delay.toInt())
                if (padding in 1..MAX_TRIM_SAMPLES) builder.setEncoderPadding(padding.toInt())
                if (delay == 0L && initialPadding in 1..MAX_TRIM_SAMPLES) builder.setEncoderDelay(initialPadding.toInt())
                builder.setMaxInputSize(maxInputSize(bitRate, isVideo = false))
            }
            else -> builder.setMaxInputSize(SUBTITLE_MAX_INPUT_BYTES)
        }
        return Track(streamIndex, trackType, builder.build())
    }

    /**
     * Color information from libavcodec's enums. Media3 only describes the
     * matrix, transfer and range; the primaries are left out like Media3's
     * own extractors do.
     */
    private fun colorInfo(fields: Array<String>): ColorInfo? {
        val colorSpace = when (fields[21].toIntOrNull()) {
            1, 5, 6 -> C.COLOR_SPACE_BT709
            // AVCOL_SPC_BT2020_NCL (9) and CL (10)
            9, 10 -> C.COLOR_SPACE_BT2020
            else -> Format.NO_VALUE
        }
        val colorTransfer = when (fields[22].toIntOrNull()) {
            // AVCOL_TRC_BT709 (1), BT2020-10 (14): SDR
            1, 14 -> C.COLOR_TRANSFER_SDR
            // AVCOL_TRC_SMPTE2084 (16), ARIB_STD_B67 (18)
            16 -> C.COLOR_TRANSFER_ST2084
            18 -> C.COLOR_TRANSFER_HLG
            else -> Format.NO_VALUE
        }
        val colorRange = when (fields[23].toIntOrNull()) {
            1 -> C.COLOR_RANGE_FULL
            2 -> C.COLOR_RANGE_LIMITED
            else -> Format.NO_VALUE
        }
        if (colorSpace == Format.NO_VALUE && colorTransfer == Format.NO_VALUE && colorRange == Format.NO_VALUE) return null
        return ColorInfo.Builder().setColorSpace(colorSpace).setColorTransfer(colorTransfer).setColorRange(colorRange).build()
    }

    /** RFC 6381 codecs string for an AVCC header, which starts with profile, compatibility and level. */
    private fun h264Codecs(extradata: ByteArray?): String? {
        if (extradata == null || extradata.size < 4 || extradata[0].toInt() != 1) return null
        fun hex(byte: Byte): String = (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        return "avc1.${hex(extradata[1])}${hex(extradata[2])}${hex(extradata[3])}"
    }

    // About 60 ms of video or 100 ms of audio at the average bit rate. The
    // renderers grow their input buffers for larger samples.
    private fun maxInputSize(bitRate: Long, isVideo: Boolean): Int {
        val minimum = if (isVideo) MIN_VIDEO_INPUT_BYTES else MIN_AUDIO_INPUT_BYTES
        val estimate = if (isVideo) bitRate / 16 else bitRate / 80
        return (maxOf(minimum, estimate).coerceAtMost(MAX_INPUT_BYTES)).toInt()
    }

    private fun normalizeLanguage(language: String): String? =
        if (language.isEmpty() || language == "und" || language.length > 7) null else language

    private class FfmpegSeekMap(private val durationUs: Long) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = durationUs
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints =
            // FFmpeg seeks by timestamp from wherever the input is, so the
            // byte position of Media3's data source can stay at the start.
            SeekMap.SeekPoints(SeekPoint(timeUs.coerceIn(0L, durationUs), 0L))
    }

    internal companion object {
        /**
         * A JPEG (or PNG, GIF...) byte stream is video only when the file is
         * named as MJPEG video; otherwise it is a still image and Media3's
         * image extractors, which come after this one, keep it.
         */
        fun acceptsProbedFormat(probed: String, fileName: String?): Boolean {
            if (probed !in STILL_IMAGE_FORMATS) return true
            val extension = fileName?.substringAfterLast('.', "")?.lowercase()
            return extension in MJPEG_EXTENSIONS && probed in MJPEG_FORMATS
        }

        /** Demuxers an MJPEG video file probes as. */
        val MJPEG_FORMATS = setOf("jpeg_pipe", "mjpeg", "image2pipe")

        /** Demuxers that read single images or image sequences. */
        val STILL_IMAGE_FORMATS = setOf(
            "image2", "image2pipe", "jpeg_pipe", "png_pipe", "gif", "webp_pipe", "bmp_pipe",
            "tiff_pipe", "jpegxl_pipe", "apng", "svg", "ico", "qoi", "xbm",
        )
        /** Extensions naming an MJPEG video file. */
        val MJPEG_EXTENSIONS = setOf("mjpg", "mjpeg")

        const val TAG = "FfmpegExtractor"
        const val FIELD_COUNT = 33
        const val STATUS = 0
        const val SIZE = 1
        const val TIME_US = 2
        const val STREAM_INDEX = 3
        const val FLAGS = 4
        const val DURATION_US = 5
        const val RESULT_OK = 0
        const val RESULT_SEEK_NEEDED = 1
        const val RESULT_END_OF_INPUT = 2
        const val RESULT_BUFFER_TOO_SMALL = 3
        const val MAX_SEEK_TRIPS = 64
        const val INITIAL_PACKET_BUFFER_BYTES = 256 * 1024
        const val MAX_INPUT_BYTES = 16L * 1024 * 1024
        const val MIN_VIDEO_INPUT_BYTES = 256 * 1024L
        const val MIN_AUDIO_INPUT_BYTES = 32 * 1024L
        const val SUBTITLE_MAX_INPUT_BYTES = 1024 * 1024
        const val MAX_TRIM_SAMPLES = 1_000_000L
        // AV_DISPOSITION_DEFAULT and AV_DISPOSITION_FORCED of libavformat.
        const val AV_DISPOSITION_DEFAULT = 1L
        const val AV_DISPOSITION_FORCED = 1L shl 1
        val DIALOGUE_PREFIX = "Dialogue: ".toByteArray(Charsets.UTF_8)
    }
}

/** Thrown when FFmpeg rejects the input or fails while reading it. */
@UnstableApi
class FfmpegExtractorException @JvmOverloads constructor(message: String, cause: Throwable? = null) : IOException(message, cause)
