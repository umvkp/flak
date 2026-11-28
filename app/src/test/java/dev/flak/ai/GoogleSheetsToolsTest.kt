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

    // Drive read also loads a Drive file into the chat's tables (block D, the user, 2026-10-19).
    @Test fun specsFollowTheGrantedScopes() = test(granted = setOf(GoogleSheetsTools.DRIVE_READ)) { _, tools, _ ->
        assertEquals(listOf("google_drive_search", GoogleSheetsTools.DRIVE_IMPORT), tools.specs().map { it.name })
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

    // --- Block D (docs/AGENT_AUDIT_2026-10-19.md): Docs write, a Drive file or a Sheet as the chat's table ---

    private val withDocsWrite = setOf(GoogleConnectorConfig.SHEETS_WRITE, GoogleSheetsTools.DRIVE_READ, GoogleSheetsTools.DOCS_WRITE)

    @Test fun docsWriteToolsNeedTheWriteScopeAndReadingStaysWithTheOldOne() {
        test(granted = setOf(GoogleSheetsTools.DOCS_READ)) { _, tools, _ ->
            assertEquals(listOf("google_docs_read"), tools.specs().map { it.name })
        }
        test(granted = setOf(GoogleSheetsTools.DOCS_WRITE)) { _, tools, _ ->
            assertEquals(listOf("google_docs_read", "google_docs_create", "google_docs_append", "google_docs_replace"), tools.specs().map { it.name })
        }
    }

    @Test fun aNewDocIsCreatedOnceWithItsTextAfterConfirmation() = test(granted = withDocsWrite) { server, tools, previews ->
        server.enqueue(MockResponse().setBody("""{"documentId":"doc_9"}"""))
        server.enqueue(MockResponse().setBody("""{"replies":[{}]}"""))
        val args = JSONObject().put("title", "Звіт OSINT").put("text", "Висновки\nДжерела")
        val first = JSONObject(tools.run(call("google_docs_create", args), args))
        assertEquals("created_and_filled", first.getString("status"))
        assertEquals("https://docs.google.com/document/d/doc_9/edit", first.getString("url"))
        assertTrue("the preview shows the title and the text", previews.single().contains("Звіт OSINT") && previews.single().contains("Висновки"))
        server.takeRequest()
        val fill = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("Висновки\nДжерела", fill.getJSONArray("requests").getJSONObject(0).getJSONObject("insertText").getString("text"))
        // The same call again (a replayed step) creates nothing more.
        tools.run(call("google_docs_create", args), args)
        assertEquals(2, server.requestCount)
    }

    @Test fun aDeclinedDocChangeSendsNothing() = test(granted = withDocsWrite, confirm = false) { server, tools, _ ->
        val args = JSONObject().put("document_id", "doc_9").put("text", "ще")
        assertEquals("cancelled", JSONObject(tools.run(call("google_docs_append", args), args)).getString("status"))
        assertEquals(0, server.requestCount)
    }

    @Test fun appendGoesToTheEndAndReplaceTellsHowMany() = test(granted = withDocsWrite) { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"replies":[{}]}"""))
        val append = JSONObject().put("document_id", "doc_9").put("text", "\nДодаток")
        assertEquals("appended", JSONObject(tools.run(call("google_docs_append", append), append)).getString("status"))
        val sent = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("requests").getJSONObject(0).getJSONObject("insertText")
        assertTrue(sent.has("endOfSegmentLocation"))
        server.enqueue(MockResponse().setBody("""{"replies":[{"replaceAllText":{"occurrencesChanged":3}}]}"""))
        val replace = JSONObject().put("document_id", "doc_9").put("find", "ТОВ").put("replace", "ТзОВ")
        assertEquals(3, JSONObject(tools.run(call("google_docs_replace", replace, "c2"), replace)).getInt("occurrencesChanged"))
        assertTrue(server.takeRequest().path!!.endsWith("/v1/documents/doc_9:batchUpdate"))
    }

    @Test fun aDocChangeWithoutTheWriteScopeAsksToReconnect() = test(granted = setOf(GoogleSheetsTools.DOCS_READ)) { server, tools, _ ->
        val args = JSONObject().put("document_id", "doc_9").put("text", "x")
        val failure = runCatching { tools.run(call("google_docs_append", args), args) }.exceptionOrNull()
        assertTrue("${failure?.message}", failure?.message.orEmpty().contains("Reconnect"))
        assertEquals(0, server.requestCount)
    }

    @Test fun aDriveCsvBecomesRows() = test(granted = withDocsWrite) { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"id":"f1","name":"leaks.csv","mimeType":"text/csv"}"""))
        server.enqueue(MockResponse().setBody("email;domain\na@x.test;x.test\nb@y.test;y.test\n"))
        val (name, rows) = tools.tableFrom("f1", null)
        assertEquals("leaks.csv", name)
        assertEquals(listOf(listOf("email", "domain"), listOf("a@x.test", "x.test"), listOf("b@y.test", "y.test")), rows.asSequence().toList())
        server.takeRequest()
        assertEquals("media", server.takeRequest().requestUrl!!.queryParameter("alt"))
    }

    @Test fun aSheetTooBigToExportIsReadThroughTheSheetsApi() = test(granted = withDocsWrite) { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"id":"s1","name":"Реєстр","mimeType":"application/vnd.google-apps.spreadsheet"}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setBody("""{"sheets":[{"properties":{"title":"2026"}}]}"""))
        server.enqueue(MockResponse().setBody("""{"values":[["код","назва"],["007","ТОВ"]]}"""))
        val (name, rows) = tools.tableFrom("s1", "2026")
        assertEquals("2026", name)
        assertEquals(listOf("007", "ТОВ"), rows.asSequence().toList()[1])
    }

    @Test fun aGoogleDocIsNoTable() = test(granted = withDocsWrite) { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"id":"d1","name":"Нотатки","mimeType":"application/vnd.google-apps.document"}"""))
        val failure = runCatching { tools.tableFrom("d1", null) }.exceptionOrNull()
        assertTrue("${failure?.message}", failure?.message.orEmpty().contains("google_docs_read"))
    }

    @Test fun anInvalidIdNeverReachesTheNetwork() = test { server, tools, _ ->
        val args = JSONObject().put("spreadsheet_id", "../etc").put("range", "A1")
        assertTrue(runCatching { tools.run(call("google_sheets_read", args), args) }.isFailure)
        assertEquals(0, server.requestCount)
    }

    // GDOC-01…04 (the user, 2026-10-22: «Потрібно перевірити та довести до надійного робочого стану інтеграцію головного чату Flak із
    // Google Drive та Google Docs»). What the user pastes is a link, not an ID: «Invalid document ID» before any request.
    @Test fun aGoogleLinkIsReadAsItsFile() = test { server, tools, _ ->
        val paragraph = JSONObject().put("paragraph", JSONObject().put("elements", JSONArray().put(JSONObject().put("textRun", JSONObject().put("content", "Звіт\n")))))
        server.enqueue(MockResponse().setBody(JSONObject().put("body", JSONObject().put("content", JSONArray().put(paragraph))).toString()))
        val args = JSONObject().put("document_id", "https://docs.google.com/document/d/1AbC_def-XYZ123/edit?usp=sharing")
        assertEquals("Звіт\n", JSONObject(tools.run(call("google_docs_read", args), args)).getString("text"))
        assertTrue(server.takeRequest().path!!.endsWith("/v1/documents/1AbC_def-XYZ123"))
        server.enqueue(MockResponse().setBody("""{"values":[["a"]]}"""))
        val sheet = JSONObject().put("spreadsheet_id", "https://docs.google.com/spreadsheets/d/9Sheet_ID-x/edit#gid=0").put("range", "A1:B2")
        tools.run(call("google_sheets_read", sheet), sheet)
        assertTrue(server.takeRequest().path!!.contains("/v4/spreadsheets/9Sheet_ID-x/values/"))
        assertEquals("9Sheet_ID-x", GoogleApiClient.fileId("https://drive.google.com/file/d/9Sheet_ID-x/view"))
        assertEquals("9Sheet_ID-x", GoogleApiClient.fileId("https://drive.google.com/open?id=9Sheet_ID-x"))
        assertEquals("plain_id", GoogleApiClient.fileId(" plain_id "))
    }

    // A long Doc is read in parts: the rest is never lost behind «truncated».
    @Test fun aLongDocIsReadInParts() = test { server, tools, _ ->
        val long = "a".repeat(GoogleSheetsTools.MAX_DOC_CHARS) + "b".repeat(10)
        val run = JSONObject().put("textRun", JSONObject().put("content", long))
        val doc = JSONObject().put("body", JSONObject().put("content", JSONArray().put(JSONObject().put("paragraph", JSONObject().put("elements", JSONArray().put(run)))))).toString()
        server.enqueue(MockResponse().setBody(doc)); server.enqueue(MockResponse().setBody(doc))
        val first = JSONObject(tools.run(call("google_docs_read", JSONObject().put("document_id", "doc_1")), JSONObject().put("document_id", "doc_1")))
        assertTrue(first.getBoolean("truncated"))
        assertEquals(GoogleSheetsTools.MAX_DOC_CHARS, first.getInt("next_offset"))
        val restArgs = JSONObject().put("document_id", "doc_1").put("offset", first.getInt("next_offset"))
        val rest = JSONObject(tools.run(call("google_docs_read", restArgs), restArgs))
        assertEquals("b".repeat(10), rest.getString("text"))
        assertFalse(rest.getBoolean("truncated"))
        assertFalse(rest.has("next_offset"))
    }

    // An error says what happened and what to do, never only «Google API HTTP 403».
    @Test fun aGoogleErrorSaysWhatToDo() = test { server, tools, _ ->
        val args = JSONObject().put("document_id", "doc_1")
        fun failure(code: Int): String {
            server.enqueue(MockResponse().setResponseCode(code).setBody("""{"error":{"message":"SECRET body"}}"""))
            return runCatching { runBlocking { tools.run(call("google_docs_read", args, "c$code"), args) } }.exceptionOrNull()?.message.orEmpty()
        }
        assertTrue(failure(401), failure(401).contains("Reconnect Google"))
        val denied = failure(403)
        assertTrue(denied, denied.contains("no access") && denied.contains("owner"))
        val missing = failure(404)
        assertTrue(missing, missing.contains("not found") && missing.contains("ID or link"))
        assertTrue(failure(429).contains("too many requests"))
        assertFalse("the response body is not the message", failure(500).contains("SECRET"))
    }

    // A search says when Drive has more than one page, newest first: never a silent cut at 30.
    @Test fun aDriveSearchSaysWhenThereAreMore() = test { server, tools, _ ->
        server.enqueue(MockResponse().setBody("""{"files":[{"id":"d1","name":"План","mimeType":"application/vnd.google-apps.document"},{"id":"d2","name":"План","mimeType":"application/vnd.google-apps.document"}],"nextPageToken":"t2"}"""))
        val args = JSONObject().put("name", "План")
        val result = JSONObject(tools.run(call("google_drive_search", args), args))
        assertTrue(result.getBoolean("more"))
        assertEquals("two files share a name: both are listed with their IDs", listOf("d1", "d2"), (0 until 2).map { result.getJSONArray("files").getJSONObject(it).getString("id") })
        assertEquals("modifiedTime desc", server.takeRequest().requestUrl!!.queryParameter("orderBy"))
    }

    // CONFIRM-01: turned off, a NEW Doc is created without its preview; a change to an existing one is still previewed.
    @Test fun aNewDocMayGoWithoutItsPreviewAndAChangeNever() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleApiClient(OkHttpClient(), { "test-token" }, server.url("/v4/spreadsheets").toString(), server.url("/v1/documents").toString(), server.url("/drive/v3/files").toString())
            val previews = mutableListOf<String>()
            val tools = GoogleSheetsTools({ true }, api, { _, preview -> previews += preview; true }, confirmNew = { false })
            server.enqueue(MockResponse().setBody("""{"documentId":"new-doc"}"""))
            val create = JSONObject().put("title", "Звіт")
            assertEquals("created", JSONObject(tools.run(call("google_docs_create", create), create)).getString("status"))
            assertTrue("no preview for a new file", previews.isEmpty())
            server.enqueue(MockResponse().setBody("""{"replies":[]}"""))
            val append = JSONObject().put("document_id", "new-doc").put("text", "Ще рядок")
            tools.run(call("google_docs_append", append, "c2"), append)
            assertEquals("a change to an existing one is previewed", 1, previews.size)
        }
    }
}
