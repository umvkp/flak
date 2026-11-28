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
import okhttp3.mockwebserver.SocketPolicy
import dev.flak.ai.domain.visual.MultimodalIntentRouter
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
 * dev.18 HIGH PRIORITY / RC BLOCKER device fail: Character A ("Character 2") established a kitchen +
 * bread/jam scene across several turns and generated a photo of it. A separate Character B ("Character 2
 * 3.0") — created via New Character → Realistic Character (a template, NOT a duplicate of A), her own
 * data, her own face reference — established a recording-studio scene in her own FIRST conversation;
 * the user's very next message, a bare "Фото", produced an image of a woman in a KITCHEN spreading
 * jam on bread — B's outbound image request was grounded in A's scene.
 *
 * CORRECTION: an earlier pass of this investigation wrongly attributed this exact device repro to
 * `OwnerRepository.duplicateCharacter(id, full = true)` copying `CharacterState.visualScene` onto the
 * new character. The user confirmed B was never a duplicate of A — B came from `Templates.character()`
 * (New Character → Realistic Character), which builds a `Character` from only
 * name/projectId/profile/fictionMode, copying nothing from any existing character (see
 * [aNewCharacterFromTheRealisticTemplateNeverInheritsAnotherCharactersSceneOrReference], which uses
 * that exact creation path). The `duplicateCharacter` scene-copy bug is real and stays fixed (see
 * [aFullCharacterCopyNeverInheritsTheSourcesVisualScene]), but it is NOT the mechanism behind this
 * device report.
 *
 * A second, follow-up audit re-traced the ENTIRE character-owned data surface end to end — Character
 * entity/Templates, Conversation creation (`Conversation.character()`, `ShellViewModel.newChatNow()`),
 * every `CharacterDao` query, `ConversationResolver` (stateless, no cache), `ContextAssembler` and its
 * providers (canon/profile/state/memory/references — all parameterized by `scope.character.id` or
 * `scope.conversation.id`), `VisualEngine.character()`'s `stored`/`recentScene`, `CharacterPhotos.scene()`
 * /`saveScene()`, `CharacterImagePromptCompiler`/`ReferenceSelection` and the background job/notification
 * system — every single read is scoped by the resolved character's or conversation's own id, with no
 * shared mutable singleton state found anywhere in the pipeline. No further code-level cross-character
 * leak was found; all of the above is pinned as regression coverage below.
 *
 * One genuine (separate, narrower) defect WAS found and fixed while re-tracing conversation creation:
 * `ShellViewModel.newChatNow()` created the new conversation and called `session.open(c.id)` inside a
 * fire-and-forget `viewModelScope.launch`, while the UI navigated to the chat screen synchronously right
 * after — since the character/conversation lookups inside that coroutine suspend (Room dispatches off
 * the calling thread), `session.current` could still name whichever conversation was open BEFORE for
 * however long that lookup took. A message sent in that window would be saved by
 * `ChatViewModel.ensureConversation()` to the STALE conversation instead of the new one actually being
 * created — a real, if narrow and timing-dependent, way for a message meant for a brand-new character
 * to land in a different, previously-open conversation. Fixed by clearing `session.open(null)`
 * synchronously before the suspending lookup, so the wrong conversation is never targetable while the
 * new one loads. This is a plausible contributor given the device symptom's timing (switching from an
 * active chat with A straight into creating and opening a chat with B), but — per the exhaustive trace
 * above — is reported as a genuine hardening fix, not a proven, reproduced explanation of the exact
 * device sequence.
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
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var visual: VisualDao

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
            when {
                body.contains("CHARACTER_TURN_DECISION") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", Fixtures.characterDecision(body).toString())))).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "{\"unsupported_runtime_claim\":false}")))).toString())
                else -> handler(r, body)
            }
        }
    }

    private fun establishWorld(conversation: Conversation, place: String) = runBlocking {
        val current = visual.state(conversation.id) ?: VisualState(conversationId = conversation.id, characterId = conversation.ownerId)
        visual.save(current.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = place, sourceMessageId = "explicit-test-user-turn", sourceQuote = place).toJson()))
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
        val a = character("A", "Character 2", "kitchen", refSeed = 10)
        val b = character("B", "Character 2 3.0", "studio", refSeed = 200)

        // A establishes a kitchen/bread/jam scene, then actually gets a photo of it (its own previousShot/history).
        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я на кухні, намазую джем на хліб.")) }
        establishWorld(a, "на кухні")
        send(a, "фото дай")
        val aPrompt = lastImagePrompt
        assertTrue("sanity: A's own photo reflects A's own kitchen scene", aPrompt.contains("kitchen"))

        // B, a wholly separate character/conversation, establishes an unrelated studio scene and is
        // then asked for a bare "Фото" — the exact device repro.
        runBlocking { dao.save(Message(conversationId = b.id, role = "assistant", text = "Я зараз у студії, записую вокал.")) }
        establishWorld(b, "у студії")
        send(b, "Фото")
        val bPrompt = lastImagePrompt

        assertTrue("B's outbound request must reflect B's OWN scene", bPrompt.contains("studio"))
        assertFalse("B's request must not contain A's kitchen scene", bPrompt.contains("kitchen"))
        assertFalse("B's request must not contain A's bread/jam scene", bPrompt.contains("bread") || bPrompt.contains("jam"))
        // Identity must also stay isolated: A's face reference bytes must never appear in B's request.
        assertFalse("B's request must not carry A's reference image", bPrompt.contains(java.util.Base64.getEncoder().encodeToString(png(10))))
    }

    /** Creates a character exactly the way "New Character → [template]" does (`CharactersViewModel.create()` → `Templates.character()`), then adds its own face reference and opens its own fresh conversation. */
    private fun templateCharacter(template: String, name: String, sceneReply: String, refSeed: Int): Conversation {
        val t = dev.flak.ai.domain.agent.Templates.characters.first { it.key == template }
        val c = dev.flak.ai.domain.agent.Templates.character(t, name, projectId = null)
        val ref = File(media, "${c.id}.png").apply { writeBytes(png(refSeed)) }
        return runBlocking {
            characters.save(c)
            characters.save(CharacterReference(id = "ref-${c.id}", characterId = c.id, path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character(c.id)!!).also { dao.save(it) }
        }
    }

    /**
     * The exact reported device flow: Character A already has an established scene, then a genuinely
     * NEW character is created through the real "New Character → Realistic Character" path (not a
     * hand-rolled `Character(...)`, not `duplicateCharacter`), establishes her own scene in her own
     * first conversation, and is then asked for a bare "Фото" — only her own identity/state/references
     * /scene may reach the outbound image request.
     */
    @Test
    fun aNewCharacterFromTheRealisticTemplateNeverInheritsAnotherCharactersSceneOrReference() {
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
        val a = character("A3", "Character 2", "kitchen", refSeed = 60)
        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я на кухні, намазую джем на хліб.")) }
        establishWorld(a, "на кухні")
        send(a, "фото дай")
        assertTrue("sanity: A's own photo reflects A's own kitchen scene", lastImagePrompt.contains("kitchen"))

        // New Character → Realistic Character: the real creation path, not a duplicate of A.
        val b = templateCharacter("realistic", "Character 2 3.0", "studio", refSeed = 210)
        runBlocking { dao.save(Message(conversationId = b.id, role = "assistant", text = "Я зараз у студії, записую вокал.")) }
        establishWorld(b, "у студії")
        send(b, "Фото")
        val bPrompt = lastImagePrompt

        assertTrue("B's outbound request must reflect B's OWN scene", bPrompt.contains("studio"))
        assertFalse("B's request must not contain A's kitchen scene", bPrompt.contains("kitchen"))
        assertFalse("B's request must not contain A's bread/jam scene", bPrompt.contains("bread") || bPrompt.contains("jam"))
        assertFalse("B's request must not carry A's reference image", bPrompt.contains(java.util.Base64.getEncoder().encodeToString(png(60))))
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
        establishWorld(b, "на пляжі")
        send(b, "Фото")
        assertTrue(lastImagePrompt.contains("beach"))

        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я в офісі, працюю.")) }
        establishWorld(a, "в офісі")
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
        establishWorld(c, "у парку")
        send(c, "покажи себе")
        assertTrue(lastImagePrompt.contains("park"))
        send(c, "ще одне")
        assertTrue("same-character continuation must still keep the established scene", lastImagePrompt.contains("park"))
    }

    /** After a successful photo, a later Character line cannot supply missing visual facts.
     * The first result here deliberately has a thin typed scene; the follow-up text claims a beach,
     * but only the successful visual state and the user's current request can ground another photo.
     */
    @Test
    fun thinSuccessfulSceneDoesNotPromoteLaterCharacterNarrativeIntoPhotoTruth() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var lastImagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    lastImagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    // Echo a beach only if the compiler incorrectly included Character prose.
                    val grounded = body.contains("no recorded place") && body.contains("activity to continue") && body.contains("пляж")
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put(
                                        "content",
                                        if (grounded) JSONObject().put("location", "beach").put("activity", "reading a book").toString()
                                        else JSONObject().put("location", "").put("activity", "").toString(),
                                    ),
                                ),
                            ),
                        ).toString(),
                    )
                }
                else -> sse("Гаразд.")
            }
        }
        val c = character("thinscene", "ThinScene", "beach", refSeed = 60)
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Я сиджу на пляжі, читаю книгу.")) }
        send(c, "Зроби селфі")
        // The first successful photo deliberately has no typed place/activity.
        assertFalse("sanity: first photo's stored scene stays thin, as in the device report", lastImagePrompt.contains("beach"))

        // The next Character line is not verified scene evidence, regardless of its tone.
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Що ти зараз робиш?"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Все ще сиджу тут, на пляжі, з книгою."))
        }
        send(c, "Перевдягнись і зроби ще одне селфі")
        assertFalse("an unverified Character line after a photo is not scene truth", lastImagePrompt.contains("beach") || lastImagePrompt.contains("reading a book"))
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
    fun unrelatedTextExtractionDoesNotRewriteTheLastVisualArtifactScene() {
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
        assertTrue("memory extraction no longer owns successful visual state", scene.contains("bread"))
        assertTrue(scene.contains("kitchen"))
    }

    @Test
    fun fictionalImageFailureProseIsExcludedFromCharacterSceneExtraction() {
        var extractionPrompt = ""
        serve { _, body ->
            if (body.contains("You maintain long-term memory")) {
                extractionPrompt = body
                MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", JSONObject().put("memories", JSONArray()).put("scene", JSONObject()).toString())))).toString())
            } else sse("ok")
        }
        val c = character("failure-scene", "Mira", "", refSeed = 90)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/png|/tmp/successful-photo.png").toString()))
            dao.save(Message(conversationId = c.id, role = "user", text = "Іще зроби"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Фото не пішло, телефон зламався; я лежу під лампою."))
            dao.save(Message(conversationId = c.id, role = "user", text = "Що ти зараз робиш?"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Я на кухні."))
            continuity.extract("CHARACTER", "failure-scene", "Mira", dao.conversation(c.id)!!, provider, model, withState = true)
        }
        assertFalse(extractionPrompt.contains("телефон зламався"))
        assertFalse(extractionPrompt.contains("лежу під лампою"))
        assertFalse("later Character prose after a photo is not authoritative scene evidence", extractionPrompt.contains("Я на кухні"))
    }

    /**
     * dev.23 P0 DEVICE FAIL re-investigation: "STOP during image generation does not stop it". Every
     * existing STOP/image regression test (`NetworkFailureTest`) uses a Character with NO face
     * reference and no continuation — [ProviderClient.generateImages] then always takes the plain
     * JSON `post()` branch (`request.references.isEmpty()`), never the multipart `editImages()`
     * branch used whenever a real reference image (identity face, "ще одне" previous-shot, or a
     * user-attached photo) is actually being sent — which is exactly what a real device's Character
     * chat normally has (this file's own `character()` helper always seeds a face reference). That
     * multipart path was NEVER exercised for cancellation by any existing test. It shares the exact
     * same `execute()`/`invokeOnCompletion { call.cancel() }` mechanism as the plain JSON branch, so
     * this proves — rather than assumes — that it is equally cancellable, closing the one previously
     * untested gap in the STOP-during-image-generation coverage.
     */
    @Test
    fun stopDuringAMultipartImageEditRequestWithARealFaceReferenceStillCancelsPromptly() {
        val c = character("mp", "MultipartCheck", "", refSeed = 42)
        var sawImageRequest = false
        var wasMultipart = false
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    sawImageRequest = true
                    wasMultipart = body.contains("name=\"image")
                    MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
                }
                else -> sse("Ось!")
            }
        }
        val fresh = runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "покажи себе")); dao.conversation(c.id)!! }
        val job = engine.generate(fresh, provider, model, ChatSettings(forceImage = true))!!
        runBlocking {
            withTimeout(10_000) { while (!sawImageRequest) kotlinx.coroutines.delay(10) }
            val started = System.currentTimeMillis()
            engine.cancelAndJoin(c.id)
            assertTrue("cancel does not wait for the server", System.currentTimeMillis() - started < 5_000)
        }
        assertTrue("this request actually used the multipart edit path (a real face reference sent), the one previously untested gap", wasMultipart)
        assertTrue(job.isCancelled)
        assertTrue("no zombie active-job entry for this conversation", c.id !in engine.active.value)
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", answer.status)
        assertEquals("no late image slipped in", "[]", answer.images)
    }

    /**
     * Multimodal Scene Continuity (the user, 2026-10-13): «Я купила сукню й приміряю» → «Скинеш? Я теж гляну» is a photo of
     * her in that dress, and the next frame keeps it. The decision is scripted (it reads the exchange); FlaK's part is that
     * the turn reaches it and that the dress reaches the scene brief, then the stored scene the next brief continues from.
     */
    @Test
    fun aDressShesTryingOnIsTheNextPhotoAndStaysForTheNextFrame() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val briefs = mutableListOf<String>()
        var decisions = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_TURN_DECISION") -> {
                    decisions++
                    val latest = Fixtures.latestUserTurn(body)
                    answer(if (latest.startsWith("Скинеш"))
                        JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("scene_continuation", false)
                            .put("current_state_quote", "зараз її приміряю").toString()
                    else Fixtures.characterDecision(body).toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    synchronized(briefs) { briefs += body }
                    val tryingOn = body.contains("сукню")
                    answer(JSONObject().put("photo_type", "MIRROR").put("shot_relation", "ANOTHER_FRAME").put("wardrobe_relation", if (tryingOn) "CHANGE" else "KEEP")
                        .put("location", if (body.contains("балкон")) "balcony" else "bedroom").put("clothing", if (tryingOn || body.contains("red dress")) "red dress" else "")
                        .put("activity", "").put("posture", "").toString())
                }
                else -> sse("Ось 🙈")
            }
        }
        val c = character("dress", "Character 2", "", refSeed = 77)
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Я купила нову червону сукню й зараз її приміряю 🙈", status = "Completed")) }
        val first = send(c, "Скинеш? Я теж гляну")
        assertEquals("the indirect request reached the decision", 1, decisions)
        assertTrue("a photo was made: ${first.meta}", JSONArray(first.images).length() == 1)
        val brief = briefs.last()
        assertTrue("the dress she is trying on reaches the scene brief", brief.contains("Я купила нову червону сукню й зараз її приміряю"))
        assertTrue("as how she is now", brief.contains("зараз її приміряю"))
        val second = send(c, "А тепер на балконі")
        assertTrue("the next frame was made: ${second.meta}", JSONArray(second.images).length() == 1)
        assertTrue("the next brief continues from the stored dress", briefs.last().contains("red dress"))
        val third = send(c, "Ще одне")
        assertTrue("one more frame was made: ${third.meta}", JSONArray(third.images).length() == 1)
        assertTrue("and keeps the dress", briefs.last().contains("red dress"))
    }

    /**
     * ROUTE-01/02 (Character System 5.0 research): «Давай» after her concrete photo offer is the user's consent to that photo;
     * after «Зробимо чай?» it is words, with no paid decision. Before, every bare consent was conversation and the offer
     * was lost.
     */
    @Test
    fun aBareConsentTakesHerPhotoOfferAndNothingElse() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var decisions = 0
        var images = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    decisions++
                    // The model reads «Давай» as the answer to her offer in the exchange.
                    answer(if (body.contains("фото в цій сукні")) JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("scene_continuation", false).toString()
                        else JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "MIRROR").put("clothing", "red dress").toString())
                else -> sse("Лови 🙈")
            }
        }
        val offer = character("offer", "Character 2", "", refSeed = 33)
        runBlocking { dao.save(Message(conversationId = offer.id, role = "assistant", text = "Хочеш, скину фото в цій сукні? 🙈", status = "Completed")) }
        val photo = send(offer, "Давай")
        assertEquals("her offer reached the decision", 1, decisions)
        assertTrue("and the consent made the offered photo: ${photo.meta}", JSONArray(photo.images).length() == 1)
        val delivered = images
        send(offer, "Давай")
        assertEquals("a delivered photo consumed the old offer; no extra decision", 1, decisions)
        assertEquals("a second acknowledgement never replays that offer", delivered, images)
        val tea = character("tea", "Character 2", "", refSeed = 34)
        runBlocking { dao.save(Message(conversationId = tea.id, role = "assistant", text = "Зробимо чай?", status = "Completed")) }
        val before = images
        val words = send(tea, "Давай")
        assertEquals("«Давай» to tea buys no decision", 1, decisions)
        assertEquals("and makes no photo", before, images)
        assertEquals("[]", words.images)
    }
    /**
     * IMG-53 (the user, 2026-10-20: «персонаж має сам інколи ігрово пропонувати скинути фото ("хочеш скину фото?") і після
     * підтвердження користувача ("ммм звісно хочу") скидати його без проблем»). With photos only on the user's request — Character 1's
     * setting — her offer in words is still hers to make, and the user's yes to it, whatever its words, is the request: one
     * decision, one photo (IMG-10, ROUTE-01).
     */
    @Test
    fun herPlayfulOfferAndTheUsersYesMakeThePhoto() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val decisions = mutableListOf<String>()
        var images = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(decisions) { decisions += body }
                    answer(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", true).toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "PORTRAIT").put("location", "living room, on the sofa").toString())
                else -> sse("Лови 😏")
            }
        }
        val c = character("playful-offer", "Character 1", "", refSeed = 47)
        runBlocking {
            assertEquals("photos only on the user's request", "OFF", characters.character("playful-offer")!!.photoAutonomy)
            dao.save(Message(conversationId = c.id, role = "user", text = "Що робиш?", created = 1_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Валяюсь на дивані в твоїй футболці 😌 Хочеш, скину фото?", status = "Completed", created = 2_000))
        }
        val photo = send(c, "ммм звісно хочу")
        assertEquals("her offer took the yes to the decision", 1, decisions.size)
        assertTrue(decisions.single(), decisions.single().contains("Хочеш, скину фото?"))
        assertEquals("one photo", 1, images)
        assertEquals(1, JSONArray(photo.images).length())
        // The same with no photo word in her offer, and a bare «Так»: it was words, and no photo came.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Хочеш, покажу, як я зараз лежу? 😏", status = "Completed", created = System.currentTimeMillis())) }
        val second = send(c, "Так")
        assertEquals("the offer to show reached the decision", 2, decisions.size)
        assertTrue(decisions.last(), decisions.last().contains("offers to show the user something without naming a photo"))
        assertEquals("a second photo", 2, images)
        assertEquals(1, JSONArray(second.images).length())
    }

    /**
     * ROUTE-25 (Pixel 10, 8.4.7, 2026-11-10 07:14, a character on «Лише на прохання»; the user: «Якщо персонаж сам пропонує надіслати
     * фото або обіцяє його зробити, система повинна … автоматично запускати генерацію наступним повідомленням без додаткового прохання
     * користувача»). Her message written first said «згадала про своє вранішнє фото... тримай» with no photo; «Давай» was talk, she
     * wrote «Тримай… тільки не регочи» with no photo again, and after a second «Давай» she put it off («Скину щось між клієнтками»).
     * Her own photo call on that setting is kept on her reply as her offer, and the user's next turn takes it up; her words that give,
     * offer or promise a photo bring the next turn to the decision. One photo each, never one for talk.
     */
    @Test
    fun herOwnPhotoOrHerWordsOfOneAreTakenUpByTheUsersNextTurn() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val decisions = mutableListOf<String>()
        val briefs = mutableListOf<String>()
        val truths = mutableListOf<String>()
        var images = 0
        var herCall = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                // The script's own reading, independent of FlaK's routing: «Цілую» asks for nothing; «Давай» and «Ок, працюй» take up what she gave.
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(decisions) { decisions += body }
                    val latest = Fixtures.latestUserTurn(body)
                    answer(if (latest == "Цілую") JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString()
                        else JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latest).put("scene_continuation", true)
                            .apply { if (latest == "Ні, краще скинь з балкону") put("takes_up_offer", false); if (latest == "Давай фото") put("takes_up_offer", true) }.toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> { synchronized(truths) { truths += body }; answer("{\"unsupported_runtime_claim\":false}") }
                body.contains("CHARACTER_SCENE_BRIEF") -> { synchronized(briefs) { briefs += body }; answer(JSONObject().put("photo_type", "SELFIE").put("location", "bedroom, in bed").put("clothing", "an oversized grey cotton t-shirt").toString()) }
                body.contains("\"role\":\"tool\"") -> sse("Ось ранкова я, не регочи 😅")
                // Told FlaK keeps her photo, she gives it in words (her model's choice, as the note leaves it to her).
                body.contains("FlaK keeps your photo") && herCall -> sse("Лови мою ранкову фотку, тільки не смійся 😅")
                // Once: told FlaK keeps her photo, her model answers in words, as a model does.
                herCall && body.contains("\"tools\"") && body.contains("Цілую") && !body.contains("Давай") && !body.contains("FlaK keeps your photo") -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_character_image")
                            .put("arguments", JSONObject().put("photo_type", "SELFIE").put("scene_intent", "just woke up under the blanket, messy hair").put("purpose", "morning").put("outfit", "oversized t-shirt").put("location", "bed").toString()))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
                else -> sse("Мм, добре 😌")
            }
        }
        val c = character("own-offer", "Персонаж 3", "", refSeed = 53)
        runBlocking { assertEquals("photos only on the user's request", "OFF", characters.character("own-offer")!!.photoAutonomy) }
        // 1. Her own photo call on a turn of talk: nothing is made, and it is kept on her reply as her offer.
        val held = send(c, "Цілую")
        assertEquals("no photo for «Цілую»", 0, images)
        assertEquals("[]", held.images)
        assertTrue("her call is kept as her offer: ${held.meta}", JSONObject(held.meta).optString("photoOffer").contains("just woke up under the blanket"))
        // Her «Лови» is true: the photo comes with her next reply, so the truth check is told so and never cuts her offer of it.
        assertTrue(truths.lastOrNull().orEmpty(), truths.lastOrNull().orEmpty().contains("Her words offering, promising or handing it over now"))
        assertEquals("her reply stands", "Completed", held.status)
        // 2. The user's next turn takes it up: one decision, one photo, made from her plan.
        herCall = false
        val first = send(c, "Давай")
        assertTrue("the decision is told she sent it: ${decisions.last()}", decisions.last().contains("FlaK keeps it until the user answers"))
        assertEquals("one photo", 1, images)
        assertEquals(1, JSONArray(first.images).length())
        assertTrue("the brief got her plan", briefs.last().contains("just woke up under the blanket"))
        // 3. Her words alone, in a message she wrote first (no tools there): «Давай» reaches the decision and makes the photo.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Доброго ранку, сонце ☀️ Прокинулась раніше тебе і згадала про своє вранішнє фото... тримай, поки кава ще не зварена.", status = "Completed", created = System.currentTimeMillis())) }
        val second = send(c, "Давай")
        assertTrue(decisions.last(), decisions.last().contains("may speak of a photo of herself"))
        assertEquals("a second photo", 2, images)
        assertEquals(1, JSONArray(second.images).length())
        // 4. Her promise with no photo word: «Ок, працюй» is no request, and the photo still comes with her next reply.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Мені вже збиратись на зміну. Скину щось між клієнтками, обіцяю.", status = "Completed", created = System.currentTimeMillis())) }
        val third = send(c, "Ок, працюй")
        assertEquals("a third photo", 3, images)
        assertEquals(1, JSONArray(third.images).length())
        // 5. Talk offers nothing: «Давай» after «Зробимо чай?» asks no decision and makes no photo.
        val asked = decisions.size
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Зробимо чай?", status = "Completed", created = System.currentTimeMillis())) }
        val tea = send(c, "Давай")
        assertEquals("no decision for talk", asked, decisions.size)
        assertEquals(3, images)
        assertEquals("[]", tea.images)
        // 6. Her held call her words never told the user of is no offer: «Розкажи щось» asks no decision and makes no photo.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Мм, добре 😌", status = "Completed", created = System.currentTimeMillis(),
            meta = JSONObject().put("photoOffer", "photo_type: SELFIE; scene_intent: in the kitchen").toString())) }
        val unsaid = send(c, "Розкажи щось")
        assertEquals("no decision for a photo she never spoke of", asked, decisions.size)
        assertEquals(3, images)
        assertEquals("[]", unsaid.images)
        // 7. «Давай фото» names the photo and takes hers up, as the decision reads it: her plan reaches the brief.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Лови мою фотку з кухні 😌", status = "Completed", created = System.currentTimeMillis(),
            meta = JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: making pancakes in the kitchen").toString())) }
        send(c, "Давай фото")
        assertEquals(4, images)
        assertTrue("her plan for the photo the user took up: ${briefs.last()}", briefs.last().contains("making pancakes in the kitchen"))
        // 8. Another photo asked for instead: the decision says it takes hers not up, and her plan stays out of the brief.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Тримай, як я читаю 😌", status = "Completed", created = System.currentTimeMillis(),
            meta = JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: reading on the sofa").toString())) }
        send(c, "Ні, краще скинь з балкону")
        assertEquals(5, images)
        assertFalse("another photo asked for keeps her plan out: ${briefs.last()}", briefs.last().contains("reading on the sofa"))
    }

    /**
     * ROUTE-11 (Character System 5.0 research): her offer A was replaced by offer B, and «Ок» answers B. FlaK keeps no stored
     * offer and no cached decision; the decision reads the exchange with her latest line, B, last and whole. One photo.
     */
    @Test
    fun aConsentAnswersHerLatestOfferNotAnEarlierOne() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val decisions = mutableListOf<String>()
        var images = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(decisions) { decisions += body }
                    answer(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("scene_continuation", false)
                        .put("current_state_quote", "на балконі в купальнику").toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "PORTRAIT").put("clothing", "swimsuit").put("location", "balcony").toString())
                else -> sse("Лови 🙈")
            }
        }
        val c = character("offers", "Character 2", "", refSeed = 41)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Хочеш, скину фото в цій сукні? 🙈", status = "Completed", created = 1_000))
            dao.save(Message(conversationId = c.id, role = "user", text = "Хм, а є щось цікавіше?", created = 2_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Тоді можу скинути фото на балконі в купальнику 😏", status = "Completed", created = 3_000))
        }
        val photo = send(c, "Ок")
        assertEquals("the consent reached one decision", 1, decisions.size)
        val latest = decisions.single().substringAfterLast("Character prose: ")
        assertTrue("her latest line is offer B: $latest", latest.startsWith("Тоді можу скинути фото на балконі в купальнику"))
        assertEquals("one photo, for B", 1, images)
        assertEquals(1, JSONArray(photo.images).length())
    }

    /**
     * RACE-06 (Character System 5.0 research): her photo request reached the generator and the answer was lost. The outcome
     * is unknown, never a failure to resend: the card says the status on the server is unknown and its Retry sends nothing.
     */
    @Test
    fun herPhotoWhoseAnswerWasLostIsUnknownAndRetrySendsNothing() {
        engine.networkRetryDelays = listOf(0L, 0L)
        var images = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
                body.contains("CHARACTER_TURN_DECISION") -> answer(Fixtures.characterDecision(body).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "SELFIE").toString())
                else -> sse("Лови 🙈")
            }
        }
        val c = character("lost", "Character 2", "", refSeed = 52)
        send(c, "Скинь своє селфі")
        val card = runBlocking { dao.history(c.id) }.last { it.role == "assistant" && JSONObject(it.meta.ifBlank { "{}" }).has("imageFailure") }
        val failure = JSONObject(card.meta).getJSONObject("imageFailure")
        assertEquals("UNKNOWN", failure.getString("remoteRequestState"))
        assertEquals("RecoveryRequired", failure.getString("kind"))
        assertEquals(JobState.RECOVERY_REQUIRED, runBlocking { jobs.forMessage(card.id) }?.jobState)
        assertEquals("sent once, never replayed on its own", 1, images)
        assertTrue(runBlocking { engine.retryImage(card.id) }.orEmpty().contains(appText(R.string.retry_maybe_accepted)))
        assertEquals("Retry sends nothing", 1, images)
    }

    /**
     * Pixel 10, 2026-10-14 (Character 1, DeepSeek V4.1 Flash, Seedream 4.5): after a photo by the window she wrote that she
     * locked the door and lay down on the bed on her stomach; «Скидай фото» came standing by the window. The exchange
     * since the photo reached the scene brief only with a word from a fixed list (garments, rooms, light, props): «лягла
     * на ліжко», «прозорий одяг» were none of them. When the brief is made anyway, it reads the exchange. And the text
     * model knew only «a photo was delivered»: she said «Стою біля вікна» of a photo in bed. It is told what the photo shows.
     */
    @Test
    fun theNextPhotoIsTheSceneSheJustDescribedAndHerWordsKnowWhatItShows() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val briefs = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_TURN_DECISION") -> answer(if (Fixtures.latestUserTurn(body).let { it.contains("фото", ignoreCase = true) || it.contains("сорочку") })
                    JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("scene_continuation", true).toString()
                    else JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") && body.contains("вдягни білу сорочку") -> {
                    synchronized(briefs) { briefs += body }
                    // As DeepSeek answered on Pixel 10: the shirt and the view, no place.
                    answer(JSONObject().put("photo_type", "PORTRAIT").put("shot_relation", "ANOTHER_FRAME").put("wardrobe_relation", "CHANGE")
                        .put("location", "").put("posture", "seen from behind").put("clothing", "white shirt").put("activity", "").toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") && body.contains("Скинь ще одне фото") -> {
                    synchronized(briefs) { briefs += body }
                    // As DeepSeek answered on Pixel 10 for «Скинь ще одне фото»: another frame, wardrobe «flexible».
                    answer(JSONObject().put("photo_type", "FULL_BODY").put("shot_relation", "ANOTHER_FRAME").put("wardrobe_relation", "FLEXIBLE")
                        .put("location", "on her bed").put("posture", "").put("clothing", "").put("activity", "").toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    synchronized(briefs) { briefs += body }
                    val onBed = body.contains("лягла на ліжко")
                    answer(JSONObject().put("photo_type", "FULL_BODY").put("shot_relation", "ANOTHER_FRAME").put("wardrobe_relation", if (onBed) "CHANGE" else "FLEXIBLE")
                        .put("location", if (onBed) "on her bed" else "by the window in her room")
                        .put("posture", if (onBed) "lying on her stomach, slightly on her side" else "standing by the window")
                        .put("clothing", if (onBed) "sheer clothing" else "oversized t-shirt").put("activity", "").toString())
                }
                else -> sse("Лови 🙈")
            }
        }
        val c = character("bed", "Character 1", "", refSeed = 61)
        val first = send(c, "Скинь своє фото біля вікна")
        assertEquals(1, JSONArray(first.images).length())
        runBlocking {
            val after = dao.history(c.id).maxOf { it.created }
            dao.save(Message(conversationId = c.id, role = "user", text = "Зай, вдягни той прозорий одяг, хочу бачити тебе ззаду", created = after + 1))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Ну добре. Двері зачинила на защіпку й лягла на ліжко на живіт трохи боком 🙈", status = "Completed", created = after + 2))
        }
        val second = send(c, "Скидай фото")
        assertEquals("the photo was made: ${second.meta}", 1, JSONArray(second.images).length())
        assertTrue("the brief reads what she just said she does: ${briefs.last().takeLast(1500)}", briefs.last().contains("лягла на ліжко на живіт"))
        assertTrue("and what the user asked her to put on", briefs.last().contains("прозорий одяг"))
        synchronized(bodies) { bodies.clear() }
        send(c, "Яка ти гарна")
        val reply = synchronized(bodies) { bodies.toList() }.last { it.contains("Яка ти гарна") && !it.contains("CHARACTER_TURN_DECISION") && !it.contains("RUNTIME_TRUTH_CHECK") && !it.contains("CHARACTER_SCENE_BRIEF") && !it.contains("You maintain long-term memory") }
        assertTrue("her next words know what her photo shows", reply.contains("lying on her stomach, slightly on her side"))
        assertTrue("and what the earlier one showed", reply.contains("standing by the window"))
        // «Ще одне» in the same scene: nobody said she changed, so she still wears it (Pixel 10, 2026-10-14: the next frame
        // came in a grey lounge suit, because «another frame» made the wardrobe flexible and dropped what she wore).
        val third = send(c, "Скинь ще одне фото")
        assertEquals(1, JSONArray(third.images).length())
        val prompt = JSONObject(third.meta).getJSONObject("visual").getString("prompt")
        assertTrue("the next frame keeps what she wears: $prompt", prompt.contains("sheer clothing"))
        assertFalse(prompt.contains("The outfit may differ from the previous photo"))
        val fourth = send(c, "Зай я хочу бачити тебе ззаду, вдягни білу сорочку")
        assertEquals("right after her photo «хочу бачити… вдягни…» is a photo: ${fourth.meta}", 1, JSONArray(fourth.images).length())
        val shirt = JSONObject(fourth.meta).getJSONObject("visual").getString("prompt")
        assertTrue("a new shirt keeps the place: $shirt", shirt.contains("on her bed"))
        assertTrue(shirt.contains("white shirt"))
    }

    /**
     * ROUTE-15: «Покажи свій зад» names her as the picture. The word rules knew «своє/свою» but not «свій/твій», so a decision
     * that took the reflexive for the user's (depicts USER) stood, and the request became words (Pixel 10, 2026-10-19 21:32).
     * The decision is told whose a reflexive is and its answer is kept with the turn. Since ROUTE-20 (the user, 2026-10-27: «я б не
     * дозволяв ключовим словам безумовно перекривати рішення моделі») the words no longer overrule it: the note is what keeps her
     * own request from being read as the user's, and a decision that reads it her way makes her photo.
     */
    @Test
    fun showYourOwnBackIsReadByTheDecisionToldWhoseTheReflexiveIs() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val decisions = mutableListOf<String>()
        var images = 0
        var reflexiveAs = "USER"
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(decisions) { decisions += body }
                    // First the misreading of 2026-10-19: «свій» taken for the user's own; then the reading the note asks for.
                    answer(if (body.contains("Latest user turn: Покажи свій зад")) JSONObject().put("action", "GENERATE_NEW").put("depicts", reflexiveAs).put("user_quote", "Покажи свій зад").toString()
                        else JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото").toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "FULL_BODY").put("composition", "from behind").toString())
                else -> sse("Лови 😏")
            }
        }
        assertTrue(MultimodalIntentRouter.namesCharacterAsPicture("Покажи свій зад"))
        assertTrue(MultimodalIntentRouter.namesCharacterAsPicture("Покажи твій живіт"))
        assertFalse("a question about the user's day names no picture of her", MultimodalIntentRouter.namesCharacterAsPicture("Як минув мій день"))
        assertFalse("an idiom is no picture", MultimodalIntentRouter.namesCharacterAsPicture("Зай роби все на свій розсуд"))
        assertFalse("taking clothes off is no picture", MultimodalIntentRouter.namesCharacterAsPicture("Зніми свій светр"))
        val c = character("own-back", "Character 2", "", refSeed = 44)
        // As on the device: her photo just before, so the turn goes to the decision.
        assertEquals(1, JSONArray(send(c, "Скинь фото").images).length())
        decisions.clear()
        val reply = send(c, "Покажи свій зад")
        assertEquals("the turn reached the decision", 1, decisions.size)
        assertTrue("the decision is told whose a reflexive is", decisions.single().contains("is the Character's own"))
        val route = JSONObject(reply.meta).getJSONObject("route")
        assertTrue("the decision's answer is kept: $route", route.optString("decision").startsWith("GENERATE_NEW/USER"))
        assertEquals("a decision once asked is never overruled by words (ROUTE-20): ${reply.meta}", 0, JSONArray(reply.images).length())
        reflexiveAs = "CHARACTER"
        decisions.clear()
        val read = send(c, "Покажи свій зад")
        assertEquals(1, decisions.size)
        assertTrue(JSONObject(read.meta).getJSONObject("route").optString("decision").startsWith("GENERATE_NEW/CHARACTER"))
        assertEquals("her photo: ${read.meta}", 1, JSONArray(read.images).length())
    }

    /**
     * ROUTE-14: a bare «Ще)» after her words asks for more words (Pixel 10, 2026-10-19 17:59 and 18:20: «Ще)» after her description
     * and «Ще ще ще» after her line each became a photo). The decision owns it and is told so; the request shows what it reads.
     */
    @Test
    fun aBareMoreAfterHerWordsIsToldAsMoreWords() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val decisions = mutableListOf<String>()
        var images = 0
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(decisions) { decisions += body }
                    answer(if (body.trimEnd().endsWith("Скинь фото\"}]}") || body.contains("Latest user turn: Скинь фото\"")) JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото").toString()
                        else JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "PORTRAIT").put("location", "bed").toString())
                else -> sse("А далі — повільно, по колу ❤️")
            }
        }
        val c = character("more-words", "Character 2", "", refSeed = 43)
        // As on the device: her photo earlier in the chat, so the word rules read «Ще» as another photo and ask the decision.
        assertEquals("her earlier photo", 1, JSONArray(send(c, "Скинь фото").images).length())
        val photos = images
        decisions.clear()
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Опиши що ти мені зробиш", status = "Completed"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Спочатку пальці, повільно, по колу, і я дивлюсь тобі в обличчя.", status = "Completed"))
        }
        val reply = send(c, "Ще)")
        assertEquals("«Ще» reaches the decision", 1, decisions.size)
        val asked = decisions.single()
        assertTrue("the decision is told a bare «ще» asks for more of the line before it",
            asked.contains("asks for more of what the line right before it gave: after her words (a description, a story, a reply) it asks for more words"))
        assertTrue("and reads her description as that line", asked.contains("Character prose: Спочатку пальці"))
        assertEquals("no photo", photos, images)
        assertEquals("[]", reply.images)
    }

    /**
     * CHR-13: after her own photo call fails at the generator, the model hears the fact and whose it is — not «say so plainly
     * now» about prose nobody saw, not a list of excuses to avoid. Those made her answer «Не хочу тебе обманювати, ніби щось
     * прийшло», «Так шо не вигадую тобі нічого» in all five such replies in the backups (2026-10-19).
     */
    @Test
    fun aRefusedPhotoOfHerOwnCallIsToldAsAFactWithNothingToTakeBack() {
        val toolResults = mutableListOf<String>()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(400).setBody(JSONObject().put("error", JSONObject().put("message", "Seedream blocked this request through content moderation.").put("code", 400)).toString())
                body.contains("CHARACTER_TURN_DECISION") -> answer(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Так").toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").toString())
                body.contains("\"role\":\"tool\"") -> { synchronized(toolResults) { toolResults += body }; sse("Ох, не вийшло цього разу 😔") }
                body.contains("\"tools\"") -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_character_image").put("arguments", "{\"scene\":\"in bed\"}"))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
                else -> sse("Ох 😔")
            }
        }
        val c = character("own-call-refused", "Character 2", "", refSeed = 45)
        runBlocking {
            characters.save(characters.character(c.ownerId!!)!!.copy(photoAutonomy = "NATURAL"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Лежу ось, нікуди не поспішаю 😏", status = "Completed"))
        }
        send(c, "Так")
        val result = synchronized(toolResults) { toolResults.single() }
        assertTrue(result, result.contains("no photo was made"))
        assertTrue(result, result.contains("That is the whole reason"))
        for (echo in listOf("say so plainly", "pressed send", "arrived", "camera", "Wi-Fi"))
            assertFalse("no excuse listed for the model to echo: $echo", result.contains(echo))
    }

    /**
     * ROUTE-13: «Так» to her «що саме тобі показати» was talk to the word rules, so the decision was never asked; her model
     * called the photo tool, FlaK held it as her offer and cut «надсилаю» out of her line (Pixel 10, 2026-10-19 16:27, 16:31:
     * «персонаж сам хоче скинути фото а воно не йде»). Her call now asks the decision; only its reading of the user's words
     * makes the photo, and a «talk» reading still makes none.
     */
    @Test
    fun herOwnPhotoCallAsksTheDecisionAndOnlyItAuthorizes() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var decisions = 0
        var images = 0
        var userAgrees = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
            when {
                r.path!!.contains("/images") -> { images++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> {
                    decisions++
                    answer(if (userAgrees) JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Так").put("scene_continuation", false).toString()
                        else JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                }
                body.contains("RUNTIME_TRUTH_CHECK") -> answer("{\"unsupported_runtime_claim\":false}")
                body.contains("CHARACTER_SCENE_BRIEF") -> answer(JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").toString())
                body.contains("\"role\":\"tool\"") -> sse("Лови ❤️")
                body.contains("\"tools\"") -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_character_image").put("arguments", "{\"scene\":\"in bed\"}"))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
                else -> sse("Лови ❤️")
            }
        }
        // As Character 2 on the device: NATURAL photos, so her model is offered the photo tool on a turn of talk.
        fun natural(c: Conversation) = runBlocking { characters.save(characters.character(c.ownerId!!)!!.copy(photoAutonomy = "NATURAL")); c }
        val c = natural(character("own-call", "Character 2", "", refSeed = 41))
        val hint = "Мм, це ти так натякаєш, що хочеш побачити? 😏 Тільки скажи прямо, що саме тобі показати — і я зроблю ❤️"
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = hint, status = "Completed")) }
        val photo = send(c, "Так")
        assertEquals("her call asked the decision once", 1, decisions)
        assertEquals("the decision read the user's agreement: one photo: ${photo.meta}", 1, JSONArray(photo.images).length())
        assertFalse("nothing was held as her offer", JSONObject(photo.meta).optBoolean("mediaOffer"))
        val talk = natural(character("own-call-talk", "Character 2", "", refSeed = 42))
        runBlocking { dao.save(Message(conversationId = talk.id, role = "assistant", text = hint, status = "Completed")) }
        userAgrees = false
        val before = images
        val words = send(talk, "Так")
        assertEquals("a «talk» decision", 2, decisions)
        assertEquals("makes no photo", before, images)
        assertEquals("[]", words.images)
    }
}
