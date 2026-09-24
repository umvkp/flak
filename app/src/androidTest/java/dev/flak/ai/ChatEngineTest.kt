package dev.flak.ai

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import dev.flak.ai.data.Credentials
import dev.flak.ai.domain.*
import dev.flak.ai.network.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun runChat(imageOnly: Boolean) {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        val dao = db.dao()
        val prefs = Preferences(context)
        val credentials = Credentials(context)
        var calls = 0
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val buffer = Buffer()
                    chain.request().body!!.writeTo(buffer)
                    val body = JSONObject(buffer.readUtf8())
                    calls++
                    val result =
                        if (imageOnly) {
                            val content =
                                body
                                    .getJSONArray("messages")
                                    .getJSONObject(0)
                                    .getJSONArray("content")
                            assertEquals("image_url", content.getJSONObject(1).getString("type"))
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Image received\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        } else if (calls == 1) {
                            assertTrue(body.getJSONArray("tools").length() > 0)
                            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"calc\",\"function\":{\"name\":\"calculator\",\"arguments\":\"{\\\"a\\\":2,\\\"b\\\":3,\\\"operation\\\":\\\"add\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n"
                        } else {
                            val messages = body.getJSONArray("messages")
                            val tool = messages.getJSONObject(messages.length() - 1)
                            assertEquals("tool", tool.getString("role"))
                            assertTrue(tool.getString("content").contains("5"))
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Result: 5\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("test fixture")
                        .body(result.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                .build()
        val engine =
            ChatEngine(
                dao,
                ProviderClient(credentials, http),
                LocalTools(dao, prefs, credentials),
                prefs,
            )
        val agent =
            Agent(
                name = "Calculator",
                instruction = "Use the calculator for arithmetic.",
                tools = "calculator",
            )
        if (!imageOnly) dao.save(agent)
        val c = Conversation(agentId = if (imageOnly) null else agent.id)
        dao.save(c)
        dao.save(
            Message(
                conversationId = c.id,
                role = "user",
                text = if (imageOnly) "" else "2 + 3?",
                images = if (imageOnly) "[\"data:image/png;base64,aGVsbG8=\"]" else "[]",
            )
        )
        val p = ProviderEntity(name = "Test", baseUrl = "https://fixture.invalid/v1")
        val model =
            ModelEntity(
                p.id,
                "fixture",
                "fixture",
                """{"id":"fixture","supported_parameters":["tools"],"architecture":{"input_modalities":["text","image"],"output_modalities":["text"]}}""",
            )
        engine.generate(c, p, model, "{}", ContextStrategy.FULL, 40)
        try {
            val answer =
                withTimeout(10000) {
                    var completed: Message? = null
                    while (completed == null) {
                        delay(20)
                        completed =
                            dao.history(c.id).lastOrNull {
                                it.role == "assistant" &&
                                    it.status in listOf("Completed", "Failed", "Cancelled")
                            }
                    }
                    completed
                }
            assertEquals(answer.diagnostics, "Completed", answer.status)
            assertEquals(if (imageOnly) "Image received" else "Result: 5", answer.text)
            assertEquals(if (imageOnly) 1 else 2, calls)
            if (!imageOnly)
                assertTrue(
                    dao.history(c.id).any { it.role == "tool" && it.text.contains("calculator") }
                )
        } finally {
            engine.cancelAndJoin(c.id)
            db.close()
        }
    }

    @Test fun imageOnlyMessageReachesProvider() = runBlocking { runChat(true) }

    @Test fun agentExecutesToolAndPersistsFinalAnswer() = runBlocking { runChat(false) }
}
