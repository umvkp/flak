package dev.flak.ai

import dev.flak.ai.domain.connectors.GoogleApiClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleSheetsApiTest {
    private fun test(block: suspend (MockWebServer, GoogleApiClient) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            block(server, GoogleApiClient(OkHttpClient(), { "test-token" }, server.url("/v4/spreadsheets").toString()))
        }
    }
    @Test fun createUsesSinglePostAndReturnsActualId() = test { server, api ->
        server.enqueue(MockResponse().setBody("""{"spreadsheetId":"real-id","spreadsheetUrl":"https://example.test/sheet"}"""))
        assertEquals("real-id", api.createSpreadsheet("Budget").getOrThrow().getString("spreadsheetId"))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("Budget", JSONObject(request.body.readUtf8()).getJSONObject("properties").getString("title"))
        assertEquals(1, server.requestCount)
    }
    @Test fun createAndAppendNeverRetryServiceFailure() = test { server, api ->
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(api.createSpreadsheet("Budget").isFailure)
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(api.writeRows("abc", "Sheet 1!A1", listOf(listOf("=1+1")), true).isFailure)
        assertEquals(2, server.requestCount)
    }
    @Test fun deterministicUpdateRetriesAndUsesRawText() = test { server, api ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""{"updatedCells":1}"""))
        assertEquals(1, api.writeRows("abc", "Sheet 1!A1", listOf(listOf("=1+1"))).getOrThrow().getInt("updatedCells"))
        val first = server.takeRequest(); val second = server.takeRequest()
        assertEquals("PUT", first.method)
        assertTrue(first.path!!.contains("valueInputOption=RAW"))
        assertEquals(first.body.readUtf8(), second.body.readUtf8())
    }
    @Test fun unauthorizedAndInvalidWritesDoNotRetry() = test { server, api ->
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(api.writeRows("abc", "A1", listOf(listOf("x"))).isFailure)
        assertTrue(api.writeRows("../bad", "A1", listOf(listOf("x"))).isFailure)
        assertEquals(1, server.requestCount)
    }

    @Test fun readDocExtractsParagraphRunsAndTableCells() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleApiClient(
                OkHttpClient(), { "test-token" }, server.url("/v4/spreadsheets").toString(),
                server.url("/v1/documents").toString(),
            )
            server.enqueue(MockResponse().setBody("""{"body":{"content":[
              {"paragraph":{"elements":[{"textRun":{"content":"Hello "}},{"textRun":{"content":"world\n"}}]}},
              {"table":{"tableRows":[{"tableCells":[
                {"content":[{"paragraph":{"elements":[{"textRun":{"content":"A\n"}}]}}]},
                {"content":[{"paragraph":{"elements":[{"textRun":{"content":"B\n"}}]}}]}
              ]}]}},
              {"paragraph":{"elements":[{"textRun":{"content":"Done\n"}}]}}
            ]}}"""))
            assertEquals("Hello world\nA\tB\nDone\n", api.readDoc("doc_123").getOrThrow())
            val request = server.takeRequest()
            assertEquals("/v1/documents/doc_123", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
        }
    }
}
