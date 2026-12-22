package app.player.playback.engine

import app.player.core.log.AppLogger
import app.player.core.model.AudioFxState
import app.player.domain.PlaybackStateRepository
import app.player.domain.ServiceSettingsRepository
import app.player.playback.engine.transcode.TranscodeCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

interface PlaybackServiceDeps {

    val appScope: CoroutineScope

    val appLogger: AppLogger

    val settings: ServiceSettingsRepository

    val audioFxFlow: Flow<AudioFxState>

    val playbackState: PlaybackStateRepository

    val durationResolver: suspend (key: String, durationMs: Long) -> Unit

    val sessionRestorer: SessionRestorePort

    val transcodeRepository: TranscodeCoordinator
}

interface PlaybackServiceHost {
    val playbackServiceDeps: PlaybackServiceDeps
}
