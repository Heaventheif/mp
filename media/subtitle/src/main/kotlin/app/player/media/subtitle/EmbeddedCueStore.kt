package app.player.media.subtitle

import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import java.util.ArrayDeque

@UnstableApi
open class EmbeddedCueStore(private val maxCues: Int = 2048) {

    private val lock = Any()

    private val cues = ArrayDeque<CuesWithTiming>()

    private var evictedOldest = false

    open val size: Int get() = synchronized(lock) { cues.size }

    private fun isTextChunk(cwt: CuesWithTiming): Boolean =
        cwt.cues.all { it.bitmap == null }

    fun record(cwt: CuesWithTiming) {
        if (!isTextChunk(cwt)) return
        synchronized(lock) {
            val last = cues.peekLast()
            if (last != null && cwt.startTimeUs < last.startTimeUs) {

                cues.clear()
                evictedOldest = false
            }
            cues.addLast(cwt)
            while (cues.size > maxCues) {
                cues.removeFirst()
                evictedOldest = true
            }
        }
    }

    fun activeAt(positionUs: Long): List<Cue> = synchronized(lock) {
        cues.filter { cwt ->
            val end = if (cwt.durationUs == androidx.media3.common.C.TIME_UNSET)
                Long.MAX_VALUE
            else cwt.startTimeUs + cwt.durationUs
            positionUs >= cwt.startTimeUs && positionUs < end
        }.flatMap { it.cues }
    }

    open fun covers(positionUs: Long): Boolean = synchronized(lock) {
        val first = cues.peekFirst() ?: return false
        val last = cues.peekLast() ?: return false
        val lastEnd = if (last.durationUs == androidx.media3.common.C.TIME_UNSET) Long.MAX_VALUE
        else last.startTimeUs + last.durationUs
        if (positionUs < first.startTimeUs - LEAD_US) {

            return !evictedOldest
        }
        positionUs <= lastEnd
    }

    open val hasTextCues: Boolean get() = synchronized(lock) { cues.isNotEmpty() }

    open fun clear() = synchronized(lock) {
        cues.clear()
        evictedOldest = false
    }

    private companion object {
        const val LEAD_US = 2_000_000L
    }
}
