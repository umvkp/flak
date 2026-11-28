package dev.flak.ai.domain.osint

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dev.flak.ai.domain.readBounded
import dev.flak.ai.network.awaitResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * Public Telegram channels through their web preview, `t.me/s/<name>` (OSINT-01): what anyone sees in a browser without an
 * account or an API key. A page holds about twenty posts; `before` reads older ones, `after` newer ones, `q` searches the
 * channel. A private channel, or one whose owner turned the preview off, has no such page: it is said so, never guessed.
 */
object TelegramWeb {
    const val BASE = "https://t.me/s/"

    private val NAME = Regex("^[A-Za-z][A-Za-z0-9_]{3,31}$")

    /** «@name», «name», «t.me/name», «https://t.me/s/name», «https://t.me/name/123» → «name»; null when it is no channel name. */
    fun channel(input: String): String? {
        val s = input.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .let { if (it.startsWith("t.me/") || it.startsWith("telegram.me/")) it.substringAfter('/') else it }
            .removePrefix("s/").removePrefix("@").substringBefore('/').substringBefore('?')
        return s.takeIf { NAME.matches(it) }
    }

    /**
     * One post as the preview shows it. [forwarded] is the preview's «Forwarded from» mark: its name and link are sometimes
     * empty in the markup (@suspilnenews, 2026-10-21), so the mark alone says it. [viewsCount] is [views] («58.3K») as a number.
     */
    data class Post(
        val channel: String, val id: Long, val url: String, val publishedAt: String, val text: String, val views: String,
        val links: List<String>, val forwardedFrom: String, val media: List<String>, val edited: Boolean,
        val forwarded: Boolean = forwardedFrom.isNotBlank(), val forwardedLink: String = "", val viewsCount: Long? = count(views),
    ) {
        fun toJson(textChars: Int = Int.MAX_VALUE): JSONObject = JSONObject().put("id", id).put("url", url).put("published_at", publishedAt)
            .put("text", if (text.length > textChars) text.take(textChars).trimEnd() + "…" else text).put("views", views)
            .apply {
                viewsCount?.let { put("views_count", it) }
                if (links.isNotEmpty()) put("links", JSONArray(links))
                if (forwarded) put("forwarded", true)
                if (forwardedFrom.isNotBlank()) put("forwarded_from", forwardedFrom)
                if (forwardedLink.isNotBlank()) put("forwarded_link", forwardedLink)
                if (media.isNotEmpty()) put("media", JSONArray(media))
                if (edited) put("edited", true)
            }
    }

    private val COUNT = Regex("""^(\d+(?:[.,]\d+)?)\s*([KMB]?)$""", RegexOption.IGNORE_CASE)

    /** «865» → 865, «58.3K» → 58 300, «1.2M» → 1 200 000; null for what is no count. */
    fun count(shown: String): Long? {
        val m = COUNT.find(shown.trim()) ?: return null
        val n = m.groupValues[1].replace(',', '.').toBigDecimal()
        val scale = when (m.groupValues[2].uppercase()) { "K" -> 1_000L; "M" -> 1_000_000L; "B" -> 1_000_000_000L; else -> 1L }
        return n.multiply(scale.toBigDecimal()).toLong()
    }

    data class Page(val channel: String, val title: String, val subscribers: String, val posts: List<Post>)

    fun parse(html: String, channel: String): Page {
        val doc = Jsoup.parse(html, "https://t.me/")
        val title = doc.selectFirst(".tgme_channel_info_header_title")?.text().orEmpty()
        val subscribers = doc.select(".tgme_channel_info_counter")
            .firstOrNull { it.selectFirst(".counter_type")?.text().orEmpty().contains("subscriber") }?.selectFirst(".counter_value")?.text().orEmpty()
        val posts = doc.select(".tgme_widget_message[data-post]").mapNotNull { m -> post(m, channel) }
        return Page(channel, title, subscribers, posts.sortedBy { it.id })
    }

    private fun post(m: Element, channel: String): Post? {
        val ref = m.attr("data-post")
        val id = ref.substringAfterLast('/').toLongOrNull() ?: return null
        val body = m.selectFirst(".tgme_widget_message_text")
        val links = body?.select("a[href]")?.map { it.absUrl("href").ifBlank { it.attr("href") } }?.filter { it.isNotBlank() }?.distinct().orEmpty()
        // Line breaks are kept: a post's lines are its structure.
        val text = body?.clone()?.also { b -> b.select("br").forEach { it.replaceWith(TextNode("\n")) } }?.wholeText()?.trim().orEmpty()
        val media = buildList {
            if (m.selectFirst(".tgme_widget_message_photo_wrap") != null) add("photo")
            if (m.selectFirst(".tgme_widget_message_video_player, .tgme_widget_message_video") != null) add("video")
            if (m.selectFirst(".tgme_widget_message_document") != null) add("document")
            if (m.selectFirst(".tgme_widget_message_poll") != null) add("poll")
            if (m.selectFirst(".tgme_widget_message_voice") != null) add("voice")
        }
        return Post(
            channel = channel, id = id, url = "https://t.me/$channel/$id",
            publishedAt = m.selectFirst(".tgme_widget_message_date time[datetime]")?.attr("datetime").orEmpty(),
            text = text, views = m.selectFirst(".tgme_widget_message_views")?.text().orEmpty(), links = links,
            forwardedFrom = m.selectFirst(".tgme_widget_message_forwarded_from_name")?.text().orEmpty(), media = media,
            edited = m.selectFirst(".tgme_widget_message_meta")?.text().orEmpty().contains("edited"),
            forwarded = m.selectFirst(".tgme_widget_message_forwarded_from") != null,
            forwardedLink = m.selectFirst("a.tgme_widget_message_forwarded_from_name[href]")?.absUrl("href").orEmpty(),
        )
    }
}

/** A channel that has no public web preview (private, or the preview turned off), or no such channel. */
class TelegramNotPublic(channel: String) : IOException("@$channel has no public web preview (a private channel, the preview turned off, or no such channel)")

/** Telegram limited the reads (HTTP 429) for longer than FlaK waits. */
class TelegramRateLimited(seconds: Long) : IOException("Telegram limits reads now (HTTP 429, retry after ${seconds}s); try again later")

/**
 * Reads public channels a page at a time (OSINT-01), with a pause between pages and one wait for a short HTTP 429. Network
 * failures and timeouts are thrown to the tool call as they are: never an empty result that looks like a quiet channel.
 */
@Singleton
class TelegramReader @Inject constructor(private val http: OkHttpClient) {
    constructor() : this(
        dev.flak.ai.network.Ssrf.guardedClient(
            followRedirects = false,
            callTimeoutSeconds = 25,
            connectTimeoutSeconds = 15,
            readTimeoutSeconds = 25,
        )
    )
    /** The preview's address; tests point it at a mock server. */
    internal var base = TelegramWeb.BASE

    /** The pause between two pages of one read. */
    internal var pageGapMs = 700L

    data class Read(val page: TelegramWeb.Page, val posts: List<TelegramWeb.Post>, val olderBefore: Long?)

    /**
     * Up to [limit] posts of [channel]: the newest, or those before [before] / after [after], or those [query] finds, oldest first.
     * [olderBefore] is what to pass as `before` to read on into the past.
     */
    suspend fun read(channel: String, before: Long? = null, after: Long? = null, query: String? = null, limit: Int = 20): Read {
        val wanted = limit.coerceIn(1, MAX_POSTS)
        val seen = LinkedHashMap<Long, TelegramWeb.Post>()
        var page: TelegramWeb.Page? = null
        var cursorBefore = before
        var cursorAfter = after
        for (round in 0 until MAX_PAGES) {
            if (round > 0) delay(pageGapMs)
            val html = fetch(channel, cursorBefore, cursorAfter, query)
            val next = TelegramWeb.parse(html, channel)
            if (page == null) page = next
            val fresh = next.posts.filter { it.id !in seen && (before == null || it.id < before) && (after == null || it.id > after) }
            if (fresh.isEmpty()) break
            fresh.forEach { seen[it.id] = it }
            if (seen.size >= wanted) break
            // Newer posts go on after the newest seen, older ones before the oldest.
            if (after != null) cursorAfter = seen.keys.max() else cursorBefore = seen.keys.min()
        }
        val posts = seen.values.sortedBy { it.id }.let { if (after != null) it.take(wanted) else it.takeLast(wanted) }
        return Read(page ?: TelegramWeb.Page(channel, "", "", emptyList()), posts, posts.firstOrNull()?.id?.takeIf { it > 1 })
    }

    private suspend fun fetch(channel: String, before: Long?, after: Long?, query: String?): String = withContext(Dispatchers.IO) {
        val startUrl = buildString {
            append(base).append(channel)
            val params = listOfNotNull(before?.let { "before=$it" }, after?.let { "after=$it" }, query?.takeIf { it.isNotBlank() }?.let { "q=" + java.net.URLEncoder.encode(it, "UTF-8") })
            if (params.isNotEmpty()) append('?').append(params.joinToString("&"))
        }
        val baseParsed = base.toHttpUrlOrNull() ?: throw IOException("Invalid Telegram base URL")
        repeat(2) { attempt ->
            var currentUrl = startUrl
            redirect@ for (hop in 0..MAX_REDIRECTS) {
                val parsed = currentUrl.toHttpUrlOrNull() ?: throw TelegramNotPublic(channel)
                val request = Request.Builder().url(parsed).header("User-Agent", USER_AGENT).header("Accept-Language", "uk,en;q=0.8").build()
                http.newCall(request).awaitResponse().use { response ->
                    if (response.code == 429) {
                        val wait = response.header("Retry-After")?.toLongOrNull() ?: 5
                        if (attempt == 0 && wait <= MAX_RETRY_AFTER_S) { delay(wait * 1000); return@repeat }
                        throw TelegramRateLimited(wait)
                    }
                    if (response.code in 300..399) {
                        val location = response.header("Location") ?: throw TelegramNotPublic(channel)
                        val resolved = response.request.url.resolve(location) ?: throw TelegramNotPublic(channel)
                        val sameHost = resolved.host.equals(baseParsed.host, ignoreCase = true)
                        val schemeOk = if (baseParsed.isHttps) resolved.isHttps else resolved.scheme == baseParsed.scheme
                        if (!sameHost || !schemeOk || !resolved.encodedPath.startsWith("/s/") || hop == MAX_REDIRECTS) {
                            throw TelegramNotPublic(channel)
                        }
                        currentUrl = resolved.toString()
                        continue@redirect
                    }
                    if (!response.isSuccessful) throw IOException("t.me answered HTTP ${response.code} for @$channel")
                    // A channel without a preview redirects to its plain page (t.me/<name>), which lists no posts.
                    if (!response.request.url.encodedPath.startsWith("/s/")) throw TelegramNotPublic(channel)
                    val html = response.body?.byteStream()?.use { String(it.readBounded(MAX_HTML_BYTES), Charsets.UTF_8) }.orEmpty()
                    if (!html.contains("tgme_channel_history") && !html.contains("tgme_widget_message")) throw TelegramNotPublic(channel)
                    return@withContext html
                }
            }
        }
        throw TelegramRateLimited(MAX_RETRY_AFTER_S)
    }

    companion object {
        const val MAX_POSTS = 200
        const val MAX_PAGES = 20
        const val MAX_REDIRECTS = 3
        const val MAX_RETRY_AFTER_S = 30L
        const val MAX_HTML_BYTES = 4 * 1024 * 1024
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 16; Pixel 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36"
    }
}
