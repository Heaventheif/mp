package app.player.playback.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SaveQueue priority: DeleteKey/BumpPlayCount must not be dropped for coalescable saves. */
class SaveQueueTest {

    @Test
    fun `non coalescable task evicts an older coalescable task when full`() {
        val q = SaveQueue(capacity = 2)
        assertTrue(q.offer(SaveQueue.Save("k1", 10, 1f)))
        assertTrue(q.offer(SaveQueue.Save("k2", 20, 1f)))
        assertTrue(q.offer(SaveQueue.DeleteKey("k1")))
        assertEquals(2, q.size)
        val first = q.poll()
        val second = q.poll()
        assertEquals(SaveQueue.Save("k2", 20, 1f), first)
        assertEquals(SaveQueue.DeleteKey("k1"), second)
    }

    @Test
    fun `non coalescable tasks overflow up to the hard bound instead of dropping`() {
        val q = SaveQueue(capacity = 2)
        repeat(2) { assertTrue(q.offer(SaveQueue.Save("s$it", 1, 1f))) }
        repeat(8) { assertTrue(q.offer(SaveQueue.BumpPlayCount("b$it"))) }
        // capacity * 4 = 8 total, so the ninth non-coalescable task is rejected.
        assertFalse(q.offer(SaveQueue.BumpPlayCount("overflow")))
        assertEquals(8, q.size)
    }

    @Test
    fun `coalescable save is rejected when the queue is full`() {
        val q = SaveQueue(capacity = 2)
        assertTrue(q.offer(SaveQueue.Save("k1", 1, 1f)))
        assertTrue(q.offer(SaveQueue.Save("k2", 1, 1f)))
        assertFalse(q.offer(SaveQueue.Save("k3", 1, 1f)))
    }
}
