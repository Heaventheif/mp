package app.player.data.source

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pure library helpers: multi-segment subtitle tags and rename overwrite guard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryLogicTest {

    @Test
    fun `subtitle matcher handles two-part language and flag tags`() {
        val candidates = listOf("Movie.ar.forced.srt", "Other.en.srt")
        assertEquals(0, SubtitleMatcher.pickBestIndex("Movie.mkv", candidates))

        val multiple = listOf("Movie.en.srt", "Movie.ar.forced.srt", "Movie.srt")
        assertEquals(2, SubtitleMatcher.pickBestIndex("Movie.mkv", multiple))
    }

    @Test
    fun `preferred language breaks subtitle ties ahead of alphabetical`() {
        val candidates = listOf("Movie.en.srt", "Movie.ar.srt")
        assertEquals(1, SubtitleMatcher.pickBestIndex("Movie.mkv", candidates, "ar"))
        assertEquals(0, SubtitleMatcher.pickBestIndex("Movie.mkv", candidates, "en"))
        // Without a preference the legacy alphabetical tie-break is unchanged.
        assertEquals(1, SubtitleMatcher.pickBestIndex("Movie.mkv", candidates))
    }

    @Test
    fun `subtitle matcher still rejects unrelated stems`() {
        val candidates = listOf("Movie2.ar.forced.srt", "Movie.en.srt")
        assertEquals(1, SubtitleMatcher.pickBestIndex("Movie.mkv", candidates))
        assertNull(SubtitleMatcher.pickBestIndex("Movie.mkv", listOf("Movie2.ar.forced.srt")))
    }

    @Test
    fun `renamer refuses to overwrite a different existing file`() {
        val dir = Files.createTempDirectory("renamer-test").toFile()
        try {
            val oldFile = File(dir, "old.mkv").apply { writeText("old") }
            val other = File(dir, "taken.mkv").apply { writeText("other") }
            val fresh = File(dir, "fresh.mkv")

            assertFalse(MediaRenamer.canReplaceFile(oldFile, other))
            assertTrue(MediaRenamer.canReplaceFile(oldFile, fresh))
            assertTrue(MediaRenamer.canReplaceFile(oldFile, oldFile))
            assertEquals("other", other.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
