package app.player.playback.client

object TranscodeOutput {
    const val OUTPUT_DIR_NAME = "transcoded_media"

    fun isOutputOf(cacheDir: java.io.File, uri: android.net.Uri): Boolean {
        if (uri.scheme != "file") return false
        return try {
            uri.path?.startsWith(
                java.io.File(cacheDir, OUTPUT_DIR_NAME).absolutePath
            ) == true
        } catch (_: Exception) {
            false
        }
    }
}
