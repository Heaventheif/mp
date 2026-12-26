package app.player.data.online

import app.player.core.model.DownloadedSubtitle
import app.player.core.model.OnlineSubtitle
import app.player.core.model.SearchResponse
import app.player.core.model.ServerEndpoint
import app.player.core.model.VideoMetadata
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URL

sealed class SubtitleApiException(message: String) : IOException(message) {
    class NotConfigured : SubtitleApiException("not_configured")
    class Unauthorized : SubtitleApiException("unauthorized")
    class RateLimited : SubtitleApiException("rate_limited")
    class QuotaExhausted : SubtitleApiException("quota")
    class Server(val code: Int) : SubtitleApiException("server_$code")
    class Network(cause: Throwable) : SubtitleApiException("network") {
        init { initCause(cause) }
    }

    companion object {

        fun errorOf(e: Throwable): app.player.core.model.SubtitleError? = when (e) {
            is NotConfigured -> app.player.core.model.SubtitleError.NotConfigured
            is Unauthorized -> app.player.core.model.SubtitleError.Unauthorized
            is RateLimited -> app.player.core.model.SubtitleError.RateLimited
            is QuotaExhausted -> app.player.core.model.SubtitleError.QuotaExhausted
            is Network -> app.player.core.model.SubtitleError.Network
            is Server -> if (e.code == 413) app.player.core.model.SubtitleError.TooLarge
                else app.player.core.model.SubtitleError.Server
            else -> null
        }
    }

    object ErrorMapper : app.player.domain.SubtitleErrorMapper {

        override fun errorOf(e: Throwable): app.player.core.model.SubtitleError? =
            SubtitleApiException.errorOf(e)
    }
}

private fun VideoMetadata.toSearchJson(): JSONObject = JSONObject().apply {
    put("v", VideoMetadata.PROTOCOL_VERSION)
    if (filename.isNotBlank()) put("filename", filename)
    hash?.let { put("hash", it) }
    fps?.takeIf { it > 0f && it.isFinite() }?.let {
        put("fps", Math.round(it * 1000f) / 1000.0)
    }
    if (embeddedSubLangs.isNotEmpty()) {
        put("slangs", JSONArray(embeddedSubLangs))
    }
}

class SubtitleApi(

    private val settings: app.player.domain.OnlineSubServerRepository,

    private val transport: HttpTransport = UrlConnectionTransport()
) {

    suspend fun search(
        filename: String,
        query: String = "",
        langs: List<String> = listOf("ar", "en"),
        meta: VideoMetadata? = null,

        refresh: Boolean = false
    ): SearchResponse = withContext(Dispatchers.IO) {
        val payload = (meta?.toSearchJson() ?: JSONObject().apply {
            put("v", VideoMetadata.PROTOCOL_VERSION)
            if (filename.isNotBlank()) put("filename", filename)
        }).apply {
            put("lang", JSONArray(langs))
            if (query.isNotBlank()) put("q", query)
            if (refresh) put("refresh", true)
        }
        val (code, body, _) = request(
            "/search",
            timeoutMs = 45_000,
            body = payload.toString().toByteArray(Charsets.UTF_8)
        )
        ensureOk(code)

        try {
            val json = JSONObject(String(body, Charsets.UTF_8))
            val q = json.optJSONObject("query")
            val arr = json.optJSONArray("results")
            val list = buildList {
                if (arr != null) for (i in 0 until arr.length()) {
                    // One malformed entry must not discard the whole result list.
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optStringOrEmpty("id")
                    if (id.isBlank()) continue
                    add(
                        OnlineSubtitle(
                            id = id,
                            source = o.optStringOrEmpty("source"),
                            lang = o.optStringOrEmpty("lang"),
                            release = o.optStringOrEmpty("release"),
                            match = o.optInt("match"),
                            rating = if (o.isNull("rating")) null else o.optDouble("rating").takeIf { it.isFinite() },
                            downloads = if (o.isNull("downloads")) null else o.optLong("downloads"),
                            format = o.optStringOrEmpty("format", "srt"),
                            hearingImpaired = o.optBoolean("hi"),
                            hashMatch = o.optBoolean("hash_match"),
                            fps = if (o.isNull("fps") || !o.has("fps")) null else o.optDouble("fps").takeIf { it.isFinite() }
                        )
                    )
                }
            }
            SearchResponse(
                title = q?.optStringOrEmpty("title").orEmpty(),
                tier = json.optInt("tier", 1),
                cached = json.optBoolean("cached"),

                results = list.sortedByDescending { it.hashMatch },
                year = q.optIntOrNull("year"),
                season = q.optIntOrNull("season"),
                episode = q.optIntOrNull("episode")
            )
        } catch (e: JSONException) {
            throw SubtitleApiException.Server(502).apply { initCause(e) }
        }
    }

    suspend fun download(id: String): DownloadedSubtitle = withContext(Dispatchers.IO) {

        require(id.isNotBlank() && id != "." && id != "..") { "invalid subtitle id" }
        val (code, body, headers) = request("/file/${pathEnc(id)}", timeoutMs = 25_000)
        ensureOk(code)
        DownloadedSubtitle(
            bytes = body,
            format = headers["X-Subtitle-Format"]?.lowercase()?.ifBlank { null } ?: "srt",
            lang = headers["X-Subtitle-Lang"].orEmpty()
        )
    }

    private fun ensureOk(code: Int) {
        when (code) {
            in 200..299 -> return
            401 -> throw SubtitleApiException.Unauthorized()
            429 -> throw SubtitleApiException.RateLimited()
            503 -> throw SubtitleApiException.QuotaExhausted()
            else -> throw SubtitleApiException.Server(code)
        }
    }

    private data class Raw(val code: Int, val body: ByteArray, val headers: Map<String, String>)

    private suspend fun request(path: String, timeoutMs: Int, body: ByteArray? = null): Raw {
        val (base, token) = settings.subServerNow()
        if (base.isBlank()) throw SubtitleApiException.NotConfigured()
        val url = try {
            URL(base.trim().trimEnd('/') + path)
        } catch (e: Exception) {
            throw SubtitleApiException.NotConfigured()
        }

        if (!ServerEndpoint.isAcceptable(url)) throw SubtitleApiException.NotConfigured()
        val code: Int
        val respBody: ByteArray
        val headers: Map<String, String>
        try {

            val result = executeWithRetry(url, token, timeoutMs, body)
            code = result.first
            respBody = result.second
            headers = result.third
        } catch (e: SubtitleApiException) {
            throw e
        } catch (e: IOException) {
            throw SubtitleApiException.Network(e)
        }
        return Raw(code, respBody, headers)
    }

    private suspend fun executeWithRetry(
        url0: URL,
        token: String,
        timeoutMs: Int,
        requestBody: ByteArray?
    ): Triple<Int, ByteArray, Map<String, String>> {
        var lastErr: IOException? = null
        for (attempt in 0..1) {
            coroutineContext.ensureActive()
            if (attempt > 0) {
                kotlinx.coroutines.delay(1_200)
            }
            try {
                return executeOnceCancellable(url0, token, timeoutMs, requestBody)
            } catch (e: TransientHttpException) {

                if (attempt == 1) return Triple(e.status, ByteArray(0), emptyMap())
                lastErr = IOException(e.message, e)
            } catch (e: SubtitleApiException) {

                throw e
            } catch (e: java.net.SocketTimeoutException) {

                throw e
            } catch (e: IOException) {
                // An abort caused by cancellation must surface as cancellation.
                coroutineContext.ensureActive()
                lastErr = e
            }
        }
        throw lastErr ?: IOException("request failed")
    }

    private class TransientHttpException(val status: Int) : IOException("http_$status")

    private companion object {
        const val MAX_BODY_BYTES = 5 * 1024 * 1024
    }

    private suspend fun executeOnceCancellable(
        url0: URL,
        token: String,
        timeoutMs: Int,
        requestBody: ByteArray?
    ): Triple<Int, ByteArray, Map<String, String>> = withContext(Dispatchers.IO) {
        val call = transport.newCall(token, connectTimeoutMs = 10_000, readTimeoutMs = timeoutMs)

        val watcher = launch(start = CoroutineStart.ATOMIC) {
            try {
                awaitCancellation()
            } finally {
                call.abort()
            }
        }
        try {
            executeOnce(call, url0, requestBody) { !isActive }
        } finally {
            watcher.cancel()
        }
    }

    private fun executeOnce(
        call: HttpTransport.Call,
        url0: URL,
        requestBody: ByteArray?,
        cancelled: () -> Boolean
    ): Triple<Int, ByteArray, Map<String, String>> {
        var current = url0
        var currentBody = requestBody
        repeat(3) {
            val (code, body, headers) = call.roundTrip(current, currentBody, cancelled, MAX_BODY_BYTES)

            if (code in 300..399) {
                val loc = headers["Location"]
                if (loc != null) {
                    val next = try { URL(current, loc) } catch (e: Exception) { null }
                    if (next != null &&
                        ServerEndpoint.isAcceptable(next) &&
                        next.protocol == current.protocol &&

                        next.host.equals(current.host, ignoreCase = true) &&

                        next.userInfo.isNullOrEmpty() &&

                        (if (next.port == -1) next.defaultPort else next.port) ==
                        (if (current.port == -1) current.defaultPort else current.port)
                    ) {

                        current = next
                        // 307/308 preserve the method and body; 301/302/303 and
                        // other redirects continue as GET without resending it.
                        if (code != 307 && code != 308) currentBody = null
                        return@repeat
                    }
                }
                if (loc == null) throw IOException("http_$code without Location")
                throw IOException("cross-origin redirect blocked")
            }

            // 503 maps to QuotaExhausted in ensureOk(): retrying it only wastes time.
            if (code in setOf(502, 504)) throw TransientHttpException(code)

            return Triple(code, body, headers)
        }
        throw IOException("too many redirects")
    }

    private fun JSONObject?.optIntOrNull(key: String): Int? =
        if (this == null || !has(key) || isNull(key)) null else optInt(key)

    // Android's org.json optString(key) returns the literal "null" string when the
    // JSON value is null; isNull() guards against that.
    private fun JSONObject.optStringOrEmpty(key: String, fallback: String = ""): String =
        if (isNull(key)) fallback else optString(key, fallback)

    private fun pathEnc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xFF)
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            ) sb.append(ch)
            else sb.append('%').append(String.format("%02X", c))
        }
        return sb.toString()
    }
}
