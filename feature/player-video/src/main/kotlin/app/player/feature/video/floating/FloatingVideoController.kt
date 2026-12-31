package app.player.feature.video.floating

import app.player.core.model.SubtitleStyle
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Binds the overlay view to the existing session. Creates no player and keeps no playback state. */
internal class FloatingVideoController(
    private val conn: PlayerConnection,
    private val view: FloatingVideoOverlayView,
    private val window: FloatingVideoWindowManager,
    private val scope: CoroutineScope
) {
    fun start(style: Flow<SubtitleStyle>, onPlaybackGone: () -> Unit) {
        conn.bridge.attachExclusive(view.playerView)
        scope.launch { conn.isPlaying.collect { view.setPlaying(it) } }
        scope.launch { conn.videoSize.collect { s -> s?.aspectRatio?.let(window::setAspect) } }
        scope.launch { style.collect { view.style = it } }
        scope.launch { feedSubtitles(conn, view.subtitleView::setCues) }
        scope.launch {
            combine(conn.isConnected, conn.hasItem, conn.mediaType) { c, item, type ->
                c && (!item || type != VIDEO)
            }.collectLatest { gone ->
                if (!gone) return@collectLatest
                // isConnected flips before the state mirror syncs; wait so a reconnect cannot close the window.
                delay(GONE_GRACE_MS)
                onPlaybackGone()
            }
        }
        scope.launch {
            conn.isConnected.collectLatest { connected ->
                while (!connected) {
                    delay(RECONNECT_MS)
                    conn.retryConnect()
                }
            }
        }
    }

    fun onButton(button: FloatingButton) {
        when (button) {
            FloatingButton.PLAY_PAUSE -> conn.togglePlayPause()
            FloatingButton.BACK -> seek(-STEP_MS)
            FloatingButton.FORWARD -> seek(STEP_MS)
        }
    }

    private fun seek(delta: Long) {
        conn.seekTo(
            FloatingGeometry.seekTarget(conn.bridge.currentPositionMs(), delta, conn.durationMs.value)
        )
    }

    fun stop() {
        conn.bridge.detachSurface(view.playerView)
    }

    private companion object {
        const val STEP_MS = 10_000L
        const val VIDEO = 1
        const val GONE_GRACE_MS = 500L
        const val RECONNECT_MS = 1_500L
    }
}
