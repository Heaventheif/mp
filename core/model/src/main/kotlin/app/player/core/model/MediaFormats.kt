package app.player.core.model

object MediaFormats {

    val AUDIO_EXT: Set<String> = setOf(
        "mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "amr",
        "aiff", "aif", "mka", "mid", "midi", "ape", "m4b", "dsf", "dff", "au", "ra"
    )

    val VIDEO_EXT: Set<String> = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "3gp", "3g2", "ts", "m2ts",
        "mts", "mpg", "mpeg", "vob", "flv", "wmv", "ogv", "rm", "rmvb", "asf", "f4v"
    )

    val SUBTITLE_EXT: Set<String> = SubtitleFormats.ALL_EXT

    val SUPPORTED_EXT: Set<String> = AUDIO_EXT + VIDEO_EXT

    private val MIME_BY_EXT: Map<String, String> = mapOf(
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "flac" to "audio/flac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
        "opus" to "audio/ogg", "wav" to "audio/x-wav", "wma" to "audio/x-ms-wma",
        "amr" to "audio/amr", "mka" to "audio/x-matroska", "m4b" to "audio/mp4",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "avi" to "video/x-msvideo", "mov" to "video/quicktime",
        "3gp" to "video/3gpp", "3g2" to "video/3gpp2", "ts" to "video/mp2t",
        "m2ts" to "video/mp2t", "mts" to "video/mp2t", "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg", "vob" to "video/mpeg", "flv" to "video/x-flv",
        "wmv" to "video/x-ms-wmv", "ogv" to "video/ogg"
    )

    fun mimeOf(ext: String): String? = MIME_BY_EXT[ext]

    private fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun classify(name: String): Pair<Int, String>? {
        val ext = extOf(name)
        if (ext.isEmpty()) return null
        val mime = MIME_BY_EXT[ext]
        return when {
            ext in AUDIO_EXT -> 0 to (mime ?: "application/octet-stream")
            ext in VIDEO_EXT -> 1 to (mime ?: "application/octet-stream")
            else -> null
        }
    }

    fun looksLikeMediaExtension(name: String): Boolean {
        val ext = extOf(name)
        if (ext.isEmpty() || ext.length > 5) return false
        if (ext in AUDIO_EXT || ext in VIDEO_EXT) return true
        return ext in SUBTITLE_EXT
    }

    private val GUESS_MIME_EXT = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi", "ts",
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "amr"
    )

    fun guessMime(name: String): String? {
        val ext = extOf(name)
        if (ext !in GUESS_MIME_EXT) return null
        return when (ext) {
            "mov" -> "video/mp4"

            "wav" -> mimeOf(ext)

            else -> mimeOf(ext)
        }
    }
}
