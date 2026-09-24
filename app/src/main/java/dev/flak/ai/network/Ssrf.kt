package dev.flak.ai.network

import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns

/**
 * Shared SSRF guard for every outbound "fetch a URL the user or a model gave us" client
 * (PageReader, HttpDocumentFetcher, DuckDuckGoBackend). Centralized so the private/local/
 * metadata blocklist is defined once and every caller gets the same protection, including on
 * redirects: each hop re-resolves through [guardedDns], so a Location header that points at a
 * private address is rejected exactly like a direct request would be, and DNS rebinding between
 * the check and the actual connection cannot bypass it (OkHttp connects to the address this
 * lookup returned, not to a second, unchecked lookup).
 */
object Ssrf {
    /** True for loopback, link-local, site-local (RFC1918), multicast, "any" and IPv6 ULA (fc00::/7). */
    fun isBlocked(address: InetAddress): Boolean =
        address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress ||
            isUniqueLocal(address)

    private fun isUniqueLocal(a: InetAddress) = a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc

    /** DNS that throws when any resolved address is private/local (includes cloud metadata IPs,
     *  which live in link-local space, e.g. 169.254.169.254). */
    fun guardedDns(): Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.any(::isBlocked)) throw UnknownHostException("Blocked: $hostname resolves to a local network address")
                return addresses
            }
        }
}
