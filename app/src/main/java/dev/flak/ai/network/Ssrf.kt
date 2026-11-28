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
    /** True for loopback, link-local, site-local (RFC1918), multicast, reserved, NAT64/6to4/mapped private, "any" and IPv6 ULA (fc00::/7). */
    fun isBlocked(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress ||
            isUniqueLocal(address) ||
            isSpecialIpv4(address)
        ) return true
        if (address is Inet6Address) {
            val embedded = embeddedIpv4(address)
            if (embedded != null && isBlocked(embedded)) return true
        }
        return false
    }

    /** 0.0.0.0/8, 10/8, 100.64/10, 127/8, 169.254/16, 172.16/12, 192.0.0.0/24, 192.168/16, 198.18/15, 224.0.0.0/4..255.255.255.255. */
    private fun isSpecialIpv4(a: InetAddress): Boolean {
        if (a !is java.net.Inet4Address) return false
        val b = a.address
        val first = b[0].toInt() and 0xff
        val second = b[1].toInt() and 0xff
        val third = b[2].toInt() and 0xff
        return first == 0 ||
            first == 10 ||
            (first == 100 && second in 64..127) ||
            first == 127 ||
            (first == 169 && second == 254) ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 0 && third == 0) ||
            (first == 192 && second == 168) ||
            (first == 198 && second in 18..19) ||
            first >= 224
    }

    private fun isUniqueLocal(a: InetAddress) = a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc

    /** Extract embedded IPv4 from IPv4-mapped (::ffff:0:0/96), IPv4-compatible (::/96), NAT64 (64:ff9b::/96), or 6to4 (2002::/16). */
    private fun embeddedIpv4(a: Inet6Address): InetAddress? {
        val b = a.address
        if (b.size != 16) return null
        val zeroPrefix10 = (0 until 10).all { b[it].toInt() == 0 }
        val v4Mapped = zeroPrefix10 && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff
        val v4Compat = zeroPrefix10 && b[10].toInt() == 0 && b[11].toInt() == 0 && (b[12].toInt() != 0 || b[13].toInt() != 0 || b[14].toInt() != 0 || (b[15].toInt() and 0xff) > 1)
        val nat64 = b[0].toInt() == 0 && (b[1].toInt() and 0xff) == 0x64 && (b[2].toInt() and 0xff) == 0xff && (b[3].toInt() and 0xff) == 0x9b && (4 until 12).all { b[it].toInt() == 0 }
        val slice = when {
            v4Mapped || v4Compat || nat64 -> b.copyOfRange(12, 16)
            (b[0].toInt() and 0xff) == 0x20 && (b[1].toInt() and 0xff) == 0x02 -> b.copyOfRange(2, 6)
            else -> null
        } ?: return null
        return runCatching { InetAddress.getByAddress(slice) }.getOrNull()
    }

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

    /** A host written as an address («127.0.0.1», «fd00::1»): OkHttp never asks [guardedDns] about it. */
    internal fun isIpLiteral(host: String): Boolean =
        ':' in host || Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)

    /**
     * The audit of 9.2.4 (F-03): OkHttp connects to an IP-literal host without a DNS lookup, so [guardedDns] never saw
     * `https://192.168.1.1/` or `https://169.254.169.254/` and a model-given address reached the local network. The first
     * check refuses such a host before any connection; the second refuses every hop whose direct route (redirects included)
     * goes to a local address before a byte of the request is written.
     */
    private val literalGuard = okhttp3.Interceptor { chain ->
        val host = chain.request().url.host
        if (isIpLiteral(host) && isBlocked(InetAddress.getByName(host))) throw UnknownHostException("Blocked: $host is a local network address")
        chain.proceed(chain.request())
    }
    private val routeGuard = okhttp3.Interceptor { chain ->
        chain.connection()?.route()?.takeIf { it.proxy.type() == java.net.Proxy.Type.DIRECT }?.socketAddress?.address?.let {
            if (isBlocked(it)) throw UnknownHostException("Blocked: ${chain.request().url.host} goes to a local network address")
        }
        chain.proceed(chain.request())
    }

    private val guardedSocketFactory = object : javax.net.SocketFactory() {
        private fun check(address: InetAddress) {
            if (isBlocked(address)) throw UnknownHostException("Blocked: ${address.hostAddress} is a local network address")
        }

        private fun guardedSocket(): java.net.Socket = object : java.net.Socket() {
            override fun connect(endpoint: java.net.SocketAddress?) {
                (endpoint as? java.net.InetSocketAddress)?.let { isa ->
                    val addr = isa.address ?: throw UnknownHostException("Blocked unresolved address: ${isa.hostString}")
                    check(addr)
                }
                super.connect(endpoint)
            }

            override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
                (endpoint as? java.net.InetSocketAddress)?.let { isa ->
                    val addr = isa.address ?: throw UnknownHostException("Blocked unresolved address: ${isa.hostString}")
                    check(addr)
                }
                super.connect(endpoint, timeout)
            }
        }

        override fun createSocket(): java.net.Socket = guardedSocket()

        override fun createSocket(host: String, port: Int): java.net.Socket {
            val addrs = InetAddress.getAllByName(host)
            if (addrs.any(::isBlocked)) throw UnknownHostException("Blocked: $host is a local network address")
            return guardedSocket().apply { connect(java.net.InetSocketAddress(addrs.first(), port)) }
        }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): java.net.Socket {
            val addrs = InetAddress.getAllByName(host)
            if (addrs.any(::isBlocked)) throw UnknownHostException("Blocked: $host is a local network address")
            return guardedSocket().apply {
                bind(java.net.InetSocketAddress(localHost, localPort))
                connect(java.net.InetSocketAddress(addrs.first(), port))
            }
        }

        override fun createSocket(host: InetAddress, port: Int): java.net.Socket {
            check(host)
            return guardedSocket().apply { connect(java.net.InetSocketAddress(host, port)) }
        }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): java.net.Socket {
            check(address)
            return guardedSocket().apply {
                bind(java.net.InetSocketAddress(localAddress, localPort))
                connect(java.net.InetSocketAddress(address, port))
            }
        }
    }

    /** Shared OkHttpClient with guarded DNS, SocketFactory and ConnectionPool; use [guardedClient] for custom timeouts or redirects. */
    val sharedHttp: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .socketFactory(guardedSocketFactory)
            .addInterceptor(literalGuard)
            .addNetworkInterceptor(routeGuard)
            .dns(guardedDns())
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun guardedClient(
        followRedirects: Boolean = false,
        callTimeoutSeconds: Long? = null,
        connectTimeoutSeconds: Long? = null,
        readTimeoutSeconds: Long? = null,
    ): okhttp3.OkHttpClient {
        if (!followRedirects && callTimeoutSeconds == null && connectTimeoutSeconds == null && readTimeoutSeconds == null) {
            return sharedHttp
        }
        return sharedHttp.newBuilder().apply {
            if (followRedirects) {
                followRedirects(true)
            }
            if (callTimeoutSeconds != null) callTimeout(callTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
            if (connectTimeoutSeconds != null) connectTimeout(connectTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
            if (readTimeoutSeconds != null) readTimeout(readTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
        }.build()
    }
}
