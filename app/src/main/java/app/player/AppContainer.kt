package app.player

import android.content.Context
import app.player.core.AppScopeFactory
import app.player.core.log.AppLogger
import app.player.core.android.AndroidAppLogger
import app.player.domain.MediaActions
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.feature.video.VideoSessionState
import app.player.playback.client.PlayerConnection
import app.player.shell.contracts.RootContainer
import kotlinx.coroutines.CoroutineScope

class AppContainer(context: Context) : RootContainer {
    private val appContext = context.applicationContext

    override val appLogger: AppLogger = AndroidAppLogger()

    override val appScope: CoroutineScope =
        AppScopeFactory.defaultAppScope(appLogger)

    private val ioWriteScope: CoroutineScope =
        AppScopeFactory.ioWriteScope(appLogger)

    private val scanScope: CoroutineScope =
        AppScopeFactory.scanScope(appScope, appLogger)

    private val data = DataGraph(appContext, appLogger, appScope, ioWriteScope, scanScope)

    init {
        data.resetLeakedAudioSpeeds()
    }

    private val playback = PlaybackGraph(
        data, appLogger, appScope, ::playbackSessionToken
    )

    private val features = FeatureGraph(data, playback, appScope)

    override val rootHost get() = playback.rootHost

    override val rootPermissions get() = data.shellPrefs
    override val rootLibrary get() = data.libraryRepo
    override val rootPrefsImportNotice get() = data.videoPrefs
    override val rootDeferredScan get() = data.deferredScanScheduler
    override val rootExternalQueue get() = data.libraryRepo
    override val rootTranscodeEvents get() = data.transcodeRepository

    override val deleteMedia: DeleteMediaUseCase get() = features.deleteMedia

    override fun newPlayerConnection(context: android.content.Context): PlayerConnection =
        playback.newPlayerConnection(context)

    override fun acquireUiConnection(): PlayerConnection = playback.connections.acquireUi()
    override fun releaseUiConnection() = playback.connections.releaseUi()
    override val floatingState get() = playback.floatingState
    val floatingSubtitleStyle get() = data.subtitlePrefs.subtitleStyle
    val floatingBackgroundAudio get() = data.playbackPrefs.videoBackgroundAudio
    val floatingSeekStepSeconds get() = data.playbackPrefs.seekStepSeconds
    fun acquireFloatingConnection(): PlayerConnection = playback.connections.acquireFloating()
    fun releaseFloatingConnection() = playback.connections.releaseFloating()

    override fun mediaActionsGate(): MediaActions = data.mediaActions

    override fun videoPlayerDeps() = features.videoPlayerDeps()

    override val libraryFeature get() = features.libraryFeature
    override val historyFeature get() = features.historyFeature
    override val settingsFeature get() = features.settingsFeature
    override val audioPlayerFeature get() = features.audioPlayerFeature
    override val audioFxFeature get() = features.audioFxFeature
    override val aboutFeature get() = features.aboutFeature

    val videoSession: VideoSessionState get() = playback.videoSession

    val externalPlayResolver get() = data.externalPlayResolver

    val playbackServiceDeps get() = playback.playbackServiceDeps

    fun trimThumbMemory(level: Int) = data.thumbLoader.trimMemory(level)
}
