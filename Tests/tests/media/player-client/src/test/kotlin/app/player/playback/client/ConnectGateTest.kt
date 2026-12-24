package app.player.playback.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Concurrency and lifecycle contracts of the connection gate (RISK-5 semantics).
 */
class ConnectGateTest {

    private class Res(var released: Boolean = false)

    @Test
    fun `connect builds and publishes once`() = runTest {
        val built = Res()
        val published = mutableListOf<Res>()
        val g = ConnectGate(
            build = { built },
            dispose = { it.released = true },
            onPublished = { published.add(it) },
            onFailed = {},
            onCleared = {},
        )
        assertSame(built, g.connect())
        assertSame(built, g.connect()) // second connect reuses the same value
        assertEquals(1, published.size)
        assertFalse(g.isBusy)
    }

    @Test
    fun `clear returns and drops the value without disposing`() = runTest {
        val built = Res()
        val cleared = mutableListOf<Unit>()
        val g = ConnectGate(
            build = { built },
            dispose = { it.released = true },
            onPublished = {},
            onFailed = {},
            onCleared = { cleared.add(Unit) },
        )
        g.connect()
        val got = g.clear()
        assertSame(built, got)
        assertNull(g.value)
        assertFalse(built.released) // clear does NOT dispose; the caller owns release
        assertEquals(1, cleared.size)
    }

    @Test
    fun `connect after clear builds a new value`() = runTest {
        val a = Res(); val b = Res()
        var toggle = false
        val g = ConnectGate(
            build = { if (toggle) b else a },
            dispose = {},
            onPublished = {},
            onFailed = {},
            onCleared = {},
        )
        g.connect()
        assertSame(a, g.clear())
        toggle = true
        assertSame(b, g.connect())
        assertNotSame(a, g.value)
        assertSame(b, g.value)
    }

    @Test
    fun `clearIfCurrent ignores a stale value (RISK-5)`() = runTest {
        val a = Res()
        val cleared = mutableListOf<Unit>()
        val g = ConnectGate(
            build = { a },
            dispose = {},
            onPublished = {},
            onFailed = {},
            onCleared = { cleared.add(Unit) },
        )
        g.connect()
        val stale = Res()
        // a stale holder tries to clear; current value `a` must survive untouched
        assertFalse(g.clearIfCurrent(stale))
        assertSame(a, g.value)
        assertEquals(0, cleared.size)
        assertFalse(stale.released)
        // the real current value clears
        assertTrue(g.clearIfCurrent(a))
        assertNull(g.value)
        assertEquals(1, cleared.size)
    }

    @Test
    fun `build failure is reported once per attempt`() = runTest {
        val failures = mutableListOf<Throwable>()
        var attempts = 0
        val g = ConnectGate(
            build = { attempts++; throw IllegalStateException("boom") },
            dispose = {},
            onPublished = {},
            onFailed = { failures.add(it) },
            onCleared = {},
        )
        assertTrue(runCatching { g.connect() }.isFailure)
        assertEquals(1, failures.size)
        assertEquals(1, attempts)
    }

    @Test
    fun `failed connect then clear then connect rebuilds`() = runTest {
        var ok = false
        var calls = 0
        val g = ConnectGate(
            build = { calls++; if (!ok) throw RuntimeException("x") else Res() },
            dispose = {},
            onPublished = {},
            onFailed = {},
            onCleared = {},
        )
        runCatching { g.connect() }
        g.clear()
        ok = true
        val r = g.connect()
        assertEquals(2, calls)
        assertSame(r, g.value)
    }

    @Test
    fun `inflight build invalidated by clear disposes the late result`() = runTest {
        val built = Res()
        val published = mutableListOf<Res>()
        var releaseBuild: (() -> Unit)? = null
        val g = ConnectGate(
            build = { releaseBuild?.invoke(); built },
            dispose = { it.released = true },
            onPublished = { published.add(it) },
            onFailed = {},
            onCleared = {},
        )
        var outcome: Result<Res>? = null
        val job = launch {
            outcome = runCatching { g.connect() }
        }
        // while the build is in flight, clear() invalidates the generation
        releaseBuild = { g.clear() }
        job.join()
        // the late build result was disposed, not published; connect failed
        assertTrue("connect should have failed: $outcome", outcome!!.isFailure)
        assertTrue(built.released)
        assertEquals(0, published.size)
        assertNull(g.value)
    }

    @Test
    fun `concurrent connects build exactly once`() = runTest {
        var builds = 0
        val g = ConnectGate(
            build = { builds++; Res() },
            dispose = {},
            onPublished = {},
            onFailed = {},
            onCleared = {},
        )
        val a = async { g.connect() }
        val b = async { g.connect() }
        assertSame(a.await(), b.await())
        assertEquals(1, builds)
        assertFalse(g.isBusy)
    }

    @Test
    fun `cancellation during build is not recorded as gate failure`() = runTest {
        var ok = false
        val g = ConnectGate(
            build = { if (!ok) throw CancellationException("no") else Res() },
            dispose = {},
            onPublished = {},
            onFailed = {},
            onCleared = {},
        )
        runCatching { g.connect() }
        ok = true
        assertSame(g.connect(), g.value)
    }
}

class ReadyGateTest {

    @Test
    fun `awaiting a failed gate returns null`() = runTest {
        val gate = ReadyGate<String>()
        gate.fail(RuntimeStateException("down"))
        assertEquals(null, gate.awaitReadyOrNull())
    }

    @Test
    fun `publish completes awaiters and later reads reuse the value`() = runTest {
        val gate = ReadyGate<String>()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReadyOrNull() }
        gate.publish("c1")
        assertEquals("c1", waiter.await())
        // a second await after publish gets the same value without a new publish
        assertEquals("c1", gate.awaitReadyOrNull())
    }

    @Test
    fun `fail while awaiting returns null to the parked awaiter`() = runTest {
        val gate = ReadyGate<String>()
        gate.fail(RuntimeStateException("pre"))
        gate.beginAttempt() // clears Failed back to Pending (reconnect path)
        supervisorScope {
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReadyOrNull() }
            gate.fail(RuntimeStateException("mid"))
            assertEquals(null, waiter.await())
        }
    }

    @Test
    fun `fail then publish recovers (reconnect path)`() = runTest {
        val gate = ReadyGate<String>()
        gate.fail(RuntimeStateException("down"))
        assertEquals(null, gate.awaitReadyOrNull())
        gate.publish("c2")
        assertEquals("c2", gate.awaitReadyOrNull())
    }

    @Test
    fun `invalidate resets so a new publish is required`() = runTest {
        val gate = ReadyGate<String>()
        gate.publish("old")
        gate.invalidate()
        // the next awaiter parks; only a NEW publish unblocks it
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReadyOrNull() }
        gate.publish("new")
        assertEquals("new", waiter.await())
        assertNotSame("old", "new")
    }

    private class RuntimeStateException(msg: String) : RuntimeException(msg)
}
