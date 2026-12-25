package app.player.playback.client

object TranscodeOutput {
    const val OUTPUT_DIR_NAME = "transcoded_media"

    fun isOutputOf(cacheDir: java.io.File, uri: android.net.Uri): Boolean {
        if (uri.scheme != "file") return false
        return try {
            val path = uri.path ?: return false
            val base = java.io.File(cacheDir, OUTPUT_DIR_NAME).canonicalPath
            val target = java.io.File(path).canonicalPath
            val prefix = if (base.endsWith(java.io.File.separator)) base
            else base + java.io.File.separator
            target.startsWith(prefix)
        } catch (_: Exception) {
            false
        }
    }
}
