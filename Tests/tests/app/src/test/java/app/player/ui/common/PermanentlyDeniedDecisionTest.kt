package app.player.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only a user who already refused once without a rationale left is sent to settings. */
class PermanentlyDeniedDecisionTest {

    @Test
    fun `first launch still gets the system dialog`() {
        assertFalse(permanentlyDenied(requestedBefore = false, anyMediaGranted = false, rationaleShown = false))
    }

    @Test
    fun `a denied request without rationale is permanent`() {
        assertTrue(permanentlyDenied(requestedBefore = true, anyMediaGranted = false, rationaleShown = false))
    }

    @Test
    fun `rationale or an existing grant keeps the normal request`() {
        assertFalse(permanentlyDenied(requestedBefore = true, anyMediaGranted = false, rationaleShown = true))
        assertFalse(permanentlyDenied(requestedBefore = true, anyMediaGranted = true, rationaleShown = false))
    }
}
