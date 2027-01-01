package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleEncodingTest {

    private val arabic = "مرحبا"

    private fun cp1256(s: String): ByteArray = s.toByteArray(charset("windows-1256"))

    @Test
    fun `one stray byte in a UTF-8 file keeps UTF-8`() {
        val utf8 = arabic.toByteArray(Charsets.UTF_8)
        val bytes = utf8 + byteArrayOf(0x92.toByte()) + utf8
        val text = SubtitleEncoding.decodeToString(bytes)
        assertEquals(arabic + "\uFFFD" + arabic, text)
    }

    @Test
    fun `legacy Arabic still falls back to CP1256`() {
        assertEquals(arabic, SubtitleEncoding.decodeToString(cp1256(arabic)))
    }

    @Test
    fun `UTF-16LE without BOM is detected`() {
        val text = "1\r\n00:00:01,000 --> 00:00:03,000\r\nHello\r\n"
        assertEquals(text, SubtitleEncoding.decodeToString(text.toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun `UTF-16BE without BOM is detected`() {
        val text = "1\r\n00:00:01,000 --> 00:00:03,000\r\nHello\r\n"
        assertEquals(text, SubtitleEncoding.decodeToString(text.toByteArray(Charsets.UTF_16BE)))
    }

    @Test
    fun `BOM with valid UTF-8 passes the bytes through unchanged`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = arabic.toByteArray(Charsets.UTF_8)
        val out = SubtitleEncoding.convertEncoding(bom + body, 0, bom.size + body.size)
        assertTrue(out.toString(Charsets.UTF_8) == arabic)
        assertTrue(body contentEquals out)
    }

    @Test
    fun `BOM followed by a stray byte is decoded, not passed through`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = arabic.toByteArray(Charsets.UTF_8)
        val out = SubtitleEncoding.convertEncoding(bom + body + byteArrayOf(0x92.toByte()) + body, 0, bom.size + 2 * body.size + 1)
        val text = out.toString(Charsets.UTF_8)
        assertEquals(arabic + "\uFFFD" + arabic, text)
        assertFalse(text.startsWith("\uFEFF"))
    }
}
