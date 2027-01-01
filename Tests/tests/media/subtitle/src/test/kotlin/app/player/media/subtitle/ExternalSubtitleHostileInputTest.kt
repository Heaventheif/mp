package app.player.media.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Malformed timestamps and hostile cue text must not abort or stall a parse. */
class ExternalSubtitleHostileInputTest {

    @Test
    fun `an absurd TTML hour count skips one cue, not the rest of the file`() {
        val raw = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body><div>
                <p begin="00:00:01.000" end="00:00:02.000">first</p>
                <p begin="99999999999999999999:00:00" end="99999999999999999999:00:05">broken</p>
                <p begin="00:00:03.000" end="00:00:04.000">last</p>
              </div></body>
            </tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(listOf(ExternalSubtitle.Entry(1000, 2000, "first"), ExternalSubtitle.Entry(3000, 4000, "last")), out)
    }

    @Test
    fun `an ASS hour count that would overflow is rejected`() {
        val raw = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,ok
            Dialogue: 0,2562047788015216:00:00.00,2562047788015216:00:05.00,Default,,0,0,0,,wrapped
            Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,fine
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(listOf(ExternalSubtitle.Entry(1000, 2000, "ok"), ExternalSubtitle.Entry(3000, 4000, "fine")), out)
    }

    @Test
    fun `an unterminated tag run is scanned in bounded time`() {
        val cue = "1\r\n00:00:01,000 --> 00:00:05,000\r\n" + "<a".repeat(100_000) + "\r\n"
        val started = System.nanoTime()
        val out = ExternalSubtitle.parse(cue)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(1, out.size)
        assertEquals("<a".repeat(100_000), out[0].text)
        assertTrue("scan took ${elapsedMs}ms", elapsedMs < 5_000)
    }
}
