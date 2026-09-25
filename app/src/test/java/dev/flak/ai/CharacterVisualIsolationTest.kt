package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.runner.RunWith

/**
 * dev.18 HIGH PRIORITY / RC BLOCKER device fail: Character A ("Юля 2.0") established a kitchen +
 * bread/jam scene across several turns and generated a photo of it. A separate Character B ("Юля
 * 3.0") — her own data, her own face reference — established a recording-studio scene in her own
 * FIRST conversation; the user's very next message, a bare "Фото", produced an image of a woman in
 * a KITCHEN spreading jam on bread — B's outbound image request was grounded in A's scene.
 *
 * Root cause found by audit: `OwnerRepository.duplicateCharacter(id, full = true)` ("Повна копія (з
 * пам'яттю)") copied the source character's [CharacterState] wholesale onto the new character,
 * including `visualScene` — a snapshot of "where they physically are / what they're doing right now"
 * in the SOURCE's own conversations. Mood and relationship are legitimately part of "memory"; the
 * active visual scene is not — it is a momentary fact, not identity or memory, and a fresh,
 * independent character must never start "already in" another character's kitchen. Every other scene
 * lookup this audit traced (`VisualEngine.character()`'s `stored`/`recentScene`, `VisualState` by
 * conversationId, `CharacterPhoto`/`recentPhotos` by characterId, `previousShot`/`activeImage` by
 * conversationId, `CharacterPhotos.scene()`/`saveScene()` by characterId or conversationId) is
 * already correctly scoped and is pinned here as regression coverage, alongside the actual bug fix.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterVisualIsolationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = mutableListOf<String>()
    private val media by lazy { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() } }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun serve(handler: (RecordedRequest, String) -> MockResponse) {
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            handler(r, body)
        }
    }

    private fun png(seed: Int = 0): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(seed, seed, seed))
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun sse(text: String) = TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = synchronized(bodies) { bodies.toList() }.filter { runCatching { it.contains("aspect_ratio") || it.contains("\"prompt\"") }.getOrDefault(false) }

    /** Establishes a character with its own face reference and lets it narrate a scene in its own words. */
    private fun character(id: String, name: String, sceneReply: String, refSeed: Int): Conversation {
        val ref = File(media, "$id.png").apply { writeBytes(png(refSeed)) }
        return runBlocking {
            characters.save(Character(id = id, name = name, memoryMode = "OFF"))
            characters.save(CharacterReference(id = "ref-$id", characterId = id, path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character(id)!!).also { dao.save(it) }
        }
    }

    @Test
    fun aSeparateCharactersPhotoRequestNeverPicksUpAnotherCharactersSceneOrReference() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var lastImagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    lastImagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") ->
                    // Whichever character this brief is for, echo back what it actually asked about
                    // (its OWN recentScene) so a leak from the other character would show up as a
                    // mismatch in the final compiled prompt below.
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put(
                                        "content",
                                        when {
                                            body.contains("студії") -> JSONObject().put("location", "recording studio").put("activity", "recording vocals").toString()
                                            body.contains("кухні") -> JSONObject().put("location", "kitchen").put("activity", "spreading jam on bread").toString()
                                            else -> JSONObject().toString()
                                        },
                                    ),
                                ),
                            ),
                        ).toString(),
                    )
                else -> sse("Гаразд.")
            }
        }
        val a = character("A", "Юля 2.0", "kitchen", refSeed = 10)
        val b = character("B", "Юля 3.0", "studio", refSeed = 200)

        // A establishes a kitchen/bread/jam scene, then actually gets a photo of it (its own previousShot/history).
        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я на кухні, намазую джем на хліб.")) }
        send(a, "фото дай")
        val aPrompt = lastImagePrompt
        assertTrue("sanity: A's own photo reflects A's own kitchen scene", aPrompt.contains("kitchen"))

        // B, a wholly separate character/conversation, establishes an unrelated studio scene and is
        // then asked for a bare "Фото" — the exact device repro.
        runBlocking { dao.save(Message(conversationId = b.id, role = "assistant", text = "Я зараз у студії, записую вокал.")) }
        send(b, "Фото")
        val bPrompt = lastImagePrompt

        assertTrue("B's outbound request must reflect B's OWN scene", bPrompt.contains("studio"))
        assertFalse("B's request must not contain A's kitchen scene", bPrompt.contains("kitchen"))
        assertFalse("B's request must not contain A's bread/jam scene", bPrompt.contains("bread") || bPrompt.contains("jam"))
        // Identity must also stay isolated: A's face reference bytes must never appear in B's request.
        assertFalse("B's request must not carry A's reference image", bPrompt.contains(java.util.Base64.getEncoder().encodeToString(png(10))))
    }

    @Test
    fun switchingBackToTheFirstCharacterIsAlsoNotContaminatedByTheSecond() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var lastImagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    lastImagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") ->
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put(
                                        "content",
                                        when {
                                            body.contains("пляжі") -> JSONObject().put("location", "beach").put("activity", "walking").toString()
                                            body.contains("офісі") -> JSONObject().put("location", "office").put("activity", "working").toString()
                                            else -> JSONObject().toString()
                                        },
                                    ),
                                ),
                            ),
                        ).toString(),
                    )
                else -> sse("Гаразд.")
            }
        }
        val a = character("A2", "Character A", "office", refSeed = 30)
        val b = character("B2", "Character B", "beach", refSeed = 40)
        runBlocking { dao.save(Message(conversationId = b.id, role = "assistant", text = "Я на пляжі, гуляю.")) }
        send(b, "Фото")
        assertTrue(lastImagePrompt.contains("beach"))

        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я в офісі, працюю.")) }
        send(a, "Фото")
        assertTrue("A's request must reflect A's own office scene", lastImagePrompt.contains("office"))
        assertFalse("A's request must not carry over B's beach scene", lastImagePrompt.contains("beach"))
    }

    /**
     * DEVICE FAIL root cause: `duplicateCharacter(full = true)` ("Повна копія (з пам'яттю)") copied
     * the source's `CharacterState.visualScene` onto the brand-new character. Mood/relationship are
     * legitimately "memory"; the active visual scene is a momentary fact about the SOURCE's own
     * conversations and must start clean on an independent new character.
     */
    @Test
    fun aFullCharacterCopyNeverInheritsTheSourcesVisualScene() {
        val source = runBlocking {
            characters.save(Character(id = "src", name = "Source", memoryMode = "OFF"))
            characters.save(CharacterState(characterId = "src", visualScene = JSONObject().put("location", "kitchen").put("action", "spreading jam on bread").toString()))
            characters.character("src")!!
        }
        val copy = runBlocking { owners.duplicateCharacter(source.id, full = true)!! }
        val copiedState = runBlocking { characters.state(copy.id) }
        assertNotNull("full copy still copies state (mood/relationship)", copiedState)
        assertEquals("the visual scene must NOT be copied onto the new, independent character", "{}", copiedState!!.visualScene)
    }

    @Test
    fun continuationStillWorksWithinTheSameCharacterAfterTheIsolationFix() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var lastImagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    lastImagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") ->
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", JSONObject().put("location", "park").put("activity", "walking a dog").toString()))),
                        ).toString(),
                    )
                else -> sse("Ось!")
            }
        }
        val c = character("cont", "Continuity", "park", refSeed = 50)
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Я зараз у парку, вигулюю собаку.")) }
        send(c, "покажи себе")
        assertTrue(lastImagePrompt.contains("park"))
        send(c, "ще одне")
        assertTrue("same-character continuation must still keep the established scene", lastImagePrompt.contains("park"))
    }

    /**
     * DEVICE FAIL (dev.18): a prop mentioned once ("хліб з варенням") kept resurfacing across many
     * later, semantically unrelated turns, surviving even after the earlier vision-instruction fix.
     * Root cause: `ContinuityEngine.extract()` saved the extracted scene by MERGING onto the OLD
     * stored `VisualScene` (`old.apply(update)`, which keeps any field the fresh extraction left
     * blank) — so once a field was set, nothing in the architecture ever cleared it; every later
     * extraction cycle just "refreshed" the same stale value forever. Fixed by REPLACING the stored
     * scene with exactly what the current extraction found (the extraction prompt already asks for
     * "empty strings otherwise" over the last ~10 messages) — when the conversation moves on and
     * nothing supports a field anymore, the extraction says so, and the stored state must actually
     * reflect that, not silently keep the old value alive.
     */
    @Test
    fun anIncidentalSceneDetailDecaysOnceLaterExtractionNoLongerFindsIt() {
        serve { _, body ->
            if (body.contains("You maintain long-term memory"))
                MockResponse().setBody(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put("role", "assistant").put(
                                    "content",
                                    // The last ~10 messages no longer mention any scene at all — the
                                    // model correctly reports nothing current, per its own instructions.
                                    JSONObject().put("memories", JSONArray()).put("scene", JSONObject().put("location", "").put("activity", "").put("held_objects", "")).toString(),
                                ),
                            ),
                        ),
                    ).toString(),
                )
            else sse("ok")
        }
        val c = runBlocking {
            characters.save(Character(id = "decay", name = "Decay", memoryMode = "AUTOMATIC", photoConfig = JSONObject().put("continuity", "SHARED").toString()))
            characters.save(CharacterState(characterId = "decay", visualScene = JSONObject().put("location", "kitchen").put("action", "eating a sandwich").put("heldObjects", "bread with jam").toString()))
            Conversation.character(characters.character("decay")!!).also { dao.save(it) }
        }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Ти щаслива?"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Так, я щаслива."))
            continuity.extract("CHARACTER", "decay", "Decay", dao.conversation(c.id)!!, provider, model, withState = true)
        }
        val scene = runBlocking { characters.state("decay")!!.visualScene }
        assertFalse("the stale prop must actually be cleared, not kept forever", scene.contains("bread"))
        assertFalse(scene.contains("kitchen"))
    }
}
