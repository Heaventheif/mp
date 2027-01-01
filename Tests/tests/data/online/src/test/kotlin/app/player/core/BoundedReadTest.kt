package app.player.core

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Subtitle and API bodies are capped: the limit is inclusive, one byte more is refused. */
class BoundedReadTest {

    private fun read(bytes: ByteArray, max: Int): ByteArray? =
        ByteArrayInputStream(bytes).use { readBoundedOrNull(it, max) }

    @Test
    fun `empty and exact-limit inputs are returned`() {
        assertEquals(0, read(ByteArray(0), 4)!!.size)
        assertEquals(4, read(ByteArray(4) { it.toByte() }, 4)!!.size)
    }

    @Test
    fun `one byte over the limit is refused`() {
        assertNull(read(ByteArray(5), 4))
        assertNull(read(ByteArray(1), 0))
    }

    @Test
    fun `inputs larger than the initial buffer are read in full`() {
        val payload = ByteArray(20_000) { (it % 251).toByte() }
        assertTrue(read(payload, 20_000)!!.contentEquals(payload))
        assertNull(read(payload, 20_000 - 1))
    }
}
