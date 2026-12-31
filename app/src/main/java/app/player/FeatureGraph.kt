package app.player

import app.player.domain.usecase.DeleteMediaUseCase
import app.player.feature.about.AboutFeature
import app.player.feature.audio.AudioFxFeature
import app.player.feature.audio.AudioPlayerFeature
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.player.feature.history.HistoryFeature
import app.player.feature.library.LibraryFeature
import app.player.feature.settings.SettingsFeature
import app.player.feature.video.LastSearchCache
import app.player.feature.video.OnlineSubtitleFeature
import app.player.feature.video.VideoPlayerDeps
import app.player.feature.video.VideoPlayerViewModel
import kotlinx.coroutines.CoroutineScope

internal class FeatureGraph(
    private val data: DataGraph,
    private val playback: PlaybackGraph,

    private val pipReceiverComponent: (android.content.Context) -> android.content.ComponentName,
    internal val appScope: CoroutineScope
) {

    internal val deleteMedia: DeleteMediaUseCase by lazy {
        DeleteMediaUseCase(data.libraryRepo)
    }

    internal val libraryFeature by lazy {
        LibraryFeature(
            data.libraryRepo,
            deleteMedia,
            data.playbackStateRepo, data.libraryPrefs, appScope,
            thumbs = data.thumbLoader
        )
    }

    internal val historyFeature by lazy {
        HistoryFeature(
            history = data.playbackStateRepo,
            appScope = appScope,
            info = data.libraryRepo,
            thumbs = data.thumbLoader
        )
    }

    internal val settingsFeature by lazy {
        SettingsFeature(
            general = data.shellPrefs,
            subtitles = data.subtitlePrefs,
            subServer = data.subServerStore,
            playback = data.playbackPrefs,
            storage = data.libraryPrefs,
            cache = data.cacheManager,
            library = data.libraryRepo,
            scope = appScope
        )
    }

    internal val audioPlayerFeature by lazy {
        AudioPlayerFeature(info = data.libraryRepo, thumbs = data.thumbLoader)
    }

    internal val audioFxFeature by lazy {
        AudioFxFeature(data.audioFxStore, appScope)
    }

    internal val aboutFeature by lazy { AboutFeature(data.appContext) }

    internal val onlineSubtitleFeature by lazy {
        OnlineSubtitleFeature(
            lastSearchCache = LastSearchCache(6),
            depsFactory = { playerSnapshot ->
                data.onlineSubtitleDepsFactory.create(playerSnapshot)
            }
        )
    }

    internal fun videoPlayerDeps(): VideoPlayerDeps =
        VideoPlayerDeps(
            viewModelFactory = viewModelFactory {
                initializer {
                    VideoPlayerViewModel(
                        playbackSettings = data.playbackPrefs,
                        subtitleSettings = data.subtitlePrefs,
                        videoPrefs = data.videoPrefs,
                        videoPrefsPersistence = data.videoPrefsCoordinator,
                        autoSubtitleFinder = data.autoSubtitleFinder,
                        appScope = appScope,
                        log = data.appLogger
                    )
                }
            },
            pip = playback.pipState,
            floating = playback.floatingState,
            pipReceiverComponent = pipReceiverComponent,
            onlineSubtitleFeature = onlineSubtitleFeature
        )
}
