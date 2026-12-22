package app.player.core.android

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri

class SafPermissionTaker(private val resolver: ContentResolver) {

    fun takePersistableRead(uri: Uri) {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            // Prefer write too so subtitles can be saved beside videos; fall back to read-only.
            resolver.takePersistableUriPermission(uri, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            resolver.takePersistableUriPermission(uri, read)
        }
    }
}
