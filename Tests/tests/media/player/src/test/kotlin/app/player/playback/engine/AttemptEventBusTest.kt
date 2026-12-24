package app.player.playback.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Attempt-isolation semantics of the event bus used by transcode (and any
 * attempt-tagged state machine built on it). Collectors run in
 * [kotlinx.coroutines.test.TestScope.backgroundScope] because a SharedFlow
 * collector never completes; `runCurrent()` ensures the collector has
 * SUBSCRIBED before events are emitted (SharedFlow drops values emitted
 * while nobody is listening, except the replay cache).
 */
class AttemptEventBusTest {

    @Test
    fun `attempt ids increase monotonically`() {
        val bus = AttemptEventBus<String>()
        val a = bus.beginAttempt()
        val b = bus.beginAttempt()
        assertTrue(b > a)
        assertEquals(b, bus.currentAttemptId())
    }

    @Test
    fun `emitFor attributes events to their attempt id`() = runTest {
        val bus = AttemptEventBus<String>()
        val first = bus.beginAttempt()
        val seen = mutableListOf<Pair<Long, String>>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { seen.add(it) }
        }
        bus.emitFor(first, "from-first")
        runCurrent()
        collector.cancel()
        assertEquals(listOf(first to "from-first"), seen)
    }

    @Test
    fun `invalidateCurrent zeroes the current id`() {
        val bus = AttemptEventBus<String>()
        bus.beginAttempt()
        bus.invalidateCurrent()
        assertEquals(0L, bus.currentAttemptId())
    }

    @Test
    fun `invalidateAttempt only invalidates the matching id`() {
        val bus = AttemptEventBus<String>()
        val a = bus.beginAttempt()
        val b = bus.beginAttempt()
        bus.invalidateAttempt(a) // a is not current anymore; must not clear b
        assertEquals(b, bus.currentAttemptId())
        bus.invalidateAttempt(b)
        assertEquals(0L, bus.currentAttemptId())
    }

    @Test
    fun `a stale attempt can still emit but consumers filter by id`() = runTest {
        val bus = AttemptEventBus<String>()
        val old = bus.beginAttempt()
        val fresh = bus.beginAttempt()
        val seen = mutableListOf<Pair<Long, String>>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { seen.add(it) }
        }
        // a late event from the older attempt arrives AFTER a newer attempt began
        bus.emitFor(old, "late-old")
        bus.emitFor(fresh, "fresh")
        runCurrent()
        collector.cancel()
        assertEquals(2, seen.size)
        // the contract: consumers drop events whose id != currentAttemptId()
        val current = bus.currentAttemptId()
        val applied = seen.filter { it.first == current }.map { it.second }
        assertEquals(listOf("fresh"), applied)
        assertTrue(seen.any { it.first == old && it.second == "late-old" })
    }

    @Test
    fun `emit uses the current attempt id`() = runTest {
        val bus = AttemptEventBus<String>()
        val id = bus.beginAttempt()
        val seen = mutableListOf<Pair<Long, String>>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { seen.add(it) }
        }
        bus.emit("now")
        runCurrent()
        collector.cancel()
        assertEquals(listOf(id to "now"), seen)
    }
}
