package app.player.media.dsp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * NATIVE-1 regression tests for the owner-approved mitigation: the native load
 * runs off the PlaybackService.onCreate critical path (background pre-warm) and
 * every concurrent caller of ensureLoaded() observes the FINAL result of the
 * in-flight attempt instead of a premature "not available".
 *
 * All tests substitute the load+probe sequence through the loadAndProbe seam,
 * so no native library is ever loaded on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PitchShiftNativeLoadTest {

    @After
    fun resetSingleton() {
        PitchShiftNative.resetForTest()
        PitchShiftNative.loadAndProbe = { _, _ ->
            throw AssertionError("loadAndProbe must not run outside a test body")
        }
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `failed load is attempted exactly once and keeps sonic fallback`() {
        var attempts = 0
        PitchShiftNative.loadAndProbe = { _, _ ->
            attempts++
            false
        }
        val ctx = context()
        PitchShiftNative.ensureLoaded(ctx)
        assertFalse(PitchShiftNative.available)
        assertEquals(1, attempts)

        // A second call must not re-run the attempt (failure is deterministic).
        PitchShiftNative.ensureLoaded(ctx)
        assertFalse(PitchShiftNative.available)
        assertEquals(1, attempts)
    }

    @Test
    fun `failed load keeps the crash marker for the next launch`() {
        PitchShiftNative.loadAndProbe = { _, _ -> false }
        val ctx = context()
        PitchShiftNative.ensureLoaded(ctx)

        val files = ctx.filesDir.listFiles { f ->
            f.name.startsWith("pitchshift_load_") && f.name.endsWith(".marker")
        }.orEmpty()
        assertEquals(1, files.size)
    }

    @Test
    fun `successful load removes the crash marker`() {
        PitchShiftNative.loadAndProbe = { _, _ -> true }
        val ctx = context()
        PitchShiftNative.ensureLoaded(ctx)
        assertTrue(PitchShiftNative.available)

        val files = ctx.filesDir.listFiles { f ->
            f.name.startsWith("pitchshift_load_") && f.name.endsWith(".marker")
        }.orEmpty()
        assertEquals(0, files.size)
    }

    @Test
    fun `existing crash marker skips the load without retrying`() {
        val ctx = context()
        val fingerprint = android.os.Build.FINGERPRINT ?: ""
        val envTag = if (fingerprint.isBlank()) "unknown" else fingerprint
        val marker = File(ctx.filesDir, PitchShiftNative.crashMarkerName(0L, envTag))
        marker.parentFile?.mkdirs()
        assertTrue(marker.createNewFile())

        PitchShiftNative.loadAndProbe = { _, _ ->
            throw AssertionError("load must be skipped when the crash marker is present")
        }
        PitchShiftNative.ensureLoaded(ctx)
        assertFalse(PitchShiftNative.available)
        assertTrue(marker.exists())
    }

    @Test
    fun `concurrent caller waits for the in-flight background load`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        PitchShiftNative.loadAndProbe = { _, _ ->
            started.countDown()
            assertTrue(release.await(10, TimeUnit.SECONDS))
            true
        }
        val ctx = context()

        // Background pre-warm (as launched by PlaybackService.onCreate).
        val prewarm = thread { PitchShiftNative.ensureLoaded(ctx) }
        assertTrue(started.await(10, TimeUnit.SECONDS))

        // A caller that arrives while the pre-warm is still running must block
        // on the load lock and observe the final result (NATIVE-1 contract);
        // the load attempt itself must never run twice.
        var callerObservedAvailable: Boolean? = null
        val caller = thread {
            PitchShiftNative.ensureLoaded(ctx)
            callerObservedAvailable = PitchShiftNative.available
        }

        // The caller must be BLOCKED on loadLock, not returned early.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (caller.state != Thread.State.BLOCKED &&
            caller.isAlive &&
            System.nanoTime() < deadline
        ) {
            assertFalse(
                "caller returned before the in-flight load completed",
                callerObservedAvailable != null
            )
            Thread.sleep(10)
        }
        assertEquals(
            "caller must block on the in-flight load instead of returning a premature result",
            Thread.State.BLOCKED,
            caller.state
        )
        assertFalse(PitchShiftNative.available)

        release.countDown()
        prewarm.join(TimeUnit.SECONDS.toMillis(10))
        caller.join(TimeUnit.SECONDS.toMillis(10))
        assertTrue(PitchShiftNative.available)
        assertEquals(java.lang.Boolean.TRUE, callerObservedAvailable)
    }

    @Test
    fun `startLoading returns at once and awaitPendingLoad observes the result`() {
        val release = CountDownLatch(1)
        var attempts = 0
        PitchShiftNative.loadAndProbe = { _, _ ->
            attempts++
            assertTrue(release.await(10, TimeUnit.SECONDS))
            true
        }
        val ctx = context()

        // Would time out inside the load if startLoading ran it on this thread.
        PitchShiftNative.startLoading(ctx)
        PitchShiftNative.startLoading(ctx)
        assertTrue(PitchShiftNative.loading)
        assertFalse(PitchShiftNative.available)

        var observed: Boolean? = null
        val waiter = thread {
            PitchShiftNative.awaitPendingLoad()
            observed = PitchShiftNative.available
        }
        waiter.join(200)
        assertTrue("waiter returned before the load finished", waiter.isAlive)

        release.countDown()
        waiter.join(TimeUnit.SECONDS.toMillis(10))
        assertEquals(java.lang.Boolean.TRUE, observed)
        assertFalse(PitchShiftNative.loading)
        assertEquals(1, attempts)
    }
}
