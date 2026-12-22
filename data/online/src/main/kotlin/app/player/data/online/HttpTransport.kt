package app.player.data.online

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

interface HttpTransport {

    interface Call {

        fun roundTrip(
            url: URL,
            requestBody: ByteArray?,
            cancelled: () -> Boolean,
            maxResponseBytes: Int
        ): Triple<Int, ByteArray, Map<String, String>>

        fun abort()
    }

    fun newCall(token: String, connectTimeoutMs: Int, readTimeoutMs: Int): Call
}

/**
 * Reads a bounded response body. Only a 2xx body can fail as 413; an oversized
 * error page is discarded so 401/429/503 status codes are never masked.
 */
internal fun readResponseBody(
    stream: java.io.InputStream,
    maxResponseBytes: Int,
    isSuccess: Boolean,
    cancelled: () -> Boolean
): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        if (cancelled()) throw IOException("cancelled")
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > maxResponseBytes) {
            if (isSuccess) throw SubtitleApiException.Server(413)
            out.reset()
            break
        }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

internal class UrlConnectionTransport : HttpTransport {

    override fun newCall(token: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpTransport.Call =
        CallImpl(token, connectTimeoutMs, readTimeoutMs)

    private class CallImpl(
        private val token: String,
        private val connectTimeoutMs: Int,
        private val readTimeoutMs: Int
    ) : HttpTransport.Call {

        private val connRef = AtomicReference<HttpURLConnection?>(null)

        override fun abort() {
            connRef.get()?.disconnect()
        }

        override fun roundTrip(
            url: URL,
            requestBody: ByteArray?,
            cancelled: () -> Boolean,
            maxResponseBytes: Int
        ): Triple<Int, ByteArray, Map<String, String>> {
            val conn = try {
                url.openConnection() as HttpURLConnection
            } catch (e: Exception) {
                throw IOException("open failed", e)
            }
            connRef.set(conn)
            try {
                if (cancelled()) throw IOException("cancelled")

                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.requestMethod = if (requestBody != null) "POST" else "GET"
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "application/json, text/plain")
                if (token.isNotBlank()) conn.setRequestProperty("X-App-Token", token)
                if (requestBody != null) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(requestBody.size)
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(requestBody) }
                }
                val code = conn.responseCode

                val ok = code in 200..299
                val stream = if (ok) conn.inputStream else conn.errorStream
                val body = stream?.use { s ->
                    readResponseBody(s, maxResponseBytes, ok, cancelled)
                } ?: ByteArray(0)

                val headers = buildMap {
                    for ((k, v) in conn.headerFields) if (k != null && !v.isNullOrEmpty()) put(k, v.last())
                }.let { raw ->
                    val ci = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
                    ci.putAll(raw)
                    ci
                }
                return Triple(code, body, headers)
            } finally {
                connRef.compareAndSet(conn, null)
                conn.disconnect()
            }
        }
    }
}
