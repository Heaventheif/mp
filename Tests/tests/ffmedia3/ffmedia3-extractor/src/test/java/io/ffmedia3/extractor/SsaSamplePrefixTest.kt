package io.ffmedia3.extractor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FFmpeg hands ASS/SSA events out without their times; the prefix the FFmpeg extractor writes
 * before each sample is the one Media3's decoders (and the libass decoder) expect, the same shape
 * Media3's Matroska extractor writes.
 */
class SsaSamplePrefixTest {

    @Test
    fun `the prefix carries the duration in the timecode form of Media3's Matroska extractor`() {
        // "Dialogue: 0:00:00:00,0:00:03:50," (Media3 writes the centiseconds with two digits).
        assertArrayEquals(
            "Dialogue: 0:00:00:00,0:00:03:50,".toByteArray(Charsets.UTF_8),
            FfmpegExtractor.ssaDialoguePrefix(0L, 3_500_000L),
        )
    }

    @Test
    fun `timecodes count hours, minutes, seconds and centiseconds`() {
        assertEquals("0:00:00:00", FfmpegExtractor.ssaTimecode(0L))
        assertEquals("0:00:01:07", FfmpegExtractor.ssaTimecode(1_070_000L))
        assertEquals("1:02:03:45", FfmpegExtractor.ssaTimecode(3_723_450_000L))
        // A round millisecond count is not a round centisecond count: it is cut, not rounded up.
        assertEquals("0:00:00:00", FfmpegExtractor.ssaTimecode(9_999L))
    }
}
