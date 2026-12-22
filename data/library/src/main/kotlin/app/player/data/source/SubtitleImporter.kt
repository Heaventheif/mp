package app.player.data.source

import android.content.Context
import android.net.Uri
import app.player.core.android.UriDisplayNameResolver

object SubtitleImporter {

    fun readBoundedOrNull(
        input: java.io.InputStream,
        maxBytes: Int = app.player.core.MAX_SUBTITLE_BYTES
    ): ByteArray? =
        app.player.core.readBoundedOrNull(input, maxBytes)

    fun displayName(context: Context, uri: Uri): String =
        UriDisplayNameResolver.queryDisplayNameNotBlank(context.contentResolver, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
            ?: "subtitle.srt"

}
