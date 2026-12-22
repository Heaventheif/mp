package app.player.shell.nav

import app.player.feature.about.AboutFeature
import app.player.feature.audio.AudioFxFeature
import app.player.feature.audio.AudioPlayerFeature
import app.player.shell.contracts.RootHostGate
import app.player.feature.history.HistoryFeature
import app.player.feature.library.LibraryFeature
import app.player.feature.settings.SettingsFeature
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.feature.video.VideoPlayerDeps
import kotlinx.coroutines.CoroutineScope

data class NavHostDeps(
    val rootHost: RootHostGate,

    val appScope: CoroutineScope,

    val deleteMedia: DeleteMediaUseCase,
    val videoPlayerDeps: Lazy<VideoPlayerDeps>,
    val libraryFeature: Lazy<LibraryFeature>,
    val historyFeature: Lazy<HistoryFeature>,
    val settingsFeature: Lazy<SettingsFeature>,
    val aboutFeature: Lazy<AboutFeature>,
    val audioPlayerFeature: Lazy<AudioPlayerFeature>,
    val audioFxFeature: Lazy<AudioFxFeature>
)
