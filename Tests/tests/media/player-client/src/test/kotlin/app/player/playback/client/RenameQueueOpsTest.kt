package app.player.playback.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §3 regression tests: the ordered rename plan guarantees that the queue item
 * replacement can never overtake the key remap - within one item's plan the
 * RemapKey op is always emitted BEFORE the replacement op.
 */
class RenameQueueOpsTest {

    private val old = "oldKey"
    private val new = "newKey"

    private fun assertRemapPrecedesReplacement(ops: List<RenameQueueOp>) {
        val remapIdx = ops.indexOfFirst { it is RenameQueueOp.RemapKey }
        val replaceIdx = ops.indexOfFirst {
            it is RenameQueueOp.ReplaceItemInPlace || it is RenameQueueOp.ReplaceCurrentItem
        }
        assertTrue("plan must contain a replacement", replaceIdx >= 0)
        if (remapIdx >= 0) {
            assertTrue(
                "RemapKey (index $remapIdx) must complete before the replacement (index $replaceIdx)",
                remapIdx < replaceIdx
            )
        }
    }

    @Test
    fun `non-current renamed item plans remap before in-place replacement`() {
        val ops = renameQueueOps(
            oldKey = old, newKey = new, itemIndex = 3,
            isCurrentItem = false, uriUnchanged = true, remapInitiated = false
        )
        assertEquals(
            listOf(
                RenameQueueOp.RemapKey(old, new),
                RenameQueueOp.ReplaceItemInPlace(3)
            ),
            ops
        )
        assertRemapPrecedesReplacement(ops)
    }

    @Test
    fun `current renamed item plans remap before session replacement`() {
        val ops = renameQueueOps(
            oldKey = old, newKey = new, itemIndex = 2,
            isCurrentItem = true, uriUnchanged = false, remapInitiated = false
        )
        assertEquals(
            listOf(
                RenameQueueOp.RemapKey(old, new),
                RenameQueueOp.ReplaceCurrentItem(old)
            ),
            ops
        )
        assertRemapPrecedesReplacement(ops)
    }

    @Test
    fun `unchanged key replaces without any remap`() {
        assertEquals(
            listOf(RenameQueueOp.ReplaceItemInPlace(4)),
            renameQueueOps(
                oldKey = old, newKey = old, itemIndex = 4,
                isCurrentItem = false, uriUnchanged = true, remapInitiated = false
            )
        )
        assertEquals(
            listOf(RenameQueueOp.ReplaceCurrentItem(old)),
            renameQueueOps(
                oldKey = old, newKey = old, itemIndex = 1,
                isCurrentItem = true, uriUnchanged = false, remapInitiated = false
            )
        )
    }

    @Test
    fun `remap already initiated earlier in the rename does not repeat`() {
        // A remap was started with an earlier matched item; the caller JOINS it
        // before executing this replacement (see onItemRenamed).
        val ops = renameQueueOps(
            oldKey = old, newKey = new, itemIndex = 5,
            isCurrentItem = false, uriUnchanged = true, remapInitiated = true
        )
        assertEquals(listOf(RenameQueueOp.ReplaceItemInPlace(5)), ops)
    }

    @Test
    fun `current item with unchanged uri is refreshed in place like non-current items`() {
        val ops = renameQueueOps(
            oldKey = old, newKey = new, itemIndex = 0,
            isCurrentItem = true, uriUnchanged = true, remapInitiated = false
        )
        assertEquals(
            listOf(RenameQueueOp.RemapKey(old, new), RenameQueueOp.ReplaceItemInPlace(0)),
            ops
        )
        assertRemapPrecedesReplacement(ops)
    }

    @Test
    fun `every plan keeps the remap first - exhaustive ordering invariant`() {
        for (isCurrent in listOf(true, false)) {
            for (uriUnchanged in listOf(true, false)) {
                for (keyChanged in listOf(true, false)) {
                    for (remapInitiated in listOf(true, false)) {
                        val ops = renameQueueOps(
                            oldKey = old,
                            newKey = if (keyChanged) new else old,
                            itemIndex = 7,
                            isCurrentItem = isCurrent,
                            uriUnchanged = uriUnchanged,
                            remapInitiated = remapInitiated
                        )
                        if (ops.isNotEmpty()) assertRemapPrecedesReplacement(ops)
                        // A remap is planned when the key changed; non-current
                        // items skip their own remap when one was initiated
                        // earlier in the rename (the caller joins it), while a
                        // current item always pairs its own remap inside its job
                        // (established behavior).
                        val hasRemap = ops.any { it is RenameQueueOp.RemapKey }
                        val expectedRemap =
                            if (isCurrent && !uriUnchanged) keyChanged
                            else keyChanged && !remapInitiated
                        assertEquals(
                            "isCurrent=$isCurrent uriUnchanged=$uriUnchanged " +
                                "keyChanged=$keyChanged remapInitiated=$remapInitiated",
                            expectedRemap,
                            hasRemap
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `trailing standalone remap only when no remap was initiated`() {
        // No queue item matched: the session media key still references oldKey,
        // so a standalone remap is required.
        assertTrue(needsStandaloneRemap(keyChanged = true, sequentialRemapQueued = false))
        // A remap was already initiated during item processing: skip.
        assertTrue(!needsStandaloneRemap(keyChanged = true, sequentialRemapQueued = true))
        assertTrue(!needsStandaloneRemap(keyChanged = false, sequentialRemapQueued = false))
    }
}
