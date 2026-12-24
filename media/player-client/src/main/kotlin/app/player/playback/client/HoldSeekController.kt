package app.player.playback.client

import androidx.media3.session.MediaController
import app.player.core.suspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

internal class HoldSeekController(

    private val scope: CoroutineScope,

    private val controller: () -> MediaController?,

    private val connectionReady: () -> Boolean,

    private val holdScopeOwner: HoldScopeOwner
) {

    @Volatile
    private var lastHoldJob: Job? = null

    @Volatile
    private var pendingSpeedJob: Job? = null

    private class ActiveHold(val c: MediaController, val forward: Boolean, val wasPlaying: Boolean)

    private val activeHold = AtomicReference<ActiveHold?>(null)

    fun onSpeedRequest(c: MediaController, speed: Float) {
        pendingSpeedJob = scope.launch { SessionCommands.setSpeed(c, speed) }
    }

    fun cancelAll() {
        // Enqueue END_HOLD on the owning controller before the caller releases it.
        flushActiveHold()
        holdScopeOwner.cancelAll()
    }

    fun startHold(forward: Boolean, speed: Float): HoldPlayback? {
        val c = controller() ?: return null

        if (!connectionReady()) return null
        val holdScope = holdScopeOwner.newScope()

        val previousHold = lastHoldJob
        val job = holdScope.launch {
            // Stop a stale hold and wait for its endHold so holdPreSpeed is never corrupted.
            previousHold?.cancelAndJoin()

            pendingSpeedJob?.let { if (it.isActive) it.join() }

            val wasPlaying = c.playWhenReady
            activeHold.set(ActiveHold(c, forward, wasPlaying))

            try {
                suspendCatching { SessionCommands.beginHold(c, if (forward) speed else 1f) }
                if (forward) {
                    suspendCatching {
                        if (!c.playWhenReady) c.play()
                    }

                    val self = coroutineContext[kotlinx.coroutines.Job]
                    launch {
                        while (true) {
                            delay(120)
                            val now = controller()
                            if (now == null || now !== c) {
                                self?.cancel()
                                break
                            }
                        }
                    }
                    awaitCancellation()
                } else {
                    suspendCatching { c.pause() }

                    var targetPos = c.currentPosition
                    var last = System.nanoTime()
                    while (true) {
                        delay(120)

                        if (controller() == null || controller() !== c) break
                        val now = System.nanoTime()
                        val dtMs = (now - last) / 1_000_000
                        last = now
                        // M2: stop looping once position 0 is reached instead of
                        // spamming seekTo(0L) every 120 ms forever.
                        targetPos = (targetPos - (dtMs * speed).toLong()).coerceAtLeast(0L)
                        suspendCatching { c.seekTo(targetPos) }
                        if (targetPos <= 0L) break
                    }
                }
            } finally {

                restoreAfterHold(c, forward, wasPlaying)
            }
        }
        return object : HoldPlayback {
            override suspend fun awaitEnd() { job.join() }
            override fun stop() { job.cancel() }
        }.also { lastHoldJob = job }
    }

    private fun flushActiveHold() {
        val h = activeHold.getAndSet(null) ?: return
        if (h.c.isConnected) {
            SessionCommands.endHoldNow(h.c, applyPlayState = true, forward = h.forward, wasPlaying = h.wasPlaying)
        }
    }

    private suspend fun restoreAfterHold(
        c: MediaController,
        forward: Boolean,
        wasPlaying: Boolean
    ) {
        // Already flushed by cancelAll(): nothing left to deliver.
        val h = activeHold.getAndSet(null) ?: return
        // Target the controller that began the hold, never a replacement.
        if (h.c !== c || !c.isConnected) return
        withContext(NonCancellable) {
            suspendCatching {
                SessionCommands.endHold(
                    c,
                    applyPlayState = true,
                    forward = forward,
                    wasPlaying = wasPlaying
                )
            }
        }
    }
}
