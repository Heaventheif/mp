package io.ffmedia3.video

import androidx.media3.decoder.DecoderInputBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The native video decoder reads packet bytes through JNI's `GetDirectBufferAddress()`, which is
 * null for heap buffers. Every input buffer the decoder hands to Media3 must therefore hold a
 * direct buffer, whatever size Media3 grows it to; with heap buffers every packet was rejected
 * with EINVAL and playback never started.
 */
class VideoInputBuffersTest {

    private fun isDirectAfter(capacity: Int): Boolean {
        val buffer = FfmpegVideoDecoder.newInputBuffer()
        assertTrue("pool buffers start without a backing buffer", buffer.data == null)
        buffer.ensureSpaceForWrite(capacity)
        val data = checkNotNull(buffer.data) { "ensureSpaceForWrite did not create a buffer" }
        return data.isDirect
    }

    @Test
    fun `input buffers are direct`() {
        assertTrue(isDirectAfter(1))
        assertTrue(isDirectAfter(1024))
        assertTrue(isDirectAfter(4 * 1024 * 1024)) // a 4K access unit
    }

    @Test
    fun `growing keeps the buffer direct`() {
        val buffer = FfmpegVideoDecoder.newInputBuffer()
        buffer.ensureSpaceForWrite(64)
        val small = checkNotNull(buffer.data)
        buffer.ensureSpaceForWrite(256 * 1024)
        val grown = checkNotNull(buffer.data)
        assertTrue(grown.isDirect)
        if (grown !== small) {
            assertEquals(0, grown.position())
            assertTrue(grown.capacity() >= 256 * 1024)
        }
    }
}
