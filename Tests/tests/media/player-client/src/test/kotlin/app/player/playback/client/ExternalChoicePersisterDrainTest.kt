package app.player.playback.client

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.player.core.log.NoopAppLogger
import app.player.domain.DurableSubtitleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * H4: the externalChoice persistence consumer runs on an app-scoped scope and
 * drains buffered choices after the producer channel is closed — the exact
 * sequence a PlayerConnection.release() triggers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalChoicePersisterDrainTest {

    private class FakeDurableSubs : DurableSubtitleRepository {
        val persisted = linkedMapOf<String, String>()
        val released = mutableListOf<String>()

        override suspend fun persistFor(mediaKey: String, uriString: String, displayName: String?): String {
            persisted[mediaKey] = uriString
            return uriString
        }

        override suspend fun persistBytes(
            mediaKey: String,
            uriString: String,
            bytes: ByteArray,
            displayName: String?
        ): String {
            persisted[mediaKey] = "bytes:$mediaKey"
            return "bytes:$mediaKey"
        }

        override suspend fun releaseFor(mediaKey: String) {
            released += mediaKey
        }

        override suspend fun contentDisplayName(uriString: String): String? = null
    }

    @Test
    fun `buffered choices drain after the producer channel closes`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val subs = FakeDurableSubs()
        val events = mutableListOf<Pair<String, String?>>()
        val choices = Channel<Pair<String, Uri?>>(Channel.BUFFERED)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        val persister = ExternalSubtitleChoicePersister(
            context, subs, keyResolver = { it }, durableResultSink = null,
            log = NoopAppLogger, scope = scope
        )
        persister.consumeFrom(choices.receiveAsFlow()) { key, uri ->
            events.add(key to uri)
        }

        // Simulate: choice picked, then activity recreation (release) closes the channel.
        choices.trySend("k1" to Uri.parse("file:///subs/a.srt"))
        choices.trySend("k2" to null)
        choices.close()

        advanceUntilIdle()

        assertEquals("file:///subs/a.srt", subs.persisted["k1"])
        assertEquals(listOf("k2"), subs.released)
        assertEquals(listOf("k1" to "file:///subs/a.srt", "k2" to null), events)
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}
