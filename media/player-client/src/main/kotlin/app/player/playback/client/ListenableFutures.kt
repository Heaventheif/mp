package app.player.playback.client

import app.player.core.suspendCatching
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val DirectExecutor = Executor { it.run() }

class SettableFuture<T> : ListenableFuture<T> {
    private val latch = CountDownLatch(1)
    private val listeners = mutableListOf<Pair<Runnable, Executor>>()

    @Volatile private var value: T? = null
    @Volatile private var error: Throwable? = null

    private val lock = Object()

    fun set(v: T) {
        val toRun: List<Pair<Runnable, Executor>>
        synchronized(lock) {
            if (isDone) return
            value = v
            latch.countDown()
            toRun = listeners.toList()
            listeners.clear()
        }

        toRun.forEach { (r, e) -> suspendCatching { e.execute(r) } }
    }

    fun setException(t: Throwable) {
        val toRun: List<Pair<Runnable, Executor>>
        synchronized(lock) {
            if (isDone) return
            error = t
            latch.countDown()
            toRun = listeners.toList()
            listeners.clear()
        }
        toRun.forEach { (r, e) -> suspendCatching { e.execute(r) } }
    }

    override fun addListener(listener: Runnable, executor: Executor) {
        val executeNow: Boolean = synchronized(lock) {
            if (isDone) true else {
                listeners.add(listener to executor)
                false
            }
        }
        if (executeNow) suspendCatching { executor.execute(listener) }
    }

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = latch.count == 0L

    override fun get(): T {
        latch.await()
        error?.let { throw ExecutionException(it) }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    override fun get(timeout: Long, unit: TimeUnit): T {
        if (!latch.await(timeout, unit)) throw TimeoutException()
        return get()
    }
}

fun <T> immediateFuture(value: T): ListenableFuture<T> = object : ListenableFuture<T> {

    override fun addListener(listener: Runnable, executor: Executor) {
        suspendCatching { executor.execute(listener) }
    }

    override fun cancel(mayInterruptIfRunning: Boolean) = false

    override fun isCancelled() = false

    override fun isDone() = true

    override fun get(): T = value

    override fun get(timeout: Long, unit: TimeUnit): T = value
}

suspend fun <T> ListenableFuture<T>.await(): T =
    suspendCancellableCoroutine { cont ->
        addListener(Runnable {
            try {
                cont.resume(get())
            } catch (t: Throwable) {
                cont.resumeWithException(t)
            }
        }, DirectExecutor)
        cont.invokeOnCancellation { cancel(false) }
    }
