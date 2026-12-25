package app.player.playback.engine.transcode

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import app.player.core.android.TranscodeState
import app.player.playback.engine.FakePlayer
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * H4 regression: stopping a player session must clear the sticky audio/video
 * track-type disables that the fallback recoverers set, so a replayed file is
 * not stuck silent or video-less in the next session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionFallbackResetTest {

    private class NoopRepo : TranscodeCoordinator {
        override val state: StateFlow<TranscodeState> = MutableStateFlow(TranscodeState.Idle)
        override val events = MutableSharedFlow<Pair<Long, TranscodeState>>()
        override fun beginSession(): Int = 0
        override fun endSessionIfCurrent(epoch: Int) {}
        override fun cleanupAll() {}
        override fun newOutputFile(): File = File("unused")
        override fun finishWrite(file: File) {}
        override fun updateState(newState: TranscodeState) {}
        override fun abandonAttempt(attemptId: Long) {}
        override fun deleteResult(resultUri: Uri) {}
        override fun markAttempted(uri: Uri) = true
        override fun clearAttempt(uri: Uri) {}
        override fun wasAttempted(uri: Uri) = true
        override fun beginTranscodeAttempt(): Long = 1L
    }

    private class NoopEnv : TranscodeEnvironment {
        override suspend fun hasEnoughSpace(sourceUri: Uri) = true
        override fun startTranscodeService(sourceUri: Uri, displayName: String) {}
        override fun stopTranscodeService() {}
    }

    @Test
    fun `clearSessionFallbacks re-enables audio and video track types`() {
        val disabled = TrackSelectionParameters.DEFAULT.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        val player = FakePlayer.create(
            mapOf("trackSelectionParameters" to disabled)
        )
        val manager = SmartMediaPlayerManager(player, NoopRepo(), NoopEnv())

        manager.clearSessionFallbacks()

        val params = player.trackSelectionParameters
        assertFalse(params.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
        assertFalse(params.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO))
        manager.release()
    }
}
