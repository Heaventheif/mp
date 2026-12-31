package app.player.feature.video.floating

import app.player.feature.video.runExternalSubtitleLoop
import app.player.playback.client.PlayerConnection
import app.player.playback.client.SubtitleCue
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

/** Live cues for a plain view: embedded from the session, external from the shared timing loop. */
internal suspend fun feedSubtitles(conn: PlayerConnection, sink: (List<SubtitleCue>) -> Unit) {
    combine(
        conn.externalSubs, conn.externalVisible, conn.subDelayUs, conn.isConnected
    ) { subs, visible, delayUs, connected -> Feed(subs != null, visible, delayUs, connected, subs) }
        .collectLatest { f ->
            when {
                !f.external -> conn.bridge.cues.collect { sink(it) }
                !f.visible || !f.connected -> sink(emptyList())
                else -> runExternalSubtitleLoop(conn, f.delayUs, sink)
            }
        }
}

// [subs] is part of equality so replacing the file restarts the loop.
private data class Feed(
    val external: Boolean,
    val visible: Boolean,
    val delayUs: Long,
    val connected: Boolean,
    val subs: Any?
)
