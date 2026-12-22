package app.player.core.android

import android.content.Intent
import androidx.core.net.toUri
import app.player.core.suspendCatching
import app.player.core.model.MediaType
import app.player.core.model.UiMedia

fun buildShareIntentMany(entities: List<UiMedia>): Intent? {
    if (entities.isEmpty()) return null
    if (entities.size == 1) return buildShareIntent(entities.first())
    return suspendCatching {
        val kinds = entities
            .map { it.mime?.substringBefore('/') ?: if (it.type == MediaType.VIDEO) "video" else "audio" }
            .distinct()
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = if (kinds.size == 1) kinds.first() + "/*" else "*/*"
            putParcelableArrayListExtra(
                Intent.EXTRA_STREAM,
                ArrayList(entities.map { it.uri.toUri() })
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }.getOrNull()
}

fun buildShareIntent(entity: UiMedia): Intent? = suspendCatching {
    val mime = entity.mime ?: if (entity.type == MediaType.VIDEO) "video/*" else "audio/*"
    Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, entity.uri.toUri())
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}.getOrNull()
