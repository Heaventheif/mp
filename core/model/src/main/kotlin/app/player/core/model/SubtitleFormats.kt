package app.player.core.model

object SubtitleFormats {

    val TEXT_EXT: Set<String> = setOf("srt", "vtt", "ass", "ssa", "ttml", "dfxp", "xml")

    val ALL_EXT: Set<String> =
        setOf("srt", "vtt", "ass", "ssa", "ttml", "dfxp", "xml", "sub", "idx", "sup")

    val SERVER_FORMATS: Set<String> = setOf("srt", "vtt", "ass", "ssa", "ttml")

    fun looksLikeSubtitle(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false

        if (bytes.size > 3 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) return false
        if (bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return false
        if (bytes.size > 6 && bytes[0] == 0x52.toByte() && bytes[1] == 0x61.toByte() &&
            bytes[2] == 0x72.toByte() && bytes[3] == 0x21.toByte()
        ) return false
        if (bytes.size > 6 && bytes[0] == 0x37.toByte() && bytes[1] == 0x7A.toByte() &&
            bytes[2] == 0xBC.toByte() && bytes[3] == 0xAF.toByte()
        ) return false

        // BUG-35: strip a real UTF-8 BOM (EF BB BF) from the BYTES before decoding.
        // Decoding as ISO-8859-1 turns the BOM into three chars, so the '\uFEFF'
        // entry in trimStart below could never remove it and a BOM'd HTML document
        // was misclassified as a subtitle.
        val body = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            bytes.copyOfRange(3, bytes.size)
        } else bytes
        // UTF-16 BOM: decode a bounded head with the right charset so an HTML
        // error page in UTF-16 is rejected like its UTF-8 form.
        val isUtf16Le = body.size >= 2 && body[0] == 0xFF.toByte() && body[1] == 0xFE.toByte()
        val isUtf16Be = body.size >= 2 && body[0] == 0xFE.toByte() && body[1] == 0xFF.toByte()
        val head = if (isUtf16Le || isUtf16Be) {
            val start = 2
            val maxLen = minOf(body.size - start, 1024)
            val aligned = maxLen and 1.inv()
            String(
                body, start, aligned,
                if (isUtf16Le) Charsets.UTF_16LE else Charsets.UTF_16BE
            ).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        } else {
            String(body, 0, minOf(body.size, 512), Charsets.ISO_8859_1)
                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        }
        // A JSON error body served with HTTP 200 is not a subtitle.
        if (head.startsWith("{\"")) return false
        if (head.startsWith("<!DOCTYPE", true) || head.startsWith("<HTML", true)) return false
        return true
    }
}
