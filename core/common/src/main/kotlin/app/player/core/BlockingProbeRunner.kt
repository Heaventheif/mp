package app.player.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs a non-interruptible blocking probe (for example MediaMetadataRetriever) in a
 * job that is not a child of the caller and waits at most [timeoutMs] for it.
 * A probe abandoned by timeout or cancellation keeps its thread; after [maxStuck] stuck probes, further probes
 * are skipped. Returns null on timeout or when saturated.
 */
class BlockingProbeRunner(
    private val scope: CoroutineScope,
    private val maxStuck: Int = 2
) {
    private val stuck = AtomicInteger(0)

    val saturated: Boolean get() = stuck.get() >= maxStuck

    suspend fun <T> run(timeoutMs: Long, probe: suspend () -> T): Result<T>? {
        // Reserve a slot atomically so two concurrent calls cannot both slip past
        // the cap. The reservation is released only when the probe returns.
        if (stuck.incrementAndGet() > maxStuck) {
            stuck.decrementAndGet()
            return null
        }
        // Exactly one side wins the transition out of RUNNING, so a slot is
        // taken and released at most once per probe.
        val state = AtomicInteger(RUNNING)
        val done = CompletableDeferred<Result<T>>()
        scope.launch {
            val result = try {
                Result.success(probe())
            } catch (e: Throwable) {
                // Errors (for example UnsatisfiedLinkError) must also release the
                // slot; otherwise one failed probe blocks every later probe.
                Result.failure(e)
            }
            // The probe coroutine runs once per call, so it is the only releaser:
            // a probe that returns after timeout/cancellation frees its slot too.
            state.set(FINISHED)
            stuck.decrementAndGet()
            done.complete(result)
        }
        var waited: Result<T>? = null
        try {
            waited = withTimeoutOrNull(timeoutMs) { done.await() }
        } finally {
            // Timeout or caller cancellation: the probe keeps its reserved slot.
            if (waited == null) state.compareAndSet(RUNNING, ABANDONED)
        }
        return waited
    }

    private companion object {
        const val RUNNING = 0
        const val FINISHED = 1
        const val ABANDONED = 2
    }
}
