package app.player.domain.usecase

import app.player.core.model.ExternalPlayResult
import app.player.core.model.MediaType
import app.player.core.model.PlaybackQueueContext
import app.player.core.model.SortField

object ResolveExternalPlayUseCase {

    /** Single source of truth: also enforced by the player's LocalOnlyDataSource. */
    private val LOCAL_SCHEMES: Set<String> = setOf(
        "content", "file", "android.resource", "asset", "rawresource", "data"
    )

    /** Anything not known to be local is remote. A null scheme is a plain file path. */
    fun isRemoteScheme(scheme: String?): Boolean =
        scheme != null && scheme.lowercase() !in LOCAL_SCHEMES

    fun resolveType(
        mime: String?,
        extensionType: MediaType?,
        probe: MediaType?
    ): ExternalPlayResult = when {
        mime?.startsWith("video/") == true -> ExternalPlayResult.Playable(MediaType.VIDEO)
        mime?.startsWith("audio/") == true -> ExternalPlayResult.Playable(MediaType.AUDIO)
        extensionType != null -> ExternalPlayResult.Playable(extensionType)
        probe != null -> ExternalPlayResult.Playable(probe)
        else -> ExternalPlayResult.Unknown
    }

    fun needsProbe(
        mime: String?,
        extensionType: MediaType?,
        scheme: String?
    ): Boolean = mime == null && extensionType == null && !isRemoteScheme(scheme)

    fun queueContext(type: MediaType, folder: String, volume: String?): PlaybackQueueContext.Library =
        PlaybackQueueContext.Library(
            type = type,
            sort = SortField.NAME,
            asc = true,
            folder = folder,
            volume = volume
        )
}
