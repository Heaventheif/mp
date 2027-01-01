package app.player.media.subtitle

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.lang.ref.WeakReference

object ExternalSubtitle {

    data class Entry(val startMs: Long, val endMs: Long, val text: String)

    internal const val DEFAULT_TTML_TICK_RATE = 1.0
    // Longer hour counts are corrupt input, not a cue time.
    private const val MAX_HOURS = 9_999L
    private const val MAX_TTML_ENTRIES = 50_000
    private const val MAX_TTML_CUE_CHARS = 8_192

    private val TIME_LINE = Regex(
        """(\d{1,3}:)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,3}:)?(\d{1,2}):(\d{2})[,.](\d{1,3})"""
    )
    private val ISO_DURATION = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?""")
    // Also strips WebVTT inline cue timestamps such as <00:01:23.456>.
    // Tag bodies are length-bounded: an unterminated "<a" run must not make the
    // scan quadratic on hostile cue text.
    private val TAGS = Regex(
        """</?[a-zA-Z][^>]{0,400}>|\{\\[^}]{0,200}\}|<(?:\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3}>"""
    )
    private val MULTI_SPACE = Regex("[ \\t]+")
    private val COLON_TIME = Regex("""(\d{1,5}):(\d{1,2})(?::(\d{1,2})(?:[.,](\d{1,3}))?)?""")
    private val TICK_TIME = Regex("""(\d{1,15}(?:\.\d{1,6})?)(ms|s|t|h|m)?""", RegexOption.IGNORE_CASE)
    // M3/U2: basic formatting is PRESERVED for the renderer; only these
    // tags survive the generic strip, plus {\anN} position overrides.
    private val KEPT_TAGS = setOf("<i>", "</i>", "<b>", "</b>", "<u>", "</u>")
    // The keyword must stand alone: "Notebook" is a valid cue identifier.
    private val VTT_NON_CUE = Regex("""^(NOTE|STYLE|REGION)([ \t\n]|$)""", RegexOption.IGNORE_CASE)
    private val AN_OVERRIDE = Regex("""\{\\an\d\}""")
    private val XML_DECL = Regex("""<\?xml|<tt\b|<tt:tt\b""", RegexOption.IGNORE_CASE)

    fun parse(raw: String, onError: ((Exception) -> Unit)? = null): List<Entry> {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

        val isVtt = text.startsWith("WEBVTT", ignoreCase = true)
        val list = when {
            looksLikeTtml(text) -> parseTtml(text, onError)
            text.contains("[Events]") || text.contains("[Script Info]") ||
                text.lineSequence().any { it.trimStart().startsWith("Dialogue:", ignoreCase = true) } -> parseAss(text)
            else -> parseTimed(text, isVtt)
        }
        return list.sortedBy { it.startMs }
    }

    private fun looksLikeTtml(text: String): Boolean =
        XML_DECL.containsMatchIn(text) && text.contains("<p", ignoreCase = true)

    private fun ms(h: String?, m: String, s: String, frac: String): Long {
        val hours = h?.trimEnd(':')?.toLongOrNull() ?: 0L
        val millis = frac.padEnd(3, '0').take(3).toLong()
        return ((hours * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + millis
    }

    private fun clean(s: String): String =
        decodeEntities(stripTags(s))
            .lines().joinToString("\n") { it.trim() }.trim()

    private val NUMERIC_ENTITY = Regex("&#(x?[0-9a-fA-F]+);")

    private fun decodeEntities(s: String): String {
        var out = s
            .replace("&nbsp;", " ").replace("&#160;", " ")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&#39;", "'").replace("&#34;", "\"")
            .replace("&mdash;", "\u2014").replace("&ndash;", "\u2013")
            .replace("&hellip;", "\u2026")
            .replace("&lrm;", "\u200E").replace("&rlm;", "\u200F")
        if (out.contains("&#")) {
            out = NUMERIC_ENTITY.replace(out) { m ->
                val raw = m.groupValues[1]
                val code = if (raw.startsWith("x", ignoreCase = true)) {
                    raw.substring(1).toIntOrNull(16)
                } else raw.toIntOrNull()
                if (code != null && code in 1..0x10FFFF && code !in 0xD800..0xDFFF) {
                    String(Character.toChars(code))
                } else m.value
            }
        }
        return out.replace("&amp;", "&")
    }

    /**
     * Parses each ASS {...} override block tag by tag: keeps \anN and maps
     * \i1/\i0, \b1/\b0, \u1/\u0 to <i>/<b>/<u>; drops the rest. Text inside a
     * vector drawing (\pN with N > 0) is discarded until \p0 or the cue end.
     */
    private fun assOverrides(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        var drawing = false
        while (i < s.length) {
            val c = s[i]
            if (c == '{') {
                val end = s.indexOf('}', i + 1)
                if (end < 0) {
                    if (!drawing) out.append(s, i, s.length)
                    break
                }
                val block = s.substring(i + 1, end)
                var j = 0
                while (j < block.length) {
                    if (block[j] != '\\') { j++; continue }
                    var k = j + 1
                    while (k < block.length && block[k] != '\\') k++
                    val token = block.substring(j + 1, k).trim().lowercase()
                    when {
                        token.length == 3 && token.startsWith("an") &&
                            token[2] in '1'..'9' -> out.append("{\\").append(token).append('}')
                        token == "i1" -> out.append("<i>")
                        token == "i0" -> out.append("</i>")
                        token == "b1" -> out.append("<b>")
                        token == "b0" -> out.append("</b>")
                        token == "u1" -> out.append("<u>")
                        token == "u0" -> out.append("</u>")
                        token.length >= 2 && token[0] == 'p' &&
                            token.substring(1).all { it.isDigit() } -> {
                            drawing = (token.substring(1).toIntOrNull() ?: 0) > 0
                        }
                    }
                    j = k
                }
                i = end + 1
            } else {
                if (!drawing) out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** Strips all tags/overrides EXCEPT <i>/<b>/<u> (any case) and {\anN}. */
    private fun stripTags(s: String): String {
        return s.replace(TAGS) { m ->
            when {
                m.value.lowercase() in KEPT_TAGS -> m.value
                AN_OVERRIDE.matches(m.value) -> m.value
                else -> ""
            }
        }
    }

    private fun cleanTtml(s: String): String =
        s.lines().joinToString("\n") { it.trim().replace(MULTI_SPACE, " ") }.trim()

    private fun parseTimed(text: String, isVtt: Boolean): List<Entry> {
        val out = ArrayList<Entry>()
        for (block in text.split(Regex("\n[ \t]*\n+"))) {

            if (isVtt && VTT_NON_CUE.containsMatchIn(block)) continue
            val lines = block.split('\n')
            val idx = lines.indexOfFirst { it.contains("-->") }
            if (idx < 0) continue
            val m = TIME_LINE.find(lines[idx]) ?: continue
            val g = m.groupValues
            val start = ms(g[1].ifEmpty { null }, g[2], g[3], g[4])
            val end = ms(g[5].ifEmpty { null }, g[6], g[7], g[8])
            val body = clean(lines.drop(idx + 1).joinToString("\n"))
            if (body.isNotEmpty() && end > start) out.add(Entry(start, end, body))
        }
        return out
    }

    private fun assTime(s: String): Long? {
        val p = s.trim().split(':', '.')
        if (p.size != 4) return null
        val h = p[0].toLongOrNull() ?: return null
        val m = p[1].toLongOrNull() ?: return null
        val sec = p[2].toLongOrNull() ?: return null
        val cs = p[3].padEnd(2, '0').take(2).toLongOrNull() ?: return null
        if (h > MAX_HOURS) return null
        return ((h * 60 + m) * 60 + sec) * 1000 + cs * 10
    }

    private fun parseAss(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var iStart = 1; var iEnd = 2; var iText = 9; var fields = 10
        for (line in text.split('\n')) {
            val l = line.trim()
            if (l.startsWith("Format:", true) && l.contains("Start", true) && l.contains("Text", true)) {
                val cols = l.substringAfter(':').split(',').map { it.trim().lowercase() }
                iStart = cols.indexOf("start"); iEnd = cols.indexOf("end")
                iText = cols.indexOf("text"); fields = cols.size
            } else if (l.startsWith("Dialogue:", true)) {
                val parts = l.substringAfter(':').trimStart().split(',', limit = fields)
                if (parts.size < fields || iStart < 0 || iEnd < 0 || iText < 0) continue
                val s = assTime(parts[iStart]) ?: continue
                val e = assTime(parts[iEnd]) ?: continue
                val body = clean(assOverrides(parts[iText]).replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "))
                if (body.isNotEmpty() && e > s) out.add(Entry(s, e, body))
            }
        }
        return out
    }

    private fun ttmlTime(s: String, tickRate: Double = DEFAULT_TTML_TICK_RATE): Long? {
        ISO_DURATION.matchEntire(s.trim())?.let { m ->
            val g = m.groupValues
            if (g[1].isEmpty() && g[2].isEmpty() && g[3].isEmpty()) return null
            val h = g[1].toLongOrNull() ?: 0L
            val min = g[2].toLongOrNull() ?: 0L
            val sec = g[3].toDoubleOrNull() ?: 0.0
            return (h * 3_600_000) + (min * 60_000) + (sec * 1000).toLong()
        }
        val t = s.trim().removePrefix("PT")
        COLON_TIME.matchEntire(t)?.let { m ->
            val g = m.groupValues
            // Bounded groups and toLongOrNull: a hostile hour count must not throw
            // out of the whole parse or wrap the timestamp.
            val h = g[1].toLongOrNull() ?: return null
            val min = g[2].toLongOrNull() ?: return null
            val sec = g[3].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
            val ms = g[4].takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.take(3)?.toLongOrNull() ?: 0L
            if (h > MAX_HOURS) return null
            return ((h * 60 + min) * 60 + sec) * 1000 + ms
        }

        TICK_TIME.matchEntire(t)?.let { m ->
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            return when (m.groupValues[2].lowercase()) {
                "ms" -> v.toLong()
                "s", "" -> (v * 1000).toLong()
                "h" -> (v * 3_600_000).toLong()
                "m" -> (v * 60_000).toLong()
                "t" -> if (tickRate > 0.0) (v * 1000.0 / tickRate).toLong() else null
                else -> null
            }
        }
        return null
    }

    private fun parseTtml(text: String, onError: ((Exception) -> Unit)? = null): List<Entry> {
        val out = ArrayList<Entry>()
        var tickRate = DEFAULT_TTML_TICK_RATE
        try {
            val xp = XmlPullParserFactory.newInstance().newPullParser()
            // Subtitle files are untrusted: never resolve DTD-declared entities.
            runCatching { xp.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            xp.setInput(StringReader(text))
            var inP = false
            var pStart = 0L
            var pEnd = 0L
            val sb = StringBuilder()
            var event = xp.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = xp.name.lowercase()
                        if (tag == "tt") {
                            tickRate = attr(xp, "tickRate")?.toDoubleOrNull()
                                ?.takeIf { it.isFinite() && it > 0.0 }
                                ?: DEFAULT_TTML_TICK_RATE
                        } else if (tag == "p") {
                            if (out.size >= MAX_TTML_ENTRIES) break
                            inP = true
                            sb.setLength(0)
                            val begin = attr(xp, "begin")?.let { ttmlTime(it, tickRate) }
                            if (begin == null) {

                                inP = false
                            } else {
                                pStart = begin
                                pEnd = attr(xp, "end")?.let { ttmlTime(it, tickRate) }
                                    ?: attr(xp, "dur")?.let { ttmlTime(it, tickRate) }
                                        ?.let { begin + it }

                                    ?: pStart
                            }
                        } else if (inP && tag == "br" && sb.length < MAX_TTML_CUE_CHARS) {
                            sb.append('\n')
                        }

                    }

                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (inP && sb.length < MAX_TTML_CUE_CHARS) {
                        val chunk = xp.text ?: ""
                        val remaining = MAX_TTML_CUE_CHARS - sb.length
                        if (chunk.length <= remaining) sb.append(chunk)
                        else sb.append(chunk, 0, remaining)
                    }

                    XmlPullParser.END_TAG -> {
                        if (xp.name.lowercase() == "p") {
                            if (inP && pEnd > pStart) {
                                val t = cleanTtml(sb.toString())
                                if (t.isNotEmpty() && out.size < MAX_TTML_ENTRIES) {
                                    out.add(Entry(pStart, pEnd, t))
                                }
                            }
                            inP = false
                        }
                    }
                }
                event = xp.next()
            }
        } catch (e: XmlPullParserException) {
            onError?.invoke(e)
        } catch (e: Exception) {
            onError?.invoke(e)
        }
        return out
    }

    private fun attr(xp: XmlPullParser, name: String): String? {
        for (i in 0 until xp.attributeCount) {
            val raw = xp.getAttributeName(i)
            if (raw.substringAfter(':').equals(name, ignoreCase = true)) {
                return xp.getAttributeValue(i)
            }
        }
        return null
    }

    private class Index(val maxEndPrefix: LongArray)

    // Identity-keyed bounded cache: lookup compares instances only, and the
    // list is held through a WeakReference so a replaced subtitle list can be
    // collected. At most 4 index arrays are retained; cleared slots are pruned.
    private class IdentityIndexCache(private val maxSize: Int = 4) {
        private class Slot(val key: WeakReference<List<Entry>>, val index: Index)
        private val slots = ArrayList<Slot>(maxSize)
        fun get(list: List<Entry>): Index? {
            val it = slots.iterator()
            while (it.hasNext()) {
                val slot = it.next()
                val key = slot.key.get()
                if (key == null) {
                    it.remove()
                } else if (key === list) {
                    return slot.index
                }
            }
            return null
        }
        fun put(list: List<Entry>, index: Index) {
            slots.removeAll { val key = it.key.get(); key == null || key === list }
            while (slots.size >= maxSize) slots.removeAt(0)
            slots.add(Slot(WeakReference(list), index))
        }
    }

    private val indexLock = Any()
    private val indexes = IdentityIndexCache()

    private fun indexFor(list: List<Entry>): Index = synchronized(indexLock) {
        indexes.get(list) ?: Index(buildPrefix(list)).also { indexes.put(list, it) }
    }

    private fun buildPrefix(list: List<Entry>): LongArray {
        val prefix = LongArray(list.size)
        var m = Long.MIN_VALUE
        for (i in list.indices) {
            if (list[i].endMs > m) m = list[i].endMs
            prefix[i] = m
        }
        return prefix
    }

    /** All cue texts active at [posMs], in ascending source order. */
    fun activeEntriesAt(list: List<Entry>, posMs: Long): List<String> {
        if (list.isEmpty() || posMs < 0) return emptyList()
        var lo = 0; var hi = list.size - 1; var last = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].startMs <= posMs) { last = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (last < 0) return emptyList()
        val prefix = indexFor(list).maxEndPrefix
        // Scan backward; stop once no earlier cue can still be active.
        val reversed = ArrayList<String>(2)
        var i = last
        while (i >= 0 && prefix[i] > posMs) {
            if (list[i].endMs > posMs) reversed.add(list[i].text)
            i--
        }
        reversed.reverse()
        return reversed
    }

    fun activeAt(list: List<Entry>, posMs: Long): String? =
        activeEntriesAt(list, posMs).takeIf { it.isNotEmpty() }?.joinToString("\n")
}
