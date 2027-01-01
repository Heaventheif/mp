package app.player.playback.client

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import app.player.core.model.MediaType
import app.player.core.model.UiMedia
import app.player.core.log.AppLogger
import app.player.core.suspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class PlayerQueueController(
    private val appContext: Context,

    private val settings: app.player.domain.PlaybackSettingsRepository,
    private val playbackStateRepo: app.player.domain.PlaybackStateRepository,

    private val scope: CoroutineScope,
    private val controller: () -> MediaController?,
    private val awaitReadyOrNull: suspend () -> MediaController?,
    private val currentKey: () -> String?,

    private val onPlayStartFailed: () -> Unit = {},

    private val onKeyRemapped: (oldKey: String, newKey: String) -> Unit = { _, _ -> },

    private val log: AppLogger = app.player.core.log.NoopAppLogger,

    private val initialSubDelays: suspend (List<String>) -> Map<String, Long> = { emptyMap() }
) {

    private companion object {

        const val DIAG = "PlaybackDiag"
    }

    private val playExecutor = PlayRequestExecutor(
        scope = scope,
        controller = controller,
        awaitReady = awaitReadyOrNull,
        onFailed = {
            log.debug(DIAG, "play request: final connection failure — request terminated")
            onPlayStartFailed()
        }
    )

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun onItemRenamed(oldKey: String, updated: UiMedia) {
        if (oldKey != updated.key) onKeyRemapped(oldKey, updated.key)
        val c = controller()
        if (c == null) {
            // No queue to patch, but session restore must still find the new key.
            scope.launch {
                if (settings.sessionMediaKey.first() == oldKey) settings.setSessionMediaKey(updated.key)
            }
            return
        }

        val fresh = updated.toMediaItem().let { item ->
            if (updated.type == MediaType.VIDEO) {
                resolveVideoDelays(listOf(updated))[updated.key]
                    ?.let { item.withInitialSubtitleDelay(it) } ?: item
            } else item
        }

        // A remap launched together with a REPLACE_CURRENT item (still in flight)
        // must be joined before any later queue replacement.
        var remapJob: Job? = null
        // A remap already completed inline during this rename.
        var remapCompleted = false
        fun remapInitiated(): Boolean = remapJob != null || remapCompleted

        suspendCatching {
            val currentIndex = c.currentMediaItemIndex
            for (i in 0 until c.mediaItemCount) {
                val old = c.getMediaItemAt(i)
                if (old.mediaId != oldKey) continue
                val isTranscode = old.localConfiguration?.uri?.let { isTranscodeOutput(it) } == true
                val uriUnchanged = !isTranscode &&
                    old.localConfiguration?.uri == fresh.localConfiguration?.uri
                val merged = (if (isTranscode) old else fresh).buildUpon()
                    .setMediaId(updated.key)
                    .setMediaMetadata(fresh.mediaMetadata)
                    .setSubtitleConfigurations(old.localConfiguration?.subtitleConfigurations ?: emptyList())
                    .build()
                val ops = renameQueueOps(
                    oldKey = oldKey,
                    newKey = updated.key,
                    itemIndex = i,
                    isCurrentItem = i == currentIndex,
                    uriUnchanged = uriUnchanged,
                    remapInitiated = remapInitiated()
                )
                if (ops.any { it is RenameQueueOp.ReplaceCurrentItem }) {
                    // Current-item behavior preserved: executed in a job, with the
                    // key remap completing before the replacement inside it.
                    val job = scope.launch { executeRenameOps(c, ops, merged) }
                    if (ops.any { it is RenameQueueOp.RemapKey }) remapJob = job
                } else {
                    // Non-current item: the playlist change may not overtake the
                    // key remap. A remap launched with an earlier current-item
                    // replacement is awaited; a remap for this item is awaited
                    // right here before replaceMediaItem.
                    remapJob?.join()
                    executeRenameOps(c, ops, merged)
                    if (ops.any { it is RenameQueueOp.RemapKey }) remapCompleted = true
                }
            }
        }
        scope.launch {
            if (settings.sessionMediaKey.first() == oldKey) settings.setSessionMediaKey(updated.key)

            if (needsStandaloneRemap(oldKey != updated.key, remapInitiated())) {
                SessionCommands.remapKey(c, oldKey, updated.key)
            }
        }
    }

    private suspend fun executeRenameOps(c: MediaController, ops: List<RenameQueueOp>, merged: MediaItem) {
        for (op in ops) {
            when (op) {
                is RenameQueueOp.RemapKey -> SessionCommands.remapKey(c, op.oldKey, op.newKey)
                is RenameQueueOp.ReplaceItemInPlace -> c.replaceMediaItem(op.itemIndex, merged)
                is RenameQueueOp.ReplaceCurrentItem ->
                    SessionCommands.replaceCurrent(c, merged, op.expectedKey)
            }
        }
    }

    private fun isTranscodeOutput(uri: Uri): Boolean =
        app.player.playback.client.TranscodeOutput.isOutputOf(appContext.cacheDir, uri)

    fun removeQueuedItem(key: String) {
        val c = controller() ?: return
        suspendCatching {

            for (i in c.mediaItemCount - 1 downTo 0) {
                if (c.getMediaItemAt(i).mediaId == key) c.removeMediaItem(i)
            }
        }
    }

    suspend fun playItems(
        items: List<UiMedia>,
        index: Int,
        contextTag: String,
        startOver: Boolean = false
    ): Boolean {
        if (items.isEmpty()) return false
        val chosen = items.getOrNull(index) ?: return false

        val (window, startIndex) = windowAround(items, index)
        val saved = if (startOver) null else playbackStateRepo.saved(chosen.key)
        val startPos = startPositionMs(saved?.positionMs, startOver)
        val delays = resolveVideoDelays(window)
        val speed = playbackSpeed(chosen.type == MediaType.VIDEO, saved?.speed, settings.defaultSpeed.first())

        // Await the executor so callers only see completion once the player accepted the queue.
        return playExecutor.submitAndAwait(afterRun = {}) { c ->

            val mediaItems = window.toMediaItemsWithDelays(startIndex, speed, delays) { it.toMediaItem() }
            c.setMediaItems(mediaItems, startIndex, startPos)
            c.prepare()
            c.playWhenReady = true

            // Persistence must never turn an already-started play into a failure.
            persistPlaySession(settings, contextTag, chosen.key, log, "playItems")

            // startOver: the service-side tracker only persists positions >= 5 s
            // (computeSavedPosition), so the previous resume position would be
            // restored if playback stops before the next periodic save. Persist
            // zero through the established repository contract right after the
            // queue is accepted.
            if (startOver) {
                resetResumeForStartOver(playbackStateRepo, chosen.key, speed, log)
            }

            log.debug(
                DIAG,
                "playItems: request submitted (items=" + window.size +
                    ", index=" + startIndex + ", isVideo=" + (chosen.type == MediaType.VIDEO) + ")"
            )
            log.debug(
                DIAG,
                "playItems: player state=" + c.playbackState +
                    " isPlaying=" + c.isPlaying + " error=" + c.playerError
            )
        }
    }

    private fun windowAround(items: List<UiMedia>, index: Int): Pair<List<UiMedia>, Int> =
        app.player.playback.client.windowAround(items, index)

    suspend fun playNext(entity: UiMedia) {
        val c = controller() ?: awaitReadyOrNull() ?: return
        if (c.mediaItemCount == 0 || c.currentMediaItem == null) {

            playItems(
                listOf(entity), 0,
                app.player.core.model.PlaybackQueueContext
                    .Single(entity.type, entity.displayName).encode()
            )
        } else {
            // Never mix audio and video in one queue: the active player screen
            // would no longer match the next item.
            val currentType = c.currentMediaItem?.mediaMetadata?.extras
                ?.getInt(EXTRA_MEDIA_TYPE)
            if (currentType != null && currentType != entity.type.code) {
                playItems(
                    listOf(entity), 0,
                    app.player.core.model.PlaybackQueueContext
                        .Single(entity.type, entity.displayName).encode()
                )
                return
            }
            val item = entity.toMediaItem().let { mapped ->
                if (entity.type == MediaType.VIDEO) {
                    resolveVideoDelays(listOf(entity))[entity.key]
                        ?.let { mapped.withInitialSubtitleDelay(it) } ?: mapped
                } else mapped
            }
            c.addMediaItem(c.currentMediaItemIndex + 1, item)
        }
    }

    suspend fun playSingle(uri: Uri, name: String, type: Int): Boolean {

        val builder = MediaItem.Builder()
            .setMediaId(uri.toString())
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(name)
                    .setMediaType(if (type == 1) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(Bundle().apply { putInt(EXTRA_MEDIA_TYPE, type) })
                    .build()
            )
        StateMapper.guessMime(name)?.let { builder.setMimeType(it) }

        val saved = suspendCatching { playbackStateRepo.saved(uri.toString()) }.getOrNull()
        val startPos = startPositionMs(saved?.positionMs, startOver = false)
        val speed = playbackSpeed(type == 1, saved?.speed, settings.defaultSpeed.first())
        val baseItem = builder.build().withInitialSpeed(speed)
        val item = if (type == 1) {
            resolveInitialDelays(listOf(uri.toString()))[uri.toString()]
                ?.let { baseItem.withInitialSubtitleDelay(it) } ?: baseItem
        } else baseItem

        return playExecutor.submitAndAwait { c ->
            c.setMediaItem(item, startPos)
            c.prepare()
            c.playWhenReady = true
            log.debug(DIAG, "playSingle: request submitted (type=" + type + ")")
            log.debug(
                DIAG,
                "playSingle: player state=" + c.playbackState +
                    " isPlaying=" + c.isPlaying + " error=" + c.playerError
            )

            persistPlaySession(
                settings,
                app.player.core.model.PlaybackQueueContext
                    .Single(app.player.core.model.MediaType.fromCode(type), name).encode(),
                uri.toString(),
                log,
                "playSingle"
            )
        }
    }

    private suspend fun resolveVideoDelays(items: List<UiMedia>): Map<String, Long> =
        resolveInitialDelays(items.videoKeys())

    private suspend fun resolveInitialDelays(keys: List<String>): Map<String, Long> =
        lookupInitialSubtitleDelays(keys, initialSubDelays) {
            log.warn(DIAG, "initial subtitle delay lookup failed", it)
        }

    fun stopPlayback() {

        val expected = currentKey()
        scope.launch {
            val c = controller() ?: awaitReadyOrNull() ?: return@launch
            SessionCommands.stopPlayback(c, expected)
        }
    }
}

internal fun startPositionMs(savedPositionMs: Long?, startOver: Boolean): Long =
    if (startOver) 0L else savedPositionMs?.takeIf { it >= 5_000 } ?: 0L

/**
 * §5: a startOver play starts at position 0, but ResumeTracker only persists
 * positions >= 5 s (computeSavedPosition). Persist zero through the established
 * repository contract right after the queue is accepted so the OLD resume
 * position cannot be restored when playback stops before the next periodic
 * save. A failed write is logged and swallowed: playback itself is unaffected.
 */
internal suspend fun resetResumeForStartOver(
    repo: app.player.domain.PlaybackStateRepository,
    key: String,
    speed: Float,
    log: AppLogger = app.player.core.log.NoopAppLogger
) {
    app.player.core.suspendCatching { repo.save(key, 0L, speed) }
        .onFailure { log.warn("PlaybackDiag", "startOver resume reset failed", it) }
}

// M19: audio honors the saved/default speed too — variable-speed listening
// for podcasts, lectures and audiobooks.
internal fun playbackSpeed(isVideo: Boolean, savedSpeed: Float?, defaultSpeed: Float): Float =
    savedSpeed?.takeIf { it > 0f } ?: if (isVideo) defaultSpeed else 1f

internal enum class RenameQueuePlan {

    REPLACE_CURRENT,

    REFRESH_IN_PLACE
}

internal fun renameQueuePlan(isCurrentItem: Boolean, uriUnchanged: Boolean): RenameQueuePlan =
    if (isCurrentItem && !uriUnchanged) {
        RenameQueuePlan.REPLACE_CURRENT
    } else {
        RenameQueuePlan.REFRESH_IN_PLACE
    }

/** Ordered operations for one renamed queue item. Execution follows the list order. */
internal sealed interface RenameQueueOp {
    /** Service-side key remap; must COMPLETE before any queue item replacement
     * (a PLAYLIST_CHANGED seeing the new key first loses the resume mapping). */
    data class RemapKey(val oldKey: String, val newKey: String) : RenameQueueOp

    /** Non-current item replaced in place; a remap in the same list runs first. */
    data class ReplaceItemInPlace(val itemIndex: Int) : RenameQueueOp

    /** Current item replaced through the session; a remap in the same list runs
     * first inside the same job. */
    data class ReplaceCurrentItem(val expectedKey: String) : RenameQueueOp
}

/**
 * Ordered plan for one matched queue item during a rename. Invariants:
 *  - a replacement is never emitted before its RemapKey in the same list;
 *  - when [remapInitiated] is true a remap was already started earlier in the
 *    rename (either completed inline or in flight with a current-item job);
 *    the caller awaits it before executing the replacement.
 */
internal fun renameQueueOps(
    oldKey: String,
    newKey: String,
    itemIndex: Int,
    isCurrentItem: Boolean,
    uriUnchanged: Boolean,
    remapInitiated: Boolean
): List<RenameQueueOp> {
    val keyChanged = oldKey != newKey
    return when (renameQueuePlan(isCurrentItem, uriUnchanged)) {
        RenameQueuePlan.REPLACE_CURRENT ->
            if (keyChanged) listOf(
                RenameQueueOp.RemapKey(oldKey, newKey),
                RenameQueueOp.ReplaceCurrentItem(oldKey)
            ) else listOf(RenameQueueOp.ReplaceCurrentItem(oldKey))

        RenameQueuePlan.REFRESH_IN_PLACE ->
            if (keyChanged && !remapInitiated) listOf(
                RenameQueueOp.RemapKey(oldKey, newKey),
                RenameQueueOp.ReplaceItemInPlace(itemIndex)
            ) else listOf(RenameQueueOp.ReplaceItemInPlace(itemIndex))
    }
}

internal fun needsStandaloneRemap(keyChanged: Boolean, sequentialRemapQueued: Boolean): Boolean =
    keyChanged && !sequentialRemapQueued

/**
 * Persists the play-session tag after a play request is accepted. A failing
 * write is logged and swallowed: it must never mark an already-started play as
 * failed. Cancellation still propagates.
 */
internal suspend fun persistPlaySession(
    settings: app.player.domain.PlaybackSettingsRepository,
    contextTag: String,
    mediaKey: String?,
    log: AppLogger = app.player.core.log.NoopAppLogger,
    label: String = "play"
) {
    suspendCatching { settings.setSession(contextTag, mediaKey) }
        .onFailure { log.warn("PlaybackDiag", "$label: session persist failed", it) }
}
