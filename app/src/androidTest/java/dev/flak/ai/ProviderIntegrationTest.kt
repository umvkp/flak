package dev.flak.ai

import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import dev.flak.ai.data.Credentials
import dev.flak.ai.domain.*
import dev.flak.ai.network.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class ProviderIntegrationTest {
    private val vault = Credentials(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun fixture(respond: (Request) -> Pair<Int, String>): ProviderClient {
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val response = respond(chain.request())
                    Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(response.first)
                        .message("fixture")
                        .body(response.second.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                .build()
        return ProviderClient(vault, http)
    }

    @Test
    fun streamingPreservesPromptAndRedactsCredentials() = runBlocking {
        val p =
            ProviderEntity(id = "network-test", name = "Test", baseUrl = "https://test.invalid/v1")
        val key = "secret-${uid()}"
        vault.put(p.id, key)
        val exact = "  literal prompt\nwith whitespace  "
        val client = fixture { request ->
            assertEquals("Bearer $key", request.header("Authorization"))
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            assertEquals(
                exact,
                JSONObject(buffer.readUtf8())
                    .getJSONArray("messages")
                    .getJSONObject(0)
                    .getString("content"),
            )
            200 to
                "data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\" world\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        }
        val result =
            client.stream(p, "fixture", turnsJson(listOf(Turn("user", exact)), false)).toList()
        assertEquals(
            "Hello world",
            result.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value },
        )
        assertEquals(StreamEvent.Done, result.last())
        assertFalse(client.inspections.value.toString().contains(key))
    }

    @Test
    fun providerErrorIncludesDetailsWithoutEchoedSecret() = runBlocking {
        val p =
            ProviderEntity(id = "error-test", name = "Test", baseUrl = "https://test.invalid/v1")
        val key = "secret-${uid()}"
        vault.put(p.id, key)
        val client = fixture { 401 to "{\"error\":{\"message\":\"invalid $key\"}}" }
        try {
            client.stream(p, "fixture", JSONArray()).toList()
            fail("Expected error")
        } catch (e: ApiFailure) {
            assertEquals("Unauthorized", e.kind)
            assertEquals(401, e.status)
            assertFalse(e.details.contains(key))
            assertTrue(e.raw.contains("invalid"))
        }
    }

    @Test
    fun anthropicToolCallIsReassembled() = runBlocking {
        val p =
            ProviderEntity(
                name = "Claude fixture",
                baseUrl = "https://test.invalid/v1",
                protocol = "ANTHROPIC",
                chatPath = "messages",
            )
        val client = fixture {
            200 to
                """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call-1","name":"calculator"}}

data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"a\":1,"}}

data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"b\":2}"}}

data: {"type":"message_stop"}

"""
        }
        val result =
            client.stream(p, "fixture", turnsJson(listOf(Turn("user", "calculate")), true)).toList()
        val call = result.filterIsInstance<StreamEvent.Tool>().single().call
        assertEquals("calculator", call.name)
        assertEquals(2, JSONObject(call.arguments).getInt("b"))
    }

    @Test
    fun dynamicCatalogCombinesTextAndImageMetadata() = runBlocking {
        val client = fixture { r ->
            200 to
                when (r.url.encodedPath) {
                    "/api/v1/key" -> "{\"data\":{}}"
                    "/api/v1/images/models" ->
                        """{"data":[{"id":"image-fixture","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},"supported_parameters":{"seed":{"type":"boolean"}}}]}"""
                    else -> """{"data":[{"id":"text-fixture","supported_parameters":["tools"]}]}"""
                }
        }
        val models =
            client.models(
                ProviderEntity(name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1")
            )
        assertEquals(2, models.size)
        assertTrue(models.single { it.id == "image-fixture" }.capabilities.images)
        assertTrue(models.single { it.id == "text-fixture" }.capabilities.tools)
    }

    @Test
    fun imageRequestUsesDedicatedApiAndReferenceSchema() = runBlocking {
        val client = fixture { r ->
            assertEquals("/api/v1/images", r.url.encodedPath)
            val buffer = Buffer()
            r.body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            assertEquals("keep this prompt", body.getString("prompt"))
            assertEquals(
                "data:image/png;base64,AA==",
                body
                    .getJSONArray("input_references")
                    .getJSONObject(0)
                    .getJSONObject("image_url")
                    .getString("url"),
            )
            200 to "{\"data\":[{\"b64_json\":\"AA==\",\"media_type\":\"image/png\"}]}"
        }
        val image = ModelInfo.parse("""{"id":"fixture","_api":"images","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]}}""")
        val response =
            client.generateImages(
                ProviderEntity(
                    name = "OpenRouter",
                    baseUrl = "https://openrouter.ai/api/v1",
                    imagePath = "images",
                ),
                ImageRequest(image, "keep this prompt", listOf("data:image/png;base64,AA==")),
            )
        assertEquals("image/png" to "data:image/png;base64,AA==", response.images.single())
    }
}
