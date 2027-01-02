package io.ffmedia3.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The change detection behind [FfmpegMediaCodecAdapter]'s format events. */
class OutputFormatTrackerTest {

    private val key44 = OutputFormatKey.of(44_100, 2, 2)
    private val key48 = OutputFormatKey.of(48_000, 2, 2)

    @Test
    fun `a frame in no format has no key`() {
        assertNull(OutputFormatKey.of(0, 0, 2))
        assertNull(OutputFormatKey.of(44_100, 0, 2))
        assertNull(OutputFormatKey.of(-1, 2, 2))
        assertEquals(OutputFormatKey(44_100, 2, 2), key44)
    }

    @Test
    fun `one report per format, however many frames share it`() {
        val tracker = OutputFormatTracker()
        // A first batch of several frames all in the same format: reported once.
        assertTrue(tracker.needsReport(key44))
        tracker.markReported(key44!!)
        assertFalse(tracker.needsReport(key44))
        assertFalse(tracker.needsReport(key44))
        // A real change: a new report.
        assertTrue(tracker.needsReport(key48))
        tracker.markReported(key48!!)
        assertFalse(tracker.needsReport(key48))
        // Back to the first format is a change again.
        assertTrue(tracker.needsReport(key44))
    }

    @Test
    fun `frames without a format never trigger a report`() {
        val tracker = OutputFormatTracker()
        assertFalse(tracker.needsReport(null))
        tracker.markReported(key44!!)
        assertFalse(tracker.needsReport(null))
        assertTrue(tracker.needsReport(key48))
    }

    @Test
    fun `flush forgets the reported format`() {
        val tracker = OutputFormatTracker()
        tracker.markReported(key44!!)
        tracker.reset()
        assertTrue(tracker.needsReport(key44))
    }
}
