package app.player.playback.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectBudgetTest {

    @Test
    fun `gives up after three attempts inside the window`() {
        val budget = ReconnectBudget()
        repeat(3) { assertTrue(budget.tryAcquire(it * 1_000L)) }
        assertFalse(budget.tryAcquire(3_000L))
    }

    @Test
    fun `old attempts expire`() {
        val budget = ReconnectBudget()
        repeat(3) { budget.tryAcquire(0L) }
        assertTrue(budget.tryAcquire(60_000L))
    }
}
