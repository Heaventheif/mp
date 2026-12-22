package app.player.data.online

import app.player.core.model.SubServerSave
import app.player.domain.OnlineSubServerRepository
import java.io.ByteArrayInputStream
import java.net.URL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** HTTP contract: quota 503 must fail fast and oversized error pages keep their status. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleHttpContractTest {

    @Test
    fun `503 quota exhaustion is not retried`() = runBlocking {
        val transport = ContractTransport(
            listOf(
                Triple(503, ByteArray(0), emptyMap()),
                Triple(200, "{\"results\":[]}".toByteArray(), emptyMap())
            )
        )
        val error = runCatching {
            SubtitleApi(ContractSettings("https://example.com"), transport).search("clip.mkv")
        }.exceptionOrNull()

        assertTrue("expected QuotaExhausted, was $error", error is SubtitleApiException.QuotaExhausted)
        assertEquals("503 must not be retried", 1, transport.calls)
    }

    @Test
    fun `oversized error body returns empty body without masking status`() {
        val body = readResponseBody(
            ByteArrayInputStream(ByteArray(64)),
            maxResponseBytes = 8,
            isSuccess = false,
            cancelled = { false }
        )
        assertEquals(0, body.size)
    }

    @Test
    fun `oversized success body still reports 413`() {
        val error = runCatching {
            readResponseBody(
                ByteArrayInputStream(ByteArray(64)),
                maxResponseBytes = 8,
                isSuccess = true,
                cancelled = { false }
            )
        }.exceptionOrNull()
        assertTrue(error is SubtitleApiException.Server)
        assertEquals(413, (error as SubtitleApiException.Server).code)
    }
}

private class ContractSettings(private val base: String) : OnlineSubServerRepository {
    override val subServerUrl = MutableStateFlow(base)
    override val hasSubServerToken = MutableStateFlow(false)
    override val sendSubFingerprint = MutableStateFlow(false)
    override suspend fun subServerNow(): Pair<String, String> = base to ""
    override suspend fun setSubServer(url: String, token: String?): SubServerSave = SubServerSave.Saved
    override suspend fun clearSubServer() {}
    override suspend fun setSendSubFingerprint(enabled: Boolean) {}
}

private class ContractTransport(
    private val replies: List<Triple<Int, ByteArray, Map<String, String>>>
) : HttpTransport {
    var calls = 0

    override fun newCall(token: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport.Call =
        object : HttpTransport.Call {
            override fun roundTrip(
                url: URL,
                requestBody: ByteArray?,
                cancelled: () -> Boolean,
                maxResponseBytes: Int
            ): Triple<Int, ByteArray, Map<String, String>> {
                calls++
                return replies[calls - 1]
            }

            override fun abort() {}
        }
}
