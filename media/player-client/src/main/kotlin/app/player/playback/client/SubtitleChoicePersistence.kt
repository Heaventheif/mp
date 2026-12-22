package app.player.playback.client

import android.content.Context
import android.net.Uri
import app.player.core.log.AppLogger
import app.player.core.suspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SubsPersistTag = "PlaybackDiag"

suspend fun persistExternalSubtitleChoice(
    appContext: Context,
    durableSubs: app.player.domain.DurableSubtitleRepository,
    k: String,
    uri: Uri,
    log: AppLogger = app.player.core.log.NoopAppLogger,
    keyResolver: (String) -> String = { it }
): String = persistExternalSubtitleChoiceResolved(
    appContext, durableSubs, k, uri, log, keyResolver
).second

suspend fun persistExternalSubtitleChoiceResolved(
    appContext: Context,
    durableSubs: app.player.domain.DurableSubtitleRepository,
    k: String,
    uri: Uri,
    log: AppLogger = app.player.core.log.NoopAppLogger,
    keyResolver: (String) -> String = { it }
): Pair<String, String> {
    val uriString = uri.toString()
    if (uriString.startsWith("file:")) {
        val resolvedKey = keyResolver(k)
        return resolvedKey to durableSubs.persistFor(resolvedKey, uriString)
    }

    val bytes = suspendCatching {
        withContext(Dispatchers.IO) {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                app.player.core.readBoundedOrNull(input)
            }
        }
    }.getOrNull()
    if (bytes == null || bytes.isEmpty()) {
        log.warn(SubsPersistTag, "could not read content subtitle; keeping original URI")
        val resolvedKey = keyResolver(k)
        return resolvedKey to durableSubs.persistFor(resolvedKey, uriString)
    }

    val name = if (uriString.startsWith("content://")) {
        durableSubs.contentDisplayName(uriString)
    } else null
    // Resolve once right before persisting so file key and emitted DB key match.
    val resolvedKey = keyResolver(k)
    return resolvedKey to durableSubs.persistBytes(resolvedKey, uriString, bytes, name)
}
