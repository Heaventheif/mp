package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-2/D-12 contracts: legacy "lib:" stays valid; "lib2:" is used only where "lib:"
 * is ambiguous (explicit volume root "" and volume-without-folder). Both must decode.
 */
class PlaybackQueueContextTest {

    private fun roundtrip(ctx: PlaybackQueueContext): PlaybackQueueContext? {
        val raw = ctx.encode()
        return PlaybackQueueContext.decode(raw)
    }

    @Test
    fun `null and empty decode to null`() {
        assertNull(PlaybackQueueContext.decode(null))
        assertNull(PlaybackQueueContext.decode(""))
    }

    @Test
    fun `history encodes and decodes`() {
        assertEquals(PlaybackQueueContext.History, PlaybackQueueContext.decode("hist"))
        assertEquals("hist", PlaybackQueueContext.History.encode())
    }

    @Test
    fun `plain library context stays on the legacy lib format`() {
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.VIDEO, sort = SortField.NAME, asc = true,
            folder = "Movies", volume = null, query = null,
        )
        val raw = ctx.encode()
        assertTrue("expected legacy lib: format, got $raw", raw.startsWith("lib:"))
        assertEquals(ctx.copy(query = null), roundtrip(ctx))
    }

    @Test
    fun `explicit volume root uses lib2 and decodes back`() {
        // D-12: folder "" means the volume root and must be represented as lib2:|f=
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.AUDIO, sort = SortField.NAME, asc = true,
            folder = "", volume = "primary",
        )
        val raw = ctx.encode()
        assertTrue("expected lib2: with empty f=, got $raw", raw.startsWith("lib2:") && raw.contains("|f="))
        assertEquals(ctx.copy(query = null), roundtrip(ctx))
    }

    @Test
    fun `volume without folder uses lib2 and decodes back`() {
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.AUDIO, sort = SortField.NAME, asc = true,
            folder = null, volume = "external",
        )
        val raw = ctx.encode()
        assertTrue("expected lib2: volume-without-folder, got $raw", raw.startsWith("lib2:"))
        assertEquals(ctx.copy(query = null), roundtrip(ctx))
    }

    @Test
    fun `all folders null volume null folder decodes to all`() {
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.VIDEO, sort = SortField.NAME, asc = false,
            folder = null, volume = null,
        )
        assertEquals(ctx.copy(query = null), roundtrip(ctx))
    }

    @Test
    fun `query round-trips through the q fragment`() {
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.AUDIO, sort = SortField.NAME, asc = true,
            folder = "A/B", volume = null, query = "سلام 100%",
        )
        assertEquals(ctx, roundtrip(ctx))
    }

    @Test
    fun `folder names with separators and equals survive`() {
        val ctx = PlaybackQueueContext.Library(
            type = MediaType.VIDEO, sort = SortField.NAME, asc = true,
            folder = "a|b=c d", volume = null,
        )
        assertEquals(ctx.copy(query = null), roundtrip(ctx))
    }

    @Test
    fun `legacy lib string with volume-first segment decodes`() {
        // legacy: lib:video:name:asc|v=primary  (folder-less, volume only)
        val decoded = PlaybackQueueContext.decode("lib:video:name:asc|v=primary")
        assertNotNull(decoded)
        decoded as PlaybackQueueContext.Library
        assertEquals("primary", decoded.volume)
        assertNull(decoded.folder)
    }

    @Test
    fun `legacy lib string with folder and volume decodes`() {
        val decoded = PlaybackQueueContext.decode("lib:video:name:asc|Movies|v=primary")
        assertNotNull(decoded)
        decoded as PlaybackQueueContext.Library
        assertEquals("Movies", decoded.folder)
        assertEquals("primary", decoded.volume)
    }

    @Test
    fun `lib2 empty f means root and absent f means all folders`() {
        val root = PlaybackQueueContext.decode("lib2:video:name:asc|f=") as PlaybackQueueContext.Library
        assertEquals("", root.folder)
        assertNull(root.volume)
        val all = PlaybackQueueContext.decode("lib2:video:name:asc") as PlaybackQueueContext.Library
        assertNull(all.folder)
        assertNull(all.volume)
    }

    @Test
    fun `unknown type or malformed input returns null`() {
        assertNull(PlaybackQueueContext.decode("lib:weird:name:asc|f="))
        assertNull(PlaybackQueueContext.decode("lib:audio"))
        assertNull(PlaybackQueueContext.decode("unknown:1:2:3"))
        assertNull(PlaybackQueueContext.decode("single:9:name")) // bad type code
    }

    @Test
    fun `single context round-trips`() {
        val ctx = PlaybackQueueContext.Single(MediaType.VIDEO, "Movie: Title?")
        assertEquals(ctx, roundtrip(ctx))
    }

    @Test
    fun `sort fallback for unknown sort id is NAME`() {
        val decoded = PlaybackQueueContext.decode("lib:video:bogus:asc|f=") as PlaybackQueueContext.Library
        assertEquals(SortField.NAME, decoded.sort)
        assertEquals(true, decoded.asc)
    }
}
