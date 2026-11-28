package dev.flak.ai.domain.research

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import dev.flak.ai.domain.readBounded
import dev.flak.ai.network.Ssrf
import dev.flak.ai.network.awaitResponse
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Canonical form of a URL so one page never becomes several sources. */
object UrlNormalizer {
    private val tracking = Regex("^(utm_.*|fbclid|gclid|dclid|msclkid|mc_cid|mc_eid|igshid|yclid|_hsenc|_hsmi|ref_src|ref|cmpid|ocid|spm)$", RegexOption.IGNORE_CASE)

    fun canonical(raw: String): String? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        val b = url.newBuilder().fragment(null)
        val keep = (0 until url.querySize).map { url.queryParameterName(it) to url.queryParameterValue(it) }.filterNot { tracking.matches(it.first) }.sortedBy { it.first }
        b.query(null)
        keep.forEach { (k, v) -> b.addQueryParameter(k, v) }
        val host = url.host.lowercase().removePrefix("www.").removePrefix("m.").removePrefix("amp.")
        b.host(host)
        var built = b.build().toString()
        if (built.endsWith("/") && url.encodedPath != "/") built = built.trimEnd('/')
        return built.replace("/amp/", "/").removeSuffix("/amp").replaceFirst("http://", "https://")
    }

    fun domain(raw: String): String = raw.toHttpUrlOrNull()?.host?.lowercase()?.removePrefix("www.").orEmpty()
}

/** Heuristic research metadata — never a truth score. */
object SourceClassifier {
    fun classify(url: String, title: String = "", ogType: String = "", mime: String = ""): SourceType {
        val d = UrlNormalizer.domain(url)
        val path = url.substringAfter(d).lowercase()
        return when {
            d.endsWith(".gov") || d.contains(".gov.") || d.endsWith(".gouv.fr") || d.endsWith(".gv.at") || d.endsWith(".mil") || d.endsWith("europa.eu") || d.endsWith(".gov.ua") -> SourceType.GOVERNMENT
            d == "arxiv.org" || d.endsWith("biorxiv.org") || d.endsWith("medrxiv.org") || d.endsWith("ssrn.com") -> SourceType.PREPRINT
            d == "doi.org" || d.endsWith("nature.com") || d.endsWith("sciencedirect.com") || d.endsWith("springer.com") || d.endsWith("wiley.com") || d.endsWith("ncbi.nlm.nih.gov") || d.endsWith("pubmed.ncbi.nlm.nih.gov") || d.endsWith(".edu") || d.endsWith("acm.org") || d.endsWith("ieee.org") || d.endsWith("jstor.org") -> SourceType.ACADEMIC
            d == "github.com" || d == "gitlab.com" || d.endsWith("bitbucket.org") || d.endsWith("sourceforge.net") -> SourceType.REPOSITORY
            d.startsWith("docs.") || d.startsWith("developer.") || d.startsWith("developers.") || path.startsWith("/docs") || path.contains("/reference/") || d.endsWith("readthedocs.io") -> SourceType.DOCUMENTATION
            d.endsWith("reddit.com") || d.endsWith("stackexchange.com") || d.endsWith("stackoverflow.com") || d.endsWith("quora.com") || path.contains("/forum") || d.startsWith("forum.") || d.startsWith("community.") -> SourceType.FORUM
            d == "x.com" || d.endsWith("twitter.com") || d.endsWith("facebook.com") || d.endsWith("instagram.com") || d.endsWith("tiktok.com") || d.endsWith("t.me") || d.endsWith("threads.net") || d.endsWith("bsky.app") || d.endsWith("youtube.com") -> SourceType.SOCIAL
            d.endsWith("wikipedia.org") || d.endsWith("britannica.com") -> SourceType.OTHER
            path.contains("/press") || path.contains("/newsroom") || path.contains("/investor") -> SourceType.COMPANY
            mime.contains("pdf") && (path.contains("report") || path.contains("filing")) -> SourceType.OFFICIAL_DOCUMENT
            d.startsWith("blog.") || path.contains("/blog/") || d.endsWith("medium.com") || d.endsWith("substack.com") -> SourceType.BLOG
            ogType == "article" || path.matches(Regex(".*/20\\d\\d/\\d\\d/.*")) -> SourceType.NEWS
            else -> SourceType.OTHER
        }
    }

    /** Separate characteristics, shown as metadata. */
    fun quality(type: SourceType, url: String, publishedAt: Long?, author: String, hasMethodology: Boolean, userProvided: Boolean): String =
        org.json.JSONObject()
            .put("sourceType", type.name)
            .put("authorityHint", when (type) { SourceType.GOVERNMENT, SourceType.OFFICIAL_DOCUMENT, SourceType.ACADEMIC, SourceType.DOCUMENTATION -> "institutional"; SourceType.PREPRINT -> "not peer-reviewed"; SourceType.FORUM, SourceType.SOCIAL, SourceType.BLOG -> "individual"; else -> "publisher" })
            .put("dated", publishedAt != null)
            .put("author", author)
            .put("methodology", hasMethodology)
            .put("userProvided", userProvided)
            .toString()
}

/** Dates from metadata, JSON-LD and <time>, with an honest confidence. */
object DateExtractor {
    fun parse(value: String?): Long? {
        val v = value?.trim().orEmpty()
        if (v.isBlank()) return null
        return runCatching { OffsetDateTime.parse(v).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(v).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(v.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
    }

    fun fromHtml(doc: Document): Long? {
        val meta =
            listOf("meta[property=article:published_time]", "meta[name=article:published_time]", "meta[property=og:published_time]", "meta[name=date]", "meta[name=dc.date]", "meta[name=DC.date.issued]", "meta[name=citation_publication_date]", "meta[itemprop=datePublished]")
                .firstNotNullOfOrNull { doc.selectFirst(it)?.attr("content")?.let(::parse) }
        if (meta != null) return meta
        doc.select("script[type=application/ld+json]").forEach { s ->
            Regex("\"datePublished\"\\s*:\\s*\"([^\"]+)\"").find(s.data())?.groupValues?.get(1)?.let(::parse)?.let { return it }
        }
        return doc.selectFirst("time[datetime]")?.attr("datetime")?.let(::parse)
    }
}

data class Link(val url: String, val anchor: String)

data class Page(val page: Int?, val text: String)

data class FetchedDocument(
    val requestedUrl: String,
    val finalUrl: String,
    val status: Int,
    val contentType: String,
    val redirects: List<String>,
    val retrievedAt: Long,
    val title: String,
    val pages: List<Page>,
    val publishedAt: Long?,
    val author: String = "",
    val publisher: String = "",
    val ogType: String = "",
    val links: List<Link> = emptyList(),
    val hasMethodology: Boolean = false,
) {
    val text: String
        get() = pages.joinToString("\n\n") { it.text }
}

class FetchException(message: String, val permanent: Boolean, val blocked: Boolean = false) : Exception(message)

interface DocumentFetcher {
    suspend fun fetch(url: String): FetchedDocument
}

/**
 * HTTPS-only web fetcher with an SSRF guard (no loopback/private/link-local targets, checked at DNS
 * time so rebinding cannot bypass it), bounded size, redirect tracking and retry with backoff for
 * 429/5xx/timeouts only.
 */
class HttpDocumentFetcher(private val context: Context, private val maxBytes: Int = 25 * 1024 * 1024) : DocumentFetcher {
    private val http = Ssrf.guardedClient(followRedirects = false, callTimeoutSeconds = 45)

    override suspend fun fetch(url: String): FetchedDocument =
        withContext(Dispatchers.IO) {
            var attempt = 0
            while (true) {
                try {
                    return@withContext fetchOnce(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FetchException) {
                    if (e.permanent || attempt >= 3) throw e
                } catch (e: java.io.IOException) {
                    if (attempt >= 2) throw FetchException(e.message ?: "Network error", permanent = false)
                }
                delay(1000L shl attempt) // 1s, 2s, 4s
                attempt++
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

    private suspend fun fetchOnce(url: String): FetchedDocument {
        var current: HttpUrl = url.toHttpUrlOrNull() ?: throw FetchException("Invalid URL", permanent = true)
        val redirects = mutableListOf<String>()
        repeat(6) {
            if (!current.isHttps) throw FetchException("Only HTTPS web sources are fetched", permanent = true)
            val response =
                http.newCall(
                        Request.Builder().url(current)
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 17) FlaK-Research/0.9")
                            .header("Accept", "text/html,application/xhtml+xml,application/pdf,text/plain,application/json;q=0.9,*/*;q=0.5")
                            .build()
                    )
                    .awaitResponse()
            response.use { res ->
                if (res.code in 300..399) {
                    val next = res.header("Location")?.let { current.resolve(it) } ?: throw FetchException("Redirect without location", permanent = true)
                    redirects += current.toString()
                    current = next
                    return@repeat
                }
                when {
                    res.code == 429 || res.code >= 500 -> throw FetchException("HTTP ${res.code}", permanent = false)
                    res.code == 401 || res.code == 402 || res.code == 403 || res.code == 451 -> throw FetchException("HTTP ${res.code} (access blocked or paywalled)", permanent = true, blocked = true)
                    !res.isSuccessful -> throw FetchException("HTTP ${res.code}", permanent = true)
                }
                val body = res.body ?: throw FetchException("Empty body", permanent = true)
                val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty().lowercase()
                val bytes = body.byteStream().readBounded(maxBytes)
                val retrieved = System.currentTimeMillis()
                val pathLower = current.encodedPath.lowercase()
                val officeExt = listOf("docx", "xlsx", "pptx").firstOrNull { pathLower.endsWith(".$it") }
                val officeMimeName = when {
                    type.contains("wordprocessingml") -> "file.docx"
                    type.contains("spreadsheetml") -> "file.xlsx"
                    type.contains("presentationml") -> "file.pptx"
                    else -> null
                }
                val officeName = officeExt?.let { current.pathSegments.lastOrNull().orEmpty().ifBlank { "file.$it" } } ?: officeMimeName
                return when {
                    type.contains("pdf") || pathLower.endsWith(".pdf") -> pdf(url, current.toString(), res.code, redirects, retrieved, bytes)
                    officeName != null -> {
                        val parsed = runCatching { dev.flak.ai.domain.OfficeDocumentParser(context).parse(officeName, bytes) }
                            .getOrElse { throw FetchException(it.message ?: "Failed to parse office document", permanent = true) }
                        FetchedDocument(url, current.toString(), res.code, type, redirects, retrieved, current.pathSegments.lastOrNull().orEmpty(), listOf(Page(null, parsed.take(400_000))), null)
                    }
                    type.contains("html") || type.isBlank() -> ArticleExtractor.html(url, current.toString(), res.code, type, redirects, retrieved, dev.flak.ai.network.HtmlCharset.decode(bytes, body.contentType()?.charset()))
                    type.startsWith("text/") || type.contains("json") || type.contains("xml") || type.contains("csv") ->
                        FetchedDocument(url, current.toString(), res.code, type, redirects, retrieved, current.pathSegments.lastOrNull().orEmpty(), listOf(Page(null, String(bytes, body.contentType()?.charset() ?: Charsets.UTF_8).take(400_000))), null)
                    else -> throw FetchException("Unsupported content type $type", permanent = true)
                }
            }
        }
        throw FetchException("Too many redirects", permanent = true)
    }

    /** Page-mapped PDF text; each chunk later knows its page number. */
    private fun pdf(url: String, finalUrl: String, code: Int, redirects: List<String>, retrieved: Long, bytes: ByteArray): FetchedDocument {
        if (Build.VERSION.SDK_INT < 35) throw FetchException("PDF text extraction needs Android 15+", permanent = true)
        val file = File.createTempFile("research-", ".pdf", context.cacheDir)
        try {
            file.writeBytes(bytes)
            val pages =
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { pdf ->
                        (0 until pdf.pageCount).map { i -> pdf.openPage(i).use { p -> Page(i + 1, p.textContents.joinToString("\n") { it.text }) } }
                    }
                }
            if (pages.all { it.text.isBlank() }) throw FetchException("PDF has no text layer (scanned); OCR is not available", permanent = true)
            return FetchedDocument(url, finalUrl, code, "application/pdf", redirects, retrieved, finalUrl.substringAfterLast('/'), pages, null)
        } finally {
            file.delete()
        }
    }
}

/** Main-content extraction: drops navigation, banners, ads, comments and related-story blocks. */
object ArticleExtractor {
    private val boilerplate = "script,style,noscript,nav,footer,header,aside,form,iframe,svg,button,[role=navigation],[role=banner],[role=contentinfo],[aria-hidden=true]"
    private val noisy = Regex("(?i)(cookie|consent|banner|advert|\\bads?\\b|promo|related|recommend|newsletter|subscribe|share|social|comment|sidebar|breadcrumb|popup|modal|footer|menu)")

    fun html(url: String, finalUrl: String, code: Int, type: String, redirects: List<String>, retrieved: Long, raw: String): FetchedDocument {
        val doc = Jsoup.parse(raw, finalUrl)
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf { it.isNotBlank() } ?: doc.title()
        val published = DateExtractor.fromHtml(doc)
        val author = doc.selectFirst("meta[name=author]")?.attr("content").orEmpty().ifBlank { doc.selectFirst("meta[name=citation_author]")?.attr("content").orEmpty() }
        val publisher = doc.selectFirst("meta[property=og:site_name]")?.attr("content").orEmpty()
        val ogType = doc.selectFirst("meta[property=og:type]")?.attr("content").orEmpty()
        val links =
            doc.select("a[href]").mapNotNull { a ->
                val href = a.absUrl("href")
                if (href.startsWith("https://") && href.toHttpUrlOrNull() != null) Link(href, a.text().take(160)) else null
            }.distinctBy { it.url }.take(400)
        doc.select(boilerplate).remove()
        doc.select("[class],[id]").filter { el -> noisy.containsMatchIn(el.className() + " " + el.id()) && el.text().length < 1500 }.forEach { it.remove() }
        val root: Element = doc.selectFirst("article") ?: doc.selectFirst("main") ?: doc.selectFirst("[role=main]") ?: largestBlock(doc) ?: doc.body()
        // Tables keep their structure as Markdown rows instead of one flattened paragraph.
        root.select("table").forEach { table ->
            val rows = table.select("tr").map { tr -> tr.select("th,td").joinToString(" | ") { it.text().replace("|", "/") } }.filter { it.isNotBlank() }
            if (rows.isNotEmpty()) {
                val header = rows.first()
                val sep = header.split(" | ").joinToString(" | ") { "---" }
                table.after("<p>\n| " + (listOf(header, sep) + rows.drop(1)).joinToString(" |\n| ") + " |\n</p>")
            }
            table.remove()
        }
        val blocks = root.select("h1,h2,h3,h4,p,li,blockquote,pre,dd,dt").map { it.text().trim() }.filter { it.length > 1 }
        val text = (if (blocks.isEmpty()) root.text() else blocks.distinct().joinToString("\n")).take(400_000)
        val methodology = Regex("(?i)(methodology|methods|how we|sample size|data sources|методологія)").containsMatchIn(text)
        return FetchedDocument(url, finalUrl, code, type, redirects, retrieved, title, listOf(Page(null, text)), published, author, publisher, ogType, links, methodology)
    }

    private fun largestBlock(doc: Document): Element? = doc.select("div,section").maxByOrNull { el -> el.select("> p").sumOf { it.text().length } }?.takeIf { it.select("> p").isNotEmpty() }
}

object Hashing {
    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Word 5-gram shingles for near-duplicate (syndication) detection. */
    fun shingles(text: String, size: Int = 5): Set<Int> {
        val words = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()
        if (words.size < size) return setOf(words.joinToString(" ").hashCode())
        return (0..words.size - size).asSequence().map { words.subList(it, it + size).joinToString(" ").hashCode() }.toSet()
    }

    fun jaccard(a: Set<Int>, b: Set<Int>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
}
