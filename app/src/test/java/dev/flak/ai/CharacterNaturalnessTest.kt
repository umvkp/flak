package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.ContextAssembler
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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Naturalness audit (Pixel 10, 4.2.0-rc.7, 2026-10-12, `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` § 7). Character 2's chat after
 * rc.7: MiniMax M3 at a median 85 words a reply (23–45 before), «…» 6.8 times a reply, «Бляяя, мась…» opening 7 replies in
 * a row; DeepSeek V4.1 Flash at 47.5 words, «мась» in 95% of replies. Her instructions ask for «часто 1–4 речення» and no
 * long monologues. What FlaK added next to the reply on every turn:
 *
 * - the extractor's reading of her own heated replies, «aroused; energy: very high; enthusiasm: very high; social openness:
 *   very high» (0.99 on three dimensions), and the line «let the user's latest message and this state shape length and
 *   tone»: the reading of the last reply asked for a louder next one;
 * - a summary that named her lines «Character 2 (model-authored репліки)», FlaK's provenance word in her own context;
 * - with Assistant mode, «When the user entrusts you with a task, do it thoroughly and get it right: it is for them» on
 *   every line of a scene.
 *
 * No length limit, no style rule, no ban: the tests check that FlaK's own amplifiers are gone and that the character's
 * saved style and instructions travel as before. Mock provider only.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterNaturalnessTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine

    private lateinit var provider: ProviderEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var extraction = "{\"memories\":[]}"

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                isExtraction(body) -> plain(extraction)
                isSummary(body) -> plain("Вони говорили про вечір.")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Ага, мась)"), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)) }
    }

    private fun model(id: String) = runBlocking { dao.catalog(provider.id).first { it.id == id } }

    /** Character 2 as the user made her: her own instructions with their style, FlaK's template style in the profile, Adult Words and Assistant mode on. */
    private fun character2(id: String): Character = runBlocking {
        val c = Character(id = id, name = "Character 2", memoryMode = "AUTOMATIC", adultWords = true, assistantMode = true,
            instructions = "Ти — Character 2, дівчина Олега. Формат — месенджер: часто 1–4 речення; іноді один короткий рядок. Не пиши довгі красиві терапевтичні монологи.",
            profile = CharacterProfile(communicationStyle = CharacterTemplateText.STYLE).toJson().toString())
        characters.save(c)
        c
    }

    private fun chat(c: Character, vararg lines: Pair<String, String>, start: Long = System.currentTimeMillis() - 600_000): Conversation = runBlocking {
        val conv = Conversation.character(c).also { dao.save(it) }
        lines.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = conv.id, role = role, text = text, status = "Completed", created = start + i * 1000)) }
        conv
    }

    private fun turn(c: Conversation, text: String, modelId: String = "deepseek/deepseek-v4.1-flash", settings: ChatSettings = ChatSettings()): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model(modelId), settings)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isExtraction(it) && !isSummary(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun messages(body: JSONObject) = (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }
    private fun perTurn(body: JSONObject) = messages(body).let { it[it.size - 2] }.getString("content")
    private fun everything(body: JSONObject) = messages(body).joinToString("\n") { it.optString("content") }

    /** A state the extractor wrote from this chat's heated scene, as on the phone (0.99 on three dimensions). */
    private fun heated(c: Character, chat: String?, at: Long) = runBlocking {
        val s = StateSnapshot(mood = "aroused", energy = 0.99, enthusiasm = 0.99, openness = 0.99, readChat = chat, readAt = at)
        characters.save(CharacterState(c.id, state = s.toJson().toString(), relationship = """{"trust":0.9,"closeness":0.95}""", lastInteractionAt = at))
    }

    private val loud = Regex("mood: aroused|energy: very high|enthusiasm: very high|social openness: very high")

    /** A short command in the middle of a heated scene: nothing of FlaK's next to it turns it into a monologue. */
    @Test fun aShortCommandInAHeatedSceneGetsNoVolumeFromFlak() {
        val c = character2("short")
        val conv = chat(c, "user" to "Хочу тебе зай", "assistant" to "Бляяя, мась... я теж 🥵", "user" to "Вульгарна лексика де?", "assistant" to "Ой, ти ж знаєш, я можу і матом)")
        heated(c, conv.id, System.currentTimeMillis() - 60_000)
        val body = turn(conv, "Скажи)")
        val block = perTurn(body)
        assertFalse(block, loud.containsMatchIn(block))
        assertFalse(block, block.contains("this state shape"))
        assertFalse(block, block.contains("shape the length"))
        assertTrue(block, block.contains("longer only when there is really something to tell"))
        // No limit of FlaK's own and nothing taken from her: the scene and the words stay hers.
        assertFalse(body.has("max_tokens"))
        assertTrue(everything(body).contains("Adult words are on for you"))
        assertTrue(everything(body).contains("часто 1–4 речення"))
    }

    /** An ordinary conversation: the style travels once next to the reply, the assistant capability says facts only. */
    @Test fun anOrdinaryConversationCarriesTheStyleOnceAndNoServiceFraming() {
        val c = character2("ordinary")
        val conv = chat(c, "user" to "Я в лісах", "assistant" to "Ооо, ти в лісі. І голодний?")
        val body = turn(conv, "Та ні, нормально")
        val all = everything(body)
        // T1: FlaK's default style travels once, as the texting voice next to the reply.
        assertEquals(1, all.split("reads like a real person's text").size - 1)
        assertTrue(perTurn(body).contains("reads like a real person's text"))
        assertFalse(all, all.contains("it is for them"))
        assertFalse(all, all.contains("do it thoroughly"))
        // The tools stay offered and said as facts (Assistant mode is the user's choice).
        if (all.contains("Also available:")) assertTrue(all, all.contains("work something out, and get that right"))
    }

    /**
     * An emotional dialogue: the extraction that read the heated turns marks the state as theirs; the next request in the
     * same chat does not say that heat again, a new chat (where those turns are not) still gets her mood.
     */
    @Test fun anEmotionalReadingIsNotSaidAgainNextToItsOwnTurns() {
        val c = character2("emotional")
        runBlocking { characters.save(CharacterState(c.id, state = StateSnapshot(mood = "calm").toJson().toString(), lastInteractionAt = System.currentTimeMillis())) }
        val conv = chat(c, "user" to "Я тебе кохаю", "assistant" to "Мась... я зараз заплачу, я так тебе кохаю 😭")
        extraction = JSONObject().put("memories", JSONArray()).put("state", JSONObject().put("mood", "elated").put("energy", 0.25).put("enthusiasm", 0.25).put("openness", 0.25)).toString()
        runBlocking { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(conv.id)!!, provider, model("deepseek/deepseek-v4.1-flash"), withState = true) }
        val stored = StateSnapshot.parse(runBlocking { characters.state(c.id)!!.state })
        assertEquals(conv.id, stored.readChat)
        assertTrue(stored.readAt > 0)
        extraction = "{\"memories\":[]}"
        val same = perTurn(turn(conv, "І я"))
        assertFalse(same, same.contains("mood: elated"))
        // Another chat: the turns that moved her are not there, so her mood is.
        val other = chat(c, "user" to "Привіт", "assistant" to "Привіт)")
        val fresh = perTurn(turn(other, "Як ти?"))
        assertTrue(fresh, fresh.contains("mood: elated"))
    }

    /** A state written before 4.2.0-rc.8 (no readChat) goes by its focus, written in the same extraction runs. */
    @Test fun aStoredStateWithoutItsChatGoesByItsFocus() {
        val c = character2("legacy")
        val conv = chat(c, "user" to "Хочу тебе", "assistant" to "Бляяя, мась... 🥵")
        val legacy = JSONObject().put("mood", "aroused").put("energy", 0.99).put("enthusiasm", 0.99).put("openness", 0.99)
            .put("focus", "інтимна сцена").put("focusChat", conv.id).put("focusAt", System.currentTimeMillis() - 30_000)
        runBlocking { characters.save(CharacterState(c.id, state = legacy.toString(), lastInteractionAt = System.currentTimeMillis() - 30_000)) }
        val here = perTurn(turn(conv, "Ще"))
        assertFalse(here, loud.containsMatchIn(here))
        val elsewhere = perTurn(turn(chat(c, "user" to "Привіт", "assistant" to "Привіт)"), "Як ти?"))
        assertTrue(elsewhere, elsewhere.contains("mood: aroused"))
    }

    /** A long scene: the summary tells it as what happened, by name, never with FlaK's provenance word. */
    @Test fun aLongSceneIsSummarisedAsAPlainAccount() {
        val c = character2("long")
        val t = System.currentTimeMillis() - 600_000
        val conv = chat(c, *(0 until 2 + ContextAssembler.COMPACTION_BATCH + 4).map { i -> (if (i % 2 == 0) "user" else "assistant") to "рядок $i" }.toTypedArray(), start = t)
        turn(conv, "А тепер?", settings = ChatSettings(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2))
        val summary = bodies.first(::isSummary)
        assertTrue(summary, summary.contains("Character 2: рядок 1"))
        assertFalse(summary, summary.contains("model-authored"))
        assertTrue(summary.contains("plain account of what happened"))
        assertTrue(summary.contains("never label lines by who generated them"))
    }

    /** Switching models in one chat: the second model gets the same FlaK text, and the scene's heat is not restated for it. */
    @Test fun switchingModelsChangesNothingFlakSays() {
        val c = character2("switch")
        val conv = chat(c, "user" to "Хочу тебе", "assistant" to "Ммм, мась...")
        heated(c, conv.id, System.currentTimeMillis() - 60_000)
        val first = turn(conv, "Ще", modelId = "deepseek/deepseek-v4.1-flash")
        val second = turn(conv, "Ще раз", modelId = "openai/gpt-6-luna")
        fun flakText(body: JSONObject) = messages(body).filter { it.getString("role") == "system" }.joinToString("\n") { it.getString("content") }
            .replace(Regex("Local time: [^\n]*"), "").replace(Regex("Time since the previous message in this chat: [^\n]*"), "")
        assertEquals(flakText(first), flakText(second))
        assertFalse(loud.containsMatchIn(flakText(second)))
        // The first model's reply is the character's line in the second request, as said.
        assertTrue(messages(second).any { it.getString("role") == "assistant" && it.getString("content") == "Ага, мась)" })
    }

    /** Automatic state read in one chat does not inject "energy/enthusiasm/social openness: very high" hype into a fresh chat. */
    @Test fun crossChatStateDoesNotCarryHighEnthusiasmOrOpennessHypeIntoAFreshChat() {
        val c = character2("no-hype-carryover")
        val oldChat = chat(c, "user" to "Привіт", "assistant" to "Ой, рада тобі!")
        runBlocking {
            val s = StateSnapshot(mood = "playful", energy = 0.85, enthusiasm = 0.85, openness = 0.85, readChat = oldChat.id, readAt = System.currentTimeMillis() - 60_000)
            characters.save(CharacterState(c.id, state = s.toJson().toString(), lastInteractionAt = System.currentTimeMillis() - 60_000))
        }
        val fresh = chat(c)
        val block = perTurn(turn(fresh, "Як пройшов ранок?"))
        assertTrue("cross-chat mood stays available: $block", block.contains("mood: playful"))
        assertFalse("cross-chat enthusiasm hype must not flood new chat: $block", block.contains("enthusiasm: very high"))
        assertFalse("cross-chat social openness hype must not flood new chat: $block", block.contains("social openness: very high"))
    }
}
