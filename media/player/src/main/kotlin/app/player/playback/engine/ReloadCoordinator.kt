package app.player.playback.engine

import android.net.Uri
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.suspendCatching
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.player.playback.client.await

@UnstableApi
internal class ReloadCoordinator(

    private val player: Player,
    private val resumeTracker: ResumeTracker,
    private val serviceScope: CoroutineScope,

    private val log: AppLogger = NoopAppLogger
) {
    private var reloadJob: Job? = null

    private var reloadingCount = 0

    fun cancel() {
        reloadJob?.cancel()
        reloadJob = null
    }

    fun scheduleSubtitleReload(stillNeeded: (() -> Boolean)? = null) {
        val expectedMediaId = player.currentMediaItem?.mediaId
        cancel()
        reloadJob = serviceScope.launch {
            delay(400)
            if (player.currentMediaItem?.mediaId != expectedMediaId) return@launch
            if (stillNeeded != null && !stillNeeded()) return@launch
            reloadCurrentItem()
        }
    }

    suspend fun reloadCurrentItem() = replaceCurrent(null, "subtitle reload failed")

    suspend fun replaceCurrentItemGuarded(newItem: MediaItem, expectedUri: Uri? = null) =
        replaceCurrent(newItem, "replace current item failed", expectedUri)

    /** Re-applies [newItem] (or the current item when null) at the same position, guarded. */
    private suspend fun replaceCurrent(
        newItem: MediaItem?,
        failureMessage: String,
        expectedUri: Uri? = null
    ) {
        val p = player
        if (p.mediaItemCount == 0) return
        if (expectedUri != null && p.currentMediaItem?.localConfiguration?.uri != expectedUri) {
            log.warn("Player", "replace skipped: current item no longer matches expected uri", null)
            return
        }
        val index = p.currentMediaItemIndex
        val position = p.currentPosition
        suspendCatching {
            withReloading {
                p.replaceMediaItem(index, newItem ?: p.getMediaItemAt(index))
                p.seekTo(index, position)
                p.prepare()
            }
        }.onFailure { log.warn("Player", failureMessage, it) }
    }

    private suspend fun <T> withReloading(block: suspend () -> T): T {
        reloadingCount++
        resumeTracker.reloading = true
        try {
            val result = block()
            awaitReloadSettled()
            return result
        } finally {
            reloadingCount--
            resumeTracker.reloading = reloadingCount > 0
        }
    }

    private suspend fun awaitReloadSettled() {

        withTimeoutOrNull(5_000) {
            if (player.playbackState == Player.STATE_READY) {
                withTimeoutOrNull(600) { awaitPlayerState { it != Player.STATE_READY } }
            }
            awaitPlayerState { isReloadSettled(it) }
        }
    }

    private suspend fun awaitPlayerState(predicate: (Int) -> Boolean) {
        val p = player
        if (predicate(p.playbackState)) return
        val done = CompletableDeferred<Unit>()
        val listener = object : Player.Listener {

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (predicate(playbackState)) done.complete(Unit)
            }
        }
        p.addListener(listener)
        try {
            done.await()
        } finally {
            p.removeListener(listener)
        }
    }
}
