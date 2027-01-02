package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaFormatsTest {

    @Test
    fun `classify maps audio video and unknown names`() {
        assertEquals(0 to "audio/mpeg", MediaFormats.classify("song.mp3"))
        assertEquals(1 to "video/x-matroska", MediaFormats.classify("Movie.MKV"))
        assertEquals(1 to "application/octet-stream", MediaFormats.classify("clip.rm"))
        assertNull(MediaFormats.classify("notes.txt"))
        assertNull(MediaFormats.classify("noextension"))
        assertNull(MediaFormats.classify("trailing."))
    }

    @Test
    fun `containers only FFmpeg reads are listed with their media type`() {
        assertEquals(1 to "application/mxf", MediaFormats.classify("clip.mxf"))
        assertEquals(1 to "video/h264", MediaFormats.classify("raw.H264"))
        assertEquals(1 to "application/octet-stream", MediaFormats.classify("frames.y4m"))
        assertEquals(0 to "audio/ac3", MediaFormats.classify("tone.ac3"))
        assertEquals(0 to "audio/vnd.dts.hd", MediaFormats.classify("tone.dtshd"))
        assertEquals(0 to "application/octet-stream", MediaFormats.classify("lossless.tta"))
        assertEquals(0 to "application/octet-stream", MediaFormats.classify("lossless.wv"))
        for (ext in MediaFormats.FFMPEG_AUDIO_EXT) assertEquals(0, MediaFormats.classify("x.$ext")!!.first)
        for (ext in MediaFormats.FFMPEG_VIDEO_EXT) assertEquals(1, MediaFormats.classify("x.$ext")!!.first)
        assertEquals(MediaFormats.AUDIO_EXT + MediaFormats.VIDEO_EXT + MediaFormats.FFMPEG_AUDIO_EXT + MediaFormats.FFMPEG_VIDEO_EXT,
            MediaFormats.SUPPORTED_EXT)
    }

    @Test
    fun `headerless pcm stays unsupported`() {
        // No sample rate or channel count in the file: FFmpeg needs them given.
        assertNull(MediaFormats.classify("raw.pcm"))
    }

    @Test
    fun `guessMime covers the device-safe set only`() {
        assertEquals("video/mp4", MediaFormats.guessMime("a.mov"))
        assertEquals("video/mp4", MediaFormats.guessMime("a.MP4"))
        assertEquals("audio/ogg", MediaFormats.guessMime("a.opus"))
        assertNull(MediaFormats.guessMime("a.rm"))
        assertNull(MediaFormats.guessMime("a.txt"))
        assertNull(MediaFormats.mimeOf("rm"))
    }
}
