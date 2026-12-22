package app.player.ui.common

import app.player.core.model.Normalize

fun parseSpeedInput(raw: String): Float? {
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when (ch) {
            '٫', '،', ',', '.' -> sb.append('.')
            else -> sb.append(Normalize.digitToAscii(ch) ?: ch)
        }
    }
    return sb.toString().trim().toFloatOrNull()
}
