package app.player.playback.engine

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class AttemptEventBus<T : Any>(
    replay: Int = 1,
    extraBufferCapacity: Int = 64
) {

    private val nextId = AtomicLong(0)
    private val lock = Any()
    private var currentId = 0L

    private val _events = MutableSharedFlow<Pair<Long, T>>(
        replay = replay,
        extraBufferCapacity = extraBufferCapacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val events: SharedFlow<Pair<Long, T>> = _events.asSharedFlow()

    fun beginAttempt(): Long = synchronized(lock) {
        nextId.incrementAndGet().also { currentId = it }
    }

    fun currentAttemptId(): Long = synchronized(lock) { currentId }

    fun invalidateCurrent() {
        synchronized(lock) { currentId = 0L }
    }

    fun invalidateAttempt(attemptId: Long) {
        synchronized(lock) { if (currentId == attemptId) currentId = 0L }
    }

    fun emit(value: T) {
        emitFor(currentAttemptId(), value)
    }

    fun emitFor(attemptId: Long, value: T) {
        _events.tryEmit(attemptId to value)
    }
}
