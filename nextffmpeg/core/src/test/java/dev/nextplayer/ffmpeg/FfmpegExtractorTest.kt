package dev.nextplayer.ffmpeg

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.EOFException
import java.io.IOException

/** An ExtractorInput over in-memory bytes that counts how often it is read. */
@OptIn(UnstableApi::class)
private class FakeExtractorInput(private val data: ByteArray, private val knownLength: Boolean = true) : ExtractorInput {
    var realPosition = 0L
        private set
    var realPeekPosition = 0L
        private set
    var readCalls = 0
    var openedAt = 0L
    var retryPosition = C.POSITION_UNSET.toLong()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        readCalls++
        val remaining = data.size - realPosition
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length.toLong(), remaining).toInt()
        System.arraycopy(data, realPosition.toInt(), buffer, offset, count)
        realPosition += count
        return count
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - realPosition < length) {
            if (allowEndOfInput) {
                realPosition = data.size.toLong()
                return false
            }
            throw EOFException()
        }
        read(target, offset, length)
        return true
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int) {
        readFully(target, offset, length, false)
    }

    override fun skip(length: Int): Int {
        val remaining = data.size - realPosition
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length.toLong(), remaining.toLong()).toInt()
        realPosition += count
        return count
    }

    override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - realPosition < length) {
            if (allowEndOfInput) {
                realPosition = data.size.toLong()
                return false
            }
            throw EOFException()
        }
        realPosition += length
        return true
    }

    override fun skipFully(length: Int) {
        skipFully(length, false)
    }

    override fun peek(target: ByteArray, offset: Int, length: Int): Int {
        val remaining = data.size - realPeekPosition
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length.toLong(), remaining.toLong()).toInt()
        System.arraycopy(data, realPeekPosition.toInt(), target, offset, count)
        return count
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
        val count = peek(target, offset, length)
        if (count == length) return true
        return allowEndOfInput
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int) {
        if (!peekFully(target, offset, length, false)) throw EOFException()
    }

    override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - realPeekPosition < length) {
            if (allowEndOfInput) {
                realPeekPosition = data.size.toLong()
                return false
            }
            throw EOFException()
        }
        realPeekPosition += length
        return true
    }

    override fun advancePeekPosition(length: Int) {
        advancePeekPosition(length, false)
    }

    override fun resetPeekPosition() {
        realPeekPosition = realPosition
    }

    override fun getPeekPosition(): Long = realPeekPosition
    override fun getPosition(): Long = realPosition
    override fun getLength(): Long = if (knownLength) data.size.toLong() else C.LENGTH_UNSET.toLong()

    override fun <E : Throwable> setRetryPosition(realPosition: Long, cause: E) {
        retryPosition = realPosition
    }

    /** Media3 reopened the data source at [ newPosition]. */
    fun reopen(newPosition: Long) {
        realPosition = newPosition
        realPeekPosition = newPosition
        openedAt = newPosition
        readCalls = 0
    }
}

@OptIn(UnstableApi::class)
class FfmpegByteCacheTest {

    @Test
    fun storesAndReadsBackTheSameBytes() {
        val cache = FfmpegByteCache(maxBytes = 1 shl 20, chunkSize = 16)
        cache.store(20, ByteArray(40) { it.toByte() }, 0, 40)
        val target = ByteArray(10)
        // A read stops at the end of the chunk holding the position (16..31).
        assertEquals(7, cache.read(25, target, 0, 10))
        assertArrayEquals(ByteArray(7) { (5 + it).toByte() }, target.copyOf(7))
        // The next chunk is served in a second read.
        assertEquals(10, cache.read(32, target, 0, 10))
        assertArrayEquals(ByteArray(10) { (12 + it).toByte() }, target.copyOf(10))
        assertTrue(cache.covers(20))
        assertTrue(cache.covers(59))
        assertFalse(cache.covers(60))
        assertFalse(cache.covers(19))
    }

    @Test
    fun aReadStopsAtTheEndOfTheCachedRange() {
        val cache = FfmpegByteCache(maxBytes = 1 shl 20, chunkSize = 16)
        cache.store(0, ByteArray(20) { 1 }, 0, 20)
        val target = ByteArray(64)
        // Only the first chunk is served per call; the caller reads again.
        assertEquals(16, cache.read(0, target, 0, 64))
        assertEquals(4, cache.read(16, target, 0, 64))
        assertEquals(0, cache.read(20, target, 0, 64))
    }

    @Test
    fun evictsTheLeastRecentlyUsedChunksOverTheLimit() {
        val cache = FfmpegByteCache(maxBytes = 16, chunkSize = 8)
        cache.store(0, ByteArray(8) { 1 }, 0, 8)
        cache.store(8, ByteArray(8) { 2 }, 0, 8)
        assertTrue("two chunks fill the limit exactly", cache.covers(0))
        assertTrue(cache.covers(8))
        // The third chunk evicts the least recently used one, the first.
        cache.read(0, ByteArray(1), 0, 1)
        cache.store(16, ByteArray(8) { 3 }, 0, 8)
        assertTrue("the touched chunk stays", cache.covers(0))
        assertFalse(cache.covers(8))
        assertTrue(cache.covers(16))
    }

    @Test
    fun clearDropsEverything() {
        val cache = FfmpegByteCache(maxBytes = 1024, chunkSize = 16)
        cache.store(0, ByteArray(16), 0, 16)
        cache.clear()
        assertFalse(cache.covers(0))
    }
}

@OptIn(UnstableApi::class)
class FfmpegExtractorInputTest {

    /** A file whose bytes are their offset: easy to tell where a byte came from. */
    private fun file(size: Int) = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun forwardReadsComeFromTheInputAndAdvanceBothPositions() {
        val input = FakeExtractorInput(file(1000))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        val buffer = ByteArray(100)

        assertEquals(100, io.read(buffer, 0, 100))
        assertArrayEquals(file(100), buffer)
        assertEquals(100L, io.position)
        assertEquals(100L, input.realPosition)
        assertEquals(1, input.readCalls)
    }

    @Test
    fun endOfInputIsReportedWithoutReadingPastTheLength() {
        val input = FakeExtractorInput(ByteArray(10))
        val io = FfmpegExtractorInput(FfmpegByteCache(1024))
        io.attach(input)
        io.alignToInput()
        val buffer = ByteArray(16)
        assertEquals(10, io.read(buffer, 0, 16))
        assertEquals(FfmpegExtractorIo.END_OF_INPUT, io.read(buffer, 0, 16))
        assertEquals(FfmpegExtractorIo.END_OF_INPUT, io.read(buffer, 0, 16))
    }

    @Test
    fun seekToTheCurrentPositionOrTheCachedPrefixIsServedFromCache() {
        val input = FakeExtractorInput(file(4096))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        val buffer = ByteArray(256)
        io.read(buffer, 0, 256)
        val readsSoFar = input.readCalls

        assertEquals(16L, io.seek(16, SEEK_SET))
        // The prefix is cached, so the bytes come from the cache.
        assertEquals(8, io.read(buffer, 0, 8))
        assertArrayEquals(file(24).copyOfRange(16, 24), buffer.copyOf(8))
        assertEquals(readsSoFar, input.readCalls)

        // Back to the real position: reads go to the input again.
        assertEquals(256L, io.seek(256, SEEK_SET))
        assertEquals(16, io.read(buffer, 0, 16))
        assertEquals(readsSoFar + 1, input.readCalls)
    }

    @Test
    fun seekToAnUncachedPositionAsksForAReposition() {
        val input = FakeExtractorInput(file(4096))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        val buffer = ByteArray(16)
        io.read(buffer, 0, 16)

        assertEquals(FfmpegExtractorIo.SEEK_NEEDED, io.seek(3000, SEEK_SET))
        assertEquals(3000L, io.pendingSeekPosition)
    }

    @Test
    fun repositioningTheInputAlignsTheDemuxerAgain() {
        val input = FakeExtractorInput(file(4096))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        assertTrue(io.attach(input))
        io.alignToInput()
        assertEquals(FfmpegExtractorIo.SEEK_NEEDED, io.seek(3000, SEEK_SET))

        input.reopen(3000)
        assertTrue(io.attach(input))
        io.alignToInput()
        val buffer = ByteArray(8)
        assertEquals(8, io.read(buffer, 0, 8))
        assertArrayEquals(file(3008).copyOfRange(3000, 3008), buffer.copyOf(8))
    }

    @Test
    fun indexAtTheEndThenHeaderAgainConverges() {
        // A demuxer reads the header, jumps to an index at the end, and then
        // returns to the header: the return trip must be served from cache.
        val data = file(64 * 1024)
        val input = FakeExtractorInput(data)
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        val buffer = ByteArray(1024)
        assertEquals(1024, io.read(buffer, 0, 1024))

        assertEquals(FfmpegExtractorIo.SEEK_NEEDED, io.seek(60 * 1024L, SEEK_SET))
        input.reopen(60 * 1024L)
        io.attach(input)
        io.alignToInput()
        assertEquals(1024, io.read(buffer, 0, 1024))
        assertArrayEquals(data.copyOfRange(60 * 1024, 61 * 1024), buffer.copyOf(1024))

        val readsBefore = input.readCalls
        assertEquals(100L, io.seek(100, SEEK_SET))
        assertEquals(50, io.read(buffer, 0, 50))
        assertArrayEquals(data.copyOfRange(100, 150), buffer.copyOf(50))
        assertEquals("the header came from the cache", readsBefore, input.readCalls)
    }

    @Test
    fun seekVariantsAndErrors() {
        val input = FakeExtractorInput(file(1000))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        assertEquals(1000L, io.seek(0, FfmpegExtractorIo.AVSEEK_SIZE))
        assertEquals(-22L, io.seek(-1, SEEK_SET))
        assertEquals(-22L, io.seek(1001, SEEK_SET))
        assertEquals(-22L, io.seek(0, 7))
        // The end of a known input is a valid position (reads return EOF).
        assertEquals(1000L, io.seek(0, SEEK_END))
        assertEquals(0L, io.seek(-1000, SEEK_END))
        assertEquals(0L, io.seek(0, SEEK_CUR))
        // An uncached position in the middle needs the input repositioned.
        assertEquals(FfmpegExtractorIo.SEEK_NEEDED, io.seek(500, SEEK_SET))
        assertEquals(500L, io.pendingSeekPosition)
    }

    @Test
    fun unknownLengthReportsItAndEndSeeksFail() {
        val input = FakeExtractorInput(file(100), knownLength = false)
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        assertFalse(io.lengthKnown)
        assertEquals(C.LENGTH_UNSET.toLong(), io.seek(0, FfmpegExtractorIo.AVSEEK_SIZE))
        assertEquals(-38L, io.seek(0, SEEK_END))
    }

    @Test
    fun peekModeReadsWithoutConsuming() {
        val input = FakeExtractorInput(file(1000))
        val io = FfmpegExtractorInput(FfmpegByteCache(1 shl 20))
        io.attach(input)
        io.alignToInput()
        io.peekMode = true
        val buffer = ByteArray(100)
        assertEquals(100, io.read(buffer, 0, 100))
        assertArrayEquals(file(100), buffer.copyOf(100))
        assertEquals("peeking consumes nothing", 0L, input.realPosition)
        assertEquals(100L, input.realPeekPosition)
        io.peekMode = false
        // The input itself is still at zero, so the demuxer reads it from there.
        assertEquals(0L, io.seek(0, SEEK_SET))
        assertEquals(10, io.read(buffer, 0, 10))
        assertArrayEquals(file(10), buffer.copyOf(10))
        assertEquals(10L, input.realPosition)
    }

    private companion object {
        const val SEEK_SET = 0
        const val SEEK_CUR = 1
        const val SEEK_END = 2
    }
}

/** Throwing extractor for the sniff guard. */
@OptIn(UnstableApi::class)
private class ThrowingSniffExtractor(private val failure: RuntimeException) : Extractor {
    var released = false
    override fun sniff(input: ExtractorInput): Boolean = throw failure
    override fun init(output: ExtractorOutput) = Unit
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = Extractor.RESULT_END_OF_INPUT
    override fun seek(position: Long, timeUs: Long) = Unit
    override fun release() {
        released = true
    }
}

@OptIn(UnstableApi::class)
class SafeSniffExtractorTest {

    @Test
    fun aRuntimeExceptionWhileSniffingCountsAsNotRecognized() {
        val inner = ThrowingSniffExtractor(IllegalStateException("Top bit not zero"))
        val guarded = SafeSniffExtractor(inner)
        // Raw H.264 and H.265 made a Media3 probe throw this way, and the load
        // failed before the FFmpeg fallback was asked.
        assertFalse(guarded.sniff(FakeExtractorInput(ByteArray(64))))
    }

    @Test
    fun ioErrorsWhileSniffingStillFailTheLoad() {
        val inner = object : Extractor {
            override fun sniff(input: ExtractorInput): Boolean = throw IOException("disk")
            override fun init(output: ExtractorOutput) = Unit
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = Extractor.RESULT_END_OF_INPUT
            override fun seek(position: Long, timeUs: Long) = Unit
            override fun release() = Unit
        }
        try {
            SafeSniffExtractor(inner).sniff(FakeExtractorInput(ByteArray(64)))
            fail("IOException must propagate")
        } catch (e: IOException) {
            assertEquals("disk", e.message)
        }
    }

    @Test
    fun everythingElseIsForwardedToTheWrappedExtractor() {
        val inner = ThrowingSniffExtractor(IllegalStateException())
        val guarded = SafeSniffExtractor(inner)
        val output = object : ExtractorOutput {
            var ended = false
            var trackCount = 0
            override fun track(id: Int, type: Int): TrackOutput = throw UnsupportedOperationException()
            override fun endTracks() { ended = true }
            override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) = Unit
        }
        guarded.init(output)
        guarded.seek(10, 20)
        assertEquals(Extractor.RESULT_END_OF_INPUT, guarded.read(FakeExtractorInput(ByteArray(1)), PositionHolder()))
        guarded.release()
        assertSame(inner, guarded.underlyingImplementation)
        assertTrue(inner.released)
    }
}

@OptIn(UnstableApi::class)
class FfmpegCodecMappingTest {

    @Test
    fun videoCodecsWithAMedia3TypeKeepIt() {
        assertEquals(MimeTypes.VIDEO_H264, FfmpegCodecMapping.videoMimeType("h264"))
        assertEquals(MimeTypes.VIDEO_H265, FfmpegCodecMapping.videoMimeType("hevc"))
        assertEquals(MimeTypes.VIDEO_MPEG2, FfmpegCodecMapping.videoMimeType("mpeg2video"))
        assertEquals(MimeTypes.VIDEO_MP4V, FfmpegCodecMapping.videoMimeType("mpeg4"))
        assertEquals(MimeTypes.VIDEO_VP8, FfmpegCodecMapping.videoMimeType("vp8"))
    }

    @Test
    fun otherVideoCodecsNameTheirDecoder() {
        assertEquals("video/theora", FfmpegCodecMapping.videoMimeType("theora"))
        assertEquals("video/x-ffmpeg-ffv1", FfmpegCodecMapping.videoMimeType("ffv1"))
        assertEquals("video/x-ffmpeg-rawvideo", FfmpegCodecMapping.videoMimeType("rawvideo"))
        assertNull("album art is not a video track", FfmpegCodecMapping.videoMimeType("png"))
        assertNull(FfmpegCodecMapping.videoMimeType("mjpeg_b"))
        assertEquals("theora", FfmpegLibrary.getCodecName("video/theora"))
        assertEquals("ffv1", FfmpegLibrary.getCodecName("video/x-ffmpeg-ffv1"))
        assertEquals("h263", FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H263))
    }

    @Test
    fun audioCodecsMapToTypesTheDecodersAnswer() {
        assertEquals(MimeTypes.AUDIO_AAC, FfmpegCodecMapping.audioMimeType("aac"))
        assertEquals(MimeTypes.AUDIO_MPEG_L2, FfmpegCodecMapping.audioMimeType("mp2"))
        assertEquals(MimeTypes.AUDIO_DTS, FfmpegCodecMapping.audioMimeType("dca"))
        assertEquals(MimeTypes.AUDIO_MSGSM, FfmpegCodecMapping.audioMimeType("gsm"))
        assertEquals("audio/x-ffmpeg-tta", FfmpegCodecMapping.audioMimeType("tta"))
        assertEquals("audio/x-ffmpeg-wavpack", FfmpegCodecMapping.audioMimeType("wavpack"))
        assertEquals("audio/x-ffmpeg-wmav1", FfmpegCodecMapping.audioMimeType("wmav1"))
        assertEquals("tta", FfmpegLibrary.getCodecName("audio/x-ffmpeg-tta"))
        assertEquals("wavpack", FfmpegLibrary.getCodecName("audio/x-ffmpeg-wavpack"))
        assertEquals("wmav1", FfmpegLibrary.getCodecName("audio/x-ffmpeg-wmav1"))
        assertEquals("gsm", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MSGSM))
    }

    @Test
    fun littleEndianPcmIsRawAudioOthersGoThroughFfmpeg() {
        assertEquals(MimeTypes.AUDIO_RAW, FfmpegCodecMapping.audioMimeType("pcm_s16le"))
        assertEquals(C.ENCODING_PCM_16BIT, FfmpegCodecMapping.pcmEncoding("pcm_s16le"))
        assertEquals(C.ENCODING_PCM_FLOAT, FfmpegCodecMapping.pcmEncoding("pcm_f32le"))
        // Big-endian PCM (AIFF, Sun AU) has no Media3 encoding: FFmpeg converts it.
        assertEquals("audio/x-ffmpeg-pcm_s16be", FfmpegCodecMapping.audioMimeType("pcm_s16be"))
        assertEquals(C.ENCODING_INVALID, FfmpegCodecMapping.pcmEncoding("pcm_s16be"))
        assertEquals("pcm_s16be", FfmpegLibrary.getCodecName("audio/x-ffmpeg-pcm_s16be"))
    }

    @Test
    fun subtitlesMedia3ParsersReadArePublishedOthersSkipped() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, FfmpegCodecMapping.subtitleMimeType("subrip"))
        assertEquals(MimeTypes.TEXT_SSA, FfmpegCodecMapping.subtitleMimeType("ass"))
        assertEquals(MimeTypes.APPLICATION_PGS, FfmpegCodecMapping.subtitleMimeType("hdmv_pgs_subtitle"))
        assertNull("VobSub needs an index Media3's parsers cannot derive here", FfmpegCodecMapping.subtitleMimeType("dvd_subtitle"))
        assertNull(FfmpegCodecMapping.subtitleMimeType("dvb_subtitle"))
    }

    @Test
    fun dtsProfilesRefineTheMimeType() {
        assertEquals(MimeTypes.AUDIO_DTS, FfmpegCodecMapping.refineDtsMimeType(MimeTypes.AUDIO_DTS, 0))
        assertEquals(MimeTypes.AUDIO_DTS_HD, FfmpegCodecMapping.refineDtsMimeType(MimeTypes.AUDIO_DTS, 30))
    }
}

@OptIn(UnstableApi::class)
class FfmpegExtractorsFactoryTest {

    @Test
    fun media3ExtractorsComeFirstAndAreGuarded() {
        val delegate = ExtractorsFactory { arrayOf(ThrowingSniffExtractor(IllegalStateException()), ThrowingSniffExtractor(IllegalStateException())) }
        val factory = FfmpegExtractorsFactory(media3Extractors = delegate, nativeAvailable = { false })
        val extractors = factory.createExtractors()
        assertEquals("without an FFmpeg pack the factory adds no FFmpeg extractor", 2, extractors.size)
        assertTrue(extractors.all { it is SafeSniffExtractor })
    }

    @Test
    fun theFfmpegFallbackCanBeDisabled() {
        val delegate = ExtractorsFactory { arrayOf(ThrowingSniffExtractor(IllegalStateException())) }
        val factory = FfmpegExtractorsFactory(media3Extractors = delegate, ffmpegExtractor = null, nativeAvailable = { false })
        assertEquals(1, factory.createExtractors().size)
    }

    @Test
    fun theFfmpegExtractorIsAppendedLastWhenAPackIsLoaded() {
        val delegate = ExtractorsFactory { arrayOf(ThrowingSniffExtractor(IllegalStateException())) }
        val factory = FfmpegExtractorsFactory(media3Extractors = delegate, nativeAvailable = { true })
        val extractors = factory.createExtractors()
        assertEquals(2, extractors.size)
        assertTrue(extractors[0] is SafeSniffExtractor)
        assertTrue(extractors[1] is FfmpegExtractor)
    }
}
