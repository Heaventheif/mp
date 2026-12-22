package app.player.core.model

fun interface CharsetDetector {

    fun detect(bytes: ByteArray): String?
}
