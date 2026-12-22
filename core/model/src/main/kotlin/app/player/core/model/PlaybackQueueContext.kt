package app.player.core.model

sealed interface PlaybackQueueContext {

    data class Library(
        val type: MediaType,
        val sort: SortField,
        val asc: Boolean,
        val folder: String? = null,
        val volume: String? = null,
        val query: String? = null
    ) : PlaybackQueueContext {
        override fun encode(): String =
            encodeLibrary(type, sort, asc, folder, volume, query)
    }

    data object History : PlaybackQueueContext {
        override fun encode(): String = "hist"
    }

    data class Single(
        val type: MediaType,
        val displayName: String
    ) : PlaybackQueueContext {
        override fun encode(): String =
            "single:${type.code}:${percentEncode(displayName)}"
    }

    fun encode(): String

    companion object {

        fun decode(raw: String?): PlaybackQueueContext? {
            if (raw.isNullOrEmpty()) return null
            return when {
                raw.startsWith("lib:") || raw.startsWith("lib2:") -> decodeLibrary(raw)
                raw == "hist" -> History
                raw.startsWith("single") -> decodeSingle(raw)
                else -> null
            }
        }

        private fun decodeLibrary(tag: String): Library? {
            val query = tag.substringAfter("#q=", "").takeIf { it.isNotEmpty() }?.let(::percentDecode)
            val base = tag.substringBefore("#q=")
            val segs = base.split('|')
            var folder: String? = null
            var volume: String? = null
            if (tag.startsWith("lib2:")) {
                // Keyed fields: "f=" present with empty value = volume root, absent = all folders.
                for (seg in segs.drop(1)) {
                    when {
                        seg.startsWith("f=") -> folder = percentDecode(seg.substring(2))
                        seg.startsWith("v=") -> volume = seg.substring(2)
                            .takeIf { it.isNotEmpty() }?.let(::percentDecode)
                    }
                }
            } else {
                // Legacy "lib:" strings. A literal "v=" can never start an encoded folder ('=' is
                // percent-encoded), so a leading "v=" segment is the volume of a folder-less context.
                val first = segs.getOrNull(1)
                if (first != null && first.startsWith("v=")) {
                    volume = first.substring(2).takeIf { it.isNotEmpty() }?.let(::percentDecode)
                } else {
                    folder = first?.takeIf { it.isNotEmpty() }?.let(::percentDecode)
                    volume = segs.getOrNull(2)
                        ?.takeIf { it.startsWith("v=") }
                        ?.let { it.substring(2).takeIf { v -> v.isNotEmpty() } }
                        ?.let(::percentDecode)
                }
            }
            val libPart = segs.getOrElse(0) { "" }
            val parts = libPart.split(':')
            if (parts.size < 4 || (parts[0] != "lib" && parts[0] != "lib2")) return null
            val type = when (parts[1]) {
                "audio" -> MediaType.AUDIO
                "video" -> MediaType.VIDEO
                else -> return null
            }

            val sort = SortField.fromId(parts[2]) ?: SortField.NAME
            val asc = parts[3] == "asc"
            return Library(type, sort, asc, folder, volume, query)
        }

        private fun decodeSingle(tag: String): Single? {
            val parts = tag.split(':', limit = 3)
            val type = parts.getOrNull(1)?.toIntOrNull()?.let(MediaType::fromCodeOrNull)
                ?: return null
            val name = parts.getOrNull(2) ?: return null
            return Single(type, percentDecode(name))
        }
    }
}

private fun percentEncode(s: String): String {
    val out = StringBuilder(s.length + 16)
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xFF
        if (c in 0x30..0x39 || c in 0x41..0x5A || c in 0x61..0x7A ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        ) {
            out.append(c.toChar())
        } else {
            out.append('%')
            val hex = Integer.toHexString(c)
            if (hex.length < 2) out.append('0')
            out.append(hex.uppercase())
        }
    }
    return out.toString()
}

private fun percentDecode(s: String): String {
    val bytes = ArrayList<Byte>(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%' && i + 2 < s.length) {
            val hi = hexValue(s[i + 1])
            val lo = hexValue(s[i + 2])
            if (hi != null && lo != null) {
                bytes.add(((hi shl 4) or lo).toByte())
                i += 3
                continue
            }
        }
        for (b in c.toString().toByteArray(Charsets.UTF_8)) bytes.add(b)
        i++
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

private fun hexValue(c: Char): Int? = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> null
}

private fun encodeLibrary(
    type: MediaType,
    sort: SortField,
    asc: Boolean,
    folder: String?,
    volume: String?,
    query: String?
): String = buildString {
    // Legacy "lib:" is kept whenever it is unambiguous; "lib2:" marks an explicit-root or
    // volume-without-folder context that the positional legacy format cannot represent.
    val explicit = (folder != null && folder.isEmpty()) ||
        (folder.isNullOrEmpty() && !volume.isNullOrEmpty())
    append(if (explicit) "lib2:" else "lib:").append(if (type == MediaType.VIDEO) "video" else "audio")
    append(':').append(sort.id)
    append(':').append(if (asc) "asc" else "desc")
    if (explicit) {
        if (folder != null) append("|f=").append(percentEncode(folder))
        volume?.takeIf { it.isNotEmpty() }?.let { append("|v=").append(percentEncode(it)) }
    } else {
        folder?.takeIf { it.isNotEmpty() }?.let { append('|').append(percentEncode(it)) }
        volume?.takeIf { it.isNotEmpty() }?.let { append("|v=").append(percentEncode(it)) }
    }
    query?.takeIf { it.isNotEmpty() }?.let { append("#q=").append(percentEncode(it)) }
}
