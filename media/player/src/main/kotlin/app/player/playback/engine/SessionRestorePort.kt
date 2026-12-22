package app.player.playback.engine

import androidx.media3.session.MediaSession

interface SessionRestorePort {

    suspend fun restore(): MediaSession.MediaItemsWithStartPosition?

    val lastRestoredVideoSpeed: Float?
}
