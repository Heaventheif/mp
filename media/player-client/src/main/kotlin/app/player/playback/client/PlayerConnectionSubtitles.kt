package app.player.playback.client

import android.net.Uri

suspend fun PlayerConnection.attachExternalSubtitle(
    uri: Uri,
    label: String? = null,
    announce: Boolean = true
): Boolean =
    subtitles.attachExternalSubtitle(uri, label, announce)

fun PlayerConnection.setExternalVisible(visible: Boolean) = subtitles.setExternalVisible(visible)

fun PlayerConnection.clearExternalSubtitle() = subtitles.clearExternalSubtitle()

suspend fun PlayerConnection.setSubtitleDelay(us: Long) = subtitles.setSubtitleDelay(us)
