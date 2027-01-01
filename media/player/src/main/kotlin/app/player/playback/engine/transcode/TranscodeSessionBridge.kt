package app.player.playback.engine.transcode

import android.net.Uri
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.player.core.android.TranscodeState
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.suspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

internal class TranscodeSessionBridge(
    private val player: Player,

    private val repo: TranscodeCoordinator,

    private val environment: TranscodeEnvironment,
    private val session: FallbackSession,
    private val recoverer: DegradedPlaybackRecoverer,
    private val reloadGuard: (suspend (MediaItem, Uri) -> Unit)? = null,

    initialTranscoded: Pair<Uri, Uri>? = null,

    private val log: AppLogger = NoopAppLogger,
) {

    private var activeTranscoded: Pair<Uri, Uri>? = initialTranscoded

    private var activeAttemptId: Long = 0L

    private var pendingSource: Uri? = null

    private var pendingAttemptId: Long = 0L

    private var watcher: Job? = null

    private var preflight: Job? = null
    private var preflightSource: Uri? = null

    fun currentTranscoded(): Pair<Uri, Uri>? =
        activeTranscoded?.takeIf { player.currentMediaItem?.localConfiguration?.uri == it.second }

    internal fun onItemTransitioned(mediaItem: MediaItem?) {
        val active = activeTranscoded
        if (active != null && mediaItem?.localConfiguration?.uri != active.second) {
            // The queue item still points at the result: put the source back before
            // the result file is deleted, so PREVIOUS reopens a playable file.
            restoreSourceInQueue(active)
            cleanupTranscodedOutput()
        }

        val pending = pendingSource
        if (pending != null && mediaItem?.localConfiguration?.uri != pending) {
            cancelPendingTranscode()
        }
    }

    internal fun release(keepActiveTranscoded: Boolean) {
        if (!(keepActiveTranscoded && currentTranscoded() != null)) {
            cleanupTranscodedOutput()
        }
        cancelPendingTranscode()
        watcher?.cancel()
        watcher = null
    }

    internal fun startTranscodeFallback(item: MediaItem, uri: Uri) {
        if (!repo.markAttempted(uri)) return

        // The attempt is allocated BEFORE the duration and disk-space checks so
        // every terminal failure (too_long, duration_unknown, no_space) is
        // associated with a real attempt id and can be acknowledged per attempt.
        val attemptId = repo.beginTranscodeAttempt()

        val durationMs = player.duration
        if (durationMs > SmartMediaPlayerManager.MAX_TRANSCODE_DURATION_MS
        ) {
            repo.updateStateForAttempt(attemptId, TranscodeState.Failed(uri, "too_long"))
            recoverer.playWithoutAudio()
            return
        }

        preflight?.cancel()
        preflightSource = uri
        var serviceStarted = false
        val job = session.scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                val knownMs = if (durationMs > 0L) durationMs
                else suspendCatching { environment.resolveDurationMs(uri) }.getOrDefault(C.TIME_UNSET)

                if (session.released ||
                    preflight !== self ||
                    player.currentMediaItem?.localConfiguration?.uri != uri
                ) {
                    // The attempt never started a service: make it inert so nothing
                    // can publish under its id.
                    repo.abandonAttempt(attemptId)
                    repo.clearAttempt(uri)
                    return@launch
                }

                if (knownMs == C.TIME_UNSET || knownMs <= 0L) {
                    // Unknown duration is never treated as safe: the 6h limit cannot be enforced.
                    repo.updateStateForAttempt(attemptId, TranscodeState.Failed(uri, "duration_unknown"))
                    recoverer.playWithoutAudio()
                    return@launch
                }
                if (knownMs > SmartMediaPlayerManager.MAX_TRANSCODE_DURATION_MS) {
                    repo.updateStateForAttempt(attemptId, TranscodeState.Failed(uri, "too_long"))
                    recoverer.playWithoutAudio()
                    return@launch
                }

                val spaceResult = suspendCatching {
                    environment.hasEnoughSpace(uri)
                }
                spaceResult.onFailure { log.warn("Transcode", "disk space check failed", it) }

                // The item can change or the session release while the disk-space
                // check suspends: never act on the stale item afterwards.
                if (session.released ||
                    preflight !== self ||
                    player.currentMediaItem?.localConfiguration?.uri != uri
                ) {
                    repo.abandonAttempt(attemptId)
                    repo.clearAttempt(uri)
                    return@launch
                }
                if (!spaceResult.getOrDefault(false)) {

                    repo.updateStateForAttempt(attemptId, TranscodeState.Failed(uri, "no_space"))
                    repo.clearAttempt(uri)
                    recoverer.playWithoutAudio()
                    return@launch
                }

                // Transformer has only platform decoders; fail before the
                // foreground service when no audio track can be decoded.
                val decoderResult = suspendCatching {
                    environment.hasPlatformAudioDecoder(uri)
                }
                decoderResult.onFailure { log.warn("Transcode", "audio decoder probe failed", it) }
                if (session.released ||
                    preflight !== self ||
                    player.currentMediaItem?.localConfiguration?.uri != uri
                ) {
                    repo.abandonAttempt(attemptId)
                    repo.clearAttempt(uri)
                    return@launch
                }
                if (!decoderResult.getOrDefault(true)) {
                    repo.updateStateForAttempt(
                        attemptId,
                        TranscodeState.Failed(uri, "audio_decoder_unsupported")
                    )
                    recoverer.playWithoutAudio()
                    return@launch
                }
                serviceStarted = true
                startTranscodeService(uri, item, attemptId)
            } catch (e: CancellationException) {
                if (!serviceStarted) {
                    repo.abandonAttempt(attemptId)
                    repo.clearAttempt(uri)
                }
                throw e
            } finally {
                if (preflight === self) {
                    preflight = null
                    preflightSource = null
                }
            }
        }
        preflight = job
        job.start()
    }

    private fun startTranscodeService(sourceUri: Uri, item: MediaItem, attemptId: Long) {
        val name = item.mediaMetadata.title?.toString()
            ?: sourceUri.lastPathSegment.orEmpty()

        pendingSource = sourceUri
        pendingAttemptId = attemptId
        observeTranscodeResult(sourceUri, attemptId)
        try {
            environment.startTranscodeService(sourceUri, name, attemptId)
        } catch (e: RuntimeException) {
            pendingSource = null
            pendingAttemptId = 0L
            cancelWatchJob()
            repo.clearAttempt(sourceUri)
            val blockedByPolicy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            val reason = if (blockedByPolicy) "fgs_not_allowed" else "fgs_start_failed"
            log.warn("Transcode", "failed to start transcode service", e)
            repo.updateStateForAttempt(attemptId, TranscodeState.Failed(sourceUri, reason))
            recoverer.playWithoutAudio()
        }
    }

    private fun observeTranscodeResult(sourceUri: Uri, attemptId: Long) {
        watcher?.cancel()
        watcher = session.scope.launch {
            val self = coroutineContext[Job]
            try {
                val terminal = repo.events.firstOrNull { (tag, st) ->
                    tag == attemptId && when (st) {
                        is TranscodeState.Success -> st.sourceUri == sourceUri
                        is TranscodeState.Failed -> st.sourceUri == sourceUri
                        else -> false
                    }
                } ?: return@launch
                when (val st = terminal.second) {
                    is TranscodeState.Success -> {
                        if (pendingSource == sourceUri) pendingSource = null
                        if (pendingAttemptId == attemptId) pendingAttemptId = 0L
                        if (player.currentMediaItem?.localConfiguration?.uri == sourceUri) {
                            if (!swapToTranscoded(sourceUri, st.resultUri, attemptId) &&
                                player.currentMediaItem?.localConfiguration?.uri == sourceUri
                            ) {
                                recoverer.playWithoutAudio()
                            }
                        } else {
                            repo.deleteResult(st.resultUri)
                            repo.clearAttempt(sourceUri)
                            clearSuccessState(sourceUri, st.resultUri, attemptId)
                        }
                    }
                    is TranscodeState.Failed -> {
                        if (pendingSource == sourceUri) pendingSource = null
                        if (pendingAttemptId == attemptId) pendingAttemptId = 0L
                        if (player.currentMediaItem?.localConfiguration?.uri == sourceUri) {
                            if (st.reason == "cancelled") player.pause()
                            else recoverer.playWithoutAudio()
                        }
                    }
                    else -> Unit
                }
            } finally {
                if (watcher === self) watcher = null
            }
        }
    }

    private fun cancelWatchJob() {
        watcher?.cancel()
        watcher = null
    }

    private fun cancelPendingTranscode() {
        preflight?.let { job ->
            preflight = null
            val src = preflightSource
            preflightSource = null
            job.cancel()
            if (src != null) repo.clearAttempt(src)
        }
        val src = pendingSource ?: return
        val attemptId = pendingAttemptId
        pendingSource = null
        pendingAttemptId = 0L
        cancelWatchJob()
        if (attemptId != 0L) repo.abandonAttempt(attemptId)
        repo.clearAttempt(src)

        environment.stopTranscodeService()
    }

    private suspend fun swapToTranscoded(
        sourceUri: Uri,
        resultUri: Uri,
        attemptId: Long
    ): Boolean {
        val current = player.currentMediaItem ?: return false
        if (current.localConfiguration?.uri != sourceUri) return false

        val transcoded = current.buildUpon()
            .setUri(resultUri)
            // The source MIME (e.g. Matroska) is wrong for the transcoded MP4; clear it so the
            // extractor is chosen by sniffing the output file.
            .setMimeType(null)
            .build()

        val previous = activeTranscoded
        activeTranscoded = sourceUri to resultUri
        try {
            val guard = reloadGuard
            if (guard != null) {
                suspendCatching { guard(transcoded, sourceUri) }.onFailure {
                    log.warn("Transcode", "guarded transcoded swap failed", it)
                }
            } else if (player.currentMediaItem?.localConfiguration?.uri == sourceUri) {
                suspendCatching {
                    val pos = player.currentPosition
                    player.replaceMediaItem(player.currentMediaItemIndex, transcoded)
                    player.seekTo(player.currentMediaItemIndex, pos)
                    player.prepare()
                }.onFailure { log.warn("Transcode", "transcoded swap failed", it) }
            }
            return finalizeTranscodedSwap(previous, sourceUri, resultUri, attemptId)
        } catch (e: CancellationException) {
            finalizeTranscodedSwap(previous, sourceUri, resultUri, attemptId)
            throw e
        }
    }

    /** Commits the swap when the player now plays [resultUri]; otherwise rolls everything back. */
    private fun finalizeTranscodedSwap(
        previous: Pair<Uri, Uri>?,
        sourceUri: Uri,
        resultUri: Uri,
        attemptId: Long
    ): Boolean {
        val replaced = player.currentMediaItem?.localConfiguration?.uri == resultUri
        if (replaced) {
            commitTranscodedSwap(previous, resultUri, attemptId)
        } else {
            if (activeTranscoded?.second == resultUri) activeTranscoded = previous
            repo.deleteResult(resultUri)
            repo.clearAttempt(sourceUri)
            clearSuccessState(sourceUri, resultUri, attemptId)
        }
        return replaced
    }

    private fun commitTranscodedSwap(
        previous: Pair<Uri, Uri>?,
        resultUri: Uri,
        attemptId: Long
    ) {
        activeAttemptId = attemptId
        if (previous != null && previous.second != resultUri) {
            repo.deleteResult(previous.second)
            repo.clearAttempt(previous.first)
        }
    }

    private fun clearSuccessState(sourceUri: Uri, resultUri: Uri?, attemptId: Long) {
        val st = repo.state.value
        if (st is TranscodeState.Success && st.sourceUri == sourceUri &&
            (resultUri == null || st.resultUri == resultUri)
        ) {
            if (attemptId != 0L) {
                repo.updateStateForAttempt(attemptId, TranscodeState.Idle)
            } else {
                repo.updateState(TranscodeState.Idle)
            }
        }
    }

    private fun restoreSourceInQueue(active: Pair<Uri, Uri>) {
        val index = (0 until player.mediaItemCount)
            .firstOrNull { player.getMediaItemAt(it).localConfiguration?.uri == active.second }
            ?: return
        val item = player.getMediaItemAt(index)
        suspendCatching {
            player.replaceMediaItem(index, item.buildUpon().setUri(active.first).build())
        }.onFailure { log.warn("Transcode", "restoring the source uri failed", it) }
    }

    private fun cleanupTranscodedOutput() {
        val active = activeTranscoded ?: return
        val attemptId = activeAttemptId
        activeTranscoded = null
        activeAttemptId = 0L
        repo.deleteResult(active.second)
        repo.clearAttempt(active.first)
        clearSuccessState(active.first, active.second, attemptId)
    }
}
