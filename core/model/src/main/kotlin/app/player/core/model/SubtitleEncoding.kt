package app.player.core.model

import java.nio.charset.Charset

object SubtitleEncoding {

    private val CP1256: Charset? = try {
        Charset.forName("windows-1256")
    } catch (_: Throwable) {
        null
    }

    fun convertEncoding(
        data: ByteArray,
        offset: Int,
        length: Int,
        detector: CharsetDetector? = null
    ): ByteArray {
        val bytes = data.copyOfRange(offset, offset + length)

        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return bytes.copyOfRange(3, bytes.size)
        }
        return decodeToString(bytes, detector).toByteArray(Charsets.UTF_8)
    }

    fun decodeToString(bytes: ByteArray, detector: CharsetDetector? = null): String {

        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        var start = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        val body = if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)

        if (isValidUtf8(body)) return String(body, Charsets.UTF_8)

        truncatedUtf8Tail(body)?.let { return String(it, Charsets.UTF_8) }

        detectCharset(body, detector)?.let { cs -> return String(body, cs) }
        return String(body, CP1256 ?: Charsets.ISO_8859_1)
    }

    private fun detectCharset(bytes: ByteArray, detector: CharsetDetector?): Charset? {
        val name = detector?.detect(bytes) ?: return null
        return try {
            when (name.uppercase()) {
                "UTF-8", "UTF8", "ASCII", "US-ASCII" -> null
                else -> Charset.forName(name)
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun isValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> i += 1

                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= bytes.size || badCont(bytes[i + 1])) return false
                    i += 2
                }

                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= bytes.size || badCont(bytes[i + 1]) || badCont(bytes[i + 2])) return false
                    if (b0 == 0xE0 && (bytes[i + 1].toInt() and 0xFF) < 0xA0) return false
                    if (b0 == 0xED && (bytes[i + 1].toInt() and 0xFF) > 0x9F) return false
                    i += 3
                }

                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= bytes.size || badCont(bytes[i + 1]) ||
                        badCont(bytes[i + 2]) || badCont(bytes[i + 3])
                    ) return false
                    if (b0 == 0xF0 && (bytes[i + 1].toInt() and 0xFF) < 0x90) return false
                    if (b0 == 0xF4 && (bytes[i + 1].toInt() and 0xFF) > 0x8F) return false
                    i += 4
                }

                else -> return false
            }
        }
        return true
    }

    fun truncatedUtf8Tail(bytes: ByteArray): ByteArray? {
        var i = 0
        var sawMultiByte = false
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val need = when {
                b0 < 0x80 -> 1
                b0 in 0xC2..0xDF -> 2
                b0 in 0xE0..0xEF -> 3
                b0 in 0xF0..0xF4 -> 4
                else -> return null
            }
            if (i + need > bytes.size) {

                for (j in i + 1 until bytes.size) if (badCont(bytes[j])) return null
                // ASCII followed by one high byte is more likely a legacy charset.
                return if (sawMultiByte) bytes.copyOf(i) else null
            }
            for (j in 1 until need) if (badCont(bytes[i + j])) return null
            if ((b0 == 0xE0 && (bytes[i + 1].toInt() and 0xFF) < 0xA0) ||
                (b0 == 0xED && (bytes[i + 1].toInt() and 0xFF) > 0x9F) ||
                (b0 == 0xF0 && (bytes[i + 1].toInt() and 0xFF) < 0x90) ||
                (b0 == 0xF4 && (bytes[i + 1].toInt() and 0xFF) > 0x8F)
            ) return null
            if (need > 1) sawMultiByte = true
            i += need
        }
        return null
    }

    private fun badCont(b: Byte): Boolean = (b.toInt() and 0xC0) != 0x80
}
