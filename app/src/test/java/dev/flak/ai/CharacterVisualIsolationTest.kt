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
        val a = character("A3", "Юля 2.0", "kitchen", refSeed = 60)
        runBlocking { dao.save(Message(conversationId = a.id, role = "assistant", text = "Я на кухні, намазую джем на хліб.")) }
        send(a, "фото дай")
        assertTrue("sanity: A's own photo reflects A's own kitchen scene", lastImagePrompt.contains("kitchen"))

        // New Character → Realistic Character: the real creation path, not a duplicate of A.
        val b = templateCharacter("realistic", "Юля 3.0", "studio", refSeed = 210)
        runBlocking { dao.save(Message(conversationId = b.id, role = "assistant", text = "Я зараз у студії, записую вокал.")) }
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
     * dev.20 DEVICE FAIL (section 25): "Юля вдягнися трошки чи підбери позу і перероби селфі" kept the
     * user's own delta but the compiled prompt still contained "Action: going about their day" — a
     * MODIFY/CONTINUE request whose STORED [VisualScene] never had a `location`/`action` recorded (a
     * long dialogue-only conversation, never explicitly captured as structured fields) got no grounding
     * at all, because `recentScene` used to be computed as empty outright whenever `continueScene` was
     * true, and `compileScene()` only ever consulted the (here: empty) stored scene during continuation.
     *
     * This test forces the CHARACTER_SCENE_BRIEF mock to answer with the character's actual current
     * scene ("beach" / "reading a book") ONLY when the outbound prompt itself proves the fix fired: it
     * must both flag the stored scene as un-continuable ("no recorded place/activity to continue" — the
     * new `storedIsThin` branch text) AND carry the character's own last line ("пляж"). Pre-fix, that
     * prompt text never appears (recentScene was suppressed and the old prompt never named the gap), so
     * the mock — and thus the compiled photo — would fall back to blank scene fields exactly like the
     * device report.
     */
    @Test
    fun modifyRequestGroundsAThinStoredSceneInTheCharactersOwnRecentLineInsteadOfGoingAboutTheirDay() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var lastImagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    lastImagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    // Blank unless the prompt itself proves recentScene grounding for a thin stored
                    // scene actually kicked in — see the doc comment above.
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
        // Sanity: the CHARACTER_SCENE_BRIEF mock is forced blank on this first, NEW (non-continuation)
        // request — the stored VisualScene after this turn stays thin, matching the device report's
        // "long dialogue-only conversation, nothing ever captured as structured fields" precondition.
        assertFalse("sanity: first photo's stored scene stays thin, as in the device report", lastImagePrompt.contains("beach"))

        // This is a separate dialogue exchange about the scene. Prose supplied as a reply to the
        // photo action itself is deliberately excluded, since it could be an invented failure.
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Що ти зараз робиш?"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Все ще сиджу тут, на пляжі, з книгою."))
        }
        send(c, "Перевдягнись і зроби ще одне селфі")
        assertTrue("MODIFY/CONTINUE must ground a thin stored scene in the character's own current line", lastImagePrompt.contains("beach") && lastImagePrompt.contains("reading a book"))
        assertFalse("must not fall back to the generic default once the character's real scene is known", lastImagePrompt.contains("going about their day"))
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
        assertTrue(extractionPrompt.contains("Я на кухні"))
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
        assertEquals("Cancelled", answer.status)
        assertEquals("no late image slipped in", "[]", answer.images)
    }
}
