package app.player.data

import app.player.core.BlockingProbeRunner

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A hung blocking probe must not hold the caller past the timeout. */
class BlockingProbeRunnerTest {

    @Test
    fun `caller resumes after timeout when the probe never returns`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val release = CountDownLatch(1)
            val runner = BlockingProbeRunner(scope, maxStuck = 2)
            val start = System.nanoTime()
            val result = runner.run(150L) {
                release.await()
                42
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            assertNull(result)
            assertTrue("caller waited ${elapsedMs}ms", elapsedMs < 2_000L)

            // Second stuck probe is allowed, then probing is skipped entirely.
            val second = runner.run(50L) { release.await(); 1 }
            assertNull(second)
            assertTrue(runner.saturated)
            val third = runner.run(50L) { 7 }
            assertNull(third)
            release.countDown()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cancelled callers still count their hung probes`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val release = CountDownLatch(1)
        try {
            val runner = BlockingProbeRunner(scope, maxStuck = 2)
            repeat(2) {
                val started = CompletableDeferred<Unit>()
                val caller = launch {
                    runner.run(10_000L) { started.complete(Unit); release.await(); 1 }
                }
                started.await()
                caller.cancelAndJoin()
            }
            assertTrue(runner.saturated)

            release.countDown()
            withTimeout(2_000L) { while (runner.saturated) delay(10) }
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `probe throwing an error releases its slot`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val runner = BlockingProbeRunner(scope, maxStuck = 1)
            val failed = runner.run(1_000L) { throw UnsatisfiedLinkError("boom") }
            assertTrue(failed?.isFailure == true)
            // The slot is free again: the next probe still runs.
            assertEquals(5, runner.run(1_000L) { 5 }?.getOrNull())
            assertTrue(!runner.saturated)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `concurrent calls never exceed the stuck cap`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val release = CountDownLatch(1)
        try {
            val runner = BlockingProbeRunner(scope, maxStuck = 2)
            // The four rejected calls must finish BEFORE the latch opens: releasing
            // while some callers have not started yet let them take the freed slots.
            val rejected = CountDownLatch(4)
            val calls = (1..6).map { i ->
                async(Dispatchers.Default) {
                    val r = runner.run(60_000L) { release.await(); i }
                    if (r == null) rejected.countDown()
                    r
                }
            }
            withTimeout(2_000L) { rejected.await() }
            assertTrue(runner.saturated)
            release.countDown()
            val values = calls.awaitAll().mapNotNull { it?.getOrNull() }
            assertEquals("only maxStuck probes may reserve a slot", 2, values.size)
            withTimeout(2_000L) { while (runner.saturated) delay(5) }
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `returning probe yields its value`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val runner = BlockingProbeRunner(scope)
            assertEquals(5, runner.run(1_000L) { 5 }?.getOrNull())
        } finally {
            scope.cancel()
        }
    }
}
