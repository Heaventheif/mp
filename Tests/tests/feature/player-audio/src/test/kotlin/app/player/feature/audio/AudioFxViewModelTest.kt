package app.player.feature.audio

import android.os.Bundle
import androidx.lifecycle.viewModelScope
import app.player.core.model.AudioFxState
import app.player.domain.AudioFxRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Equalizer monitoring must survive the first connection timeout: a player that
 * connects later in the same ViewModel lifetime must still be observed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioFxViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeAudioFxRepository : AudioFxRepository {
        override val flow: Flow<AudioFxState> = flowOf(AudioFxState())
        override suspend fun set(state: AudioFxState) {}
        override suspend fun setPitch(pitch: Float) {}
        override fun postPitch(pitch: Float) {}
    }

    @Test
    fun `equalizer monitoring retries after first connection timeout`() = runTest(dispatcher) {
        val connected = MutableStateFlow(false)
        val currentKey = MutableStateFlow<String?>("k1")
        val isPlaying = MutableStateFlow(false)
        var layoutReady = false
        val info = Bundle().apply {
            putFloatArray("freqs", floatArrayOf(60f, 230f, 910f))
            putIntArray("range", intArrayOf(-1500, 1500))
        }
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val viewModel = AudioFxViewModel(
            awaitConnected = { connected.first { it } },
            equalizerInfo = { if (layoutReady) info else null },
            currentKey = currentKey,
            isConnected = connected,
            isPlaying = isPlaying,
            setPitch = {},
            audioFxStore = FakeAudioFxRepository(),
            appScope = appScope,
            connectTimeoutMs = 10_000L,
            refreshIntervalMs = 1_500L
        )
        try {
            runCurrent()
            advanceTimeBy(15_000L)
            runCurrent()

            // The first wait timed out, but monitoring must still be active.
            assertTrue(viewModel.ui.value.eqRetrying)

            layoutReady = true
            connected.value = true
            runCurrent()
            advanceTimeBy(1_000L)
            runCurrent()

            assertFalse(viewModel.ui.value.eqRetrying)
            val freqs = viewModel.ui.value.eqInfo?.freqs
            assertNotNull(freqs)
            assertEquals(3, freqs?.size)
            assertEquals(230f, freqs?.get(1) ?: 0f, 0.0001f)
        } finally {
            viewModel.viewModelScope.cancel()
            appScope.cancel()
        }
    }
}
