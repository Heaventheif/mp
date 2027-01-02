package dev.nextplayer.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.DataReader
import androidx.media3.common.ParserException
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.jpeg.JpegExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.png.PngExtractor
import androidx.media3.extractor.ts.PsExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException

/**
 * The order FfmpegExtractorsFactory gives Media3, and the hand-over rule for
 * containers Media3 reads but cannot always decode (VerifiedExtractor).
 */
@UnstableApi
class FfmpegExtractorsFactoryOrderTest {

    private class ScriptedExtractor(private val script: Script) : Extractor {
        enum class Action { FAIL, UNKNOWN_TRACK, VIDEO_TRACK, SEEK, EOF }
        lateinit var output: ExtractorOutput
        override fun sniff(input: ExtractorInput): Boolean = true
        override fun init(output: ExtractorOutput) { this.output = output }
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            when (script.action) {
                Action.FAIL -> throw ParserException.createForMalformedContainer("no valid tracks", IOException())
                Action.UNKNOWN_TRACK -> publish("video/x-unknown")
                Action.VIDEO_TRACK -> publish(MimeTypes.VIDEO_H264)
                Action.SEEK -> { seekPosition.position = 0; return Extractor.RESULT_SEEK }
                Action.EOF -> return Extractor.RESULT_END_OF_INPUT
            }
            return Extractor.RESULT_END_OF_INPUT
        }
        private fun publish(mime: String) {
            output.track(0, C.TRACK_TYPE_VIDEO).format(Format.Builder().setSampleMimeType(mime).build())
            output.endTracks()
        }
        override fun seek(position: Long, timeUs: Long) {}
        override fun release() {}
        class Script(var action: Action)
    }

    private class BytesInput(private val data: ByteArray) : ExtractorInput {
        private var position = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, data.size - position)
            if (count <= 0) return C.RESULT_END_OF_INPUT
            System.arraycopy(data, position, buffer, offset, count); position += count; return count
        }
        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (data.size - position < length) { if (!allowEndOfInput) throw EOFException(); position = data.size; return false }
            read(target, offset, length); return true
        }
        override fun readFully(target: ByteArray, offset: Int, length: Int) { readFully(target, offset, length, false) }
        override fun skip(length: Int): Int { val n = minOf(length, data.size - position); position += n; return n }
        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean { if (data.size - position < length) { if (!allowEndOfInput) throw EOFException(); position = data.size; return false }; position += length; return true }
        override fun skipFully(length: Int) { skipFully(length, false) }
        override fun peek(target: ByteArray, offset: Int, length: Int): Int { val n = minOf(length, data.size - position); if (n <= 0) return C.RESULT_END_OF_INPUT; System.arraycopy(data, position, target, offset, n); return n }
        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (data.size - position < length) { if (!allowEndOfInput) throw EOFException(); return false }
            System.arraycopy(data, position, target, offset, length); return true
        }
        override fun peekFully(target: ByteArray, offset: Int, length: Int) { peekFully(target, offset, length, false) }
        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean = true
        override fun advancePeekPosition(length: Int) {}
        override fun resetPeekPosition() {}
        override fun getPosition(): Long = position.toLong()
        override fun getPeekPosition(): Long = position.toLong()
        override fun getLength(): Long = data.size.toLong()
        override fun <E : Throwable> setRetryPosition(position: Long, cause: E) {}
    }

    private class RecordingOutput : ExtractorOutput {
        var tracks = 0
        override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
            override fun format(format: Format) { tracks++ }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = 0
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {}
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {}
        }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }

    private fun verified(script: ScriptedExtractor.Script): VerifiedExtractor {
        val delegate = ScriptedExtractor(ScriptedExtractor.Script(ScriptedExtractor.Action.EOF))
        val trial = ScriptedExtractor(script)
        return VerifiedExtractor(SafeSniffExtractor(delegate), trial)
    }

    @Test
    fun `Media3 keeps a file whose tracks it names`() {
        assertTrue(verified(ScriptedExtractor.Script(ScriptedExtractor.Action.VIDEO_TRACK)).sniff(BytesInput(ByteArray(64))))
    }

    @Test
    fun `a file Media3 fails to parse is handed to FFmpeg`() {
        assertFalse(verified(ScriptedExtractor.Script(ScriptedExtractor.Action.FAIL)).sniff(BytesInput(ByteArray(64))))
    }

    @Test
    fun `a track with an unknown type is handed to FFmpeg`() {
        assertFalse(verified(ScriptedExtractor.Script(ScriptedExtractor.Action.UNKNOWN_TRACK)).sniff(BytesInput(ByteArray(64))))
    }

    @Test
    fun `a trial that needs a real seek keeps Media3`() {
        assertTrue(verified(ScriptedExtractor.Script(ScriptedExtractor.Action.SEEK)).sniff(BytesInput(ByteArray(64))))
    }

    @Test
    fun `the trial leaves the input position untouched`() {
        val input = BytesInput(ByteArray(64))
        verified(ScriptedExtractor.Script(ScriptedExtractor.Action.VIDEO_TRACK)).sniff(input)
        assertEquals(0L, input.position)
    }

    @Test
    fun `Media3 audio and video extractors come first, then FFmpeg, then still images`() {
        val factory = FfmpegExtractorsFactory(
            media3Extractors = ExtractorsFactory { arrayOf(JpegExtractor(), Mp3Extractor(), PngExtractor(), PsExtractor()) },
            ffmpegExtractor = FfmpegExtractor(),
            nativeAvailable = { true },
        )
        val order = factory.createExtractors().map { it.underlyingImplementation.javaClass }
        val ffmpegIndex = order.indexOfFirst { it == FfmpegExtractor::class.java }
        assertTrue(order.indexOfFirst { it == Mp3Extractor::class.java } < ffmpegIndex)
        assertTrue(order.indexOfFirst { it == PsExtractor::class.java } < order.indexOfFirst { it == Mp3Extractor::class.java })
        assertTrue(ffmpegIndex < order.indexOfFirst { it == JpegExtractor::class.java })
        assertTrue(ffmpegIndex < order.indexOfFirst { it == PngExtractor::class.java })
    }

    @Test
    fun `without the native library only Media3 extractors are returned`() {
        val factory = FfmpegExtractorsFactory(
            media3Extractors = ExtractorsFactory { arrayOf(Mp3Extractor()) },
            ffmpegExtractor = FfmpegExtractor(),
            nativeAvailable = { false },
        )
        assertEquals(listOf(Mp3Extractor::class.java), factory.createExtractors().map { it.underlyingImplementation.javaClass })
    }

    @Test
    fun `the FFmpeg extractor leaves still images to Media3 unless named as MJPEG video`() {
        assertFalse(FfmpegExtractor.acceptsProbedFormat("jpeg_pipe", "photo.jpg"))
        assertFalse(FfmpegExtractor.acceptsProbedFormat("jpeg_pipe", "PHOTO.JPG"))
        assertTrue(FfmpegExtractor.acceptsProbedFormat("jpeg_pipe", "clip.MJPG"))
        assertTrue(FfmpegExtractor.acceptsProbedFormat("jpeg_pipe", "clip.mjpeg"))
        assertFalse(FfmpegExtractor.acceptsProbedFormat("png_pipe", "clip.mjpg"))
        assertTrue(FfmpegExtractor.acceptsProbedFormat("matroska", null))
        assertFalse(FfmpegExtractor.acceptsProbedFormat("image2pipe", null))
    }
}
