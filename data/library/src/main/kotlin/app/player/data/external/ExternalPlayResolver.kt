package app.player.data.external

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.IntentCompat
import app.player.core.android.UriDisplayNameResolver
import app.player.core.model.ExternalPlayResult
import app.player.core.model.MediaFormats
import app.player.core.model.MediaType
import app.player.core.suspendCatching
import app.player.domain.usecase.ResolveExternalPlayUseCase
import app.player.data.BlockingProbeRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ExternalPlayResolver(
    private val context: Context,
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    probeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val probeRunner: BlockingProbeRunner = BlockingProbeRunner(probeScope, maxStuck = 2)
) {

    data class Resolved(val uri: Uri, val name: String, val result: ExternalPlayResult)

    private val resolver get() = context.contentResolver

    suspend fun resolve(uri: Uri, intentType: String?): Resolved {
        val name = UriDisplayNameResolver.queryDisplayNameNotBlank(resolver, uri)
            ?: UriDisplayNameResolver.lastSegmentName(uri)
            ?: uri.toString()

        val resolverMime = suspendCatching { resolver.getType(uri) }.getOrNull()

        val mime = listOf(resolverMime, intentType).firstOrNull {
            it != null && (it.startsWith("video/") || it.startsWith("audio/"))
        }

        val extensionType = MediaFormats.classify(name)
            ?.first?.let(MediaType::fromCodeOrNull)

        val probe = if (ResolveExternalPlayUseCase.needsProbe(mime, extensionType, uri.scheme)) {
            probeHasVideo(uri)
        } else null

        val result = ResolveExternalPlayUseCase.resolveType(
            mime = mime, extensionType = extensionType, probe = probe
        )
        return Resolved(uri, name, result)
    }

    internal suspend fun probeHasVideo(uri: Uri): MediaType? {
        // The blocking retriever runs in a detached job; only await() is bounded.
        val result = probeRunner.run(probeTimeoutMs) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") MediaType.VIDEO
                else if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes") MediaType.AUDIO
                else null
            } catch (e: Exception) {
                null
            } finally {
                suspendCatching { retriever.release() }
            }
        }
        return result?.getOrNull()
    }

    private companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS = 10_000L
    }

    fun streamUri(intent: Intent): Uri? {
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { return it }
            }
        }
        return IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    }
}
