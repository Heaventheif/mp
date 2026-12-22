package app.player.data.source

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.player.core.suspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object SubtitleGrantJanitor {

    private const val SOFT_LIMIT = 100

    suspend fun prune(context: Context, safTrees: Set<String>, subTrees: Set<String>) =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver

            val legit = (safTrees + subTrees).map { it.toUri() }.toSet()

            val all = resolver.persistedUriPermissions
            var excess = all.size - SOFT_LIMIT
            if (excess <= 0) return@withContext
            val singles = all
                .filter { it.uri !in legit && it.uri.pathSegments.firstOrNull() != "tree" }
                .sortedBy { it.persistedTime }
            for (perm in singles) {
                if (excess <= 0) break
                val uri = perm.uri
                suspendCatching {
                    resolver.releasePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                excess--
            }
        }
}
