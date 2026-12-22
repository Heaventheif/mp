package app.player.core.android

import androidx.media3.common.MimeTypes

object SubtitleMimeTypes {

    fun playerMime(format: String): String = when (format.lowercase()) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ttml", "xml", "dfxp" -> MimeTypes.APPLICATION_TTML
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}
