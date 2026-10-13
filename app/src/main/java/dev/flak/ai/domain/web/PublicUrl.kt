package dev.flak.ai.domain.web

import java.net.InetAddress
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A page FlaK hands to a third-party reading service must be a public HTTPS address: the service fetches it from its
 * own servers, so a local or private one (a router page, `localhost`, a LAN host) would leak the user's network.
 * FlaK's own reader keeps its guarded DNS ([dev.flak.ai.network.Ssrf]).
 */
object PublicUrl {
    fun require(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Not a web address: $url")
        require(parsed.isHttps) { "Only HTTPS web sources are supported" }
        val host = parsed.host.lowercase()
        require(host != "localhost" && !host.endsWith(".local") && !host.endsWith(".internal") && !host.endsWith(".lan") && '.' in host) { "Not a public address: $host" }
        val addresses = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        require(addresses.none { dev.flak.ai.network.Ssrf.isBlocked(it) }) { "Not a public address: $host" }
    }
}
