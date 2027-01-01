package app.player

import app.player.core.android.IcuCharsetDetector
import app.player.core.log.AppLogger
import app.player.core.suspendCatching
import app.player.domain.ServiceSettingsRepository
import app.player.playback.client.PlayerConnection
import app.player.playback.engine.PlaybackServiceDeps
import app.player.playback.engine.SessionRestorer
import app.player.feature.video.VideoSessionState
import app.player.shell.contracts.RootHostGate
import kotlinx.coroutines.CoroutineScope

internal class PlaybackGraph(
    private val data: DataGraph,
    private val appLogger: AppLogger,
    internal val appScope: CoroutineScope,

    private val playbackSessionToken: (android.content.Context) -> androidx.media3.session.SessionToken
) {

    internal val videoSession: VideoSessionState = VideoSessionState()

    internal val floatingState = app.player.feature.video.floating.FloatingVideoState()

    internal val connections: app.player.feature.video.floating.SharedResource<PlayerConnection> by lazy {
        app.player.feature.video.floating.SharedResource(
            create = { newPlayerConnection(data.appContext).also { rootHost.bindPlayerConnection(it) } },
            release = { rootHost.unbindPlayerConnection(it); it.release() }
        )
    }

    internal val rootHost: RootHostGate = object : RootHostGate {

        @Volatile
        private var active: PlayerConnection? = null

        override fun bindPlayerConnection(connection: PlayerConnection) {
            active = connection
        }

        override fun unbindPlayerConnection(connection: PlayerConnection) {
            if (active === connection) active = null
        }

        override val activePlayerConnection: PlayerConnection?
            get() = active

        override fun newPlayerConnection(context: android.content.Context) =
            this@PlaybackGraph.newPlayerConnection(context)

        override val videoBackgroundAudio get() = data.playbackPrefs.videoBackgroundAudio

        override suspend fun setLastSection(section: String) =
            data.shellPrefs.setLastSection(section)

        override val startupSection get() = data.shellPrefs.lastSection
        override val language get() = data.shellPrefs.language
    }

    internal fun newPlayerConnection(context: android.content.Context): PlayerConnection =
        PlayerConnection(
            context, playbackSessionToken, data.playbackPrefs, data.audioFxStore,
            data.playbackStateRepo, data.durableSubs,

            charsetDetector = IcuCharsetDetector(),
            // D-23: durable subtitle results persist through the app-scoped coordinator,
            // independent of any video screen lifetime (RISK-6).
            durableResultSink = data.videoPrefsCoordinator::applyDurableExtSubUri,
            // H4: the externalChoice persistence consumer runs on the app scope so a
            // recreated activity cannot cancel the durable copy/delete mid-flight.
            durableChoiceScope = appScope,
            log = appLogger,
            initialSubDelays = data::initialVideoDelays
        )

    internal val sessionRestorer: SessionRestorer by lazy {

        SessionRestorer(
            library = data.libraryRepo,
            playbackState = data.playbackStateRepo,
            recentKeys = data.playbackStateRepo,
            settings = data.playbackPrefs,
            initialSubDelays = data::initialVideoDelays,
            log = appLogger
        )
    }

    internal val playbackServiceDeps: PlaybackServiceDeps =
        object : PlaybackServiceDeps {
            override val appScope get() = this@PlaybackGraph.appScope
            override val appLogger get() = this@PlaybackGraph.appLogger

            override val settings = object : ServiceSettingsRepository {
                override val videoBackgroundAudio get() = data.playbackPrefs.videoBackgroundAudio
                override val preferredSubLanguage get() = data.subtitlePrefs.preferredSubLanguage
                override val seekStepSeconds get() = data.playbackPrefs.seekStepSeconds
                override suspend fun setSessionMediaKey(key: String) =
                    data.playbackPrefs.setSessionMediaKey(key)
            }
            override val audioFxFlow get() = data.audioFxStore.flow
            override val playbackState get() = data.playbackStateRepo
            override val durationResolver: suspend (String, Long) -> Unit = { key, durationMs ->
                suspendCatching { data.libraryRepo.resolveDuration(key, durationMs) }
            }
            override val sessionRestorer get() = this@PlaybackGraph.sessionRestorer
            override val transcodeRepository get() = data.transcodeRepository
        }
}
