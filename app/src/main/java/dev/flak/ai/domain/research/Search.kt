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

/** The chosen engine that cannot run without its secret (its own key, a zone or a login), or null. */
fun keylessApiBackend(settings: Map<String, String>, credentials: Credentials): String? =
    dev.flak.ai.domain.web.WebServices.missingSearchSecret(settings, credentials)?.id

/** Configuration error text for [keylessApiBackend]. */
fun keylessBackendMessage(name: String) = dev.flak.ai.domain.web.WebServices.missingKeyMessage(dev.flak.ai.domain.web.WebService.search(name))

/**
 * The configured web search: DuckDuckGo's built-in HTML search needs no API key and is the
 * default; Tavily/Brave/Serper (or a compatible custom endpoint) remain available for users who
 * configure a key, unchanged from before.
 */
class WebSearchProvider(
    private val prefs: Preferences,
    private val credentials: Credentials,
    private val http: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder().dns(dev.flak.ai.network.Ssrf.guardedDns()).build(),
) : ResearchSearchProvider {
    override var name: String = "web"
        private set

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val settings = prefs.values.first()
        val service = dev.flak.ai.domain.web.WebService.search(settings["searchBackend"])
        name = service.id
        val secret = withContext(Dispatchers.IO) { dev.flak.ai.domain.web.WebServices.secret(service, credentials, settings) }
        return dev.flak.ai.domain.web.WebServices(http).search(service, query, limit, secret, settings["searchEndpoint"].orEmpty()).mapIndexed { i, h ->
            SearchHit(h.title, h.url, h.snippet, DateExtractor.parse(h.date), i)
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
