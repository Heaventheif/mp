package app.player.service

import android.app.Application
import android.content.Intent
import android.app.Service
import androidx.test.core.app.ApplicationProvider
import app.player.core.android.TranscodeState
import app.player.core.log.AppLogger
import app.player.core.log.NoopAppLogger
import app.player.core.model.AudioFxState
import app.player.core.model.SavedPlaybackPosition
import app.player.domain.PlaybackStateRepository
import app.player.domain.ServiceSettingsRepository
import app.player.playback.engine.PlaybackServiceDeps
import app.player.playback.engine.PlaybackServiceHost
import app.player.playback.engine.SessionRestorePort
import app.player.playback.engine.transcode.TranscodeCoordinator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Minimal fake: records state writes per attempt. */
internal class FakeTranscodeRepo : TranscodeCoordinator {
    val writes = mutableListOf<Pair<Long?, TranscodeState>>()
    override val state: StateFlow<TranscodeState> = MutableStateFlow(TranscodeState.Idle)
    override val events = MutableSharedFlow<Pair<Long, TranscodeState>>()
    override fun beginSession(): Int = 0
    override fun endSessionIfCurrent(epoch: Int) {}
    override fun cleanupAll() {}
    override fun newOutputFile(): File = File("unused")
    override fun finishWrite(file: File) {}
    override fun updateState(newState: TranscodeState) { writes += null to newState }
    override fun updateStateForAttempt(attemptId: Long, newState: TranscodeState) {
        writes += attemptId to newState
    }

    override fun abandonAttempt(attemptId: Long) {}
    override fun deleteResult(resultUri: android.net.Uri) {}
    override fun markAttempted(uri: android.net.Uri) = true
    override fun clearAttempt(uri: android.net.Uri) {}
    override fun wasAttempted(uri: android.net.Uri) = true
    override fun beginTranscodeAttempt(): Long = 1L
}

/** Application providing the fake PlaybackServiceHost dependency graph. */
class TranscodeServiceTestApp : Application(), PlaybackServiceHost {

    internal val repo = FakeTranscodeRepo()

    private val settings = object : ServiceSettingsRepository {
        override val videoBackgroundAudio: Flow<Boolean> = flowOf(false)
        override val preferredSubLanguage: Flow<String> = flowOf("")
        override val seekStepSeconds: Flow<Int> = flowOf(10)
        override suspend fun setSessionMediaKey(key: String) {}
    }

    private val playbackState = object : PlaybackStateRepository {
        override suspend fun get(key: String): SavedPlaybackPosition? = null
        override suspend fun saved(key: String): SavedPlaybackPosition? = null
        override suspend fun save(key: String, positionMs: Long, speed: Float) {}
        override suspend fun bumpPlayCount(key: String) {}
        override suspend fun delete(key: String) {}
    }

    override val playbackServiceDeps: PlaybackServiceDeps = object : PlaybackServiceDeps {
        override val appScope: CoroutineScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        override val appLogger: AppLogger = NoopAppLogger
        override val settings: ServiceSettingsRepository = this@TranscodeServiceTestApp.settings
        override val audioFxFlow: Flow<AudioFxState> = emptyFlow()
        override val playbackState: PlaybackStateRepository =
            this@TranscodeServiceTestApp.playbackState
        override val durationResolver: suspend (String, Long) -> Unit = { _, _ -> }
        override val sessionRestorer: SessionRestorePort = object : SessionRestorePort {
            override suspend fun restore() = null
            override val lastRestoredVideoSpeed: Float? = null
        }
        override val transcodeRepository: TranscodeCoordinator = repo
    }
}

/**
 * §7 regression test: a stale ACTION_CANCEL (the cancel notification outlived
 * the service process) must stop the service safely - attempt foreground
 * promotion, use its result, and stop promptly - instead of assuming the
 * promotion succeeded. Robolectric cannot reproduce the platform
 * ForegroundServiceDidNotStartInTimeException; that path stays device-verified
 * (DEV-1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TranscodeServiceTestApp::class)
class TranscodeForegroundServiceCancelTest {

    private fun startWithAction(action: String?): TranscodeForegroundService {
        val app = ApplicationProvider.getApplicationContext<TranscodeServiceTestApp>()
        val intent = Intent(app, TranscodeForegroundService::class.java).setAction(action)
        return Robolectric.buildService(TranscodeForegroundService::class.java, intent)
            .create()
            .get()
    }

    @Test
    fun `ACTION_CANCEL with no running job stops the service and writes no state`() {
        val service = startWithAction(TranscodeForegroundService.ACTION_CANCEL)
        val app = ApplicationProvider.getApplicationContext<TranscodeServiceTestApp>()
        val intent = Intent(app, TranscodeForegroundService::class.java)
            .setAction(TranscodeForegroundService.ACTION_CANCEL)

        val result = service.onStartCommand(intent, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        // Stopped promptly: no lingering foreground service after a stale cancel.
        assertTrue(shadowOf(service).isStoppedBySelf)
        // No job was active: no state may be written by the cancel path.
        assertTrue(app.repo.writes.isEmpty())
    }

    @Test
    fun `unknown action also stops the service safely`() {
        val service = startWithAction("app.player.transcode.UNKNOWN")

        val result = service.onStartCommand(null, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }
}
