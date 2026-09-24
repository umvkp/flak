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

    suspend fun read(url: String): JSONObject =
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
                            val raw =
                                response.body
                                    ?.byteStream()
                                    ?.readBounded(2 * 1024 * 1024)
                                    ?.toString(Charsets.UTF_8)
                                    .orEmpty()
                            val doc = Jsoup.parse(raw, current.toString())
                            doc.select("script,style,nav,footer").remove()
                            return@withContext JSONObject()
                                .put("url", current.toString())
                                .put("title", doc.title())
                                .put("text", doc.body().text().take(16000))
                                .put(
                                    "date",
                                    doc.selectFirst("meta[property=article:published_time]")
                                        ?.attr("content")
                                        .orEmpty(),
                                )
                                .put("retrieved", System.currentTimeMillis())
                        }
                    }
            }
            error("Too many redirects")
        }
}
