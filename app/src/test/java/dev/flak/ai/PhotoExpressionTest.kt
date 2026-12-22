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
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * IMG-163 (the user, 2026-11-24, with explicit permission on the frozen scene brief):
 * (1) `compileScene` asks for her expression in this very moment (gaze, mouth, brows, head angle) — never a default soft smile, and
 * not the previous photo's expression (`stored.emotional`) when continuing a scene;
 * (2) in a rear view of her lying on her front or side, her face turns back only within a real neck's reach or stays turned away.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PhotoExpressionTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()

    @Volatile private var decision: (String) -> JSONObject = {
        JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "photo")
    }
    @Volatile private var briefAnswer = ""

    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}"""
    )

    private fun png(size: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString()
    )

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("FLAK_PHOTO_CHECK") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefAnswer)
                body.contains("CHARACTER_TURN_DECISION") -> plain(decision(body).toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(provider.id, "sk-test-key-123")
            dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "mira", name = "Character 7", memoryMode = "OFF", description = "Character 7, 24 роки."))
            referenceStore.add("mira", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(): Conversation = runBlocking {
        Conversation.character(characters.character("mira")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun briefContents(): List<String> = bodies
        .filter { it.second.contains("CHARACTER_SCENE_BRIEF") }
        .map { (_, body) ->
            val messages = JSONObject(body).optJSONArray("messages")
            (0 until (messages?.length() ?: 0)).joinToString("\n") { i -> messages!!.getJSONObject(i).optString("content") }
        }

    @Test fun theBriefAsksForThisMomentsFaceNotADefaultSmile() {
        val c = chat()
        decision = { body ->
            JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", false)
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"by the window","clothing":"a grey sweater","composition":"close chest-up portrait","emotional":"a soft smile","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото біля вікна").status)

        val firstBrief = briefContents().last()
        assertFalse(firstBrief.contains("magnetic eye contact"))
        assertTrue(firstBrief.contains("Preserve expression for the same instant"))
        assertTrue(firstBrief.contains("Use the requested expression first"))
        assertTrue(firstBrief.contains("folds where fabric bends"))
        assertTrue(firstBrief.contains("Neither task implies a selfie"))
        assertTrue("fresh brief forbids default soft smile: $firstBrief", firstBrief.contains("never a default soft smile"))
        assertTrue("fresh brief asks for gaze, mouth, brows and head angle: $firstBrief", firstBrief.contains("emotional is her face in this very moment"))
        assertFalse("fresh brief has no previous expression yet: $firstBrief", firstBrief.contains("Previous photo's expression:"))

        decision = { body ->
            JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", true)
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"by the window","clothing":"a grey sweater","composition":"close chest-up portrait","emotional":"focused, eyes half-closed","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Зроби ще одне фото тут").status)

        val secondBrief = briefContents().last()
        assertTrue("continuation brief keeps the instruction: $secondBrief", secondBrief.contains("never a default soft smile"))
        assertTrue("continuation brief passes the stored expression: $secondBrief", secondBrief.contains("Previous photo's expression: «a soft smile»."))

        decision = { body ->
            JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", false)
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"inside a quiet cafe","clothing":"a black sweater","composition":"chest-up portrait at eye level","emotional":"brows slightly raised, glancing aside","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото в кафе").status)

        val thirdBrief = briefContents().last()
        assertTrue("new-scene brief still receives prior expressions: $thirdBrief", thirdBrief.contains("Recent expressions already used"))
        assertTrue("new-scene brief includes second expression: $thirdBrief", thirdBrief.contains("«focused, eyes half-closed»"))
        assertTrue("new-scene brief includes first expression: $thirdBrief", thirdBrief.contains("«a soft smile»"))
        assertTrue("brief enforces eye-level framing: $thirdBrief", thirdBrief.contains("Keep the camera level with her eyes"))
        assertTrue("brief grounds hands on real surfaces: $thirdBrief", thirdBrief.contains("each visible hand rests naturally on a real surface"))
    }

    @Test fun aRearViewOfHerLyingDownTurnsHerHeadOnlyAsFarAsANeckCan() {
        val c = chat()
        decision = { body ->
            JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", false)
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bedroom on the bed","clothing":"an oversized tee","posture":"lying on her side","composition":"three-quarter view from behind at bed level","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Покажи фото попи, як ти лежиш на ліжку").status)

        val brief = briefContents().last()
        assertTrue("rear-view neck limit must be in the brief: $brief",
            brief.contains("from behind her face glancing back over her shoulder only as far as her pose lets her head turn — lying on her front or side she looks back within a real neck's reach, or her face stays turned away"))
        assertFalse("old forced glancing back phrasing must be replaced: $brief",
            brief.contains("her face glancing back over her shoulder when it is from behind"))
    }
}
