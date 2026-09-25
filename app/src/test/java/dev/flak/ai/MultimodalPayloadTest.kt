package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "images arrive as a strange set of characters" bug class: attached images must reach every
 * provider as native image parts with their real format, in order, never as text.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MultimodalPayloadTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val media by lazy { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() } }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions") || r.path!!.endsWith("/messages")) TestServer.sse(Fixtures.chunk("Бачу три фото."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        runBlocking { Fixtures.seedProvider(dao, prefs) }
    }

    private fun image(name: String, w: Int, h: Int, format: android.graphics.Bitmap.CompressFormat = android.graphics.Bitmap.CompressFormat.PNG, color: Int = android.graphics.Color.RED): File {
        val config = if (format == android.graphics.Bitmap.CompressFormat.PNG) android.graphics.Bitmap.Config.ARGB_8888 else android.graphics.Bitmap.Config.RGB_565
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, config).apply { eraseColor(color) }
        return File(media, name).apply { outputStream().use { bitmap.compress(format, 90, it) } }
    }

    /** Provider as configured by the "Google Gemini" preset (OpenAI-compatible endpoint). */
    private fun gemini(): Pair<ProviderEntity, ModelEntity> = runBlocking {
        val p = ProviderEntity(id = "gm", name = "Google Gemini", baseUrl = TestServer.baseUrl())
        dao.save(p)
        val m = ModelEntity("gm", "gemini-2.5-flash", "Gemini 2.5 Flash", JSONObject().put("id", "models/gemini-2.5-flash").toString())
        dao.saveModels(listOf(m))
        p to m
    }

    private fun send(provider: ProviderEntity, model: ModelEntity, text: String, images: List<File>, conversation: Conversation = Conversation(), meta: String = "{}"): Pair<JSONObject?, Message> = runBlocking {
        dao.save(conversation)
        dao.save(Message(conversationId = conversation.id, role = "user", text = text, images = JSONArray(images.map { "image/png|${it.absolutePath}" }).toString(), meta = meta))
        val before = TestServer.requests.size
        withTimeout(20_000) {
            engine.generate(conversation, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val body = TestServer.requests.drop(before).firstOrNull { it.path!!.endsWith("/chat/completions") || it.path!!.endsWith("/messages") }?.body?.readUtf8()?.let(::JSONObject)
        body to dao.history(conversation.id).last { it.role == "assistant" }
    }

    private fun lastUserContent(body: JSONObject): JSONArray {
        val messages = body.getJSONArray("messages")
        val user = (0 until messages.length()).map { messages.getJSONObject(it) }.last { it.getString("role") == "user" }
        return user.getJSONArray("content")
    }

    private fun decode(dataUrl: String) = java.util.Base64.getDecoder().decode(dataUrl.substringAfter(','))

    @Test
    fun threePngsAndTextReachGeminiAsImageParts() {
        val (p, m) = gemini()
        val files = listOf(image("2812.png", 40, 30, color = android.graphics.Color.RED), image("2811.png", 50, 20, color = android.graphics.Color.GREEN), image("2813.png", 20, 60, color = android.graphics.Color.BLUE))
        val (body, answer) = send(p, m, "це ти", files)
        assertNotNull("request sent", body)
        val parts = lastUserContent(body!!)
        assertEquals(4, parts.length())
        // Order as composed: the three images, then the user's words.
        for (i in 0 until 3) {
            val part = parts.getJSONObject(i)
            assertEquals("image_url", part.getString("type"))
            val url = part.getJSONObject("image_url").getString("url")
            assertTrue(url.startsWith("data:image/png;base64,"))
            assertArrayEquals("image ${i + 1} bytes intact", files[i].readBytes(), decode(url))
        }
        assertEquals(JSONObject().put("type", "text").put("text", "це ти").toString(), parts.getJSONObject(3).toString())
        // No image bytes anywhere as text.
        for (i in 0 until body.getJSONArray("messages").length()) {
            val c = body.getJSONArray("messages").getJSONObject(i).opt("content")
            val texts = if (c is String) listOf(c) else (0 until (c as JSONArray).length()).map { c.getJSONObject(it) }.filter { it.optString("type") == "text" }.map { it.getString("text") }
            texts.forEach { t -> assertFalse("base64 in a text part", t.contains("iVBOR") || t.contains("base64,")) }
        }
        val request = JSONObject(answer.meta).getJSONObject("request")
        assertEquals(3, request.getInt("imageParts"))
        assertEquals("OPENAI_COMPATIBLE", request.getString("adapter"))
    }

    @Test
    fun tenImagesKeepTheirOrder() {
        val (p, m) = gemini()
        val files = (1..10).map { image("img$it.png", 10 + it, 10) }
        val (body, _) = send(p, m, "опиши", files)
        val parts = lastUserContent(body!!)
        assertEquals(11, parts.length())
        (0 until 10).forEach { i -> assertArrayEquals(files[i].readBytes(), decode(parts.getJSONObject(i).getJSONObject("image_url").getString("url"))) }
    }

    @Test
    fun misnamedWebpAndHugeImagesAreSentInTheirRealFormat() {
        val (p, m) = gemini()
        // A real 1×1 lossless WebP saved under a .png name (as some apps and downloads do).
        val webpAsPng = File(media, "fake.png").apply { writeBytes(java.util.Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==")) }
        val huge = image("huge.jpg", 3000, 1500, android.graphics.Bitmap.CompressFormat.JPEG)
        val (body, _) = send(p, m, "що це?", listOf(webpAsPng, huge))
        val parts = lastUserContent(body!!)
        // The file said PNG, the bytes are WebP: the provider is told the truth.
        assertTrue(parts.getJSONObject(0).getJSONObject("image_url").getString("url").startsWith("data:image/webp;base64,"))
        val big = decode(parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(big, 0, big.size, bounds)
        assertEquals("downscaled to the long side limit", 2048, maxOf(bounds.outWidth, bounds.outHeight))
    }

    @Test
    fun anthropicGetsNativeImageBlocks() {
        val p = runBlocking { ProviderEntity(id = "an", name = "Anthropic", baseUrl = TestServer.baseUrl(), protocol = "ANTHROPIC", chatPath = "messages").also { dao.save(it) } }
        val m = runBlocking { ModelEntity("an", "claude-sonnet-4-5", "Claude Sonnet 4.5", JSONObject().put("id", "claude-sonnet-4-5").toString()).also { dao.saveModels(listOf(it)) } }
        TestServer.handler = { r -> if (r.path!!.endsWith("/messages")) MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n") else MockResponse().setResponseCode(404) }
        val file = image("a.png", 12, 12)
        val (body, _) = send(p, m, "це ти", listOf(file))
        val parts = lastUserContent(body!!)
        assertEquals("image", parts.getJSONObject(0).getString("type"))
        val source = parts.getJSONObject(0).getJSONObject("source")
        assertEquals("base64", source.getString("type"))
        assertEquals("image/png", source.getString("media_type"))
        assertArrayEquals(file.readBytes(), java.util.Base64.getDecoder().decode(source.getString("data")))
        assertEquals("це ти", parts.getJSONObject(1).getString("text"))
    }

    @Test
    fun nonVisionModelNeverReceivesImagesAsText() {
        val p = runBlocking { ProviderEntity(id = "tx", name = "Text only", baseUrl = TestServer.baseUrl()).also { dao.save(it) } }
        val m = runBlocking { ModelEntity("tx", "text-only-1", "Text Only", JSONObject().put("id", "text-only-1").put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text"))).toString()).also { dao.saveModels(listOf(it)) } }
        val (body, answer) = send(p, m, "що на фото?", listOf(image("x.png", 8, 8)))
        assertNull("nothing was sent", body)
        assertTrue(JSONObject(answer.meta).getJSONObject("error").getString("message").contains("не приймає зображення"))
    }

    @Test
    fun filesAreSeparateTextPartsNotMixedIntoTheUsersWords() {
        val (p, m) = gemini()
        val doc = File(media, "notes.txt").apply { writeText("Рецепт: борщ") }
        val meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "notes.md").put("path", doc.absolutePath).put("mime", "text/markdown").put("size", 20))).toString()
        val (body, _) = send(p, m, "підсумуй", listOf(image("photo.png", 8, 8)), meta = meta)
        val parts = lastUserContent(body!!)
        assertEquals("image_url", parts.getJSONObject(0).getString("type"))
        assertEquals("[Файл: notes.md]\nРецепт: борщ\n[Кінець файлу: notes.md]", parts.getJSONObject(1).getString("text"))
        assertEquals("підсумуй", parts.getJSONObject(2).getString("text"))
    }

    @Test
    fun characterReferenceImagesReachVisionModelsAsImages() {
        val (p, m) = gemini()
        val refs = (1..3).map { image("ref$it.png", 16, 16 + it) }
        runBlocking {
            characters.save(Character(id = "y", name = "Юля", instructions = "Зберігай зовнішність персонажа", memoryMode = "OFF"))
            refs.forEachIndexed { i, f -> characters.save(CharacterReference(id = "r$i", characterId = "y", path = f.absolutePath, mime = "image/png", role = if (i == 0) "PRIMARY" else "FACE")) }
        }
        val chat = Conversation.character(runBlocking { characters.character("y")!! })
        val (body, _) = send(p, m, "привіт", emptyList(), conversation = chat)
        val parts = lastUserContent(body!!)
        assertEquals(4, parts.length())
        (0 until 3).forEach { assertEquals("image_url", parts.getJSONObject(it).getString("type")) }
        assertEquals("привіт", parts.getJSONObject(3).getString("text"))
        val system = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(system.contains("reference photos of Юля"))
        assertTrue("instructions stay text, references stay images", system.contains("Зберігай зовнішність персонажа") && !system.contains("base64"))
        // DEVICE FAIL (dev.18): a model resent these images every turn treated incidental content in
        // them (a prop held in the photo) as an ongoing fact and kept bringing it up unprompted. The
        // instruction must draw the identity-only boundary, not just say "use for appearance".
        assertTrue(
            "the instruction must forbid treating reference-photo content as a current scene/fact",
            system.contains("not a scene from this conversation") && system.contains("something happening now"),
        )
    }
}
