package app.player.playback.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §4 multi-controller hold-safety semantics: the controller that owns the
 * active hold is tracked explicitly; a secondary controller's disconnect or a
 * stale END_HOLD must never terminate another controller's hold.
 */
class HoldOwnershipTest {

    private data class Ctrl(val id: Int)

    @Test
    fun `secondary controller disconnect during active hold does not terminate it`() {
        val o = HoldOwnership<Ctrl>()
        val owner = Ctrl(1)
        val secondary = Ctrl(2)

        o.onBegin(owner)

        // Secondary disconnects: not the owner, hold untouched.
        assertFalse(o.onDisconnected(secondary))
        assertSame(owner, o.activeOwner)
        assertTrue(o.onEnd(owner))
    }

    @Test
    fun `hold owner disconnect releases the hold`() {
        val o = HoldOwnership<Ctrl>()
        val owner = Ctrl(1)
        o.onBegin(owner)

        assertTrue(o.onDisconnected(owner))
        assertNull(o.activeOwner)

        // A follow-up END_HOLD from the now-disconnected owner is stale.
        assertFalse(o.onEnd(owner))
    }

    @Test
    fun `stale END_HOLD after owner disconnect is ignored`() {
        val o = HoldOwnership<Ctrl>()
        val owner = Ctrl(1)
        o.onBegin(owner)
        o.onEnd(owner) // regular end

        assertFalse(o.onEnd(owner)) // duplicate/stale end: no hold active
    }

    @Test
    fun `new hold takes ownership and stale END from previous owner cannot end it`() {
        val o = HoldOwnership<Ctrl>()
        val first = Ctrl(1)
        val second = Ctrl(2)

        o.onBegin(first)
        // The previous owner never sent END_HOLD; a new controller starts a hold
        // (a new hold replaces the previous one, matching beginHold semantics).
        o.onBegin(second)

        // A stale END_HOLD from the FIRST owner arrives late: it must not
        // terminate the second controller's hold.
        assertFalse(o.onEnd(first))
        assertSame(second, o.activeOwner)

        // The actual owner can still end it.
        assertTrue(o.onEnd(second))
        assertNull(o.activeOwner)
    }

    @Test
    fun `end without any hold is a no-op`() {
        val o = HoldOwnership<Ctrl>()
        assertFalse(o.onEnd(Ctrl(1)))
        assertFalse(o.onDisconnected(Ctrl(1)))
    }

    @Test
    fun `owner can end and restart holds repeatedly`() {
        val o = HoldOwnership<Ctrl>()
        val owner = Ctrl(7)
        repeat(3) {
            o.onBegin(owner)
            assertTrue(o.onEnd(owner))
        }
        assertNull(o.activeOwner)
    }
}
