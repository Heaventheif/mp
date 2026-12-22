package app.player.data.online

import app.player.core.model.SubServerSave
import app.player.domain.OnlineSubServerRepository
import java.net.URL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleApiRedirectTest {

    @Test
    fun `301 302 and 303 redirects drop the POST body`() = runBlocking {
        for (code in listOf(301, 302, 303)) {
            val transport = FakeTransport(
                listOf(
                    Triple(code, ByteArray(0), mapOf("Location" to "/next")),
                    Triple(500, ByteArray(0), emptyMap())
                )
            )
            try {
                SubtitleApi(FakeSettings("https://example.com"), transport).search("clip.mkv")
            } catch (_: SubtitleApiException.Server) {
            }

            assertEquals("redirect code $code", 2, transport.calls.size)
            assertNotNull("initial POST body for $code", transport.calls[0].body)
            assertNull("body after $code redirect", transport.calls[1].body)
            assertEquals("/next", transport.calls[1].url.path)
        }
    }

    @Test
    fun `307 and 308 redirects keep the POST body`() = runBlocking {
        for (code in listOf(307, 308)) {
            val transport = FakeTransport(
                listOf(
                    Triple(code, ByteArray(0), mapOf("Location" to "/next")),
                    Triple(500, ByteArray(0), emptyMap())
                )
            )
            try {
                SubtitleApi(FakeSettings("https://example.com"), transport).search("clip.mkv")
            } catch (_: SubtitleApiException.Server) {
            }

            assertEquals("redirect code $code", 2, transport.calls.size)
            val first = transport.calls[0].body
            val second = transport.calls[1].body
            assertNotNull("initial POST body for $code", first)
            assertNotNull("body after $code redirect", second)
            assertTrue("body must be preserved for $code", first!!.contentEquals(second!!))
            assertEquals("https://example.com/next", transport.calls[1].url.toString())
        }
    }
}

private class FakeSettings(private val base: String) : OnlineSubServerRepository {
    override val subServerUrl = MutableStateFlow(base)
    override val hasSubServerToken = MutableStateFlow(false)
    override val sendSubFingerprint = MutableStateFlow(false)
    override suspend fun subServerNow(): Pair<String, String> = base to ""
    override suspend fun setSubServer(url: String, token: String?): SubServerSave = SubServerSave.Saved
    override suspend fun clearSubServer() {}
    override suspend fun setSendSubFingerprint(enabled: Boolean) {}
}

private class FakeTransport(
    private val replies: List<Triple<Int, ByteArray, Map<String, String>>>
) : HttpTransport {
    data class Recorded(val url: URL, val body: ByteArray?)

    val calls = mutableListOf<Recorded>()

    override fun newCall(token: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport.Call =
        object : HttpTransport.Call {
            override fun roundTrip(
                url: URL,
                requestBody: ByteArray?,
                cancelled: () -> Boolean,
                maxResponseBytes: Int
            ): Triple<Int, ByteArray, Map<String, String>> {
                calls += Recorded(url, requestBody)
                return replies[calls.size - 1]
            }

            override fun abort() {}
        }
}
