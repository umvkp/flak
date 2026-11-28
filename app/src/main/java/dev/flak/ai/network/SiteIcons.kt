package dev.flak.ai.network

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * D14 (Pixel 10, 8.2.12, the user: «де іконки списку?»): the icons a site declares on its home page (`<link rel="icon">`,
 * `apple-touch-icon`). Many sites keep none at the two places FlaK guesses (bestrobotscompared.com an SVG, vacuumwars.com
 * WordPress PNGs and an empty /favicon.ico, sweepandsuction.com «/icon.png?…»), so their pills and cards showed a letter.
 * Asked only for a host the caller already allows (a reply's source), through the guarded DNS, the page read only to its head;
 * an icon on an unrelated host is never taken. Found once per host for the process.
 */
object SiteIcons {
    internal data class Icon(val url: String, val touch: Boolean, val size: Int, val svg: Boolean)

    private val http by lazy { guarded().newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }

    /** A client for a site's page and its icons: the guarded DNS on every hop, never from https down to http. */
    private val guardedClient: OkHttpClient by lazy {
        Ssrf.sharedHttp.newBuilder().followRedirects(true).followSslRedirects(false).build()
    }

    fun guarded(): OkHttpClient = guardedClient
    private val found = ConcurrentHashMap<String, CompletableDeferred<List<Icon>>>()

    /** The page's HTML up to its head, null when the site answered with no page to read; throws when it could not be reached. Replaced in tests. */
    internal var fetch: suspend (HttpUrl) -> Pair<HttpUrl, String>? = ::home

    /**
     * The icons [host] declares, best first for a large tile or a small pill. What a read page declares is kept for the process
     * (none included); a page that could not be reached (offline, a timeout) or a read cancelled with its pill is not, so the
     * next pill asks again.
     */
    suspend fun declared(host: String, large: Boolean): List<String> {
        val key = host.lowercase().removePrefix("www.")
        while (true) {
            val mine = CompletableDeferred<List<Icon>>()
            val pending = found.putIfAbsent(key, mine)
            if (pending != null) {
                runCatching { pending.await() }.getOrNull()?.let { return order(it, large) }
                currentCoroutineContext().ensureActive()
                continue // the read it waited for failed and left the map: read again
            }
            try {
                val page = "https://$key/".toHttpUrlOrNull()?.let { fetch(it) }
                val icons = page?.let { (url, html) -> parse(html, url, key) }.orEmpty()
                mine.complete(icons)
                return order(icons, large)
            } catch (e: Throwable) {
                found.remove(key, mine)
                mine.completeExceptionally(e)
                if (e is CancellationException) throw e
                return emptyList()
            }
        }
    }

    internal fun order(icons: List<Icon>, large: Boolean): List<String> {
        // Raster first (sharp at its own size), an SVG after it; a large tile wants the touch icon and the biggest, a pill the smallest from 32 px.
        val sorted = if (large) icons.sortedWith(compareBy<Icon> { it.svg }.thenByDescending { it.touch }.thenByDescending { it.size })
        else icons.sortedWith(compareBy<Icon> { it.svg }.thenBy { it.touch }.thenBy { if (it.size >= 32) it.size else Int.MAX_VALUE })
        return sorted.map { it.url }.distinct()
    }

    private val LINK = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")

    internal fun parse(html: String, page: HttpUrl, host: String): List<Icon> = LINK.findAll(html).mapNotNull { tag ->
        val attrs = ATTR.findAll(tag.value).associate { m -> m.groupValues[1].lowercase() to (m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[4] }) }
        val rel = attrs["rel"].orEmpty().lowercase().split(Regex("\\s+"))
        val touch = rel.any { it.startsWith("apple-touch-icon") }
        if (!touch && "icon" !in rel) return@mapNotNull null // mask-icon is a one-colour silhouette
        val href = attrs["href"]?.replace("&amp;", "&")?.trim().orEmpty()
        val url = page.resolve(href)?.takeIf { it.isHttps && related(it.host, host) } ?: return@mapNotNull null
        val type = attrs["type"].orEmpty().lowercase()
        val svg = "svg" in type || url.encodedPath.endsWith(".svg", ignoreCase = true)
        val size = attrs["sizes"].orEmpty().lowercase().let { s -> if (s == "any") 1024 else s.substringBefore('x').toIntOrNull() ?: 0 }
        Icon(url.toString(), touch, size, svg)
    }.toList()

    /** The site's own host or one of its subdomains — never a parent (a page on bbc.co.uk naming «co.uk») or an unrelated host. */
    internal fun related(iconHost: String, host: String): Boolean {
        val a = iconHost.lowercase().removePrefix("www."); val b = host.lowercase().removePrefix("www.")
        return a == b || a.endsWith(".$b")
    }

    private suspend fun home(url: HttpUrl): Pair<HttpUrl, String>? = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 16) FlaK").header("Accept", "text/html").build()).awaitResponse().use { r ->
            val body = r.body ?: return@use null
            if (!r.isSuccessful || r.request.url.isHttps.not() || body.contentType()?.subtype?.contains("html") == false) return@use null
            val source = body.source()
            val text = StringBuilder()
            // Icons live in the head: read until it ends, never more than 512 KB.
            while (text.length < 512 * 1024 && source.request(1)) {
                text.append(source.readUtf8(minOf(8192L, source.buffer.size)))
                if (text.contains("</head>", ignoreCase = true)) break
            }
            r.request.url to text.toString()
        }
    }
}
