package app.player.core.model

import java.net.URL

object ServerEndpoint {

    fun looksAcceptable(raw: String): Boolean {
        val u = raw.trim()
        if (u.isEmpty()) return true

        if (u.any { it == '?' || it == '#' || it == '@' }) return false
        return try {
            isAcceptable(URL(u))
        } catch (e: Exception) {
            false
        }
    }

    fun isAcceptable(url: URL): Boolean {

        if (!url.userInfo.isNullOrEmpty()) return false
        if (url.host.isNullOrEmpty()) return false
        return url.protocol?.lowercase() == "https"
    }

    fun endpointKeyOf(url: String): Pair<String?, Int> = try {
        val u = URL(url)
        (u.host?.lowercase()) to (u.port.takeIf { p -> p >= 0 } ?: 443)
    } catch (_: Exception) {
        null to -1
    }
}
