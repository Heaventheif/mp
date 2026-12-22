package app.player.core

const val MAX_SUBTITLE_BYTES: Int = 5 * 1024 * 1024

fun readBoundedOrNull(input: java.io.InputStream, maxBytes: Int = MAX_SUBTITLE_BYTES): ByteArray? {
    var buf = ByteArray(8192)
    var size = 0
    while (true) {
        if (size == buf.size) {

            val grown = minOf(buf.size.toLong() * 2, maxBytes.toLong() + 1)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            if (grown <= buf.size) return null
            buf = buf.copyOf(grown)
        }
        val n = input.read(buf, size, buf.size - size)
        if (n < 0) break
        size += n
        if (size > maxBytes) return null
    }
    return if (size == buf.size) buf else buf.copyOf(size)
}
