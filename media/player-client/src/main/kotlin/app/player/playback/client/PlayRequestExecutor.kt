package app.player.playback.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

internal class PlayRequestExecutor<C : Any>(
    private val scope: CoroutineScope,
    private val controller: () -> C?,
    private val awaitReady: suspend () -> C?,
    private val onFailed: () -> Unit
) {

    private enum class State {
        ACCEPTED, EXECUTING, COMPLETED, FAILED, CANCELLED, SUPERSEDED
    }

    private inner class Request(
        val id: Long,
        val afterRun: suspend () -> Unit,
        val run: suspend (C) -> Unit
    ) {
        var state = State.ACCEPTED
        val outcome = CompletableDeferred<Boolean>()
    }

    private var current: Request? = null

    private val sequence = AtomicLong(0L)

    private val execLock = Mutex()

    private val seatLock = Any()

    fun submit(afterRun: suspend () -> Unit = {}, run: suspend (C) -> Unit): Job {
        val req = enqueue(afterRun, run)
        return scope.launch { execute(req) }
    }

    /** Runs the request and returns true only when the player accepted it. */
    suspend fun submitAndAwait(afterRun: suspend () -> Unit = {}, run: suspend (C) -> Unit): Boolean {
        val req = enqueue(afterRun, run)
        val job = scope.launch { execute(req) }
        job.invokeOnCompletion { req.outcome.complete(false) }
        job.join()
        return req.outcome.await()
    }

    private fun enqueue(afterRun: suspend () -> Unit, run: suspend (C) -> Unit): Request {
        val req = Request(sequence.incrementAndGet(), afterRun, run)
        synchronized(seatLock) {
            current?.state = State.SUPERSEDED
            current = req
        }
        return req
    }

    private suspend fun execute(req: Request) {
        var accepted = false
        try {
            executeInner(req) { accepted = true }
        } finally {
            req.outcome.complete(accepted)
        }
    }

    private suspend fun executeInner(req: Request, markAccepted: () -> Unit) {
        var c: C? = null

        synchronized(seatLock) { c = controller() }

        if (c == null) {
            try {
                c = awaitReady()
            } catch (e: CancellationException) {

                return
            }
        }

        var finalFailure = false
        synchronized(seatLock) {
            if (current !== req) return
            if (c == null) {

                req.state = State.FAILED
                finalFailure = true
            }
        }

        if (finalFailure) {
            onFailed()
            execLock.withLock {
                synchronized(seatLock) {
                    if (current !== req) return@withLock
                }
                withContext(NonCancellable) { req.afterRun() }
            }
            return
        }

        execLock.withLock {
            synchronized(seatLock) {
                if (current !== req) {
                    req.state = State.SUPERSEDED
                    return@withLock
                }
                req.state = State.EXECUTING
            }
            var runPrimary: Throwable? = null
            try {
                req.run(c!!)
                synchronized(seatLock) { req.state = State.COMPLETED }
                markAccepted()
            } catch (t: Throwable) {
                synchronized(seatLock) {
                    req.state = if (t is CancellationException) State.CANCELLED else State.FAILED
                }
                runPrimary = t
            }

            try {
                withContext(NonCancellable) { req.afterRun() }
            } catch (after: Throwable) {
                val p = runPrimary
                if (p == null) runPrimary = after
                else if (p !== after) p.addSuppressed(after)
            }
            runPrimary?.let { throw it }
        }

    }

    internal fun currentId(): Long? = synchronized(seatLock) { current?.id }
}
