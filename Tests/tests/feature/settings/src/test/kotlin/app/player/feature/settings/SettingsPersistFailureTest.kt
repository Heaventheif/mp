package app.player.feature.settings

import app.player.core.model.RepeatMode
import app.player.domain.CacheManager
import app.player.domain.GeneralSettingsRepository
import app.player.domain.MediaLibraryRepository
import app.player.domain.OnlineSubServerRepository
import app.player.domain.PlaybackSettingsRepository
import app.player.domain.StorageSettingsRepository
import app.player.domain.SubtitleSettingsRepository
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A storage failure while saving a setting is reported, never thrown into the scope. */
class SettingsPersistFailureTest {

    private class DiskFullPlayback : PlaybackSettingsRepository {
        override val repeatMode = MutableStateFlow(RepeatMode.OFF)
        override val shuffle = MutableStateFlow(false)
        override val defaultSpeed = MutableStateFlow(1f)
        override val holdSpeed = MutableStateFlow(2f)
        override val seekStepSeconds = MutableStateFlow(10)
        override val videoBackgroundAudio = MutableStateFlow(false)
        override val sessionContext = MutableStateFlow<String?>(null)
        override val sessionMediaKey = MutableStateFlow<String?>(null)
        var calls = 0
        private suspend fun fail(): Nothing { calls++; throw IOException("disk full") }
        override suspend fun setRepeatMode(mode: RepeatMode) = fail()
        override suspend fun setShuffle(enabled: Boolean) = fail()
        override suspend fun setDefaultSpeed(speed: Float) = fail()
        override suspend fun setHoldSpeed(speed: Float) = fail()
        override suspend fun setSeekStepSeconds(seconds: Int) = fail()
        override suspend fun setVideoBackgroundAudio(enabled: Boolean) = fail()
        override suspend fun setSession(contextTag: String, mediaKey: String?) = fail()
        override suspend fun setSessionMediaKey(key: String) = fail()
    }

    /** Repositories the test never calls: flow getters return an empty flow. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> stub(type: Class<T>): T = Proxy.newProxyInstance(
        type.classLoader, arrayOf(type)
    ) { _, method, _ ->
        check(method.returnType == Flow::class.java) { "unexpected call: ${method.name}" }
        emptyFlow<Any>()
    } as T

    @Test
    fun `a failed setting write reports saveFailed and does not reach the scope handler`() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + StandardTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, t -> uncaught += t }
        )
        val playback = DiskFullPlayback()
        val vm = SettingsViewModel(
            general = stub(GeneralSettingsRepository::class.java),
            subtitles = stub(SubtitleSettingsRepository::class.java),
            subServer = stub(OnlineSubServerRepository::class.java),
            playback = playback,
            storage = stub(StorageSettingsRepository::class.java),
            cache = object : CacheManager {
                override suspend fun usageBytes(): Long = 0L
                override suspend fun clear() {}
            },
            library = stub(MediaLibraryRepository::class.java),
            scope = scope
        )
        var reported = 0
        // Eager dispatcher: the collector is subscribed before the writes run (no replay).
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.saveFailed.collect { reported++ }
        }

        vm.applySeekStep(15)
        vm.applyDefaultSpeed(1.5f)
        advanceUntilIdle()

        assertEquals(2, playback.calls)
        assertEquals(2, reported)
        assertTrue("unexpected uncaught exceptions: $uncaught", uncaught.isEmpty())
        collector.cancel()
    }
}
