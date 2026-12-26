package app.player.feature.video

import android.net.Uri
import app.player.core.android.SaveResult
import app.player.core.android.gates.OnlineSubtitleGate
import app.player.core.model.DownloadedSubtitle
import app.player.core.model.SearchResponse
import app.player.core.model.SubtitleError
import app.player.core.model.UiMedia
import app.player.core.model.VideoMetadata
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Bug 13 (fingerprint hashing): the send-fingerprint setting must be read
 * before metadata collection, threaded into collectMetadata so the file is
 * not hashed when disabled, and a cached meta must be recomputed when the
 * setting changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnlineSubtitleControllerHashTest {

    private lateinit var scope: CoroutineScope
    private lateinit var gate: FakeGate
    private lateinit var controller: OnlineSubtitleController

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        gate = FakeGate()
        controller = OnlineSubtitleController(
            videoKey = "content://test/video",
            videoName = "video.mkv",
            deps = gate,
            lastSearchCache = LastSearchCache(4),
            scope = scope,
            videoUri = Uri.parse("content://test/video")
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `fingerprint flag is read before collecting and threaded into collectMetadata`() {
        controller.search()

        val flagAt = gate.events.indexOf("flag")
        val collectAt = gate.events.indexOfFirst { it.startsWith("collect:") }
        assertTrue("flag must be read first", flagAt >= 0 && collectAt > flagAt)
        assertEquals("disabled flag must not request hashing", listOf(false), gate.collectCalls)
        assertNull("no hash may be sent while disabled", gate.lastSentMeta?.hash)
    }

    @Test
    fun `same setting reuses the cached meta`() {
        controller.search()
        controller.search()

        assertEquals("one collection per flag state", listOf(false), gate.collectCalls)
    }

    @Test
    fun `cached meta is recomputed when the setting turns on`() {
        controller.search()
        assertEquals(listOf(false), gate.collectCalls)

        gate.fingerprintEnabled = true
        controller.search()

        assertEquals("off -> on must recompute with hashing", listOf(false, true), gate.collectCalls)
        assertEquals("recomputed meta carries the hash", "deadbeef", gate.lastSentMeta?.hash)
    }

    private class FakeGate : OnlineSubtitleGate {
        val events = CopyOnWriteArrayList<String>()
        val collectCalls = CopyOnWriteArrayList<Boolean>()
        var lastSentMeta: VideoMetadata? = null

        @Volatile
        var fingerprintEnabled: Boolean = false

        override suspend fun collectMetadata(
            uri: Uri,
            fallbackName: String,
            entity: UiMedia?,
            includeHash: Boolean
        ): VideoMetadata? {
            events += "collect:$includeHash"
            collectCalls += includeHash
            return VideoMetadata(
                filename = fallbackName,
                hash = if (includeHash) "deadbeef" else null
            )
        }

        override suspend fun searchSubtitles(
            filename: String,
            query: String,
            meta: VideoMetadata?,
            refresh: Boolean,
            langs: List<String>
        ): SearchResponse {
            lastSentMeta = meta
            return SearchResponse(title = "", tier = 1, cached = false, results = emptyList())
        }

        override suspend fun downloadSubtitle(id: String): DownloadedSubtitle =
            error("unused in this test")

        override suspend fun findLibraryEntity(key: String): UiMedia? = null

        override suspend fun saveSubtitle(
            videoUri: Uri,
            videoName: String,
            entity: UiMedia?,
            format: String,
            bytes: ByteArray,
            allowPrompt: Boolean
        ): SaveResult = error("unused in this test")

        override suspend fun rememberTree(tree: Uri) {}

        override suspend fun sendFingerprintEnabled(): Boolean {
            events += "flag"
            return fingerprintEnabled
        }

        override suspend fun preferredSubLanguage(): String = ""

        override suspend fun subServerUrl(): String = "https://example.com"

        override fun errorOf(e: Throwable): SubtitleError? = null
    }
}
