package app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.player.core.android.StorageAccessChecker
import app.player.core.model.ExternalPlayResult
import app.player.data.external.ExternalPlayResolver
import app.player.domain.usecase.ResolveExternalPlayUseCase
import app.player.shell.ExternalPlay
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns external VIEW/SEND play requests across configuration changes. The request stays
 * pending until [app.player.shell.AppRoot] confirms it was handed to the player, so a
 * recreated activity retries instead of losing it.
 */
class ExternalPlayViewModel : ViewModel() {

    /** Pending request; the UI clears it only after playback was delivered. */
    val request = mutableStateOf<ExternalPlay?>(null)

    /** True once the current intent produced a result the UI may consume. */
    var intentHandled = false
        private set

    private var resolveJob: Job? = null

    val isResolving: Boolean get() = resolveJob?.isActive == true

    /** Restores the handled flag after the activity was recreated. */
    fun restoreHandled() {
        intentHandled = true
    }

    fun handleIntent(context: Context, intent: Intent?, resolver: ExternalPlayResolver) {
        val appContext = context.applicationContext
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> resolver.streamUri(intent)
            else -> null
        } ?: run {
            intentHandled = true
            return
        }

        resolveJob?.cancel()
        request.value = null
        intentHandled = false

        val scheme = uri.scheme?.lowercase()

        if (ResolveExternalPlayUseCase.isRemoteScheme(scheme)) {
            request.value = ExternalPlay(uri, nameOf(uri), ExternalPlayResult.RemoteBlocked)
            intentHandled = true
            return
        }
        if (scheme != "content" && scheme != "file") {
            request.value = ExternalPlay(uri, nameOf(uri), ExternalPlayResult.Unknown)
            intentHandled = true
            return
        }
        if (scheme == "file" &&
            (!StorageAccessChecker.hasAnyMediaPermission(appContext) ||
                isAppPrivateFile(appContext, uri) ||
                // A media grant may not cover this file (e.g. audio only, or partial video).
                uri.path?.let { File(it).canRead() } != true)
        ) {
            request.value = ExternalPlay(uri, nameOf(uri), ExternalPlayResult.NoAccess)
            intentHandled = true
            return
        }

        val intentType = intent?.type
        resolveJob = viewModelScope.launch(Dispatchers.IO) {
            val resolved = resolver.resolve(uri, intentType)
            withContext(Dispatchers.Main) {
                request.value = ExternalPlay(resolved.uri, resolved.name, resolved.result)
                intentHandled = true
            }
        }
    }

    private fun nameOf(uri: Uri): String =
        uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: uri.toString()

    /** True when a file:// URI resolves inside this app's private data directories. */
    private fun isAppPrivateFile(context: Context, uri: Uri): Boolean {
        val path = uri.path ?: return true
        return try {
            val canon = File(path).canonicalPath
            listOfNotNull(
                context.applicationInfo.dataDir,
                context.applicationInfo.deviceProtectedDataDir,
                context.filesDir?.path,
                context.cacheDir?.path,
                context.noBackupFilesDir?.path
            ).map { File(it).canonicalPath }
                .any { canon == it || canon.startsWith(it + File.separator) }
        } catch (_: java.io.IOException) {
            true
        }
    }
}
