package app.player.data.repo

import app.player.core.database.MediaEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * H6: queues built from libraryNow must collapse duplicate copies exactly like
 * the collapsed UI feed (collapseCopies with showCopies = false).
 */
class CollapseCopiesTest {

    private fun entity(
        key: String,
        displayName: String = key,
        contentHash: String? = null
    ): MediaEntity = MediaEntity(
        key = key,
        type = 0,
        uri = "content://media/$key",
        displayName = displayName,
        artist = null,
        sortKey = displayName,
        searchKey = displayName.lowercase(),
        durationMs = 1_000L,
        sizeBytes = 100L,
        dateModifiedSec = 1L,
        mime = "audio/mpeg",
        volume = "external_primary",
        source = 0,
        folderPath = "Music",
        contentHash = contentHash
    )

    @Test
    fun `identical content hashes collapse to one representative`() {
        val rows = listOf(
            entity("a", "song.mp3", contentHash = "h1"),
            entity("b", "song copy.mp3", contentHash = "h1"),
            entity("c", "other.mp3", contentHash = "h2")
        )
        val collapsed = collapseCopies(rows, showCopies = false)
        assertEquals(2, collapsed.size)
        assertEquals("a", collapsed[0].first.key)
        assertEquals("c", collapsed[1].first.key)
    }

    @Test
    fun `files without a hash never merge`() {
        val rows = listOf(entity("x"), entity("y"))
        val collapsed = collapseCopies(rows, showCopies = false)
        assertEquals(2, collapsed.size)
    }

    @Test
    fun `showCopies keeps every row`() {
        val rows = listOf(
            entity("a", "song.mp3", contentHash = "h1"),
            entity("b", "song copy.mp3", contentHash = "h1")
        )
        assertEquals(2, collapseCopies(rows, showCopies = true).size)
    }
}
