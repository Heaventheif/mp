package app.player.media.subtitle

import app.player.media.subtitle.ExternalSubtitle.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSubtitleSrtTest {

    @Test
    fun `valid srt with two entries`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,500
            Hello world

            2
            00:00:03,000 --> 00:00:04,000
            Second line
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(2, out.size)
        assertEquals(Entry(1000, 2500, "Hello world"), out[0])
        assertEquals(Entry(3000, 4000, "Second line"), out[1])
    }

    @Test
    fun `entries are sorted by start time`() {
        val raw = """
            2
            00:00:10,000 --> 00:00:11,000
            Later

            1
            00:00:01,000 --> 00:00:02,000
            Earlier
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("Earlier", out[0].text)
        assertEquals("Later", out[1].text)
    }

    @Test
    fun `empty and blank input produce no entries`() {
        assertEquals(0, ExternalSubtitle.parse("").size)
        assertEquals(0, ExternalSubtitle.parse("   \n \n").size)
    }

    @Test
    fun `malformed timestamp blocks are skipped`() {
        val raw = """
            1
            not a timestamp --> 00:00:02,000
            Broken

            2
            00:00:03,000 --> 00:00:04,000
            Works
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals("Works", out[0].text)
    }

    @Test
    fun `zero or negative duration entries are dropped`() {
        val raw = """
            1
            00:00:05,000 --> 00:00:05,000
            Same time

            2
            00:00:06,000 --> 00:00:05,000
            Backwards
        """.trimIndent()
        assertEquals(0, ExternalSubtitle.parse(raw).size)
    }

    @Test
    fun `three digit hours are accepted (R2-11)`() {
        val raw = """
            1
            100:00:01,000 --> 100:00:02,000
            Long clip
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals(100L * 3_600_000 + 1000L, out[0].startMs)
    }

    @Test
    fun `bom and crlf are normalized`() {
        // BOM at the very start is removed by parse(); CRLF becomes LF
        val raw = "\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\r\nLine one"
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals("Line one", out[0].text)
    }

    @Test
    fun `basic formatting and an-position overrides are preserved for the renderer`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,000
            {\an8}<i>Bold</i> and {\fs20}plain
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        // M3: <i>/<b>/<u> and {\anN} survive so OutlineSubtitleView can render
        // them; unrelated overrides ({\fs20}) are still stripped.
        assertEquals("{\\an8}<i>Bold</i> and plain", out[0].text)
    }

    @Test
    fun `webvtt inline cue timestamps are stripped`() {
        val raw = """
            WEBVTT

            00:00:01.000 --> 00:00:02.000
            <00:00:01.500>Keep this
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("Keep this", out[0].text)
    }

    @Test
    fun `entities are decoded`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,000
            a &amp; b &lt;c&gt; &quot;d&quot; &#39;e&#39;
        """.trimIndent()
        assertEquals("a & b <c> \"d\" 'e'", ExternalSubtitle.parse(raw)[0].text)
    }

    @Test
    fun `comma and dot fraction separators are both accepted`() {
        val a = ExternalSubtitle.parse("1\n00:00:01,500 --> 00:00:02,000\nx")
        val b = ExternalSubtitle.parse("1\n00:00:01.500 --> 00:00:02.000\nx")
        assertEquals(a[0].startMs, b[0].startMs)
        assertEquals(1500L, a[0].startMs)
    }
}

class ExternalSubtitleVttTest {

    @Test
    fun `note style and region blocks are skipped`() {
        val raw = """
            WEBVTT

            NOTE this is a comment

            STYLE
            ::cue { color: red }

            REGION
            id:fred

            00:00:01.000 --> 00:00:02.000
            Real cue
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals("Real cue", out[0].text)
    }

    @Test
    fun `hours may be omitted`() {
        val raw = "WEBVTT\n\n00:01.000 --> 00:02.000\nShort"
        val out = ExternalSubtitle.parse(raw)
        assertEquals(Entry(1000, 2000, "Short"), out[0])
    }

    @Test
    fun `non vtt without arrow blocks yield nothing`() {
        assertEquals(0, ExternalSubtitle.parse("just some text\nno timestamps").size)
    }
}

class ExternalSubtitleAssTest {

    private val header = """
        [Script Info]
        Title: x

        [V4+ Styles]
        Format: Name, Fontname

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    """.trimIndent()

    @Test
    fun `dialogue lines parse with default field layout`() {
        val raw = header + "\n" +
            "Dialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,Hello \\Nworld"
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals(Entry(1000, 2500, "Hello\nworld"), out[0])
    }

    @Test
    fun `custom format column order is honored`() {
        val raw = """
            [Events]
            Format: Text, Start, End
            Dialogue: First,0:00:01.00,0:00:02.00
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        // fields = 3: Text=0, Start=1, End=2
        assertEquals(1, out.size)
        assertEquals("First", out[0].text)
        assertEquals(1000L, out[0].startMs)
        assertEquals(2000L, out[0].endMs)
    }

    @Test
    fun `centisecond precision converts to ms`() {
        val raw = header + "\nDialogue: 0,0:00:01.05,0:00:01.10,Default,,0,0,0,,x"
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1050L, out[0].startMs)
        assertEquals(1100L, out[0].endMs)
    }

    @Test
    fun `hard space escape becomes a space`() {
        val raw = header + "\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,a\\hb"
        assertEquals("a b", ExternalSubtitle.parse(raw)[0].text)
    }

    @Test
    fun `missing time yields no entry`() {
        val raw = header + "\nDialogue: 0,bad,0:00:02.00,Default,,0,0,0,,x"
        assertEquals(0, ExternalSubtitle.parse(raw).size)
    }
}

class ExternalSubtitleTtmlTest {

    @Test
    fun `basic ttml parses`() {
        val raw = """
            <tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en">
              <body><div>
                <p begin="00:00:01.000" end="00:00:02.500">Hello TTML</p>
              </div></body>
            </tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals(Entry(1000, 2500, "Hello TTML"), out[0])
    }

    @Test
    fun `combined ISO durations are supported (R2-11)`() {
        val raw = """
            <tt><body><div>
              <p begin="PT1H2M3.5S" end="PT1H2M4S">ISO</p>
            </div></body></tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        // 1h = 3,600,000 + 2m = 120,000 + 3.5s = 3,500 -> 3,723,500
        assertEquals(3_600_000L + 120_000L + 3_500L, out[0].startMs)
        assertEquals(3_600_000L + 120_000L + 4_000L, out[0].endMs)
    }

    @Test
    fun `colon clock time without seconds works`() {
        val raw = "<tt><body><div><p begin=\"00:01\" end=\"00:01:05\">x</p></div></body></tt>"
        val out = ExternalSubtitle.parse(raw)
        // 00:01 = 1 minute = 60,000 ms; 00:01:05 = 65,000 ms
        assertEquals(60_000L, out[0].startMs)
        assertEquals(65_000L, out[0].endMs)
    }

    @Test
    fun `dur attribute extends an implicit end`() {
        val raw = "<tt><body><div><p begin=\"00:00:10.000\" dur=\"2s\">y</p></div></body></tt>"
        val out = ExternalSubtitle.parse(raw)
        assertEquals(10_000L, out[0].startMs)
        assertEquals(12_000L, out[0].endMs)
    }

    @Test
    fun `tickRate t unit converts using the declared rate`() {
        val raw = """
            <tt xmlns="t" tickRate="10">
              <body><div><p begin="20t" end="40t">ticks</p></div></body>
            </tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals(2000L, out[0].startMs) // 20 ticks at 10/s = 2 s
        assertEquals(4000L, out[0].endMs)
    }

    @Test
    fun `br becomes newline and text is whitespace-collapsed`() {
        val raw = """
            <tt><body><div>
              <p begin="00:00:01.000" end="00:00:02.000">Line   one<br/>line   two</p>
            </div></body></tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("Line one\nline two", out[0].text)
    }

    @Test
    fun `p without parsable begin is dropped`() {
        val raw = "<tt><body><div><p end=\"00:00:02.000\">no begin</p></div></body></tt>"
        assertEquals(0, ExternalSubtitle.parse(raw).size)
    }

    @Test
    fun `doctype is tolerated and not processed (BUG-32)`() {
        val raw = """
            <?xml version="1.0" ?>
            <!DOCTYPE tt [
              <!ENTITY evil "SYSTEM CRASH ATTEMPT">
            ]>
            <tt><body><div><p begin="00:00:01.000" end="00:00:02.000">ok</p></div></body></tt>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals(1, out.size)
        assertEquals("ok", out[0].text)
    }

    @Test
    fun `malformed xml yields no entries instead of throwing`() {
        val raw = "<tt><body><div><p begin=\"00:00:01.000\">unclosed"
        val out = ExternalSubtitle.parse(raw)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `tt without any p falls back to timed parsing`() {
        val raw = "<tt>header only, no cues"
        assertEquals(0, ExternalSubtitle.parse(raw).size)
    }
}

class ExternalSubtitleActiveAtTest {

    private val cues = listOf(
        Entry(1000, 2000, "one"),
        Entry(1500, 2500, "two"),
        Entry(10_000, 11_000, "later"),
    )

    @Test
    fun `overlapping cues are joined in order`() {
        assertEquals("one\ntwo", ExternalSubtitle.activeAt(cues, 1600))
    }

    @Test
    fun `no cue before the first start`() {
        assertEquals(null, ExternalSubtitle.activeAt(cues, 0))
        assertEquals(null, ExternalSubtitle.activeAt(cues, 999))
    }

    @Test
    fun `position inside exactly one cue`() {
        assertEquals("two", ExternalSubtitle.activeAt(cues, 2400))
    }

    @Test
    fun `end boundary is exclusive`() {
        // 2000 is past cue one's end but still inside cue two
        assertEquals("two", ExternalSubtitle.activeAt(cues, 2000))
        // just before one's end both are active
        assertEquals("one\ntwo", ExternalSubtitle.activeAt(cues, 1999))
        // after the last end nothing is active
        assertEquals(null, ExternalSubtitle.activeAt(cues, 2500))
    }

    @Test
    fun `negative position and empty list are null`() {
        assertEquals(null, ExternalSubtitle.activeAt(cues, -1))
        assertEquals(null, ExternalSubtitle.activeAt(emptyList(), 5))
    }
}

/** H4/U2.5: uppercase tags are preserved like lowercase ones. */
class ExternalSubtitleCasePreservationTest {

    @Test
    fun `uppercase I B U tags are kept`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,000
            <I>Italic</I> and <B>bold</B> and <U>under</U>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("<I>Italic</I> and <B>bold</B> and <U>under</U>", out[0].text)
    }

    @Test
    fun `mixed case tags are kept`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,000
            <i>one</i> <B>two</B> <u>three</U>
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("<i>one</i> <B>two</B> <u>three</U>", out[0].text)
    }

    @Test
    fun `uppercase unrelated tags are still stripped`() {
        val raw = """
            1
            00:00:01,000 --> 00:00:02,000
            <FONT COLOR="x">styled</FONT> plain
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        assertEquals("styled plain", out[0].text)
    }
}

/** 9: combined ASS override blocks keep their tags and vector drawings are dropped. */
class ExternalSubtitleAssOverridesTest {

    private fun ass(text: String): String {
        val raw = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,$text
        """.trimIndent()
        val out = ExternalSubtitle.parse(raw)
        return out.firstOrNull()?.text ?: ""
    }

    @Test
    fun `combined an and italic block keeps both`() {
        assertEquals("{\\an8}<i>Sign</i>", ass("{\\an8\\i1}Sign{\\i0}"))
    }

    @Test
    fun `combined italic and bold block keeps both`() {
        assertEquals("<i><b>Both</b></i>", ass("{\\i1\\b1}Both{\\b0\\i0}"))
    }

    @Test
    fun `underline maps to u tags`() {
        assertEquals("<u>Under</u>", ass("{\\u1}Under{\\u0}"))
    }

    @Test
    fun `vector drawing data is discarded until p0`() {
        assertEquals("Hi!", ass("Hi{\\p1}m 0 0 l 100 0{\\p0}!"))
        assertEquals("", ass("{\\p1}m 0 0 l 100 0"))
    }

    @Test
    fun `pos pbo bord blur and weighted bold are not confused with p or b tags`() {
        assertEquals("Text", ass("{\\pos(10,20)\\pbo5\\bord2\\blur1\\fs20\\b700}Text"))
    }

    @Test
    fun `vtt cue identifier starting with a keyword is kept`() {
        val vtt = "WEBVTT\n\nNotebook\n00:00:01.000 --> 00:00:02.000\nHello\n\nNOTE hidden\n00:00:03.000 --> 00:00:04.000\nNo\n"
        assertEquals(listOf("Hello"), ExternalSubtitle.parse(vtt).map { it.text })
    }
}
