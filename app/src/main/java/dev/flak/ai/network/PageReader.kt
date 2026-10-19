package dev.flak.ai.network

import dev.flak.ai.domain.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup

suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }
        }
    )
}

/** Resolves and validates at the transport boundary (see [Ssrf]), so a second DNS lookup cannot rebind. */
class PageReader {
    private val http =
        OkHttpClient.Builder()
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .dns(Ssrf.guardedDns())
            .build()

    /** A data file may be tens of megabytes on a phone's network: the same guards, a longer deadline. */
    private val files by lazy { http.newBuilder().callTimeout(180, TimeUnit.SECONDS).build() }

    /** Downloads provider-returned media without forwarding the provider's credentials. */
    suspend fun image(url: String): Pair<String, ByteArray> =
        withContext(Dispatchers.IO) {
            var current = url.toHttpUrl()
            repeat(5) {
                require(current.isHttps) { "Image download requires HTTPS" }
                http.newCall(Request.Builder().url(current).build()).awaitResponse().use { response
                    ->
                    if (response.code in 300..399) {
                        current =
                            current.resolve(
                                response.header("Location") ?: error("Missing redirect")
                            ) ?: error("Invalid redirect")
                    } else {
                        require(response.isSuccessful) {
                            "Image download returned HTTP ${response.code}"
                        }
                        val body = response.body ?: error("Empty image response")
                        val mime = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                        require(
                            mime in setOf("image/png", "image/jpeg", "image/webp", "image/gif")
                        ) {
                            "Unsupported image media type: $mime"
                        }
                        return@withContext mime to body.byteStream().readBounded(32 * 1024 * 1024)
                    }
                }
            }
            error("Too many image redirects")
        }

    /**
     * A public page or document as text, [PAGE_CHARS] at a time from [offset]: `total_chars` and `next_offset` say
     * how much is left. A page is decoded in the charset it declares ([HtmlCharset]); a PDF, DOCX, XLSX or PPTX
     * goes through [documents]. Before, every page was decoded as UTF-8 (windows-1251 sites came out unreadable),
     * only its first 16 000 characters could be read, and a linked PDF was parsed as HTML.
     */
    suspend fun read(url: String, offset: Int = 0, documents: DocumentParser? = null): JSONObject =
        withContext(Dispatchers.IO) {
            var current = url.toHttpUrl()
            repeat(5) {
                require(current.isHttps) { "Only HTTPS web sources are supported" }
                http
                    .newCall(
                        Request.Builder().url(current).header("User-Agent", "FlaK/0.1").build()
                    )
                    .awaitResponse()
                    .use { response ->
                        if (response.code in 300..399) {
                            current =
                                current.resolve(
                                    response.header("Location") ?: error("Redirect has no location")
                                ) ?: error("Invalid redirect")
                        } else {
                            require(response.isSuccessful) { "Page returned HTTP ${response.code}" }
                            val body = response.body ?: error("Empty response")
                            val bytes = body.byteStream().readBounded(MAX_BYTES)
                            val page = extract(bytes, body.contentType(), current.pathSegments.lastOrNull().orEmpty(), current.toString(), documents)
                            return@withContext page.slice(offset).put("url", current.toString()).put("retrieved", System.currentTimeMillis())
                        }
                    }
            }
            error("Too many redirects")
        }

    /**
     * A public file as it is (a CSV, JSON or XLSX for an agent's dataset), at most [limit] bytes, through the same guarded
     * DNS and redirect checks as [read]: an address a page planted never reaches the device's own network.
     */
    suspend fun file(url: String, limit: Int): Triple<ByteArray, MediaType?, String> =
        withContext(Dispatchers.IO) {
            var current = url.toHttpUrl()
            repeat(5) {
                require(current.isHttps) { "Only HTTPS web sources are supported" }
                files.newCall(Request.Builder().url(current).header("User-Agent", "FlaK/0.1").build()).awaitResponse().use { response ->
                    if (response.code in 300..399) {
                        current = current.resolve(response.header("Location") ?: error("Redirect has no location")) ?: error("Invalid redirect")
                    } else {
                        require(response.isSuccessful) { "File returned HTTP ${response.code}" }
                        val body = response.body ?: error("Empty response")
                        return@withContext Triple(body.byteStream().readBounded(limit), body.contentType(), current.pathSegments.lastOrNull().orEmpty())
                    }
                }
            }
            error("Too many redirects")
        }

    /** What a fetched body says: its title, publication date and whole text. */
    data class Page(val title: String, val date: String, val text: String) {
        /** [PAGE_CHARS] of the text from [offset], with how much there is and where the next part starts. */
        fun slice(offset: Int): JSONObject {
            val from = offset.coerceIn(0, text.length)
            val to = minOf(text.length, from + PAGE_CHARS)
            return JSONObject().put("title", title).put("text", text.substring(from, to)).put("offset", from)
                .put("total_chars", text.length).apply { if (to < text.length) put("next_offset", to) }.put("date", date)
        }
    }

    companion object {
        fun extract(bytes: ByteArray, type: MediaType?, path: String, url: String, documents: DocumentParser?): Page {
            val mime = type?.let { "${it.type}/${it.subtype}" }.orEmpty().lowercase()
            val name = path.ifBlank { "document" }
            val document = documents != null && (mime in DOCUMENT_MIMES ||
                (mime.isBlank() || mime == "application/octet-stream") && kindOf(name, bytes) in DOCUMENT_KINDS)
            return when {
                document -> Page(name, "", documents!!.parse(name.takeIf { '.' in it } ?: "$name.${kindOf(name, bytes)}", bytes))
                mime.startsWith("text/plain") || mime.endsWith("json") || mime.endsWith("csv") || (mime.endsWith("/xml") && !mime.contains("html")) ->
                    Page(name, "", String(bytes, type?.charset() ?: Charsets.UTF_8))
                else -> {
                    val doc = Jsoup.parse(HtmlCharset.decode(bytes, type?.charset()), url)
                    doc.select("script,style,nav,footer").remove()
                    Page(doc.title(), doc.selectFirst("meta[property=article:published_time]")?.attr("content").orEmpty(), doc.body()?.text().orEmpty())
                }
            }
        }

        const val PAGE_CHARS = 16_000
        const val MAX_BYTES = 25 * 1024 * 1024
        val DOCUMENT_MIMES = setOf(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        )
        val DOCUMENT_KINDS = setOf("pdf", "docx", "xlsx", "pptx")
    }
}

/**
 * HTML in the charset the page declares: the response header, else its own `<meta charset>` or `http-equiv`
 * content type, else UTF-8. windows-1251 pages without a header charset were read as UTF-8.
 */
object HtmlCharset {
    private val meta = Regex("(?i)<meta[^>]+charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9._:-]+)")

    fun decode(bytes: ByteArray, header: java.nio.charset.Charset?): String {
        val charset = header ?: meta.find(String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1))?.groupValues?.get(1)
            ?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(bytes, charset)
    }
}
