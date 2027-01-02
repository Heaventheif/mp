package dev.nextplayer.ffmpeg

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Releases native handles when the owning Kotlin object is garbage collected.
 *
 * Uses [WeakReference] and [ReferenceQueue] on a small daemon thread instead of
 * `java.lang.ref.Cleaner`, which exists only on Android 13 (API 33) and newer.
 * Explicit [NativeHandleLease.release] calls are safe and can run at any time;
 * the handle is released exactly once.
 */
internal object NativeHandleReaper {
    private val queue = ReferenceQueue<Any>()

    /**
     * Strong references to every registered [Entry].
     *
     * The garbage collector only enqueues a [WeakReference] when the reference
     * object itself is still strongly reachable at the moment its owner becomes
     * unreachable. An entry that is only referenced through the owner would be
     * collected together with it, never reach [queue], and the native handle
     * would leak as if there were no reaper at all.
     */
    private val entries: MutableSet<Entry> =
        Collections.newSetFromMap(ConcurrentHashMap<Entry, Boolean>())

    private class Entry(
        owner: Any,
        queue: ReferenceQueue<Any>,
        private val lease: NativeHandleLease,
    ) : WeakReference<Any>(owner, queue) {
        fun release() = lease.release()
    }

    @Suppress("unused")
    private val thread = Thread({ loop() }, "NextFFmpeg-native-reaper").apply {
        isDaemon = true
        start()
    }

    private fun loop() {
        while (true) {
            try {
                val entry = queue.remove() as? Entry ?: continue
                entries.remove(entry)
                entry.release()
            } catch (_: InterruptedException) {
                // Keep waiting; the thread is a daemon and never needs to stop.
            } catch (_: Throwable) {
                // Never let the reaper thread die.
            }
        }
    }

    fun register(owner: Any, initialHandle: Long, releaser: (Long) -> Unit): NativeHandleLease {
        val lease = NativeHandleLease(initialHandle, releaser)
        val entry = Entry(owner, queue, lease)
        entries.add(entry)
        // An explicit release drops the entry, so a released owner no longer
        // keeps the reaper's bookkeeping alive.
        lease.onReleased = { entries.remove(entry) }
        return lease
    }

    /** Number of handles currently tracked. Used by tests. */
    fun trackedCount(): Int = entries.size
}

internal class NativeHandleLease(initialHandle: Long, private val releaser: (Long) -> Unit) {
    private val handle = AtomicLong(initialHandle)
    private val cleanup = AtomicReference<(() -> Unit)?>()

    val value: Long get() = handle.get()

    /** Runs once after the handle has been released. Set by [NativeHandleReaper.register]. */
    internal var onReleased: (() -> Unit)?
        get() = cleanup.get()
        set(value) {
            cleanup.set(value)
        }

    /**
     * Releases the handle. The first caller (explicit or the reaper thread)
     * releases it; later calls are no-ops.
     */
    fun release() {
        val current = handle.getAndSet(0L)
        if (current == 0L) return
        try {
            releaser(current)
        } finally {
            cleanup.getAndSet(null)?.invoke()
        }
    }
}
