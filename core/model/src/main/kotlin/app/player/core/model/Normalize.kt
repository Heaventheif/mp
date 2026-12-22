package app.player.core.model

object Normalize {

    fun digitToAscii(ch: Char): Char? = when (ch) {
        in '٠'..'٩' -> '0' + (ch - '٠')
        in '۰'..'۹' -> '0' + (ch - '۰')
        else -> null
    }

    fun naturalKey(name: String): String {
        val sb = StringBuilder(name.length)
        for (ch in name) {
            sb.append(digitToAscii(ch) ?: unifyLetter(ch))
        }
        val lower = sb.toString().lowercase()
        return digitRegex.replace(lower) { it.value.padStart(10, '0') }
    }

    fun searchKey(name: String): String {
        val sb = StringBuilder(name.length)
        for (ch in name) {
            when (ch) {
                in '\u064B'..'\u065F' -> Unit
                in '\u0670'..'\u0670' -> Unit
                '\u0640' -> Unit
                'آ', 'أ', 'إ', 'ٱ' -> sb.append('ا')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                'ک' -> sb.append('ك')
                'ی' -> sb.append('ي')
                else -> {
                    val d = digitToAscii(ch)
                    if (d != null) sb.append(d) else sb.append(ch)
                }
            }
        }
        return sb.toString().lowercase()
    }

    private fun unifyLetter(ch: Char): Char = when (ch) {
        'ک' -> 'ك'
        'ی' -> 'ي'
        else -> ch
    }

    fun likeArg(q: String): String =
        searchKey(q.trim())
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")

    const val MAX_FILE_NAME_BYTES = 224

    fun utf8Bytes(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    fun truncateUtf8Bytes(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (utf8Bytes(s) <= maxBytes) return s
        val sb = StringBuilder(s.length)
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val w = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (n + w > maxBytes) break
            sb.appendCodePoint(cp)
            n += w
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private val digitRegex = Regex("\\d+")
}
