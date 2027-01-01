package app.player.data.repo

import app.player.core.database.MediaEntity
import app.player.core.database.SyncFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A probed duration must survive rescans that still report zero. */
class ScanCarryDurationTest {

    private val row = MediaEntity(
        key = "k", type = 1, uri = "content://media/external/video/media/1", displayName = "a.mp4",
        sortKey = "a", searchKey = "a", durationMs = 0L, sizeBytes = 1000L, dateModifiedSec = 10L,
        mime = "video/mp4", volume = "external", source = 0, dupKey = "1000:0"
    )

    private fun prev(durationMs: Long, size: Long = 1000L, modified: Long = 10L) = SyncFingerprint(
        key = "k", type = 1, displayName = "a.mp4", folderPath = "", sizeBytes = size, dateModifiedSec = modified,
        durationMs = durationMs, searchKey = "a", sortKey = "a", mime = "video/mp4", artist = null,
        available = true, contentHash = "h", dupKey = "1000:$durationMs"
    )

    @Test
    fun `an unchanged file keeps its probed duration and dup key`() {
        val out = carryProbedDuration(row, prev(540_000L))
        assertEquals(540_000L, out.durationMs)
        assertEquals("1000:540000", out.dupKey)
    }

    @Test
    fun `a replaced file loses the stale duration`() {
        val out = carryProbedDuration(row, prev(540_000L, size = 2000L))
        assertEquals(0L, out.durationMs)
        assertEquals("1000:0", out.dupKey)
        assertEquals(0L, carryProbedDuration(row, prev(540_000L, modified = 11L)).durationMs)
    }

    @Test
    fun `a failed probe is not retried for an unchanged file`() {
        val out = carryProbedDuration(row, prev(MediaEntity.DURATION_PROBE_FAILED))
        assertEquals(MediaEntity.DURATION_PROBE_FAILED, out.durationMs)
        assertEquals(MediaEntity.DURATION_PROBE_FAILED, prev(MediaEntity.DURATION_PROBE_FAILED).durationMs)
    }

    @Test
    fun `a failed probe is retried once the file changed`() {
        val out = carryProbedDuration(row, prev(MediaEntity.DURATION_PROBE_FAILED, modified = 9L))
        assertEquals(0L, out.durationMs)
        assertNull("contentHash stays untouched by the carry", out.contentHash)
    }
}
