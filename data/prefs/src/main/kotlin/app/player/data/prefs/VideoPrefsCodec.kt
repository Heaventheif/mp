package app.player.data.prefs

import app.player.core.model.VideoPrefs

object VideoPrefsCodec {

    private val KEEP = Regex("[A-Za-z0-9_\\-!.~*'()]")

    fun encodeField(s: String): String {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (c in 0x21..0x7E && KEEP.matches(ch.toString())) sb.append(ch)
            else sb.append('%').append(HEX[c ushr 4]).append(HEX[c and 0xF])
        }
        return sb.toString()
    }

    fun decodeField(s: String): String {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val h = hexVal(s[i + 1])
                val l = hexVal(s[i + 2])
                if (h >= 0 && l >= 0) {
                    out.write((h shl 4) or l)
                    i += 3
                    continue
                }
            }
            val bytes = c.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes)
            i += 1
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private val HEX = "0123456789ABCDEF".toCharArray()

    @Suppress("DEPRECATION")
    fun encode(p: VideoPrefs): String =
        "${p.delayUs}|${p.subBottom ?: ""}|${p.rotate}|${p.aspect}|${p.brightness}" +
            "|${p.subEnabled?.let { if (it) "1" else "0" } ?: ""}" +
            "|${p.subDelayUs ?: ""}|${p.subSize ?: ""}|${p.subColor ?: ""}" +

            "|${p.extSubUri?.let { encodeField(it) } ?: ""}" +
            "|${p.subTrack?.let { encodeField(it) } ?: ""}" +

            "|${p.modifiedAt}"

    @Suppress("DEPRECATION")
    fun decode(raw: String): VideoPrefs {
        val p = raw.split('|')
        val d = VideoPrefs()
        return VideoPrefs(
            delayUs = p.getOrNull(0)?.toLongOrNull() ?: d.delayUs,
            subBottom = p.getOrNull(1)?.toFloatOrNull(),
            rotate = p.getOrNull(2)?.toIntOrNull() ?: d.rotate,
            aspect = p.getOrNull(3)?.toIntOrNull() ?: d.aspect,
            brightness = p.getOrNull(4)?.toFloatOrNull() ?: d.brightness,

            subEnabled = p.getOrNull(5)?.let { when (it) { "1" -> true; "0" -> false; else -> null } },
            subDelayUs = p.getOrNull(6)?.toLongOrNull(),
            subSize = p.getOrNull(7)?.toFloatOrNull(),
            subColor = p.getOrNull(8)?.toIntOrNull(),
            extSubUri = p.getOrNull(9)?.takeIf { it.isNotEmpty() }?.let { decodeField(it) },
            subTrack = p.getOrNull(10)?.takeIf { it.isNotEmpty() }?.let { decodeField(it) },

            modifiedAt = p.getOrNull(11)?.toLongOrNull() ?: 0L
        )
    }

    fun decodeStrict(raw: String): VideoPrefs? {
        if (raw.isEmpty()) return null
        val p = raw.split('|')
        fun f(i: Int): String? = p.getOrNull(i)

        if (f(0)?.toLongOrNull() == null) return null
        if (f(1)?.takeIf { it.isNotEmpty() }?.let { it.toFloatOrNull()?.isFinite() != true } == true) return null
        if (f(2)?.toIntOrNull() == null) return null
        if (f(3)?.toIntOrNull() == null) return null
        if (f(4)?.toFloatOrNull()?.isFinite() != true) return null
        if (f(5)?.takeIf { it.isNotEmpty() }?.let { it != "1" && it != "0" } == true) return null
        if (f(6)?.takeIf { it.isNotEmpty() }?.let { it.toLongOrNull() == null } == true) return null
        if (f(7)?.takeIf { it.isNotEmpty() }?.let { it.toFloatOrNull()?.isFinite() != true } == true) return null
        if (f(8)?.takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() == null } == true) return null
        if (f(11)?.takeIf { it.isNotEmpty() }?.let { it.toLongOrNull() == null } == true) return null
        return decode(raw)
    }
}
