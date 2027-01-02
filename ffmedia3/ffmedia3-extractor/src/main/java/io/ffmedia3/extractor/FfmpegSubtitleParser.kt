package io.ffmedia3.extractor

import android.graphics.Bitmap
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import io.ffmedia3.extractor.internal.ExtractorNative

/**
 * The bitmap subtitles of DivX files (FFmpeg's `xsub`). Media3 has no MIME type for them and no
 * parser; [FfmpegSubtitleParserFactory] decodes them with FFmpeg.
 */
@UnstableApi
const val MIME_TEXT_XSUB: String = "text/x-xsub"

/**
 * A [SubtitleParser] for the bitmap subtitles FFmpeg decodes: DivX (XSUB) always, and VobSub
 * when the track carries no palette (Media3's own VobSub parser needs the palette of an index
 * file and shows nothing without one; FFmpeg's decoder uses a stand-in palette) or when asked
 * for. Media3 itself parses PGS, DVB and VobSub with a palette.
 *
 * The subtitles are parsed while the file is read, into cues ([CuesWithTiming]) that a Media3
 * text renderer shows as it shows any bitmap subtitle. Formats FFmpeg does not handle here are left to [delegate].
 *
 * Use the factory wherever Media3 asks for one: `FfmpegExtractorsFactory.setSubtitleParserFactory`
 * and `DefaultMediaSourceFactory.setSubtitleParserFactory`.
 */
@UnstableApi
class FfmpegSubtitleParserFactory
@JvmOverloads
constructor(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
    private val decodeVobsubWithFfmpeg: Boolean = false,
) : SubtitleParser.Factory {
    // The subtitle decoders this build has; null when the native library did not load, in which
    // case everything is left to the delegate.
    private val decoders: Set<String>? = FfmpegExtractors.native()?.availableSubtitleDecoders()?.toSet()

    override fun supportsFormat(format: Format): Boolean = ffmpegDecoderFor(format) != null || delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int =
        if (ffmpegDecoderFor(format) != null) Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
        else delegate.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        val native = FfmpegExtractors.native()
        val decoderName = ffmpegDecoderFor(format)
        return if (native != null && decoderName != null) {
            FfmpegSubtitleParser(native, decoderName, format.initializationData.firstOrNull(), format.width, format.height)
        } else {
            delegate.create(format)
        }
    }

    /** The FFmpeg decoder that parses [format] here, or null when the format is the delegate's. */
    private fun ffmpegDecoderFor(format: Format): String? {
        val decoders = decoders ?: return null
        val name =
            decoderNameFor(format.sampleMimeType, format.initializationData.isNotEmpty(), decodeVobsubWithFfmpeg)
                ?: return null
        return name.takeIf { it in decoders }
    }

    internal companion object {
        /**
         * The FFmpeg decoder that decodes a subtitle of [mimeType] here. VobSub is Media3's unless
         * its track has no index data ([hasInitializationData] is false) or FFmpeg is asked for
         * ([decodeVobsubWithFfmpeg]).
         */
        fun decoderNameFor(mimeType: String?, hasInitializationData: Boolean, decodeVobsubWithFfmpeg: Boolean): String? =
            when (mimeType) {
                MIME_TEXT_XSUB -> "xsub"
                MimeTypes.APPLICATION_VOBSUB -> if (decodeVobsubWithFfmpeg || !hasInitializationData) "dvdsub" else null
                else -> null
            }
    }
}

/**
 * Parses one track of bitmap subtitles with an FFmpeg decoder (see [FfmpegSubtitleParserFactory]).
 * A decoder is opened for each packet; subtitle streams carry few, and nothing is left behind
 * when the track is dropped.
 */
@UnstableApi
internal class FfmpegSubtitleParser(
    private val native: ExtractorNative,
    private val decoderName: String,
    initializationData: ByteArray?,
    frameWidth: Int,
    frameHeight: Int,
) : SubtitleParser {
    private val extradata: ByteArray? = initializationData?.copyOf()
    private val frameWidth: Int = frameWidth.coerceAtLeast(0)
    private val frameHeight: Int = frameHeight.coerceAtLeast(0)

    /** Every group says all that is on screen from its time, so a later one replaces the one before. */
    override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        val cuesHandle = native.subtitleDecode(decoderName, extradata, frameWidth, frameHeight, data, offset, length)
        if (cuesHandle == 0L) return // a damaged packet shows nothing
        try {
            val info = LongArray(CUE_INFO_SIZE)
            val count = native.subtitleCueCount(cuesHandle)
            val cues = ArrayList<TimedCue>(count)
            for (index in 0 until count) {
                native.subtitleCueInfo(cuesHandle, index, info)
                val width = info[INDEX_WIDTH].toInt()
                val height = info[INDEX_HEIGHT].toInt()
                val pixels = native.subtitleCuePixels(cuesHandle, index)
                if (width <= 0 || height <= 0 || pixels.size != width * height) continue
                cues += TimedCue(
                    startUs = info[INDEX_START],
                    endUs = if (info[INDEX_DURATION] >= 0) info[INDEX_START] + info[INDEX_DURATION] else -1L,
                    cue = bitmapCue(pixels, width, height, info, info[INDEX_CANVAS_WIDTH].toInt(), info[INDEX_CANVAS_HEIGHT].toInt()),
                )
            }
            for (cuesWithTiming in inOutputOrder(assemble(cues), outputOptions)) output.accept(cuesWithTiming)
        } finally {
            native.subtitleCuesRelease(cuesHandle)
        }
    }

    internal companion object {
        /** The frame pictures are placed in when neither the track nor the stream says (PAL DVD). */
        const val DEFAULT_CANVAS_WIDTH = 720
        const val DEFAULT_CANVAS_HEIGHT = 576

        private const val CUE_INFO_SIZE = 8
        private const val INDEX_START = 0
        private const val INDEX_DURATION = 1
        private const val INDEX_X = 2
        private const val INDEX_Y = 3
        private const val INDEX_WIDTH = 4
        private const val INDEX_HEIGHT = 5
        private const val INDEX_CANVAS_WIDTH = 6
        private const val INDEX_CANVAS_HEIGHT = 7

        private fun bitmapCue(pixels: IntArray, width: Int, height: Int, info: LongArray, canvasWidth: Int, canvasHeight: Int): Cue {
            val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            val place = bitmapGeometry(info[INDEX_X].toInt(), info[INDEX_Y].toInt(), width, height, canvasWidth, canvasHeight)
            return Cue.Builder()
                .setBitmap(bitmap)
                .setPosition(place.position)
                .setPositionAnchor(Cue.ANCHOR_TYPE_START)
                .setLine(place.line, Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(Cue.ANCHOR_TYPE_START)
                .setSize(place.size)
                .setBitmapHeight(place.bitmapHeight)
                .build()
        }
    }
}

/** One picture of a decoded packet and when it is shown; [endUs] is negative when it is never ended. */
internal class TimedCue(val startUs: Long, val endUs: Long, val cue: Cue)

/** A picture's place in the frame, as the fractions of it that a [Cue] is made of. */
internal class BitmapPlace(val position: Float, val line: Float, val size: Float, val bitmapHeight: Float)

/**
 * The place of a picture `width` x `height` pixels at (`x`, `y`) in a frame of `canvasWidth` x
 * `canvasHeight` pixels. A frame of unknown size is taken to be a PAL DVD frame.
 */
internal fun bitmapGeometry(x: Int, y: Int, width: Int, height: Int, canvasWidth: Int, canvasHeight: Int): BitmapPlace {
    val frameWidth = (if (canvasWidth > 0) canvasWidth else FfmpegSubtitleParser.DEFAULT_CANVAS_WIDTH).toFloat()
    val frameHeight = (if (canvasHeight > 0) canvasHeight else FfmpegSubtitleParser.DEFAULT_CANVAS_HEIGHT).toFloat()
    return BitmapPlace(x / frameWidth, y / frameHeight, width / frameWidth, height / frameHeight)
}

/**
 * Groups the pictures of one packet by the time they start, in time order. A group lasts until
 * its last picture ends; when the stream never ends them the duration is [C.TIME_UNSET] and the
 * next group replaces them.
 */
internal fun assemble(cues: List<TimedCue>): List<CuesWithTiming> {
    val sorted = cues.sortedBy { it.startUs }
    val groups = ArrayList<CuesWithTiming>()
    var index = 0
    while (index < sorted.size) {
        val startUs = sorted[index].startUs
        val shown = ArrayList<Cue>()
        var endUs = -1L
        while (index < sorted.size && sorted[index].startUs == startUs) {
            shown += sorted[index].cue
            if (sorted[index].endUs > endUs) endUs = sorted[index].endUs
            index++
        }
        groups += CuesWithTiming(shown, startUs, if (endUs >= startUs) endUs - startUs else C.TIME_UNSET)
    }
    return groups
}

/**
 * The groups in the order [options] asks for: all of them, in time order, or those from
 * `startTimeUs` on first (a seek lands there) followed by the earlier ones.
 */
internal fun inOutputOrder(groups: List<CuesWithTiming>, options: SubtitleParser.OutputOptions): List<CuesWithTiming> {
    if (options.outputAllCues) return groups
    return groups.filter { it.startTimeUs >= options.startTimeUs } + groups.filter { it.startTimeUs < options.startTimeUs }
}
