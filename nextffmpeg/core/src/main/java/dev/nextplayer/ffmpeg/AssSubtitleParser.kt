package dev.nextplayer.ffmpeg

import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * ASS/SSA parser that uses libass to rasterise styled events into Media3
 * bitmap [Cue]s. Media3's stock `SubtitleView` and `TextRenderer` draw these
 * cues without a custom renderer or overlay.
 *
 * Two input shapes are supported:
 *  - Embedded tracks (Matroska) with a format line and style header in
 *    `Format.initializationData`; each sample is one event, rendered on its
 *    own and shifted to the sample time by Media3. Overlapping embedded
 *    events are drawn by Media3 as separate bitmap cues.
 *  - Complete scripts (sidecar `.ass` / `.ssa` files); every event boundary
 *    becomes a composite bitmap cue.
 *
 * Animations are sampled at the middle of each event span. Static styling,
 * positions, outlines, shadows, fonts and overlapping lines use libass layout.
 */
@UnstableApi
internal class AssSubtitleParser(
    private val format: Format,
    private val fontPaths: List<String>,
) : SubtitleParser {

    private val embedded: Boolean = format.initializationData.size >= 2
    private val header: ByteArray = if (embedded) format.initializationData[1] else ByteArray(0)
    private val fonts: Array<ByteArray> = collectFonts(format)

    private var handle: Long = 0L
    private var lease: NativeHandleLease? = null
    private val canvasWidth = if (format.width > 0) format.width else CANVAS_WIDTH
    private val canvasHeight = if (format.height > 0) format.height else CANVAS_HEIGHT

    override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE

    @Synchronized
    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        if (length <= 0) return
        // Same limit as AssFileExtractor. The native side would reject a larger
        // script, but only after it has been copied twice on the Java side.
        if (length > MAX_SCRIPT_BYTES) {
            Log.w(TAG, "ASS script of $length bytes exceeds the $MAX_SCRIPT_BYTES byte limit; ignored")
            return
        }
        val bytes = normalizeText(data.copyOfRange(offset, offset + length))
        if (!ensureHandle()) return
        if (embedded) {
            parseDialogueSamples(bytes, output)
        } else {
            parseCompleteScript(bytes, outputOptions, output)
        }
    }

    /**
     * Clears rendered events but keeps the native library with its loaded
     * fonts. Recreating it would read up to 64 MB of system fonts again on
     * every seek.
     */
    @Synchronized
    override fun reset() {
        if (handle != 0L) FfmpegAssNative.nativeAssFlushEvents(handle)
    }

    private fun ensureHandle(): Boolean {
        if (handle != 0L) return true
        if (!FfmpegAss.isAvailable()) return false
        handle = FfmpegAssNative.nativeAssCreate(header, fonts, fontPaths.toTypedArray())
        if (handle != 0L) {
            lease = NativeHandleReaper.register(this, handle, FfmpegAssNative::nativeAssRelease)
        }
        return handle != 0L
    }

    /** Releases the native context when the parser is no longer in use. */
    @Synchronized
    fun release() {
        lease?.release()
        lease = null
        handle = 0L
    }

    private fun parseCompleteScript(
        script: ByteArray,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        if (!FfmpegAssNative.nativeAssLoadScript(handle, script)) return

        val eventTimes = FfmpegAssNative.nativeAssGetEventTimes(handle)
        if (eventTimes.size < 2) return
        val boundaries = ArrayList<Long>(eventTimes.size)
        var i = 0
        while (i + 1 < eventTimes.size) {
            val start = eventTimes[i]
            val duration = eventTimes[i + 1]
            if (duration > 0) {
                boundaries.add(start)
                boundaries.add(start + duration)
            }
            i += 2
        }
        if (boundaries.size < 2) return
        boundaries.sort()

        var index = 0
        while (index + 1 < boundaries.size) {
            val startMs = boundaries[index]
            val endMs = boundaries[index + 1]
            index++
            if (endMs <= startMs) continue
            val startUs = startMs * 1000L
            val durationUs = (endMs - startMs) * 1000L
            if (startUs + durationUs < outputOptions.startTimeUs && !outputOptions.outputAllCues) continue
            val bitmap = render(startMs + (endMs - startMs) / 2)
            if (bitmap != null) {
                output.accept(CuesWithTiming(listOf(bitmap.cue), startUs, durationUs))
            }
        }
    }

    private fun parseDialogueSamples(
        data: ByteArray,
        output: Consumer<CuesWithTiming>,
    ) {
        var lineStart = 0
        for (lineEnd in 0..data.size) {
            if (lineEnd != data.size && data[lineEnd] != '\n'.code.toByte()) continue
            var start = lineStart
            var end = lineEnd
            while (start < end && data[start] == '\r'.code.toByte()) start++ // tolerate CR-only prefixes
            while (end > start && data[end - 1] == '\r'.code.toByte()) end--
            lineStart = lineEnd + 1
            if (end - start < DIALOGUE_PREFIX.length) continue

            val lineBytes = data.copyOfRange(start, end)
            val line = String(lineBytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
            if (!line.startsWith(DIALOGUE_PREFIX, ignoreCase = true)) continue
            // Media3 gives embedded samples as
            // "Dialogue: <start>,<end>,<raw Matroska event fields>". libass wants
            // only the raw fields (ReadOrder, Layer, Style, Name, margins,
            // Effect, Text) and gets the times as separate arguments.
            val fields = line.substring(DIALOGUE_PREFIX.length).split(",", limit = 3)
            if (fields.size < 3) continue
            val startMs = parseTimeMs(fields[0]) ?: continue
            val endMs = parseTimeMs(fields[1]) ?: continue
            val durationMs = endMs - startMs
            val startUs = startMs * 1000L
            val durationUs = durationMs * 1000L
            if (durationMs <= 0) continue
            // Embedded Matroska samples carry times relative to their own sample
            // start. Media3 adds the sample time after parsing, so comparing
            // these relative times with the absolute output start time would
            // drop every cue after a seek.

            val payload = fields[2].toByteArray(StandardCharsets.UTF_8)
            if (!FfmpegAssNative.nativeAssProcessChunk(handle, payload, startMs, durationMs)) {
                FfmpegAssNative.nativeAssFlushEvents(handle)
                continue
            }
            // Each embedded sample carries one event relative to its own start.
            // Flush after rendering so earlier samples do not overlap this one.
            val bitmap = render(startMs + durationMs / 2)
            FfmpegAssNative.nativeAssFlushEvents(handle)
            if (bitmap != null) {
                output.accept(CuesWithTiming(listOf(bitmap.cue), startUs, durationUs))
            }
        }
    }

    private fun render(timeMs: Long): RenderedCue? {
        val bounds = IntArray(6)
        val bitmap = FfmpegAssNative.nativeAssRender(handle, timeMs, canvasWidth, canvasHeight, bounds) ?: return null
        return RenderedCue(assBitmapCue(bitmap, bounds))
    }

    private fun parseTimeMs(value: String): Long? {
        val match = TIMECODE.matchEntire(value.trim()) ?: return null
        val hours = match.groupValues[1].ifEmpty { "0" }.toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val fraction = match.groupValues[4]
        val millis = (fraction + "000").substring(0, 3).toLongOrNull() ?: return null
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + millis
    }

    /** Converts UTF-16 scripts with BOM to UTF-8, which libass expects. */
    private fun normalizeText(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val charset: Charset? = when {
                b0 == 0xFF && b1 == 0xFE -> StandardCharsets.UTF_16LE
                b0 == 0xFE && b1 == 0xFF -> StandardCharsets.UTF_16BE
                else -> null
            }
            if (charset != null) return String(bytes, charset).toByteArray(StandardCharsets.UTF_8)
        }
        return bytes
    }

    private fun collectFonts(format: Format): Array<ByteArray> {
        val metadata = format.metadata ?: return emptyArray()
        val result = ArrayList<ByteArray>()
        for (i in 0 until metadata.length()) {
            val entry = metadata[i]
            if (entry is BinaryFrame && entry.id in FONT_METADATA_IDS) {
                result.add(entry.data)
            }
        }
        return result.toTypedArray()
    }

    private class RenderedCue(val cue: Cue)

    private companion object {
        const val TAG = "AssSubtitleParser"
        const val CANVAS_WIDTH = 1280
        const val CANVAS_HEIGHT = 720
        const val MAX_SCRIPT_BYTES = 16 * 1024 * 1024
        const val DIALOGUE_PREFIX = "Dialogue:"
        val TIMECODE = Regex("""(?:(\d+):)?(\d+):(\d+)[:.](\d+)""")
        val FONT_METADATA_IDS = setOf(
            "nextffmpeg/matroska-font",
            "matroska-font",
            "androidx.media3.extractor.text.ssa.font",
        )
    }
}
