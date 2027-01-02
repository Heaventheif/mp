package dev.nextplayer.ffmpeg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The reaper relies on the garbage collector enqueuing a [WeakReference] only
 * when the reference object itself is still strongly reachable. These tests
 * exercise that contract on the JVM without the native library.
 */
class NativeHandleReaperTest {

    @Test
    fun releasesHandleWhenOwnerIsGarbageCollected() {
        val releases = AtomicInteger()
        val releasedHandle = AtomicLong()
        val owner = AtomicReference<WeakReference<Any>>()
        // Other tests in this JVM may keep handles tracked; compare counts.
        val trackedBefore = NativeHandleReaper.trackedCount()
        // Register on a short-lived thread. A stale stack slot on the test
        // thread could otherwise keep the entry alive during the first
        // collections and hide a missing strong reference.
        val registrar = Thread { owner.set(registerAndForget(releases, releasedHandle)) }
        registrar.start()
        registrar.join()
        assertEquals(trackedBefore + 1, NativeHandleReaper.trackedCount())

        assertTrue("The test owner was not collected", awaitCollection(owner.get()))
        assertTrue(
            "The reaper did not release the handle after the owner was collected",
            await { releases.get() > 0 },
        )

        assertEquals(1, releases.get())
        assertEquals(HANDLE, releasedHandle.get())
        assertTrue("The released entry stayed tracked", await { NativeHandleReaper.trackedCount() == trackedBefore })
        assertEquals(trackedBefore, NativeHandleReaper.trackedCount())
    }

    @Test
    fun explicitReleaseReleasesOnceAndStopsTracking() {
        val releases = AtomicInteger()
        val releasedHandle = AtomicLong()
        val trackedBefore = NativeHandleReaper.trackedCount()
        var keptAlive: Any? = Any()
        val lease = NativeHandleReaper.register(keptAlive!!, HANDLE) { handle ->
            releases.incrementAndGet()
            releasedHandle.set(handle)
        }

        lease.release()
        lease.release()

        assertEquals(1, releases.get())
        assertEquals(HANDLE, releasedHandle.get())
        assertEquals(0L, lease.value)
        assertEquals(trackedBefore, NativeHandleReaper.trackedCount())

        // Collecting the owner afterwards must not release a second time.
        val owner = WeakReference(keptAlive)
        keptAlive = null
        assertTrue(awaitCollection(owner))
        Thread.sleep(200)
        assertEquals(1, releases.get())
    }

    private fun registerAndForget(releases: AtomicInteger, releasedHandle: AtomicLong): WeakReference<Any> {
        val owner = Any()
        NativeHandleReaper.register(owner, HANDLE) { handle ->
            releases.incrementAndGet()
            releasedHandle.set(handle)
        }
        return WeakReference(owner)
    }

    /** Forces collection cycles until the weak reference is cleared. */
    private fun awaitCollection(reference: WeakReference<Any>, timeoutMs: Long = 15_000): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val churn = ArrayDeque<ByteArray>()
        while (reference.get() != null && System.nanoTime() < deadline) {
            System.gc()
            System.runFinalization()
            // Allocation pressure makes a collection likely even when the JVM
            // ignores explicit System.gc() requests.
            repeat(32) { churn.addLast(ByteArray(64 * 1024)) }
            repeat(32) { churn.removeFirst() }
            Thread.sleep(20)
        }
        return reference.get() == null
    }

    private fun await(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(20)
        }
        return condition()
    }

    private companion object {
        const val HANDLE = 0x1234_5678_9ABC_DEL
    }
}
