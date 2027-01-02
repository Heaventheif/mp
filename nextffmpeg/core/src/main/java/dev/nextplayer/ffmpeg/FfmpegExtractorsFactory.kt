package dev.nextplayer.ffmpeg

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.DataReader
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.avif.AvifExtractor
import androidx.media3.extractor.bmp.BmpExtractor
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.heif.HeifExtractor
import androidx.media3.extractor.jpeg.JpegExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.png.PngExtractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.ts.PsExtractor
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.webp.WebpExtractor
import java.io.IOException

/**
 * Media3's extractors followed by the FFmpeg extractor.
 *
 * Media3 handles the common containers itself; FFmpeg only fills what Media3
 * lacks (see `native/media3_coverage.conf`, the table this order implements):
 *
 * - A file that none of Media3's extractors recognizes reaches
 *   [FfmpegExtractor]: ASF/WMV, AIFF, CAF, AU, VOC, RealMedia, NUT, MXF, raw
 *   H.264/H.265/MPEG video, TrueAudio, WavPack and the other containers
 *   Media3 has no extractor for.
 * - For the containers where Media3 knows the file but not every codec that
 *   can live in it (Matroska, AVI, FLV, WAV), the Media3 extractor's result is
 *   verified during sniffing: when it fails to read the file or names a track
 *   with an unknown type (`x-unknown`), FFmpeg reads the file instead. Media3
 *   keeps every file it can play: the common combinations never reach FFmpeg.
 * - Still-image extractors come after FFmpeg, so an MJPEG video file (`.mjpg`)
 *   is played as video and not shown as one JPEG image.
 * - MPEG-PS is tried before MP3, so an MPEG program stream keeps its video
 *   track also when the Uri carries no `.mpg` extension (content Uris often
 *   do not).
 *
 * Sniffing is also made safe: a Media3 extractor that throws on damaged data
 * (raw H.264 and H.265 made a probe fail with "Top bit not zero") counts as
 * not recognizing the file, so the FFmpeg fallback still gets its turn
 * instead of the load failing.
 *
 * ```kotlin
 * val mediaSourceFactory = DefaultMediaSourceFactory(
 *     context, FfmpegExtractorsFactory())
 * ```
 *
 * [FfmpegMediaSourceFactory] installs it by default. Without an FFmpeg pack
 * (`FfmpegLibrary.isAvailable()` is false) only Media3's extractors are used
 * and nothing is verified.
 */
@UnstableApi
class FfmpegExtractorsFactory(
    /** Media3's extractors, tried first. */
    private val media3Extractors: ExtractorsFactory = DefaultExtractorsFactory(),
    /**
     * The FFmpeg fallback, or null to disable it. Unless it was created for a
     * forced format, the factory builds one per `createExtractors` call with
     * the file name of the URI, which helps formats without a probe function.
     */
    private val ffmpegExtractor: FfmpegExtractor? = FfmpegExtractor(),
    /** Whether a pack with FFmpeg libraries is loaded; tests replace it. */
    private val nativeAvailable: () -> Boolean = { FfmpegLibrary.isAvailable() },
    /**
     * File extensions whose Media3 extraction is verified before it is
     * accepted (see the class comment). Empty disables the verification.
     */
    private val verifiedExtensions: Set<String> = VERIFIED_EXTENSIONS,
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> {
        val media3 = arrange(media3Extractors.createExtractors().toList(), null)
        return withFallback(media3, fileName = null)
    }

    @OptIn(UnstableApi::class)
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val fileName = fileNameOf(uri)
        val extractors = media3Extractors.createExtractors(uri, responseHeaders).toList()
        val media3 = arrange(extractors, extensionOf(fileName))
        return withFallback(media3, fileName = fileName)
    }

    /**
     * Media3's extractors in the serving order, each wrapped for sniffing.
     * A second list from the same factory provides fresh instances for the
     * verification trial; Media3's factory builds the same order for the same
     * arguments, so both lists pair up by index.
     */
    private fun arrange(extractors: List<Extractor>, extension: String?): List<Extractor> {
        val trials = if (extension in verifiedExtensions) media3Extractors.createExtractors().toList() else emptyList()
        val images = ArrayList<Extractor>()
        val arranged = ArrayList<Extractor>()
        for ((index, extractor) in extractors.withIndex()) {
            if (isStillImage(extractor)) {
                images += extractor
            } else {
                val safe = SafeSniffExtractor(extractor)
                arranged += if (index < trials.size) VerifiedExtractor(safe, trials[index]) else safe
            }
        }
        // MPEG program streams start with a pack header that MP3 sniffs past;
        // trying PS first keeps their video track.
        val psIndex = arranged.indexOfFirst { it is PsExtractor || it.underlyingImplementation is PsExtractor }
        if (psIndex > 0) {
            val mp3Index = arranged.indexOfFirst { it is Mp3Extractor || it.underlyingImplementation is Mp3Extractor }
            if (mp3Index in 0 until psIndex) {
                val ps = arranged.removeAt(psIndex)
                arranged.add(mp3Index, ps)
            }
        }
        arranged += images.map { SafeSniffExtractor(it) }
        return arranged
    }

    private fun withFallback(media3: List<Extractor>, fileName: String?): Array<Extractor> {
        val fallback = ffmpegExtractor
        if (fallback == null || !nativeAvailable()) return media3.toTypedArray()
        // An extractor for a forced format probes nothing and claims every
        // input; it needs no file name and is shared.
        val extractor = if (fallback.isForcedFormat) fallback else FfmpegExtractor(fileName = fileName)
        val images = media3.filter { isStillImage(it) }
        val leading = media3.filterNot { isStillImage(it) }
        return (leading + extractor + images).toTypedArray()
    }

    /**
     * An extractors factory that opens headerless little-endian 16-bit PCM
     * (`s16le`) with the given shape. Such files have nothing to probe, so the
     * FFmpeg extractor must be told the format; it then claims every input.
     */
    @JvmOverloads
    fun withRawPcm(sampleRate: Int = 48_000, channelCount: Int = 2): FfmpegExtractorsFactory {
        val layout = when (channelCount) {
            1 -> "mono"
            2 -> "stereo"
            else -> "$channelCount channels"
        }
        val options = mapOf("sample_rate" to sampleRate.toString(), "ch_layout" to layout)
        return FfmpegExtractorsFactory(media3Extractors, FfmpegExtractor(forcedFormat = "s16le", formatOptions = options))
    }

    private fun fileNameOf(uri: Uri): String? = uri.lastPathSegment ?: uri.path?.substringAfterLast('/')

    @OptIn(UnstableApi::class)
    private fun isStillImage(extractor: Extractor): Boolean {
        val real = extractor.underlyingImplementation
        return real is JpegExtractor || real is PngExtractor || real is WebpExtractor ||
            real is BmpExtractor || real is HeifExtractor || real is AvifExtractor
    }

    private companion object {
        const val TAG = "FfmpegExtractorsFactory"

        fun extensionOf(fileName: String?): String? =
            fileName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 5 }

        /**
         * Containers Media3 reads but whose codec range it does not cover.
         * `native/media3_coverage.conf` lists the samples behind each.
         */
        val VERIFIED_EXTENSIONS: Set<String> = setOf("mkv", "mka", "mks", "avi", "flv", "wav")
    }
}

/**
 * A Media3 extractor for a container with codecs Media3 cannot handle.
 * Sniffing runs the extractor once on a copy of the input: when it fails or
 * names a track with a type no renderer can decode, the file is reported as
 * not recognized and the FFmpeg extractor reads it instead.
 *
 * The copy only peeks, so the input Media3 hands to the real extraction is
 * untouched; the trial uses a second instance of the same extractor.
 */
@UnstableApi
internal class VerifiedExtractor(
    private val delegate: Extractor,
    private val trialInstance: Extractor,
) : Extractor {

    @OptIn(UnstableApi::class)
    override fun sniff(input: ExtractorInput): Boolean {
        if (!delegate.sniff(input)) return false
        input.resetPeekPosition()
        val output = TrialOutput()
        val trialInput = PeekingInput(input)
        var verdict = Verdict.KEEP
        try {
            trialInstance.init(output)
            val holder = PositionHolder()
            while (output.tracks.isEmpty() || !output.ended) {
                val result = trialInstance.read(trialInput, holder)
                if (result == Extractor.RESULT_SEEK) return true // needs a real input: trust Media3
                if (result == Extractor.RESULT_END_OF_INPUT) break
            }
            if (output.ended && (output.tracks.isEmpty() || output.tracks.any { isUnknown(it) })) verdict = Verdict.HAND_OVER
        } catch (e: IOException) {
            verdict = Verdict.HAND_OVER
        } catch (e: RuntimeException) {
            verdict = Verdict.HAND_OVER
        }
        if (verdict == Verdict.HAND_OVER) {
            android.util.Log.i(
                TAG,
                "${delegate.underlyingImplementation.javaClass.simpleName} cannot read this file " +
                    "(${output.tracks.joinToString()}; ${output.error}); handing it to FFmpeg."
            )
            return false
        }
        return true
    }

    override fun init(output: ExtractorOutput) = delegate.init(output)

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

    override fun release() = delegate.release()

    @OptIn(UnstableApi::class)
    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation

    @OptIn(UnstableApi::class)
    override fun getSniffFailureDetails(): MutableList<SniffFailure> = delegate.sniffFailureDetails

    private enum class Verdict { KEEP, HAND_OVER }

    private class TrialOutput : ExtractorOutput {
        val tracks = ArrayList<String?>()
        var ended = false
        var error: String? = null

        override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
            private val scratch = ByteArray(64 * 1024)
            override fun format(format: Format) {
                tracks += format.sampleMimeType
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                var remaining = length
                while (remaining > 0) {
                    val read = input.read(scratch, 0, minOf(remaining, scratch.size))
                    if (read == C.RESULT_END_OF_INPUT) {
                        if (!allowEndOfInput) throw IOException("trial input ended")
                        return length - remaining
                    }
                    remaining -= read
                }
                return length
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                data.skipBytes(length)
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
        }

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) = Unit
    }

    private fun isUnknown(mimeType: String?): Boolean =
        mimeType == null || mimeType.endsWith("/x-unknown")

    private companion object {
        const val TAG = "VerifiedExtractor"
    }
}

/** Reads without consuming: every read or skip peeks the real input instead. */
@UnstableApi
internal class PeekingInput(private val real: ExtractorInput) : ExtractorInput {
    private var virtualPosition = real.position

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = real.peek(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        virtualPosition += count
        return count
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
        if (!real.peekFully(target, offset, length, allowEndOfInput)) return false
        virtualPosition += length
        return true
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int) {
        readFully(target, offset, length, false)
    }

    override fun skip(length: Int): Int {
        if (!real.advancePeekPosition(length, /* allowEndOfInput= */ true)) return C.RESULT_END_OF_INPUT
        virtualPosition += length
        return length
    }

    override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
        if (!real.advancePeekPosition(length, allowEndOfInput)) return false
        virtualPosition += length
        return true
    }

    override fun skipFully(length: Int) {
        skipFully(length, false)
    }

    override fun peek(target: ByteArray, offset: Int, length: Int): Int =
        real.peek(target, offset, length).also { virtualPosition += maxOf(it, 0) }

    override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean =
        real.peekFully(target, offset, length, allowEndOfInput).also { if (it) virtualPosition += length }

    override fun peekFully(target: ByteArray, offset: Int, length: Int) {
        real.peekFully(target, offset, length)
        virtualPosition += length
    }

    override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean =
        real.advancePeekPosition(length, allowEndOfInput).also { if (it) virtualPosition += length }

    override fun advancePeekPosition(length: Int) {
        real.advancePeekPosition(length)
        virtualPosition += length
    }

    override fun resetPeekPosition() = real.resetPeekPosition()

    override fun getPosition(): Long = virtualPosition
    override fun getPeekPosition(): Long = real.peekPosition
    override fun getLength(): Long = real.length
    override fun <E : Throwable> setRetryPosition(position: Long, cause: E) = Unit
}

/**
 * An extractor whose sniffing never throws for damaged input. Only [sniff]
 * is changed; every other call goes to the wrapped extractor. The members
 * are forwarded one by one on purpose: Kotlin's `by` delegation would leave
 * the interface's default methods on this wrapper.
 */
@UnstableApi
internal class SafeSniffExtractor(private val delegate: Extractor) : Extractor {

    private companion object {
        const val TAG = "SafeSniffExtractor"
    }

    @OptIn(UnstableApi::class)
    override fun sniff(input: ExtractorInput): Boolean {
        return try {
            delegate.sniff(input)
        } catch (e: RuntimeException) {
            // Media3's probes throw IllegalStateException on malformed headers.
            android.util.Log.w(TAG, "${delegate.underlyingImplementation.javaClass.simpleName} could not probe the input: ${e.message}")
            false
        }
    }

    override fun init(output: ExtractorOutput) = delegate.init(output)

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

    override fun release() = delegate.release()

    @OptIn(UnstableApi::class)
    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation

    @OptIn(UnstableApi::class)
    override fun getSniffFailureDetails(): MutableList<SniffFailure> = delegate.sniffFailureDetails
}
