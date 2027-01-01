package app.player.playback.engine.transcode

import android.net.Uri
import app.player.core.android.gates.TranscodeEventsGate
import app.player.core.android.TranscodeState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface TranscodeCoordinator : TranscodeEventsGate {

    override val state: StateFlow<TranscodeState>

    val events: SharedFlow<Pair<Long, TranscodeState>>

    fun beginSession(): Int

    fun endSessionIfCurrent(epoch: Int)

    fun cleanupAll()

    fun newOutputFile(): File

    fun finishWrite(file: File)

    fun updateState(newState: TranscodeState)

    /** Publishes a state that belongs to a specific attempt; stale attempts cannot change state. */
    fun updateStateForAttempt(attemptId: Long, newState: TranscodeState) {
        updateState(newState)
    }

    /** Stops an attempt from publishing future results, clearing its running state. */
    fun abandonAttempt(attemptId: Long) {}

    fun deleteResult(resultUri: Uri)

    fun markAttempted(uri: Uri): Boolean

    fun clearAttempt(uri: Uri)

    fun wasAttempted(uri: Uri): Boolean

    fun beginTranscodeAttempt(): Long

    /** Playback stopped: every URI may be attempted again on the next play. */
    fun onPlaybackSessionEnded() {}
}
