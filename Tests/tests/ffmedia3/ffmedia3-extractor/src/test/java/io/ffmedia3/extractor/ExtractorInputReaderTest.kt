package io.ffmedia3.extractor

import androidx.media3.common.C
import android.net.Uri
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader keeps a window of already-read bytes so that the demuxer can seek back into it.
 * The bytes behind the window are read from the Media3 input, which only moves forward, so the
 * window may only be used while the input still sits at the window's end; the old code served
 * the window regardless and then silently handed the demuxer bytes from a later position.
 */
class ExtractorInputReaderTest {

    /**
     * A forward-only source of distinct bytes that counts how far it has really been read.
     * Wrapped in Media3's [DefaultExtractorInput], which is what the reader sees in production.
     */
    private open class FakeDataSource(private val data: ByteArray) : BaseDataSource(/* isNetwork= */ false) {
        var position = 0L
        var idleReadsBeforeData = 0

        override fun open(dataSpec: DataSpec): Long {
            position = dataSpec.position
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            if (idleReadsBeforeData > 0) {
                idleReadsBeforeData--
                return 0
            }
            val count = minOf(length.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), target, offset, count)
            position += count
            return count
        }

        override fun getUri(): Uri? = null

        override fun close() = Unit
    }

    private fun fakeInput(data: ByteArray, idleReads: Int = 0): Pair<FakeDataSource, DefaultExtractorInput> {
        val source = FakeDataSource(data).apply { idleReadsBeforeData = idleReads }
        return source to DefaultExtractorInput(source, /* position= */ 0, /* length= */ data.size.toLong())
    }

    private fun bytes(size: Int): ByteArray = ByteArray(size) { (it * 31 + it / 251).toByte() }

    private fun read(reader: ExtractorInputReader, size: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (out.size() < size) {
            val buffer = ByteBuffer.allocate(size - out.size())
            val n = reader.read(buffer, size - out.size())
            if (n <= 0) break
            out.write(buffer.array(), 0, n)
        }
        return out.toByteArray()
    }

    private fun readFully(reader: ExtractorInputReader, position: Long, size: Int): ByteArray {
        assertEquals(position, reader.seek(position))
        return read(reader, size)
    }

    @Test
    fun `reads come from the source in order`() {
        val data = bytes(10_000)
        val (_, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        val got = read(reader, 10_000)
        assertTrue(got.contentEquals(data))
    }

    @Test
    fun `seeks back into the window are served from it while the input is at the window end`() {
        val data = bytes(1_500_000)
        val (source, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        read(reader, 900_000)
        // The input sits exactly at the window end (nothing was read past the window).
        val again = readFully(reader, 500_000, 600_000) // 500k from the window, then 100k fresh
        assertTrue(again.contentEquals(data.copyOfRange(500_000, 1_100_000)))
        assertEquals(1_100_000L, input.position)
        // Forward seeks within reach skip through the input and reset the window.
        assertEquals(1_200_000L, reader.seek(1_100_000 + 100_000))
        assertTrue(read(reader, 10).contentEquals(data.copyOfRange(1_200_000, 1_200_010)))
        // A backward seek outside the window is impossible (Media3 then re-opens the source).
        assertEquals(-1L, reader.seek(10))
    }

    @Test
    fun `a seek into a full window is refused once the input has moved past it`() {
        // The window holds at most 8 MiB; a larger source lets reading continue past it.
        val data = bytes(9 * 1024 * 1024 + 4096)
        val (source, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        // Read past the window: the first 8 MiB are cached, the rest comes straight from the
        // input, which now sits beyond the window end.
        val head = read(reader, 8 * 1024 * 1024 + 4096)
        assertTrue(head.contentEquals(data.copyOfRange(0, 8 * 1024 * 1024 + 4096)))
        assertEquals(8 * 1024 * 1024 + 4096L, input.position)
        // The old reader accepted these seeks and later read bytes from the wrong position.
        assertEquals(-1L, reader.seek(8 * 1024 * 1024L)) // exactly the window end
        assertEquals(-1L, reader.seek(4 * 1024 * 1024L)) // inside the window
        // Positions at or beyond the input are still fine.
        assertEquals(input.position, reader.seek(input.position))
        assertEquals(input.position + 1000, reader.seek(input.position + 1000))
    }

    @Test
    fun `a seek into a full window works while the input has not moved past it`() {
        val data = bytes(8 * 1024 * 1024 + 4096)
        val (source, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        read(reader, 8 * 1024 * 1024) // exactly the window: the input is at its end
        assertEquals(8 * 1024 * 1024L, input.position)
        assertEquals(7_000_000L, reader.seek(7_000_000L))
        // Reading on crosses the window end and continues from the input, which is right there.
        val tail = read(reader, 1_048_576)
        assertTrue(tail.contentEquals(data.copyOfRange(7_000_000, 8_048_576)))
    }

    @Test
    fun `repositioning the input restarts the window`() {
        val data = bytes(100_000)
        val (source, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        read(reader, 50_000)
        source.position = 90_000
        reader.onRepositioned(90_000)
        assertEquals(-1L, reader.seek(45_000)) // the old window is gone
        assertTrue(read(reader, 10_000).contentEquals(data.copyOfRange(90_000, 100_000)))
    }

    @Test
    fun `end of input is reported once nothing can be read`() {
        val (_, input) = fakeInput(bytes(100))
        val reader = ExtractorInputReader(input)
        read(reader, 100)
        assertEquals(-1, reader.read(ByteBuffer.allocate(10), 10))
    }

    @Test
    fun `a source that keeps returning nothing fails instead of spinning`() {
        val (_, input) = fakeInput(bytes(1000), idleReads = 10_000)
        val reader = ExtractorInputReader(input)
        try {
            reader.read(ByteBuffer.allocate(10), 10)
            throw AssertionError("expected an IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("no data"))
        }
        // A few idle reads (as a live network may produce) are tolerated.
        val (_, input2) = fakeInput(bytes(1000), idleReads = 3)
        assertTrue(read(ExtractorInputReader(input2), 10).contentEquals(bytes(1000).copyOfRange(0, 10)))
    }

    @Test
    fun `short reads are assembled into the requested size`() {
        class TrickleSource(data: ByteArray) : FakeDataSource(data) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int =
                super.read(target, offset, minOf(length, 7))
        }
        val data = bytes(1000)
        val reader = ExtractorInputReader(DefaultExtractorInput(TrickleSource(data), 0, data.size.toLong()))
        assertTrue(read(reader, 1000).contentEquals(data))
    }

    /**
     * After Media3 re-opened the source at another position (a seek), the reader is told so by
     * [ExtractorInputReader.onRepositioned]; the window of the old position must not be served
     * anymore, because the input can never return to it.
     */
    @Test
    fun `a repositioned input starts a new window and the old one is gone`() {
        val data = bytes(200_000)
        val (source, input) = fakeInput(data)
        val reader = ExtractorInputReader(input)
        assertEquals(data.copyOfRange(0, 4000).toList(), read(reader, 4000).toList())
        assertEquals(1000L, reader.seek(1000))  // still inside the window

        // Media3 seeks: the data source is re-opened at the key frame's position and the reader
        // is told where the input is now.
        source.position = 100_000
        reader.onRepositioned(100_000)
        assertEquals(100_000L, reader.seek(100_000))
        assertEquals(-1L, reader.seek(1000))  // the old window is not served anymore
        assertEquals(-1L, reader.seek(99_999))
        // Reading continues at the new position and caches it.
        assertEquals(data.copyOfRange(100_000, 100_064).toList(), read(reader, 64).toList())
        assertEquals(100_016L, reader.seek(100_016))
        assertEquals(data.copyOfRange(100_016, 100_024).toList(), read(reader, 8).toList())
    }
}
