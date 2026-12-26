package app.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class SubtitleFormatsTest {

    @Test
    fun `empty bytes are not subtitles`() {
        assertFalse(SubtitleFormats.looksLikeSubtitle(ByteArray(0)))
    }

    @Test
    fun `archive magic bytes are rejected`() {
        // PK zip
        assertFalse(SubtitleFormats.looksLikeSubtitle(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)))
        // gzip
        assertFalse(SubtitleFormats.looksLikeSubtitle(byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00, 1, 2, 3, 4)))
        // rar (real signature: "Rar!" = 52 61 72 21)
        assertFalse(
            SubtitleFormats.looksLikeSubtitle(
                byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00, 1)
            )
        )
        // 7z
        assertFalse(
            SubtitleFormats.looksLikeSubtitle(
                byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0, 0)
            )
        )
    }

    @Test
    fun `html doctype is rejected`() {
        val html = "<!DOCTYPE html><html><body>hi</body></html>".toByteArray()
        assertFalse(SubtitleFormats.looksLikeSubtitle(html))
    }

    @Test
    fun `srt text is accepted`() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        assertTrue(SubtitleFormats.looksLikeSubtitle(srt))
    }

    @Test
    fun `leading plain whitespace is skipped before html detection`() {
        val html = "\n  <!DOCTYPE html>".toByteArray()
        assertFalse(SubtitleFormats.looksLikeSubtitle(html))
    }

    /**
     * BUG-35 (Phase 4 §4): a real UTF-8 BOM (EF BB BF) decodes via ISO-8859-1 to
     * three chars, so the old `trimStart('\uFEFF', ...)` could never strip it and a
     * BOM'd HTML document was classified as a subtitle. The fix strips the EF BB BF
     * prefix from the BYTES before decoding and evaluating the head.
     */
    @Test
    fun `utf8 bom followed by html is rejected (BUG-35)`() {
        val html = "\uFEFF<!DOCTYPE html><html></html>".toByteArray()
        assertFalse(SubtitleFormats.looksLikeSubtitle(html))
    }

    @Test
    fun `utf8 bom followed by html tag without doctype is rejected (BUG-35)`() {
        val html = "\uFEFF<html><body>error page</body></html>".toByteArray()
        assertFalse(SubtitleFormats.looksLikeSubtitle(html))
    }

    @Test
    fun `utf8 bom followed by valid srt content is accepted (BUG-35)`() {
        val srt = "\uFEFF1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        assertTrue(SubtitleFormats.looksLikeSubtitle(srt))
    }

    @Test
    fun `utf8 bom followed by valid vtt content is accepted (BUG-35)`() {
        val vtt = "\uFEFFWEBVTT\n\n00:01.000 --> 00:02.000\nHello\n".toByteArray()
        assertTrue(SubtitleFormats.looksLikeSubtitle(vtt))
    }

    @Test
    fun `html without bom is still rejected (BUG-35 regression guard)`() {
        val html = "<html><body>hi</body></html>".toByteArray()
        assertFalse(SubtitleFormats.looksLikeSubtitle(html))
    }

    @Test
    fun `valid srt without bom is still accepted (BUG-35 regression guard)`() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        assertTrue(SubtitleFormats.looksLikeSubtitle(srt))
    }

    @Test
    fun `utf16 bom followed by html is rejected`() {
        val html = "\uFEFF<!DOCTYPE html><html><body>error</body></html>"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + html.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + html.toByteArray(Charsets.UTF_16BE)
        assertFalse(SubtitleFormats.looksLikeSubtitle(le))
        assertFalse(SubtitleFormats.looksLikeSubtitle(be))
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        val srtLe = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + srt.toByteArray(Charsets.UTF_16LE)
        assertTrue(SubtitleFormats.looksLikeSubtitle(srtLe))
    }

    @Test
    fun `extension sets are consistent`() {
        assertTrue(SubtitleFormats.TEXT_EXT.contains("srt"))
        assertTrue(SubtitleFormats.ALL_EXT.containsAll(SubtitleFormats.TEXT_EXT))
        // bitmap formats are in ALL but not TEXT
        assertTrue(SubtitleFormats.ALL_EXT.contains("sup"))
        assertFalse(SubtitleFormats.TEXT_EXT.contains("sup"))
        // server formats are a subset of text formats
        assertTrue(SubtitleFormats.TEXT_EXT.containsAll(SubtitleFormats.SERVER_FORMATS))
    }
}

class ServerEndpointTest {

    @Test
    fun `empty and blank are acceptable`() {
        assertTrue(ServerEndpoint.looksAcceptable(""))
        assertTrue(ServerEndpoint.looksAcceptable("   "))
    }

    @Test
    fun `must be https`() {
        assertTrue(ServerEndpoint.looksAcceptable("https://example.com"))
        assertFalse(ServerEndpoint.looksAcceptable("http://example.com"))
        assertFalse(ServerEndpoint.looksAcceptable("ftp://example.com"))
    }

    @Test
    fun `userinfo query and fragment are rejected`() {
        assertFalse(ServerEndpoint.looksAcceptable("https://user:pass@example.com"))
        assertFalse(ServerEndpoint.looksAcceptable("https://example.com?q=1"))
        assertFalse(ServerEndpoint.looksAcceptable("https://example.com#f"))
    }

    @Test
    fun `missing host or garbage is rejected`() {
        assertFalse(ServerEndpoint.looksAcceptable("https://"))
        assertFalse(ServerEndpoint.looksAcceptable("not a url"))
    }

    @Test
    fun `endpointKeyOf defaults port to 443 and lowercases host`() {
        assertEquals("example.com" to 443, ServerEndpoint.endpointKeyOf("https://Example.com/api"))
        assertEquals("example.com" to 8443, ServerEndpoint.endpointKeyOf("https://example.com:8443"))
        assertEquals(null to -1, ServerEndpoint.endpointKeyOf("::::"))
    }

    @Test
    fun `invalid url yields null to -1`() {
        assertEquals(null to -1, ServerEndpoint.endpointKeyOf(""))
    }

    @Test
    fun `json error body is rejected`() {
        assertFalse(SubtitleFormats.looksLikeSubtitle("{\"error\":\"quota\"}".toByteArray()))
        assertTrue(SubtitleFormats.looksLikeSubtitle("{1}{25}Hello".toByteArray()))
    }
}
