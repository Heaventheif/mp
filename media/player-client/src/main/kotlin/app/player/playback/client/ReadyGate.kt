package app.player.playback.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal class ReadyGate<T : Any> {

    private sealed interface Fate

    private object Pending : Fate

    private class Failed(val error: Throwable) : Fate

    private inner class Snapshot(val deferred: CompletableDeferred<T>, val fate: Fate)

    private val lock = Any()

    private var deferred: CompletableDeferred<T> = CompletableDeferred()

    private var fate: Fate = Pending

    fun publish(value: T) {
        synchronized(lock) {
            if (fate === Pending) {
                deferred.complete(value)
            } else if (fate is Failed) {

                deferred.complete(value)
                fate = Pending
            }

        }
    }

    fun fail(error: Throwable) {
        synchronized(lock) {
            if (fate === Pending) {
                deferred.completeExceptionally(error)
                deferred = CompletableDeferred()
                fate = Failed(error)
            }
        }
    }

    fun beginAttempt() {
        synchronized(lock) {
            if (fate is Failed) fate = Pending
        }
    }

    fun invalidate() {
        synchronized(lock) {
            val old = deferred
            deferred = CompletableDeferred()
            fate = Pending
            old.cancel(CancellationException(RELEASED_MESSAGE))
        }
    }

    suspend fun awaitReadyOrNull(): T? {
        val snap = snapshot()
        return try {
            snap.deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            null
        }
    }


    private fun snapshot(): Snapshot = synchronized(lock) {
        val f = fate
        if (f is Failed) {
            val failed = CompletableDeferred<T>()
            failed.completeExceptionally(f.error)
            Snapshot(failed, f)
        } else {
            Snapshot(deferred, f)
        }
    }

    private companion object {
        const val RELEASED_MESSAGE = "connector released"
    }
}
