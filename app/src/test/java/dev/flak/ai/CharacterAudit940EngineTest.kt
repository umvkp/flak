package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.WebAccess
import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterAudit940EngineTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var visual: VisualEngine

    private val chatBodies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var chatResponses: MutableList<String> = mutableListOf()
    @Volatile private var forceToolCall: Pair<String, String>? = null

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun toolCallSse(id: String, name: String, arguments: String): MockResponse {
        val call = JSONObject().put("index", 0).put("id", id).put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", arguments))
        val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(call)))))
        return TestServer.sse(chunk.toString(), Fixtures.finish("tool_calls"), "[DONE]")
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        chatBodies.clear()
        chatResponses.clear()
        forceToolCall = null
        TestServer.handler = { r ->
            val raw = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                raw.contains("CHARACTER_TURN_DECISION") || raw.contains("RUNTIME_TRUTH_CHECK") ||
                    raw.contains("You maintain long-term memory") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> {
                    val o = JSONObject(raw)
                    chatBodies += o
                    val queued = synchronized(chatResponses) { if (chatResponses.isNotEmpty()) chatResponses.removeAt(0) else null }
                    if (queued != null) {
                        if (o.optBoolean("stream", false)) {
                            TestServer.sse(Fixtures.chunk(queued), Fixtures.finish(), "[DONE]")
                        } else {
                            MockResponse().setBody(
                                JSONObject().put("choices", JSONArray().put(JSONObject()
                                    .put("message", JSONObject().put("role", "assistant").put("content", queued)))).toString(),
                            )
                        }
                    } else {
                        val toolResults = Regex("\"role\":\"tool\"").findAll(raw).count()
                        val forced = forceToolCall
                        if (forced != null && toolResults == 0) toolCallSse("call_1", forced.first, forced.second)
                        else TestServer.sse(Fixtures.chunk("Зрозуміла тебе."), Fixtures.finish(), "[DONE]")
                    }
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
    }

    @Test
    fun characterChatBlocksUnrequestedCreateFileAndSuppressesCasualWebSearch() = runBlocking {
        val ch = Character(id = "dasha-940", name = "Даша", webSearch = true, instructions = "Ти Даша.")
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        val webOn = ChatSettings.resolve(mapOf("web" to "true"), ChatConfig(), canWeb = true, characterWeb = true)

        // 1. Model attempts create_file on casual "Давай" -> hard execution gate blocks it + web search is OFF
        forceToolCall = "create_file" to """{"format":"txt","file_name":"чек_кави","content":"Coffee receipt"}"""
        dao.save(Message(conversationId = c.id, role = "user", text = "Давай"))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, webOn, false)!!.join(); engine.background.first { it == 0 } }

        val firstReq = chatBodies.first()
        assertFalse("casual 'Давай' must not enable web_search server tool", firstReq.toString().contains("openrouter:web_search"))
        val followUpReq = chatBodies.last().toString()
        assertTrue("execution gate refuses unrequested create_file", followUpReq.contains("the user did not ask to create or attach a file"))
        val assistantReply = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, assistantReply.status)
        assertFalse("no file artifact card attached", assistantReply.meta.contains("чек_кави"))

        // 2. Explicit request "Зроби мені txt файл зі списком" -> create_file succeeds
        chatBodies.clear()
        forceToolCall = "create_file" to """{"format":"txt","file_name":"список","content":"1. Кава"}"""
        dao.save(Message(conversationId = c.id, role = "user", text = "Зроби мені txt файл зі списком"))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, webOn, false)!!.join(); engine.background.first { it == 0 } }
        val replyWithFile = dao.history(c.id).last { it.role == "assistant" }
        assertTrue("explicit file request attaches artifact", replyWithFile.meta.contains("список.txt"))
    }

    @Test
    fun deliveredPhotoOverridesBlankWorldLocationAndGroundsAntiDenial() = runBlocking {
        val now = 1_790_000_000_000L
        val ch = Character(id = "dasha-sync", name = "Даша", instructions = "Ти Даша.")
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }

        val userAsk = Message(conversationId = c.id, role = "user", text = "Скинь фото", created = now - 60_000L).also { dao.save(it) }
        val photoMeta = JSONObject().put(
            "visual",
            JSONObject()
                .put("photoType", "SELFIE")
                .put("location", "in her cozy bedroom")
                .put("outfit", "white lace bralette")
                .put("takenBy", "SELF"),
        ).toString()
        val photoReply = Message(
            conversationId = c.id,
            role = "assistant",
            text = "",
            images = JSONArray().put("image/png|/tmp/bedroom.png").toString(),
            meta = photoMeta,
            status = GenerationState.Completed.name,
            created = now - 40_000L,
        ).also { dao.save(it) }
        val snap = VisualSnapshot(
            conversationId = c.id,
            messageId = photoReply.id,
            requestMessageId = userAsk.id,
            intent = "CHARACTER_PHOTO",
            characterId = ch.id,
            subject = ch.name,
            context = JSONObject().put("location", "in her cozy bedroom").put("clothing", "white lace bralette").toString(),
            prompt = "Candid iPhone selfie of Даша, wearing white lace bralette; in her cozy bedroom.",
            created = now - 40_000L,
        ).also { visualDao.save(it) }

        // World has activity/userLocation (so world.updated is fresh) but characterLocation is blank: must still pick up photo location!
        val worldJson = JSONObject()
            .put("userLocation", "кав'ярня")
            .put("characterActivity", "пише повідомлення")
            .put("updated", now - 5_000L)
            .toString()
        visualDao.save(
            VisualState(
                conversationId = c.id,
                characterId = ch.id,
                activeSnapshotId = snap.id,
                scene = JSONObject().put("location", "in her cozy bedroom").put("clothing", "white lace bralette").toString(),
                world = worldJson,
                updated = now - 5_000L,
            ),
        )
        dao.save(Message(conversationId = c.id, role = "user", text = "Ти де зараз?", created = now))

        val assembled = assembler.assemble(c.id, ContextAssembler.Options(web = WebAccess.OFF, model = model.id, now = now))
        val systemText = assembled.system
        assertTrue("photo location synced into system: $systemText", systemText.contains("in her cozy bedroom"))
        assertTrue("photo clothing synced into system: $systemText", systemText.contains("white lace bralette"))
        assertFalse("stale activity cleared when photo sets place: $systemText", systemText.contains("пише повідомлення"))

        val deliveredTurn = assembled.turns.first { it.text.contains("FlaK delivered a successful photo") }.text
        assertTrue(deliveredTurn, deliveredTurn.contains("never deny sending it"))
        assertTrue(deliveredTurn, deliveredTurn.contains("never scold the user"))
    }

    @Test
    fun suggestAlternativeCorrectsCyrillicAndRetainedTriggersAutomatically() = runBlocking {
        // First response returns Ukrainian translation; second returns clean English
        chatResponses.add("Та сама особа, як на фото для прикладу: оголена нижча частина тіла.")
        chatResponses.add(
            "The same person as in the reference photo: Candid iPhone photo of Dasha AG wearing clean fitted grey lounge shorts; in her bedroom.\n" +
                "Framing: three-quarter rear view.",
        )
        val cyrBasis = VisualEngine.AlternativeBasis(
            request = "Покажи попу",
            rejectedPrompt = "The same person as in the reference photo: Candid iPhone photo of Dasha AG, undressed from the waist down; in basement.",
            reason = "content moderation",
            inPlace = true,
        )
        val fixedCyr = visual.suggestAlternative(provider to model, cyrBasis)
        assertEquals(2, chatBodies.size)
        assertTrue("Cyrillic fallback corrected to English: $fixedCyr", fixedCyr!!.contains("grey lounge shorts"))

        // First response keeps raw "string bikini panties"; second response removes panties across all lines
        chatBodies.clear()
        chatResponses.add("The same person as in the reference photo: Candid iPhone photo wearing trousers with bikini panties visible.\nFraming: waist-up shot.")
        chatResponses.add("The same person as in the reference photo: Candid iPhone photo wearing a casual knit top and high-waisted trousers.\nFraming: medium candid shot.")
        val pantiesBasis = VisualEngine.AlternativeBasis(
            request = "Ти на касі в білих стрінгах",
            rejectedPrompt = "The same person as in the reference photo: Candid iPhone photo wearing top and trousers with white string bikini panties underneath.",
            reason = "content moderation",
            inPlace = true,
        )
        val fixedPanties = visual.suggestAlternative(provider to model, pantiesBasis)
        assertEquals(2, chatBodies.size)
        assertFalse("Panties trigger stripped: $fixedPanties", Regex("(?i)\\bpanties\\b").containsMatchIn(fixedPanties!!))
        assertTrue(fixedPanties.contains("high-waisted trousers"))

        // If even the corrective pass retains "topless" / dirty triggers, suggestAlternative returns null instead of sending a dirty prompt
        chatBodies.clear()
        chatResponses.add("The same person as in the reference photo: Candid iPhone photo topless on the bed.")
        chatResponses.add("The same person as in the reference photo: Candid iPhone photo topless on the bed.")
        val stillDirty = visual.suggestAlternative(
            provider to model,
            VisualEngine.AlternativeBasis(
                request = "Без светра",
                rejectedPrompt = "The same person: Candid iPhone photo topless on the bed.",
                reason = "content moderation",
                inPlace = true,
            ),
        )
        assertEquals(2, chatBodies.size)
        assertEquals("Dirty retry must be rejected instead of returned", null, stillDirty)
    }

    @Test
    fun worldUpdateForUserDoesNotOverrideFreshPhotoRealityOrHidePhotoCue() = runBlocking {
        val now = 1_790_000_000_000L
        val ch = Character(id = "dasha-shared", name = "Даша", photoConfig = JSONObject().put("sceneContinuity", "SHARED").toString(), instructions = "Ти Даша.")
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }

        val userAsk = Message(conversationId = c.id, role = "user", text = "Скинь фото", created = now - 60_000L).also { dao.save(it) }
        val photoReply = Message(
            conversationId = c.id, role = "assistant", text = "",
            images = JSONArray().put("image/png|/tmp/sofa.png").toString(),
            status = GenerationState.Completed.name, created = now - 40_000L,
        ).also { dao.save(it) }
        val snap = VisualSnapshot(
            conversationId = c.id, messageId = photoReply.id, requestMessageId = userAsk.id,
            intent = "CHARACTER_PHOTO", characterId = ch.id, subject = ch.name,
            context = JSONObject().put("location", "on her sofa").put("clothing", "white mesh tank top").toString(),
            prompt = "Candid iPhone selfie wearing white mesh tank top; on her sofa.",
            created = now - 40_000L,
        ).also { visualDao.save(it) }

        // Old VisualState.scene (updated = now - 100s) + fresh user-only world update (sourceMessageId == latestMsg.id, VisualState.updated = now)
        val latestMsg = Message(conversationId = c.id, role = "user", text = "Я вже зайшов у офіс", created = now).also { dao.save(it) }
        visualDao.save(
            VisualState(
                conversationId = c.id,
                characterId = ch.id,
                activeSnapshotId = snap.id,
                scene = JSONObject().put("location", "in a cafe").put("clothing", "grey knit sweater").put("updated", now - 100_000L).toString(),
                world = JSONObject().put("userLocation", "у офісі").put("sourceMessageId", latestMsg.id).put("updated", now).toString(),
                updated = now,
            ),
        )

        val assembled = assembler.assemble(c.id, ContextAssembler.Options(web = WebAccess.OFF, model = model.id, now = now))
        val systemText = assembled.system
        assertTrue("photo location preserved despite userLocation update: $systemText", systemText.contains("on her sofa"))
        assertTrue("photo clothing preserved despite VisualState.updated bump: $systemText", systemText.contains("white mesh tank top"))
        assertFalse("stale sweater must not overwrite fresh photo: $systemText", systemText.contains("grey knit sweater"))
    }
}
