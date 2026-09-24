package dev.flak.ai.domain.research

import dev.flak.ai.data.Credentials
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Preferences
import dev.flak.ai.domain.DuckDuckGoBackend
import dev.flak.ai.domain.Retriever
import dev.flak.ai.domain.WebSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Normalized search result from any backend. Snippets are for discovery only. */
data class SearchHit(
    val title: String,
    val url: String,
    val snippet: String,
    val publishedAt: Long? = null,
    val rank: Int = 0,
    /** Inline full text for non-web sources (project files); web hits are fetched instead. */
    val content: String? = null,
    val origin: String = "WEB",
)

interface ResearchSearchProvider {
    val name: String

    suspend fun search(query: String, limit: Int): List<SearchHit>
}

/** Name of the built-in, no-API-key search backend (see [DuckDuckGoBackend]). Default for new users. */
const val SEARCH_BACKEND_DUCKDUCKGO = "DuckDuckGo"

/**
 * The backend a search runs on: DuckDuckGo (no key) unless the user explicitly chose an API backend
 * (Tavily/Brave/Serper/custom). An explicitly chosen API backend is honoured — without its key that
 * is a configuration error to show, never a silent switch. The one rule every search path and every
 * screen uses.
 */
fun effectiveSearchBackend(selected: String?): String = if (selected.isNullOrBlank()) SEARCH_BACKEND_DUCKDUCKGO else selected

/** The explicitly chosen API backend that has no key (search cannot run until it is fixed), or null. */
fun keylessApiBackend(selected: String?, hasKey: Boolean): String? =
    effectiveSearchBackend(selected).takeIf { it != SEARCH_BACKEND_DUCKDUCKGO && !hasKey }

/** Configuration error text for [keylessApiBackend]. */
fun keylessBackendMessage(name: String) = "Вибрано пошук $name, але ключ не додано. Додайте ключ або виберіть DuckDuckGo (без ключа) у Налаштування → Дослідження."

/**
 * The configured web search: DuckDuckGo's built-in HTML search needs no API key and is the
 * default; Tavily/Brave/Serper (or a compatible custom endpoint) remain available for users who
 * configure a key, unchanged from before.
 */
class WebSearchProvider(private val prefs: Preferences, private val credentials: Credentials) : ResearchSearchProvider {
    override var name: String = "web"
        private set

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val settings = prefs.values.first()
        val backend = effectiveSearchBackend(settings["searchBackend"])
        name = backend
        val hits: List<JSONObject> =
            if (backend == SEARCH_BACKEND_DUCKDUCKGO) DuckDuckGoBackend().search(query, limit)
            else {
                val key = withContext(Dispatchers.IO) { credentials.get("search") }
                require(key.isNotBlank()) { keylessBackendMessage(backend) }
                WebSearch(settings["searchEndpoint"] ?: "https://api.tavily.com/search", key, backend).search(query, limit)
            }
        return hits.mapIndexed { i, o: JSONObject ->
            SearchHit(o.optString("title"), o.optString("url"), o.optString("snippet"), DateExtractor.parse(o.optString("published_date").ifBlank { o.optString("date").ifBlank { o.optString("age") } }), i)
        }
    }
}

/**
 * Local knowledge of ONE project (only when the user selected "Project files"). Nothing from
 * these files is sent to the web search provider.
 */
class ProjectFilesProvider(private val dao: LumaDao, private val retriever: Retriever, private val projectId: String) : ResearchSearchProvider {
    override val name = "project"

    override suspend fun search(query: String, limit: Int): List<SearchHit> =
        retriever.retrieve(query, projectId, limit).mapIndexed { i, d ->
            SearchHit(d.source.ifBlank { d.name }, "project://$projectId/${d.id}", d.text.take(300), null, i, content = d.text, origin = "PROJECT_FILE")
        }
}
