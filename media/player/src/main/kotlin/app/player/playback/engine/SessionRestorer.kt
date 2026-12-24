package app.player.playback.engine

import androidx.media3.session.MediaSession
import app.player.core.model.MediaType
import app.player.core.model.MediaSource
import app.player.core.model.PlaybackQueueContext
import app.player.core.model.UiMedia
import app.player.domain.MediaLibraryRepository
import app.player.domain.PlaybackHistoryRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.PlaybackStateRepository
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import kotlinx.coroutines.flow.first
import app.player.playback.client.toMediaItem
import app.player.playback.client.windowAround
import app.player.playback.client.lookupInitialSubtitleDelays
import app.player.playback.client.toMediaItemsWithDelays
import app.player.playback.client.videoKeys

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionRestorer(

    private val library: MediaLibraryRepository,

    private val playbackState: PlaybackStateRepository,

    private val recentKeys: PlaybackHistoryRepository,

    private val settings: PlaybackSettingsRepository,

    private val uriFactory: (String) -> android.net.Uri = android.net.Uri::parse,

    private val initialSubDelays: suspend (List<String>) -> Map<String, Long> = { emptyMap() },

    private val log: AppLogger = NoopAppLogger
) : SessionRestorePort {

    @Volatile
    override var lastRestoredVideoSpeed: Float? = null
        private set

    override suspend fun restore(): MediaSession.MediaItemsWithStartPosition? {
        lastRestoredVideoSpeed = null
        val tag = settings.sessionContext.first() ?: return null
        val lastKey = settings.sessionMediaKey.first()?.takeIf { it.isNotBlank() }
        val resolved = itemsForTag(tag)
        // History plays same-type queues (see HistoryScreen.playFrom); restore the same shape.
        val items = if (PlaybackQueueContext.decode(tag) == PlaybackQueueContext.History) {
            val lastType = resolved.firstOrNull { it.key == lastKey }?.type
            if (lastType != null) resolved.filter { it.type == lastType } else resolved
        } else resolved
        if (items.isEmpty()) return null
        val index = items.indexOfFirst { it.key == lastKey }.takeIf { it >= 0 } ?: 0

        val chosenKey = items[index].key
        val state = playbackState.saved(chosenKey)
        val pos = state?.positionMs ?: 0L
        if (items[index].type == MediaType.VIDEO) {
            lastRestoredVideoSpeed = state?.speed?.takeIf { it > 0f }
        }

        val (window, startIndex) = windowAround(items, index)
        val delays = lookupInitialSubtitleDelays(window.videoKeys(), initialSubDelays) {
            log.warn("SessionRestorer", "initial subtitle delay lookup failed", it)
        }
        return MediaSession.MediaItemsWithStartPosition(
            window.toMediaItemsWithDelays(startIndex, lastRestoredVideoSpeed ?: 0f, delays) {
                it.toMediaItem(uriFactory)
            },
            startIndex,
            pos
        )
    }

    suspend fun itemsForTag(tag: String): List<UiMedia> =
        PlaybackQueueContext.decode(tag)?.let { itemsForContext(it) } ?: emptyList()

    suspend fun itemsForContext(context: PlaybackQueueContext): List<UiMedia> =
        when (context) {
            is PlaybackQueueContext.Library ->
                // H6: the queue the user saw was collapsed; restore it collapsed too.
                library.libraryNow(
                    context.type, context.sort, context.asc,
                    context.query, context.folder, context.volume,
                    collapseCopies = true
                )

            PlaybackQueueContext.History -> historyResolved()
            is PlaybackQueueContext.Single -> singleResolved(context)
        }

    private suspend fun singleResolved(context: PlaybackQueueContext.Single): List<UiMedia> {
        val key = settings.sessionMediaKey.first()?.takeIf { it.isNotBlank() } ?: return emptyList()
        library.byKey(key)?.let { return listOf(it) }
        val name = context.displayName.takeIf { it.isNotBlank() } ?: key.substringAfterLast('/')
        return listOf(
            UiMedia(
                key = key, type = context.type, uri = key, displayName = name,
                durationMs = 0L, sizeBytes = 0L, dateModifiedSec = 0L,
                volume = "", source = MediaSource.SAF
            )
        )
    }

    private suspend fun historyResolved(): List<UiMedia> {
        val keys = recentKeys.recentMediaKeys()
        val byKey = library.byKeys(keys).associateBy { it.key }
        return keys.mapNotNull { k -> byKey[k] }
    }
}
