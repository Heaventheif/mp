package app.player.core.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import app.player.core.suspendCatching

object UriDisplayNameResolver {

    fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? =
        suspendCatching {
            resolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()

    fun queryDisplayNameNotBlank(resolver: ContentResolver, uri: Uri): String? =
        queryDisplayName(resolver, uri)?.takeIf { it.isNotBlank() }

    fun lastSegmentName(uri: Uri): String? =
        uri.lastPathSegment?.substringAfterLast('/')
}
