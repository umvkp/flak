package dev.flak.ai

import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.connectors.GoogleApiClient
import dev.flak.ai.domain.connectors.GoogleConnectorConfig
import dev.flak.ai.domain.connectors.GoogleSheetsTools
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The Google tool layer agents call: scopes, confirmation, write cache, limits and read tools. */
class GoogleSheetsToolsTest {
    private val all = setOf(GoogleConnectorConfig.SHEETS_WRITE, GoogleSheetsTools.DRIVE_READ, GoogleSheetsTools.DOCS_READ)

    private fun test(granted: Set<String> = all, confirm: Boolean = true, block: suspend (MockWebServer, GoogleSheetsTools, MutableList<String>) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleApiClient(OkHttpClient(), { "test-token" }, server.url("/v4/spreadsheets").toString(),
                server.url("/v1/documents").toString(), server.url("/drive/v3/files").toString())
            val previews = mutableListOf<String>()
            block(server, GoogleSheetsTools({ it in granted }, api, { _, preview -> previews += preview; confirm }), previews)
        }
    }

    private fun call(name: String, args: JSONObject, id: String = "c1") = ToolCall(id, name, args.toString())

    @Test fun specsFollowTheGrantedScopes() = test(granted = setOf(GoogleSheetsTools.DRIVE_READ)) { _, tools, _ ->
        assertEquals(listOf("google_drive_search"), tools.specs().map { it.name })
    }

    @Test fun noGrantNoTools() = test(granted = emptySet()) { _, tools, _ ->
        assertTrue(tools.specs().isEmpty())
    }

    @Test fun aDeclinedWriteSendsNothing() = test(confirm = false) { server, tools, previews ->
        val result = JSONObject(tools.run(call("google_sheets_create", JSONObject().put("title", "Budget")), JSONObject().put("title", "Budget")))
        assertEquals("cancelled", result.getString("status"))
        assertEquals(1, previews.size)
        assertEquals(0, server.requestCount)
    }

    @Test fun theSameCreateCallIsNeverRepeated() = test { server, tools, previews ->
        server.enqueue(MockResponse().setBody("""{"spreadsheetId":"real-id","spreadsheetUrl":"https://example.test/s"}"""))
        val args = JSONObject().put("title", "Budget")
        val first = tools.run(call("google_sheets_create", args), args)
        val again = tools.run(call("google_sheets_create", args), args)
        assertEquals(first, again)
        assertEquals("real-id", JSONObject(first).getString("spreadsheetId"))
        assertEquals(1, server.requestCount)
        assertEquals(1, previews.size)
    }

    @Test fun aWriteWithoutTheSheetsScopeFails() = test(granted = setOf(GoogleSheetsTools.DOCS_READ)) { server, tools, _ ->
        val args = JSONObject().put("spreadsheet_id", "abc").put("range", "A1").put("mode", "update").put("values", JSONArray().put(JSONArray().put("x")))
        assertTrue(runCatching { tools.run(call("google_sheets_write", args), args) }.isFailure)
        assertEquals(0, server.requestCount)
    }

    @Test fun rowsOverTheLimitAreRejected() = test { _, tools, _ ->
        val rows = JSONArray().apply { repeat(1001) { put(JSONArray().put("x")) } }
        assertTrue(runCatching { tools.parseRows(rows) }.isFailure)
        assertEquals(listOf(listOf("a", "b")), tools.parseRows(JSONArray().put(JSONArray().put("a").put("b"))))
    }

    @Test fun driveSearchEscapesTheNameAndNeedsNoConfirmation() = test { server, tools, previews ->
        server.enqueue(MockResponse().setBody("""{"files":[{"id":"d1","name":"John's plan","mimeType":"application/vnd.google-apps.document","webViewLink":"https://docs.google.com/d1"}]}"""))
        val args = JSONObject().put("name", "John's").put("type", "docs")
        val result = JSONObject(tools.run(call("google_drive_search", args), args))
        assertEquals("d1", result.getJSONArray("files").getJSONObject(0).getString("id"))
        val q = server.takeRequest().requestUrl!!.queryParameter("q")!!
        assertTrue(q, q.contains("name contains 'John\\'s'"))
        assertTrue(q, q.contains("mimeType = 'application/vnd.google-apps.document'"))
        assertTrue(previews.isEmpty())
    }

    @Test fun docsReadReturnsTextAndMarksATruncatedDocument() = test { server, tools, _ ->
        val long = "a".repeat(GoogleSheetsTools.MAX_DOC_CHARS + 10)
        val run = JSONObject().put("textRun", JSONObject().put("content", long))
        val paragraph = JSONObject().put("paragraph", JSONObject().put("elements", JSONArray().put(run)))
        val doc = JSONObject().put("body", JSONObject().put("content", JSONArray().put(paragraph)))
        server.enqueue(MockResponse().setBody(doc.toString()))
        val args = JSONObject().put("document_id", "doc_1")
        val result = JSONObject(tools.run(call("google_docs_read", args), args))
        assertTrue(result.getBoolean("truncated"))
        assertEquals(GoogleSheetsTools.MAX_DOC_CHARS, result.getString("text").length)
        assertTrue(server.takeRequest().path!!.endsWith("/v1/documents/doc_1"))
    }

    @Test fun sheetsReadWithoutARangeReadsTheFirstSheet() = test { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"sheets":[{"properties":{"title":"Q1 '26"}},{"properties":{"title":"Q2"}}]}"""))
        server.enqueue(MockResponse().setBody("""{"values":[["Name","Sum"],["Rent","500"]]}"""))
        val args = JSONObject().put("spreadsheet_id", "sheet_1")
        val result = JSONObject(tools.run(call("google_sheets_read", args), args))
        assertEquals(listOf("Q1 '26", "Q2"), (0 until 2).map { result.getJSONArray("sheets").getString(it) })
        assertEquals("Rent", result.getJSONArray("values").getJSONArray(1).getString(0))
        server.takeRequest()
        val values = server.takeRequest().requestUrl!!
        assertEquals(listOf("v4", "spreadsheets", "sheet_1", "values", "'Q1 ''26'"), values.pathSegments)
    }

    @Test fun anInvalidIdNeverReachesTheNetwork() = test { server, tools, _ ->
        val args = JSONObject().put("spreadsheet_id", "../etc").put("range", "A1")
        assertTrue(runCatching { tools.run(call("google_sheets_read", args), args) }.isFailure)
        assertEquals(0, server.requestCount)
    }
}
