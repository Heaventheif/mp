package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.ssa.SsaParser
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Keeps a complete ASS/SSA sidecar script as one sample. The sample is sent
 * to [FfmpegAssRenderer], which lets libass render only the frame at the
 * current playback time instead of rasterising every event up front.
 *
 * The script is read and parsed once. Every seek starts a new load of the
 * media period, and those loads re-emit the cached sample instead of reading
 * the file and running the text parser again.
 */
@UnstableApi
internal class AssFileExtractor(private val format: Format) : Extractor {
    private lateinit var track: TrackOutput
    private lateinit var output: ExtractorOutput
    private val script = ByteArrayOutputStream()
    private val buffer = ByteArray(BUFFER_SIZE)
    private var cachedScript: ByteArray? = null
    private var cachedDurationUs = C.TIME_UNSET
    private var seekMapPublished = false

    override fun sniff(input: ExtractorInput): Boolean = true

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_TEXT)
        track.format(format)
        output.endTracks()
        // The first load publishes a placeholder so the period can prepare
        // before the script has been read. Later loads already published the
        // real seek map, and publishing again would refresh the source info on
        // every seek.
        if (!seekMapPublished) {
            output.seekMap(IndexSeekMap(longArrayOf(0), longArrayOf(0), C.TIME_UNSET))
        }
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        cachedScript?.let { cached ->
            emit(cached, publishSeekMap = false)
            return Extractor.RESULT_END_OF_INPUT
        }
        if (input.length > MAX_SCRIPT_BYTES) throw IOException("ASS script exceeds 16 MiB")
        val remaining = MAX_SCRIPT_BYTES + 1 - script.size()
        val count = input.read(buffer, 0, minOf(buffer.size, remaining))
        if (count == C.RESULT_END_OF_INPUT) {
            val bytes = script.toByteArray()
            if (bytes.size > MAX_SCRIPT_BYTES) throw IOException("ASS script exceeds 16 MiB")
            cachedDurationUs = scriptDurationUs(bytes)
            cachedScript = bytes
            emit(bytes, publishSeekMap = true)
            return Extractor.RESULT_END_OF_INPUT
        }
        if (script.size() + count > MAX_SCRIPT_BYTES) throw IOException("ASS script exceeds 16 MiB")
        script.write(buffer, 0, count)
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        // A seek before the script was read completely restarts the read. A
        // cached script is kept and re-emitted by the next read.
        if (cachedScript == null) script.reset()
    }

    override fun release() {
        cachedScript = null
    }

    private fun emit(bytes: ByteArray, publishSeekMap: Boolean) {
        if (publishSeekMap && !seekMapPublished) {
            output.seekMap(IndexSeekMap(longArrayOf(0), longArrayOf(0), cachedDurationUs))
            seekMapPublished = true
        }
        track.sampleData(ParsableByteArray(bytes), bytes.size)
        track.sampleMetadata(0, C.BUFFER_FLAG_KEY_FRAME, bytes.size, 0, null)
    }

    /** Reads only the text cues to find the timeline duration; no bitmaps are made. */
    private fun scriptDurationUs(bytes: ByteArray): Long {
        if (bytes.isEmpty()) return 0L
        var endTimeUs = 0L
        runCatching {
            SsaParser().parse(bytes, 0, bytes.size, SubtitleParser.OutputOptions.allCues()) {
                if (it.endTimeUs > endTimeUs) endTimeUs = it.endTimeUs
            }
        }
        return endTimeUs
    }

    private companion object {
        const val BUFFER_SIZE = 8192
        const val MAX_SCRIPT_BYTES = 16 * 1024 * 1024
    }
}
