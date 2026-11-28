package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.agent.AgentDatasets
import dev.flak.ai.domain.agent.InvestigationGraph
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AGT-06, block B of docs/AGENT_AUDIT_2026-10-19.md: what an investigation found — entities, sources, links — is recorded in
 * the chat's own database and read back from it, not kept in the chat's text and remembered.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InvestigationGraphTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val datasets = AgentDatasets(context)
    private val graph = InvestigationGraph(datasets)

    @After fun tearDown() { AgentDatasets.prune(context, emptySet()) }

    private fun entity(type: String, name: String, vararg attrs: Pair<String, String>, source: String? = null, aliases: List<String> = emptyList()) =
        JSONObject().put("type", type).put("name", name).put("attributes", JSONObject().apply { attrs.forEach { (k, v) -> put(k, v) } })
            .put("aliases", JSONArray(aliases)).apply { source?.let { put("source", it).put("quote", "words of $it") } }

    private fun link(from: String, to: String, relation: String, source: String? = null, confidence: String? = null) =
        JSONObject().put("from", from).put("to", to).put("relation", relation).apply { source?.let { put("source", it) }; confidence?.let { put("confidence", it) } }

    private fun note(chat: String, entities: List<JSONObject> = emptyList(), links: List<JSONObject> = emptyList(), sources: List<JSONObject> = emptyList()) = runBlocking {
        graph.note(chat, JSONObject().put("entities", JSONArray(entities)).put("links", JSONArray(links)).put("sources", JSONArray(sources)))
    }

    @Test fun theSameEntityNotedAgainIsOneRowWithItsAttributesMerged() {
        note("chat-g", listOf(entity("person", "Іван Петренко", "role" to "director", source = "https://a.example/1")))
        val second = note("chat-g", listOf(entity("Person", "іван петренко", "born" to "1980", aliases = listOf("I. Petrenko"))))
        assertEquals("no new entity: same type and name, any case", 0, second.getInt("new_entities"))
        val view = runBlocking { graph.graph("chat-g", "Іван Петренко") }
        val e = view.getJSONArray("entities").getJSONObject(0)
        val attributes = JSONObject(e.getString("attributes"))
        assertEquals("director", attributes.getString("role"))
        assertEquals("1980", attributes.getString("born"))
        assertTrue(e.getString("aliases").contains("I. Petrenko"))
        assertEquals("https://a.example/1", view.getJSONArray("sources_of_entity").getJSONObject(0).getString("url"))
        // Another type is another entity: an account named like the person.
        assertEquals(1, note("chat-g", listOf(entity("account", "Іван Петренко"))).getInt("new_entities"))
    }

    @Test fun linksFindTheirEndsByNameAliasOrTypeAndCreateTheMissingOne() {
        note("chat-g", listOf(entity("person", "Character 8 Коваль", aliases = listOf("olena_k")), entity("organization", "ТОВ Ромашка")))
        val r = note("chat-g", links = listOf(
            link("Character 8 Коваль", "organization:ТОВ Ромашка", "works_at", "https://registry.example/42", "confirmed"),
            link("olena_k", "olena.example.com", "owns_domain", confidence = "maybe"),
        ))
        assertEquals(2, r.getInt("new_links"))
        assertEquals("the domain was not noted: created as «other»", 3L, r.getJSONObject("totals").getLong("entities"))
        val view = runBlocking { graph.graph("chat-g", "Character 8 Коваль") }
        val links = view.getJSONArray("links")
        assertEquals(2, links.length())
        val work = (0 until links.length()).map { links.getJSONObject(it) }.single { it.getString("relation") == "works_at" }
        assertEquals("ТОВ Ромашка", work.getString("to"))
        assertEquals("confirmed", work.getString("confidence"))
        assertEquals("https://registry.example/42", work.getString("source"))
        val other = (0 until links.length()).map { links.getJSONObject(it) }.single { it.getString("relation") == "owns_domain" }
        assertEquals("an unknown confidence is unverified", "unverified", other.getString("confidence"))
        // The same link from the same source is not noted twice.
        assertEquals(0, note("chat-g", links = listOf(link("Character 8 Коваль", "ТОВ Ромашка", "works_at", "https://registry.example/42"))).getInt("new_links"))
    }

    @Test fun theNeighbourhoodReachesTwoStepsAndTheOverviewCountsByType() {
        note("chat-g", links = listOf(link("person:A", "organization:B", "works_at"), link("organization:B", "person:C", "owned_by"), link("person:C", "domain:d.example", "owns")))
        val one = runBlocking { graph.graph("chat-g", "A", depth = 1) }
        assertEquals(1, one.getJSONArray("links").length())
        val two = runBlocking { graph.graph("chat-g", "A", depth = 2) }
        assertEquals("A–B and B–C", 2, two.getJSONArray("links").length())
        val overview = runBlocking { graph.graph("chat-g") }
        assertEquals(4L, overview.getJSONObject("totals").getLong("entities"))
        val byType = overview.getJSONArray("by_type")
        assertEquals("person", byType.getJSONObject(0).getString("type"))
        assertEquals("B is the most connected", "B", overview.getJSONArray("most_connected").getJSONObject(0).getString("name"))
        assertTrue(runBlocking { graph.graph("chat-g", "Nobody") }.has("error"))
    }

    @Test fun theRecordIsReadableBySqlAndAnswersStayShort() {
        note("chat-g", (1..150).map { entity("account", "user_$it", source = "https://social.example/$it") })
        note("chat-g", links = (1..150).map { link("person:Hub", "account:user_$it", "follows") })
        val sql = runBlocking { datasets.query("chat-g", "SELECT type, COUNT(*) FROM _osint_entities GROUP BY type ORDER BY type") }
        assertEquals("account", sql.getJSONArray("rows").getJSONArray(0).getString(0))
        val view = runBlocking { graph.graph("chat-g", "Hub") }
        assertTrue("under the cap: ${view.toString().length}", view.toString().length <= InvestigationGraph.MAX_CHARS)
        assertTrue(view.optBoolean("links_cut") || view.optBoolean("entities_cut"))
        // A dataset of the same name never replaces the record: a leading underscore is not kept.
        runBlocking { datasets.import("chat-g", "_osint_entities", dev.flak.ai.domain.agent.DatasetParser.rows("x.csv", "a\n1\n".toByteArray())) }
        assertEquals(151L, runBlocking { graph.graph("chat-g") }.getJSONObject("totals").getLong("entities"))
    }

    @Test fun theExportCarriesJsonAndCsvAndTheRecordGoesWithTheChat() {
        assertTrue("nothing noted: nothing exported", runBlocking { graph.export("chat-g", context.cacheDir.resolve("g0")) }.isEmpty())
        note("chat-g", listOf(entity("person", "Марія, \"Кравець\"", source = "https://news.example/a")), links = listOf(link("Марія, \"Кравець\"", "place:London", "lives_in")),
            sources = listOf(JSONObject().put("url", "https://news.example/a").put("title", "Стаття")))
        val files = runBlocking { graph.export("chat-g", context.cacheDir.resolve("g1")) }.toMap()
        assertEquals(setOf("graph/graph.json", "graph/entities.csv", "graph/links.csv", "graph/sources.csv"), files.keys)
        val json = JSONObject(files.getValue("graph/graph.json").readText())
        assertEquals(2, json.getJSONArray("entities").length())
        assertEquals("London", json.getJSONArray("links").getJSONObject(0).getString("to_name"))
        assertTrue("a comma and quotes are quoted in CSV", files.getValue("graph/entities.csv").readText().contains("\"Марія, \"\"Кравець\"\"\""))
        assertTrue(files.getValue("graph/sources.csv").readText().contains("Стаття"))
        datasets.forget("chat-g")
        assertEquals(0, runBlocking { graph.graph("chat-g") }.getInt("entities"))
        assertFalse("another chat never sees it", runBlocking { graph.graph("chat-other") }.has("totals"))
    }
}
