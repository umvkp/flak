package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.*
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.network.ImageInput
import dev.flak.ai.testing.*
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Capture the serialized HTTP boundary, not just an intermediate compiler draft. No live calls. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterMediaOutboundTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var photos: CharacterPhotos
    private val files = mutableListOf<File>()
    private val sentinels = listOf("PRIVATE_BIO", "PRIVATE_CANON", "PRIVATE_PROFILE", "PRIVATE_INSTRUCTIONS",
        "PRIVATE_MEMORY", "PRIVATE_HISTORY", "PRIVATE_DESIGN_SCENE", "PRIVATE_DESIGN_OUTFIT")

    @Before fun setup() { hilt.inject(); TestServer.reset() }
    @After fun cleanup() { TestServer.reset(); files.forEach { it.delete() } }

    private fun image(name: String, color: Int): String {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.filesDir, name).also { files += it }
        android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
            file.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
        return "image/png|${file.absolutePath}"
    }

    private suspend fun verifyRoute(host: String, api: String) {
        val face = image("outbound-face.png", android.graphics.Color.RED)
        val previous = image("outbound-previous.png", android.graphics.Color.GREEN)
        val unrelated = image("outbound-unrelated.png", android.graphics.Color.BLUE)
        val provider = ProviderEntity(id = "outbound", name = "Fixture", baseUrl = TestServer.namedBaseUrl(host))
        val model = ModelEntity(providerId = provider.id, id = "fixture-image", name = "Fixture image", image = true,
            raw = """{"id":"fixture-image","_api":"$api","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]}}""")
        val design = JSONObject().put("character_design", JSONObject()
            .put("prompt_anchor", JSONObject().put("short_identity_description", "oval face with green eyes")
                .put("short_outfit_description", "PRIVATE_DESIGN_OUTFIT"))
            .put("scene", "PRIVATE_DESIGN_SCENE")).toString()
        val character = Character(id = "outbound-character", name = "Mira", description = "PRIVATE_BIO",
            canon = "PRIVATE_CANON", profile = """{"identity":"PRIVATE_PROFILE"}""",
            instructions = "PRIVATE_INSTRUCTIONS", visualIdentity = VisualIdentity(hair = "copper hair", visualCanon = design).toJson().toString())
        dao.save(provider); dao.saveModels(listOf(model)); characters.save(character)
        credentials.put(provider.id, "fixture-secret")
        characters.save(CharacterReference(id = "face", characterId = character.id, path = face.substringAfter('|'), role = "PRIMARY"))
        characters.save(CharacterReference(id = "disabled", characterId = character.id, path = unrelated.substringAfter('|'), enabled = false))
        val c = Conversation.character(character)
        dao.save(c)
        dao.save(Message(conversationId = c.id, role = "user", text = "PRIVATE_HISTORY", images = JSONArray().put(unrelated).toString()))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = character.id, content = "PRIVATE_MEMORY"))
        val scope = ConversationScope.CharacterChat(c, character, null, null)
        val route = ModelResolver.ImageResolution(ImageRoutingMode.SEPARATE_GENERATOR,
            ModelResolver.Resolved(provider, model, "fixture"), ModelResolver.ImageAvailability.AVAILABLE)
        val output = java.util.Base64.getEncoder().encodeToString(File(face.substringAfter('|')).readBytes())
        TestServer.handler = { request ->
            if (api == "chat") MockResponse().setBody("""{"choices":[{"message":{"images":[{"image_url":{"url":"data:image/png;base64,$output"}}]}}]}""")
            else MockResponse().setBody("""{"data":[{"b64_json":"$output"}]}""")
        }
        val scene = VisualScene(location = "garden", action = "reading", clothing = "blue shirt", posture = "sitting",
            heldObjects = "book", lighting = "daylight", updated = System.currentTimeMillis())
        val call = ToolCall("photo", "send_character_photo", """{"photo_type":"PORTRAIT","scene_intent":"reading"}""")
        for ((text, edit, fresh) in listOf(Triple("Зроби фото в саду", false, true),
            Triple("З іншого боку", false, false), Triple("Перероби це фото", true, false))) {
            TestServer.requests.clear()
            val result = photos.handle(scope, call, text, userAction = true, imageRoute = route,
                context = PhotoContext(baseScene = scene, update = scene, freshScene = fresh,
                    previousShot = previous.takeUnless { fresh }, requiredPrevious = edit, edit = edit,
                    shotRelation = if (fresh) ShotRelation.UNSPECIFIED else ShotRelation.ANOTHER_FRAME))
            val request = TestServer.requests.single { it.method == "POST" }
            val bytes = request.body.clone().readByteArray()
            val body = bytes.toString(Charsets.UTF_8)
            sentinels.forEach { assertFalse("leaked $it", body.contains(it)) }
            val expected = if (fresh) listOf(face) else if (edit) listOf(previous, face) else listOf(face, previous)
            val prompt: String
            when {
                api == "chat" -> {
                    val messages = JSONObject(body).getJSONArray("messages")
                    assertEquals(1, messages.length())
                    assertEquals("user", messages.getJSONObject(0).getString("role"))
                    val content = messages.getJSONObject(0).getJSONArray("content")
                    val parts = (0 until content.length()).map { content.getJSONObject(it) }
                    prompt = parts.single { it.optString("type") == "text" }.getString("text")
                    assertEquals(expected.size + 1, content.length())
                    val refs = parts.filter { it.optString("type") == "image_url" }
                    expected.forEachIndexed { i, ref -> assertEquals(ImageInput.dataUrl(ref), refs[i].getJSONObject("image_url").getString("url")) }
                }
                host == TestServer.OPENROUTER_HOST -> {
                    val payload = JSONObject(body)
                    prompt = payload.getString("prompt")
                    assertFalse(payload.has("messages"))
                    val refs = payload.getJSONArray("input_references")
                    assertEquals(expected.size, refs.length())
                    expected.forEachIndexed { i, ref -> assertEquals(ImageInput.dataUrl(ref), refs.getJSONObject(i).getJSONObject("image_url").getString("url")) }
                }
                else -> {
                    prompt = body.substringAfter("name=\"prompt\"").substringAfter("\r\n\r\n").substringBefore("\r\n--")
                    assertEquals(expected.size, Regex("filename=\"reference-").findAll(body).count())
                    expected.forEach { ref ->
                        val raw = java.util.Base64.getDecoder().decode(ImageInput.dataUrl(ref).substringAfter(','))
                        assertTrue("missing multipart reference bytes", bytes.asList().windowed(raw.size).any { it == raw.asList() })
                    }
                    assertTrue(request.path!!.contains("images/edits"))
                }
            }
            assertEquals("inspector must match sent prompt", prompt, result.prompt)
            assertTrue(prompt.contains("Current request: $text"))
            assertTrue(prompt.contains("place: garden"))
            assertTrue(prompt.contains("props: book") && prompt.contains("light: daylight"))
            assertTrue(prompt.contains("oval face with green eyes"))
            assertTrue(prompt.length < 1800)
            assertFalse(body.contains(ImageInput.dataUrl(unrelated)))
        }
    }

    @Test fun openRouterImagesFirstRepeatAndEdit() = runBlocking { verifyRoute(TestServer.OPENROUTER_HOST, "images") }
    @Test fun chatImageFirstRepeatAndEdit() = runBlocking { verifyRoute(TestServer.OPENROUTER_HOST, "chat") }
    @Test fun multipartFirstRepeatAndEdit() = runBlocking { verifyRoute(TestServer.NAMED_HOST, "images") }
}
