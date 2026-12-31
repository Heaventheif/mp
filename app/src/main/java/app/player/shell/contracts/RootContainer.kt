package app.player.shell.contracts

import app.player.core.log.AppLogger
import app.player.domain.GeneralSettingsRepository
import app.player.domain.MediaLibraryRepository
import app.player.domain.MediaScanCoordinator
import app.player.domain.MediaActions
import app.player.domain.VideoPreferencesRepository
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.playback.client.PlayerConnection
import app.player.feature.about.AboutFeature
import app.player.feature.audio.AudioFxFeature
import app.player.feature.audio.AudioPlayerFeature
import app.player.feature.history.HistoryFeature
import app.player.feature.library.LibraryFeature
import app.player.feature.settings.SettingsFeature
import app.player.feature.video.VideoPlayerDeps
import app.player.core.android.gates.ExternalPlayQueueGate
import app.player.core.android.gates.TranscodeEventsGate
import kotlinx.coroutines.CoroutineScope

interface RootContainer {

    val appScope: CoroutineScope

    val appLogger: AppLogger

    val rootHost: RootHostGate

    val rootPermissions: GeneralSettingsRepository
    val rootLibrary: MediaLibraryRepository
    val rootPrefsImportNotice: VideoPreferencesRepository
    val rootDeferredScan: MediaScanCoordinator
    val rootExternalQueue: ExternalPlayQueueGate
    val rootTranscodeEvents: TranscodeEventsGate

    val deleteMedia: DeleteMediaUseCase

    fun newPlayerConnection(context: android.content.Context): PlayerConnection

    fun acquireUiConnection(): PlayerConnection
    fun releaseUiConnection()
    val floatingState: app.player.feature.video.floating.FloatingVideoState

    fun mediaActionsGate(): MediaActions

    fun videoPlayerDeps(): VideoPlayerDeps

    val libraryFeature: LibraryFeature
    val historyFeature: HistoryFeature
    val settingsFeature: SettingsFeature
    val audioPlayerFeature: AudioPlayerFeature
    val audioFxFeature: AudioFxFeature
    val aboutFeature: AboutFeature
}
