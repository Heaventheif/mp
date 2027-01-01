package app.player.playback.engine.transcode

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlin.coroutines.ContinuationInterceptor

internal class FallbackSession(providedScope: CoroutineScope?) {
    val job: Job = SupervisorJob(providedScope?.coroutineContext?.get(Job))
    val scope: CoroutineScope = CoroutineScope(
        job +
            (providedScope?.coroutineContext?.get(ContinuationInterceptor)
                ?: Dispatchers.Main.immediate)
    )

    @Volatile
    var released: Boolean = false
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SmartMediaPlayerManager(
    private val player: Player,

    private val repo: TranscodeCoordinator,

    environment: TranscodeEnvironment,

    reloadGuard: (suspend (MediaItem, Uri) -> Unit)? = null,

    onPreferFfmpegAudio: suspend (Uri) -> Boolean = { _ -> false },

    onPreferFfmpegVideo: suspend (Uri) -> Boolean = { _ -> false },

    providedScope: CoroutineScope? = null,

    inherited: FallbackBookkeeping? = null,

    initialLastSeenUri: Uri? = null,

    initialTranscoded: Pair<Uri, Uri>? = null,

    log: app.player.core.log.AppLogger = app.player.core.log.NoopAppLogger
) {

    private val session = FallbackSession(providedScope)

    internal val recoverer = DegradedPlaybackRecoverer(
        player,
        inheritedVideoDisabledUri = inherited?.videoDisabledUri,
        inheritedSilentUri = inherited?.silentUri,

        videoFallbackPending = { uri ->
            fallbackCoordinator.ffmpegVideoFallbackPending(uri)
        },

        log = log
    )

    internal val bridge: TranscodeSessionBridge = TranscodeSessionBridge(
        player, repo,
        environment,
        session,
        recoverer,
        reloadGuard,
        initialTranscoded,
        log
    )

    internal val fallbackCoordinator: PlaybackFallbackCoordinator =
        PlaybackFallbackCoordinator(
        player, repo,
        session,
        recoverer,
        bridge,
        onPreferFfmpegAudio,
        onPreferFfmpegVideo,
        inherited,
        initialLastSeenUri,
        log
    )

    companion object {

        const val MAX_TRANSCODE_DURATION_MS = 6L * 60L * 60L * 1000L
    }

    fun attach() {
        fallbackCoordinator.attach()
    }

    fun release(keepActiveTranscoded: Boolean = false) {
        session.released = true
        fallbackCoordinator.detach()
        bridge.release(keepActiveTranscoded)
        fallbackCoordinator.clearAttemptHistory()

        session.job.cancel()
    }

    fun clearSessionFallbacks() {
        // A stopped and replayed file must get a fresh transcode attempt.
        repo.onPlaybackSessionEnded()
        fallbackCoordinator.clearAttemptHistory()
        recoverer.clearRecoveryGuards()
        recoverer.clearTrackTypeDisables()
    }

    fun snapshotFallbacks(): FallbackBookkeeping = fallbackCoordinator.snapshotFallbacks()

    fun currentLastSeenUri(): Uri? = fallbackCoordinator.currentLastSeenUri()

    fun currentTranscoded(): Pair<Uri, Uri>? = bridge.currentTranscoded()
}
