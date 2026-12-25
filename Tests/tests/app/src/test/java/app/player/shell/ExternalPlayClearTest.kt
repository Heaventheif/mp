package app.player.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M15 regression: the external-play request is cleared only while it is still
 * the current request, the connection is live, and the launch job completed.
 */
class ExternalPlayClearTest {

    @Test
    fun `matching nonce on a live connected completion is cleared`() {
        assertTrue(
            shouldClearExternalPlay(
                currentNonce = 7L,
                requestNonce = 7L,
                connected = true,
                jobCancelled = false
            )
        )
    }

    @Test
    fun `a newer request nonce is never cleared by an older completion`() {
        assertFalse(
            shouldClearExternalPlay(
                currentNonce = 8L,
                requestNonce = 7L,
                connected = true,
                jobCancelled = false
            )
        )
        assertFalse(
            shouldClearExternalPlay(
                currentNonce = null,
                requestNonce = 7L,
                connected = true,
                jobCancelled = false
            )
        )
    }

    @Test
    fun `disconnected or cancelled completion leaves the request pending`() {
        assertFalse(
            shouldClearExternalPlay(
                currentNonce = 7L,
                requestNonce = 7L,
                connected = false,
                jobCancelled = false
            )
        )
        assertFalse(
            shouldClearExternalPlay(
                currentNonce = 7L,
                requestNonce = 7L,
                connected = true,
                jobCancelled = true
            )
        )
    }
}
