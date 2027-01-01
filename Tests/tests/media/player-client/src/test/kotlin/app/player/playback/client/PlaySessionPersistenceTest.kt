package app.player.playback.client

import app.player.core.log.AppLogger
import app.player.core.model.RepeatMode
import app.player.domain.PlaybackSettingsRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bug 5 (playback hidden on DataStore failure): the queue is already accepted
 * when the session tag is persisted, so a failing session write must not mark
 * the play request as failed. Cancellation must still propagate.
 */
class PlaySessionPersistenceTest {

    private open class BaseSettings : PlaybackSettingsRepository {
        override val repeatMode = MutableStateFlow(RepeatMode.OFF)
        override val shuffle = MutableStateFlow(false)
        override val defaultSpeed = MutableStateFlow(1f)
        override val holdSpeed = MutableStateFlow(1f)
        override val seekStepSeconds = MutableStateFlow(10)
        override val videoBackgroundAudio = MutableStateFlow(false)
        override val sessionContext: Flow<String?> = MutableStateFlow(null)
        override val sessionMediaKey: Flow<String?> = MutableStateFlow(null)
        override suspend fun setRepeatMode(mode: RepeatMode) {}
        override suspend fun setShuffle(enabled: Boolean) {}
        override suspend fun setDefaultSpeed(speed: Float) {}
        override suspend fun setHoldSpeed(speed: Float) {}
        override suspend fun setSeekStepSeconds(seconds: Int) {}
        override suspend fun setVideoBackgroundAudio(enabled: Boolean) {}
        override suspend fun setSession(contextTag: String, mediaKey: String?) {}
        override suspend fun setSessionMediaKey(key: String) {}
    }

    private class RecordingSettings(
        private val failWith: Exception? = null,
        private val cancelWith: CancellationException? = null
    ) : BaseSettings() {
        val sessions = mutableListOf<Pair<String, String?>>()
        override suspend fun setSession(contextTag: String, mediaKey: String?) {
            cancelWith?.let { throw it }
            failWith?.let { throw it }
            sessions += contextTag to mediaKey
        }
    }

    @Test
    fun `a failing session write is swallowed and does not throw`() = runTest {
        val settings = RecordingSettings(failWith = IOException("datastore unavailable"))

        // Must not throw: the queue was already accepted, so the play must not
        // be reported as failed.
        persistPlaySession(settings, "ctx", "media-key")
    }

    @Test
    fun `a failing session write is logged and arguments are preserved when it works`() = runTest {
        val logger = RecordingLogger()
        val failing = RecordingSettings(failWith = IOException("disk"))
        persistPlaySession(failing, "ctx", "media-key", logger)
        assertEquals("the failure is logged", 1, logger.warns.size)

        val ok = RecordingSettings()
        persistPlaySession(ok, "ctx-tag", "the-key")
        assertEquals(listOf("ctx-tag" to "the-key"), ok.sessions)
    }

    @Test
    fun `cancellation still propagates from the session write`() = runTest {
        val settings = RecordingSettings(
            cancelWith = CancellationException("caller cancelled")
        )
        val thrown = runCatching { persistPlaySession(settings, "ctx", "key") }
            .exceptionOrNull()
        assertTrue("cancellation must propagate", thrown is CancellationException)
    }

    private class RecordingLogger : AppLogger {
        val warns = mutableListOf<String>()
        override fun debug(tag: String, message: String, error: Throwable?) {}
        override fun warn(tag: String, message: String, error: Throwable?) {
            warns += "$tag|$message|${error?.message}"
        }
    }
}
