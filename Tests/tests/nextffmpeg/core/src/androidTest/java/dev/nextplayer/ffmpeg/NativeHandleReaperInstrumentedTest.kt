package dev.nextplayer.ffmpeg

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Checks the reaper on the Android runtime. It only releases a handle if the
 * garbage collector enqueues the weak reference, which requires the reference
 * object to stay strongly reachable while its owner does not.
 */
@RunWith(AndroidJUnit4::class)
class NativeHandleReaperInstrumentedTest {

    @Test
    fun releasesHandleWhenOwnerIsGarbageCollected() {
        val releases = AtomicInteger()
        val releasedHandle = AtomicLong()
        val owner = AtomicReference<WeakReference<Any>>()
        val registrar = Thread { owner.set(registerAndForget(releases, releasedHandle)) }
        registrar.start()
        registrar.join()

        assertTrue("The test owner was not collected", awaitCollection(owner.get()))
        assertTrue(
            "The reaper did not release the handle after the owner was collected",
            await { releases.get() > 0 },
        )
        assertEquals(1, releases.get())
        assertEquals(HANDLE, releasedHandle.get())
    }

    private fun registerAndForget(releases: AtomicInteger, releasedHandle: AtomicLong): WeakReference<Any> {
        val owner = Any()
        NativeHandleReaper.register(owner, HANDLE) { handle ->
            releases.incrementAndGet()
            releasedHandle.set(handle)
        }
        return WeakReference(owner)
    }

    private fun awaitCollection(reference: WeakReference<Any>, timeoutMs: Long = 20_000): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val churn = ArrayDeque<ByteArray>()
        while (reference.get() != null && System.nanoTime() < deadline) {
            System.gc()
            System.runFinalization()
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
