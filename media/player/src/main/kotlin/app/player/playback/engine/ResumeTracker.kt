package app.player.playback.engine

import app.player.core.suspendCatching
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Player.PositionInfo
import app.player.domain.PlaybackStateRepository
import app.player.core.log.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ResumeTrackerDedupState(
    val readyBumped: Set<String> = emptySet(),
    val durationResolved: Set<String> = emptySet()
)

class ResumeTracker(
    private val player: Player,
    private val repo: PlaybackStateRepository,
    private val mainScope: CoroutineScope,
    bgScope: CoroutineScope,

    private val persistedSpeed: () -> Float,

    private val onDurationResolved: suspend (key: String, durationMs: Long) -> Unit = { _, _ -> },

    bgDispatcher: CoroutineDispatcher = Dispatchers.IO,

    private val log: AppLogger = app.player.core.log.NoopAppLogger,

    inherited: ResumeTrackerDedupState? = null,

    priorDrain: Job? = null
) : Player.Listener {

    @Volatile
    var reloading = false

    private var lastKey: String? = null

    private var pendingReadyBump: String? = null

    // Keys produced by a rename remap: the follow-up PLAYLIST_CHANGED transition is not a new play.
    private val renamedKeys = HashSet<String>()

    private val readyBumped = LinkedHashSet(inherited?.readyBumped ?: emptySet())

    private val durationResolved = LinkedHashSet(inherited?.durationResolved ?: emptySet())

    @Volatile private var lastPos = 0L
    @Volatile private var lastDur = 0L
    @Volatile private var lastSpeed = 1f

    private companion object {

        const val SNAPSHOT_INTERVAL_MS = 15_000L

        const val POSITION_SAVE_THRESHOLD_MS = 1_000L
    }

    private var tickerJob: Job? = null
    private var resumeSeekJob: Job? = null
    private var drainJob: Job? = null

    private val queue = SaveQueue()
    private val wake = Channel<Unit>(capacity = 1)

    private val lastQueued = HashMap<String, Long>()

    init {
        player.addListener(this)
        drainJob = bgScope.launch(bgDispatcher) {
            // A rebuilt player's tracker must not overtake the old tracker's
            // final save (queue drains are ordered across rebuilds).
            priorDrain?.join()
            while (true) {
                wake.receiveCatching().getOrNull() ?: run {

                    drain()
                    break
                }
                drain()
            }
        }
    }

    /** Job that completes after destroy() has drained the remaining save tasks. */
    fun drainCompletion(): Job? = drainJob

    private suspend fun drain() {
        while (true) {
            val task = queue.poll() ?: return
            try {
                when (task) {
                    is SaveQueue.Save -> repo.save(task.key, task.positionMs, task.speed)
                    is SaveQueue.BumpPlayCount -> repo.bumpPlayCount(task.key)
                    is SaveQueue.ResolveDuration -> onDurationResolved(task.key, task.durationMs)
                    is SaveQueue.DeleteKey -> repo.delete(task.key)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("ResumeTracker", "save task failed", e)
            }
        }
    }

    private fun enqueue(task: SaveQueue.Task) {
        if (!queue.offer(task)) {
            log.warn("ResumeTracker", "save queue full; dropped ${task::class.simpleName} for ${task.key}", null)
        }
        wake.trySend(Unit)
    }

    private fun snapshot() {

        if (!reloading) {
            lastPos = player.currentPosition
            lastDur = player.duration

            lastSpeed = persistedSpeed()
        }
        enqueueSave()
    }

    private fun enqueueSave(force: Boolean = false) {
        val key = lastKey ?: return
        if (reloading && !force) return
        val pos = lastPos
        val dur = lastDur
        val speed = lastSpeed

        val p = computeSavedPosition(pos, dur) ?: return

        if (!force) {
            val prev = lastQueued[key]
            if (prev != null && kotlin.math.abs(p - prev) < POSITION_SAVE_THRESHOLD_MS) return
        }
        lastQueued[key] = p
        enqueue(SaveQueue.Save(key, p, speed))
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        snapshot()
        tickerJob?.cancel()
        if (isPlaying) {
            tickerJob = mainScope.launch {
                while (isActive) {
                    delay(SNAPSHOT_INTERVAL_MS)
                    snapshot()
                }
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        enqueueSave()
        lastKey = mediaItem?.mediaId
        lastPos = 0L
        lastDur = 0L

        lastQueued.remove(lastKey)
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
            val key = mediaItem?.mediaId
            if (key != null) {
                pruneDedup(readyBumped)
                readyBumped.add(key)
                enqueue(SaveQueue.BumpPlayCount(key))
            }
            pendingReadyBump = null
            renamedKeys.clear()
        } else {

            val id = mediaItem?.mediaId
            pendingReadyBump = if (id != null && renamedKeys.remove(id)) null else id
        }

        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
        ) {
            val key = mediaItem?.mediaId ?: return
            resumeSeekJob?.cancel()
            resumeSeekJob = mainScope.launch {
                val saved = suspendCatching { repo.get(key) }.getOrNull() ?: return@launch
                val pos = saved.positionMs
                if (pos < 5_000) return@launch

                if (player.currentMediaItem?.mediaId != key) return@launch
                if (player.currentPosition > 2_000) return@launch
                val dur = player.duration
                if (dur > 0 && pos >= dur * 95 / 100) return@launch
                player.seekTo(pos)
            }
        }
    }

    override fun onPositionDiscontinuity(oldPosition: PositionInfo, newPosition: PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {

            lastPos = oldPosition.positionMs
            return
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK ||
            reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
        ) {
            if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                lastPos = newPosition.positionMs
                lastDur = player.duration

                if (!reloading && newPosition.positionMs < 5_000) {
                    val key = lastKey
                    if (key != null) {
                        val pos = newPosition.positionMs
                        lastQueued[key] = pos
                        enqueue(SaveQueue.Save(key, pos, lastSpeed))
                    }
                }
            } else {
                // Cross-item seek: refresh the cached duration instead of keeping
                // the previous item's value, which may be stale.
                lastPos = oldPosition.positionMs
                lastDur = player.duration.takeIf { it > 0L } ?: lastDur
            }
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) snapshot()

        if (playbackState == Player.STATE_READY && !reloading) {
            val key = lastKey
            if (key != null && player.currentMediaItem?.mediaId == key) {
                if (key == pendingReadyBump && key !in readyBumped) {

                    pruneDedup(readyBumped)
                    readyBumped.add(key)
                    pendingReadyBump = null
                    enqueue(SaveQueue.BumpPlayCount(key))
                }
                val dur = player.duration
                if (dur > 0 && key !in durationResolved) {
                    pruneDedup(durationResolved)
                    durationResolved.add(key)
                    enqueue(SaveQueue.ResolveDuration(key, dur))
                }
            }
        }
    }

    fun saveNow() {
        snapshot()

        enqueueSave(force = true)
    }

    private fun pruneDedup(set: MutableSet<String>) {
        if (set.size <= 128) return
        val excess = set.size - 96
        val iter = set.iterator()
        repeat(excess) {
            iter.next()
            iter.remove()
        }
    }

    fun forgetCurrent() {
        lastKey = null
        lastPos = 0L
        lastDur = 0L
        pendingReadyBump = null
    }

    fun remapKey(oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        // Only the active item produces a follow-up PLAYLIST_CHANGED transition on rename.
        val wasCurrent = lastKey == oldKey
        if (wasCurrent) lastKey = newKey
        val hadPendingBump = pendingReadyBump == oldKey
        if (hadPendingBump) pendingReadyBump = newKey
        if (wasCurrent && !hadPendingBump) renamedKeys.add(newKey)
        if (renamedKeys.remove(oldKey)) renamedKeys.add(newKey)
        if (readyBumped.remove(oldKey)) readyBumped.add(newKey)
        if (durationResolved.remove(oldKey)) durationResolved.add(newKey)
        lastQueued.remove(oldKey)
        lastQueued.remove(newKey)

        enqueue(SaveQueue.DeleteKey(oldKey))
    }

    fun snapshotDedupState(): ResumeTrackerDedupState = ResumeTrackerDedupState(
        readyBumped = readyBumped.toSet(),
        durationResolved = durationResolved.toSet()
    )

    fun destroy() {
        tickerJob?.cancel()
        resumeSeekJob?.cancel()
        snapshot()

        enqueueSave(force = true)

        player.removeListener(this)
        wake.close()
    }
}
