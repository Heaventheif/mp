package app.player.media.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M17: activeAt alternates between different entry lists; the LRU keeps both
 * indexes so lookups no longer thrash a single-slot cache.
 */
class ExternalSubtitleIndexReuseTest {

    private fun listA() = listOf(
        ExternalSubtitle.Entry(0, 2_000, "A1"),
        ExternalSubtitle.Entry(60_000, 62_000, "A2")
    )

    private fun listB() = listOf(
        ExternalSubtitle.Entry(10_000, 12_000, "B1"),
        ExternalSubtitle.Entry(70_000, 72_000, "B2")
    )

    @Test
    fun `alternating lookups keep returning each list's active cue`() {
        val a = listA()
        val b = listB()
        assertEquals("A1", ExternalSubtitle.activeAt(a, 1_000))
        assertEquals("B1", ExternalSubtitle.activeAt(b, 11_000))
        assertEquals("A2", ExternalSubtitle.activeAt(a, 61_000))
        assertEquals("B2", ExternalSubtitle.activeAt(b, 71_000))
    }

    @Test
    fun `gaps in one list return null while the other stays usable`() {
        val a = listA()
        val b = listB()
        assertNull(ExternalSubtitle.activeAt(a, 30_000))
        assertEquals("B1", ExternalSubtitle.activeAt(b, 11_000))
        assertNull(ExternalSubtitle.activeAt(b, 30_000))
        assertEquals("A2", ExternalSubtitle.activeAt(a, 61_000))
    }

    @Test
    fun `concurrent overlapping cues are joined in start order`() {
        val list = listOf(
            ExternalSubtitle.Entry(1_000, 5_000, "top"),
            ExternalSubtitle.Entry(1_500, 4_000, "inner")
        )
        assertEquals("top\ninner", ExternalSubtitle.activeAt(list, 2_000))
    }
}
