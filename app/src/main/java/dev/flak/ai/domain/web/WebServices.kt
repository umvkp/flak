package dev.flak.ai.domain.web

import dev.flak.ai.data.Credentials
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.errorKind
import dev.flak.ai.domain.readBounded
import dev.flak.ai.domain.redact
import dev.flak.ai.network.awaitResponse
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials as BasicAuth
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * The web services FlaK can search with or read pages through (Settings → «Веб-пошук»). Each keeps its own secret
 * in [Credentials] (`web.<id>`); non-secret extras (a Bright Data zone, a NetNut login) are preferences. The stored
 * engine choice is the existing `searchBackend` value, so a choice made before (DuckDuckGo, Tavily, Brave, Serper,
 * Custom) stays as it was.
 */
enum class WebService(
    /** The stored value (`searchBackend` / `webReader`) and the credential suffix. */
    val id: String,
    val label: String,
    val auth: Auth,
    /** Where the user gets a key. */
    val keyUrl: String,
    /** Real endpoint; tests point it at the mock server through [WebServices.endpoints]. */
    val endpoint: String,
    val searches: Boolean,
    val reads: Boolean,
) {
    DUCKDUCKGO("DuckDuckGo", "DuckDuckGo", Auth.NONE, "", "https://html.duckduckgo.com/html/", searches = true, reads = false),
    TAVILY("Tavily", "Tavily", Auth.KEY, "https://app.tavily.com", "https://api.tavily.com/search", searches = true, reads = false),
    SERPER("Serper", "Serper (Google)", Auth.KEY, "https://serper.dev/api-key", "https://google.serper.dev/search", searches = true, reads = false),
    BRAVE("Brave", "Brave Search", Auth.KEY, "https://api-dashboard.search.brave.com", "https://api.search.brave.com/res/v1/web/search", searches = true, reads = false),
    FIRECRAWL("Firecrawl", "Firecrawl", Auth.KEY, "https://www.firecrawl.dev/app/api-keys", "https://api.firecrawl.dev/v2", searches = true, reads = true),
    TINYFISH("TinyFish", "TinyFish", Auth.KEY, "https://agent.tinyfish.ai", "https://api.search.tinyfish.ai", searches = true, reads = true),
    BRIGHT_DATA("Bright Data", "Bright Data (SERP API)", Auth.KEY_AND_ZONE, "https://brightdata.com/cp/zones", "https://api.brightdata.com/request", searches = true, reads = false),
    NETNUT("NetNut", "NetNut (SERP API)", Auth.LOGIN, "https://netnut.io", "https://serp-api.netnut.io/search", searches = true, reads = false),
    TABSTACK("Tabstack", "Tabstack (Mozilla)", Auth.KEY, "https://tabstack.ai", "https://api.tabstack.ai/v1/extract/markdown", searches = false, reads = true),
    /** A Tavily-compatible endpoint the user names (`searchEndpoint`). */
    CUSTOM("Custom", "Custom", Auth.KEY, "", "", searches = true, reads = false);

    enum class Auth { NONE, KEY, KEY_AND_ZONE, LOGIN }

    /** Credential id of the service's secret (the key, or NetNut's password). */
    val secretId get() = "web.${id.lowercase().replace(' ', '_')}"

    companion object {
        fun search(id: String?): WebService = entries.firstOrNull { it.searches && it.id == id } ?: DUCKDUCKGO

        /** The page reader; null: FlaK's own reader ([dev.flak.ai.network.PageReader]). */
        fun reader(id: String?): WebService? = entries.firstOrNull { it.reads && it.id == id }

        /** TinyFish fetches pages at its own host. */
        const val TINYFISH_FETCH = "https://api.fetch.tinyfish.ai"
        const val READER_KEY = "webReader"
        const val VIA_KEY = "webSearchVia"
        /** `webSearchVia`: the chosen engine also where the provider has its own search (OpenRouter). */
        const val VIA_FLAK = "flak"
        const val ZONE_KEY = "web.brightdata.zone"
        const val NETNUT_USER_KEY = "web.netnut.user"
        const val DEFAULT_ZONE = "serp_api1"
        /** Before per-service keys, one key («search») served Tavily, Brave, Serper and Custom. */
        private val legacyKeyServices = setOf(TAVILY, BRAVE, SERPER, CUSTOM)

        fun legacyKey(service: WebService) = service in legacyKeyServices
    }
}

/** A search hit as every search path reads it. */
data class WebHit(val title: String, val url: String, val snippet: String, val date: String = "") {
    fun json(): JSONObject = JSONObject().put("title", title).put("url", url).put("snippet", snippet).put("retrieved", System.currentTimeMillis())
        .apply { if (date.isNotBlank()) put("date", date) }
}

/** What a service needs besides its endpoint. */
data class WebSecret(val key: String = "", val zone: String = "", val user: String = "") {
    fun ready(service: WebService) = when (service.auth) {
        WebService.Auth.NONE -> true
        WebService.Auth.KEY -> key.isNotBlank()
        WebService.Auth.KEY_AND_ZONE -> key.isNotBlank() && zone.isNotBlank()
        WebService.Auth.LOGIN -> key.isNotBlank() && user.isNotBlank()
    }

    fun redactions() = listOf(key, user).filter { it.isNotBlank() }
}

/** Search and page reading through the chosen web services. One client for chats, agents and Deep Research. */
class WebServices(
    private val http: OkHttpClient,
    /** Endpoint per service: the real one, or the mock server's in tests. */
    private val endpointOf: (WebService) -> String = { endpoints[it] ?: it.endpoint },
) {
    private val client = http.newBuilder().callTimeout(45, TimeUnit.SECONDS).followRedirects(false).build()
    private val json = "application/json".toMediaType()

    /**
     * [savedEndpoint]: `searchEndpoint`. Before per-service settings, choosing Tavily, Brave or Serper stored its URL there, and
     * Custom is only that URL; for those it is honoured as before. The other services have fixed endpoints.
     */
    suspend fun search(service: WebService, query: String, limit: Int, secret: WebSecret, savedEndpoint: String = "", language: String = ""): List<WebHit> {
        require(secret.ready(service)) { missingKeyMessage(service) }
        if (service == WebService.DUCKDUCKGO)
            return dev.flak.ai.domain.DuckDuckGoBackend(http = http).search(query, limit).map { WebHit(it.optString("title"), it.optString("url"), it.optString("snippet")) }
        val n = limit.coerceIn(1, 20)
        fun at(s: WebService) = if (WebService.legacyKey(s) && savedEndpoint.startsWith("https://")) savedEndpoint
            else if (s == WebService.CUSTOM) WebService.TAVILY.endpoint else endpointOf(s)
        val request = when (service) {
            WebService.TAVILY, WebService.CUSTOM -> post(at(service),
                JSONObject().put("query", query).put("max_results", n)).header("Authorization", "Bearer ${secret.key}").header("X-API-KEY", secret.key)
            WebService.SERPER -> post(at(service), JSONObject().put("q", query).put("num", n)).header("X-API-KEY", secret.key)
            WebService.BRAVE -> Request.Builder().url(at(service).toHttpUrl().newBuilder().addQueryParameter("q", query).addQueryParameter("count", n.toString()).build())
                .header("X-Subscription-Token", secret.key).header("Accept", "application/json")
            WebService.FIRECRAWL -> post(endpointOf(service).trimEnd('/') + "/search",
                JSONObject().put("query", query).put("limit", n).put("sources", JSONArray().put(JSONObject().put("type", "web")))).header("Authorization", "Bearer ${secret.key}")
            WebService.TINYFISH -> Request.Builder().url(endpointOf(service).toHttpUrl().newBuilder().addQueryParameter("query", query)
                .apply { if (language.isNotBlank()) addQueryParameter("language", language) }.build()).header("X-API-Key", secret.key)
            WebService.BRIGHT_DATA -> {
                val google = "https://www.google.com/search".toHttpUrl().newBuilder().addQueryParameter("q", query).addQueryParameter("num", n.toString())
                    .apply { if (language.isNotBlank()) addQueryParameter("hl", language) }.addQueryParameter("brd_json", "1").build().toString()
                post(endpointOf(service), JSONObject().put("zone", secret.zone).put("url", google).put("format", "raw")).header("Authorization", "Bearer ${secret.key}")
            }
            WebService.NETNUT -> Request.Builder().url(endpointOf(service).toHttpUrl().newBuilder().addQueryParameter("q", query).addQueryParameter("num", n.toString())
                .apply { if (language.isNotBlank()) addQueryParameter("hl", language) }.build()).header("Authorization", BasicAuth.basic(secret.user, secret.key))
            WebService.DUCKDUCKGO, WebService.TABSTACK -> error("${service.label} does not search")
        }
        val body = call(service, request.build(), secret)
        // The SERP services were written from their docs and never met a live answer: NetNut documents its answer inside
        // «data», Bright Data's parsed preview lists «results» with a «type». Read every documented place; an answer with
        // none of them is an error naming the service, never a silent «nothing found» for every question.
        fun organic(o: JSONObject?): JSONArray? = o?.let {
            it.optJSONArray("organic") ?: it.optJSONArray("organic_results")
                ?: it.optJSONArray("results")?.let { all -> JSONArray((0 until all.length()).mapNotNull(all::optJSONObject).filter { r -> r.optString("type", "organic") == "organic" }) }
        }
        val items: JSONArray = when (service) {
            WebService.TAVILY, WebService.CUSTOM, WebService.TINYFISH -> body.optJSONArray("results")
            WebService.SERPER, WebService.BRIGHT_DATA, WebService.NETNUT -> organic(body) ?: organic(body.optJSONObject("data"))
            WebService.BRAVE -> body.optJSONObject("web")?.optJSONArray("results")
            WebService.FIRECRAWL -> body.optJSONObject("data")?.optJSONArray("web") ?: body.optJSONArray("data")
            else -> null
        } ?: throw ApiFailure(errorKind(502, ""), "${service.label}: the answer has no results in a known format (" +
            body.keys().asSequence().take(8).joinToString() + ")", 502, service.label)
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { o ->
            WebHit(
                title = o.optString("title"),
                url = o.optString("url").ifBlank { o.optString("link") },
                snippet = o.optString("content").ifBlank { o.optString("snippet").ifBlank { o.optString("description") } },
                date = o.optString("published_date").ifBlank { o.optString("date").ifBlank { o.optString("age") } },
            )
        }.filter { it.url.startsWith("http") }.take(n)
    }

    /** A page as Markdown through a reading service (Firecrawl, Tabstack, TinyFish). */
    suspend fun read(service: WebService, url: String, secret: WebSecret): WebPage {
        require(service.reads) { "${service.label} does not read pages" }
        require(secret.ready(service)) { missingKeyMessage(service) }
        val request = when (service) {
            WebService.FIRECRAWL -> post(endpointOf(service).trimEnd('/') + "/scrape",
                JSONObject().put("url", url).put("formats", JSONArray().put("markdown")).put("onlyMainContent", true)).header("Authorization", "Bearer ${secret.key}")
            WebService.TABSTACK -> post(endpointOf(service), JSONObject().put("url", url).put("metadata", true)).header("Authorization", "Bearer ${secret.key}")
            WebService.TINYFISH -> post(endpoints[service]?.let { it.trimEnd('/') + "/fetch" } ?: WebService.TINYFISH_FETCH,
                JSONObject().put("urls", JSONArray().put(url)).put("format", "markdown")).header("X-API-Key", secret.key)
            else -> error("${service.label} does not read pages")
        }
        val body = call(service, request.build(), secret)
        return when (service) {
            WebService.FIRECRAWL -> body.optJSONObject("data").let { d -> WebPage(url, d?.optJSONObject("metadata")?.optString("title").orEmpty(), d?.optString("markdown").orEmpty()) }
            WebService.TABSTACK -> WebPage(body.optString("url").ifBlank { url }, body.optJSONObject("metadata")?.optString("title").orEmpty(), body.optString("content"))
            WebService.TINYFISH -> {
                val r = body.optJSONArray("results")?.optJSONObject(0)
                if (r == null) {
                    val e = body.optJSONArray("errors")?.optJSONObject(0)
                    throw ApiFailure(errorKind(422, e?.toString().orEmpty()), "${service.label}: ${e?.optString("error") ?: "no content"}", 422, service.label)
                }
                WebPage(r.optString("final_url").ifBlank { url }, r.optString("title"), r.opt("text")?.toString().orEmpty())
            }
            else -> error("unreachable")
        }.also { if (it.text.isBlank()) throw ApiFailure(errorKind(422, ""), "${service.label}: the page came back empty", 422, service.label) }
    }

    private fun post(url: String, body: JSONObject) = Request.Builder().url(url).post(body.toString().toRequestBody(json)).header("Content-Type", "application/json")

    private suspend fun call(service: WebService, request: Request, secret: WebSecret): JSONObject = withContext(Dispatchers.IO) {
        require(request.url.isHttps) { "${service.label}: HTTPS only" }
        client.newCall(request).awaitResponse().use { res ->
            val raw = res.body?.byteStream()?.use { String(it.readBounded(8 * 1024 * 1024), Charsets.UTF_8) }.orEmpty()
            if (!res.isSuccessful) throw ApiFailure(errorKind(res.code, raw), redact("${service.label}: $raw", secret.redactions()).take(600), res.code, service.label)
            runCatching { JSONObject(raw) }.getOrElse { throw ApiFailure(errorKind(502, raw), "${service.label}: the answer is not JSON", 502, service.label) }
        }
    }

    companion object {
        /** Test hook: a service's endpoint replaced by the mock server's. Empty in the app. */
        @androidx.annotation.VisibleForTesting
        val endpoints = java.util.concurrent.ConcurrentHashMap<WebService, String>()

        fun missingKeyMessage(service: WebService) = when (service.auth) {
            WebService.Auth.KEY_AND_ZONE -> "Вибрано ${service.label}, але не додано ключ або зону. Налаштування → Веб-пошук."
            WebService.Auth.LOGIN -> "Вибрано ${service.label}, але не додано логін або пароль. Налаштування → Веб-пошук."
            else -> "Вибрано ${service.label}, але ключ не додано. Додайте ключ або виберіть DuckDuckGo (без ключа): Налаштування → Веб-пошук."
        }

        /** The secret of [service]: its own key, or the one shared «search» key it used before per-service keys. */
        fun secret(service: WebService, credentials: Credentials, settings: Map<String, String>): WebSecret {
            val own = credentials.get(service.secretId)
            val key = own.ifBlank { if (WebService.legacyKey(service)) credentials.get("search") else "" }
            return WebSecret(key = key, zone = settings[WebService.ZONE_KEY]?.takeIf { it.isNotBlank() } ?: WebService.DEFAULT_ZONE,
                user = settings[WebService.NETNUT_USER_KEY].orEmpty())
        }

        /** The chosen search engine when it cannot run (no key), or null: search works. */
        fun missingSearchSecret(settings: Map<String, String>, credentials: Credentials): WebService? =
            WebService.search(settings["searchBackend"]).takeUnless { secret(it, credentials, settings).ready(it) }
    }
}

data class WebPage(val url: String, val title: String, val text: String)
