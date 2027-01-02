package io.ffmedia3.extractor

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The track type [FfmpegExtractor] reports for a track's MIME type. A subtitle type that
 * `MimeTypes.isText` does not know must be named here: a VobSub track reported as
 * [C.TRACK_TYPE_UNKNOWN] would never be selected for playback (the text renderer sees no text
 * track at all).
 */
@OptIn(UnstableApi::class)
class TrackTypeTest {

    @Test
    fun `the bitmap subtitle types are text tracks`() {
        assertEquals(C.TRACK_TYPE_TEXT, FfmpegExtractor.trackTypeForMimeType("application/vobsub"))
        assertEquals(C.TRACK_TYPE_TEXT, FfmpegExtractor.trackTypeForMimeType("application/pgs"))
        assertEquals(C.TRACK_TYPE_TEXT, FfmpegExtractor.trackTypeForMimeType("application/dvbsubs"))
        assertEquals(C.TRACK_TYPE_TEXT, FfmpegExtractor.trackTypeForMimeType("application/x-subrip"))
    }

    @Test
    fun `media types keep their track types`() {
        assertEquals(C.TRACK_TYPE_VIDEO, FfmpegExtractor.trackTypeForMimeType("video/hevc"))
        assertEquals(C.TRACK_TYPE_AUDIO, FfmpegExtractor.trackTypeForMimeType("audio/mpeg"))
        assertEquals(C.TRACK_TYPE_TEXT, FfmpegExtractor.trackTypeForMimeType("text/x-ssa"))
        assertEquals(C.TRACK_TYPE_UNKNOWN, FfmpegExtractor.trackTypeForMimeType("application/x-ffmedia3-unknown"))
        assertEquals(-1, C.TRACK_TYPE_UNKNOWN)  // the value Media3's track selection compares with
    }
}
