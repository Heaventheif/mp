package app.player.playback.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ConnectGate<T : Any>(
    private val build: suspend () -> T,

    private val dispose: (T) -> Unit = {},

    private val onPublished: (T) -> Unit = {},

    private val onFailed: (Throwable) -> Unit = {},

    private val onCleared: () -> Unit = {},

    private val onAttemptStarted: () -> Unit = {},
) {

    private class Generation

    private val buildLock = Mutex()

    private val stateLock = Any()

    private var generation = Generation()

    @Volatile
    var value: T? = null
        private set

    @Volatile
    private var failGeneration = 0

    @Volatile
    private var lastFailure: Throwable? = null

    val isBusy: Boolean get() = buildLock.isLocked

    suspend fun connect(): T {
        val genAtEntry = failGeneration
        return buildLock.withLock {
            val myGen = synchronized(stateLock) {
                value?.let { return it }

                if (failGeneration != genAtEntry) throw lastFailure ?: IllegalStateException("connect failed")
                onAttemptStarted()
                generation
            }
            try {
                build().also { built ->
                    val publish = synchronized(stateLock) {
                        if (generation === myGen) {
                            value = built
                            onPublished(built)
                            true
                        } else {
                            false
                        }
                    }
                    if (!publish) {

                        dispose(built)
                        throw CancellationException("connection invalidated during build")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastFailure = t
                failGeneration++
                synchronized(stateLock) { if (generation === myGen) onFailed(t) }
                throw t
            }
        }
    }

    fun clear(): T? = synchronized(stateLock) {
        val v = value
        value = null
        generation = Generation()
        onCleared()
        v
    }

    /**
     * Atomic compare-and-clear: invalidates the published value only if it is
     * still [expected]. Returns true when cleared; a stale [expected] leaves the
     * current value, generation and callbacks untouched.
     */
    fun clearIfCurrent(expected: T): Boolean = synchronized(stateLock) {
        if (value !== expected) return false
        value = null
        generation = Generation()
        onCleared()
        true
    }
}
