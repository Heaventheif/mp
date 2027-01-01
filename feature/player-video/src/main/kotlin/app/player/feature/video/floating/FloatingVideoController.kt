package app.player.feature.video.floating

import app.player.core.model.SubtitleStyle
import app.player.core.suspendCatching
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
    private val scope: CoroutineScope,
    private val aspectMode: Int,
    private val screenRatio: Float
) {
    private var stepMs = 10_000L

    fun start(style: Flow<SubtitleStyle>, seekStepSeconds: Flow<Int>, onPlaybackGone: () -> Unit) {
        conn.bridge.attachExclusive(view.playerView)
        scope.launch { conn.isPlaying.collect { view.setPlaying(it) } }
        scope.launch {
            conn.videoSize.collect { s ->
                s?.aspectRatio?.let { window.setAspect(FloatingGeometry.windowAspect(aspectMode, it, screenRatio)) }
            }
        }
        scope.launch {
            seekStepSeconds.collect {
                stepMs = it * 1_000L
                view.setSeekStep(it)
            }
        }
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
            // The window has no manual-retry UI, so it drives the reconnect itself;
            // a service that keeps failing must not be restarted forever.
            var failures = 0
            conn.isConnected.collectLatest { connected ->
                if (connected) {
                    delay(STABLE_CONNECTION_MS)
                    failures = 0
                    return@collectLatest
                }
                while (true) {
                    delay(RECONNECT_MS)
                    val failed = suspendCatching { conn.connect() }.isFailure
                    if (failed && ++failures >= MAX_RECONNECT_FAILURES) {
                        onPlaybackGone()
                        return@collectLatest
                    }
                }
            }
        }
    }

    fun onButton(button: FloatingButton) {
        when (button) {
            FloatingButton.PLAY_PAUSE -> conn.togglePlayPause()
            FloatingButton.BACK -> seek(-stepMs)
            FloatingButton.FORWARD -> seek(stepMs)
            FloatingButton.EXPAND, FloatingButton.CLOSE -> Unit // handled by the service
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
        const val VIDEO = 1
        const val GONE_GRACE_MS = 500L
        const val RECONNECT_MS = 1_500L
        const val MAX_RECONNECT_FAILURES = 3
        const val STABLE_CONNECTION_MS = 30_000L
    }
}
