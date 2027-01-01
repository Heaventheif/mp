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
    fun `guessMime covers the device-safe set only`() {
        assertEquals("video/mp4", MediaFormats.guessMime("a.mov"))
        assertEquals("video/mp4", MediaFormats.guessMime("a.MP4"))
        assertEquals("audio/ogg", MediaFormats.guessMime("a.opus"))
        assertNull(MediaFormats.guessMime("a.rm"))
        assertNull(MediaFormats.guessMime("a.txt"))
        assertNull(MediaFormats.mimeOf("rm"))
    }
}
