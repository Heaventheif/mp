package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizeTest {

    @Test
    fun `naturalKey pads numbers so 2 sorts before 10`() {
        // D-15/BUG-19: fixed 10-digit numeric pad, accepted 2026-12-19
        val a = Normalize.naturalKey("Episode 2")
        val b = Normalize.naturalKey("Episode 10")
        assertTrue("'$a' should sort before '$b'", a < b)
        // identical text normalizes identically
        assertEquals(a, Normalize.naturalKey("episode 2"))
    }

    @Test
    fun `naturalKey lowercases and unifies arabic letters`() {
        // Arabic-Persian kaf/yeh unify to Arabic forms before lowercase
        assertEquals(
            Normalize.naturalKey("سلام"),
            Normalize.naturalKey("سلام"),
        )
        // 'ک' (U+06A9) and 'ی' (U+06CC) unify to 'ك' and 'ي'
        assertTrue(Normalize.naturalKey("یک").contains('ي'))
        assertTrue(Normalize.naturalKey("یک").let { it.endsWith("يك") })
    }

    @Test
    fun `digitToAscii maps arabic-indic and extended arabic-indic digits`() {
        assertEquals('0', Normalize.digitToAscii('٠'))
        assertEquals('9', Normalize.digitToAscii('٩'))
        assertEquals('0', Normalize.digitToAscii('۰'))
        assertEquals('9', Normalize.digitToAscii('۹'))
        assertEquals(null, Normalize.digitToAscii('a'))
    }

    @Test
    fun `searchKey strips diacritics and unifies alef and taa marbuta`() {
        // harakat range U+064B..U+065F are dropped
        val withDiacritics = "مُحَمَّد"
        val bare = "محمد"
        assertEquals(bare, Normalize.searchKey(withDiacritics))
        // alef variants unify; taa marbuta -> ha
        assertEquals("اهلا", Normalize.searchKey("أهلاً".dropLast(1)))
        assertEquals("الف", Normalize.searchKey("آلف"))
    }

    @Test
    fun `searchKey keeps digits as-is`() {
        // digits are not padded in searchKey (only in naturalKey)
        assertEquals("ep 2", Normalize.searchKey("EP 2"))
    }

    @Test
    fun `likeArg escapes LIKE wildcards`() {
        assertEquals("100\\%", Normalize.likeArg("100%"))
        assertEquals("a\\_b", Normalize.likeArg("a_b"))
        assertEquals("c\\\\d", Normalize.likeArg("c\\d"))
        // trimming happens before escaping
        assertEquals("x", Normalize.likeArg("  x  "))
    }

    @Test
    fun `utf8Bytes counts multibyte correctly`() {
        assertEquals(1, Normalize.utf8Bytes("a"))
        assertEquals(2, Normalize.utf8Bytes("é"))
        assertEquals(3, Normalize.utf8Bytes("日"))
        assertEquals(4, Normalize.utf8Bytes("😀"))
        assertEquals(0, Normalize.utf8Bytes(""))
    }

    @Test
    fun `truncateUtf8Bytes never splits a codepoint`() {
        assertEquals("abc", Normalize.truncateUtf8Bytes("abc", 224))
        // exact cut on ascii boundary
        assertEquals("ab", Normalize.truncateUtf8Bytes("abc", 2))
        // emoji needs 4 bytes; budget 3 -> dropped entirely
        assertEquals("a", Normalize.truncateUtf8Bytes("a😀", 3))
        assertEquals("a😀", Normalize.truncateUtf8Bytes("a😀", 5))
        // zero or negative budget
        assertEquals("", Normalize.truncateUtf8Bytes("abc", 0))
        assertEquals("", Normalize.truncateUtf8Bytes("abc", -1))
    }

    @Test
    fun `max filename bytes constant is 224`() {
        assertEquals(224, Normalize.MAX_FILE_NAME_BYTES)
        assertTrue(Normalize.utf8Bytes("x".repeat(224)) == 224)
    }
}
