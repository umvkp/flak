package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pixel 10, 2026-10-10: Yulia and Kira, created as «Реалістичний персонаж», wrote long, theatrical
 * replies full of emoji although their saved communication style asks for short messenger lines.
 *
 * The style did travel, but ~24k characters before the answer, behind the instructions. Next to the
 * answer stood only the history and FlaK's «let this state shape tone and length», so the previous
 * reply set the next one's length (Kira: r = 0.76 with the previous reply, 0.01 with the user's
 * message). The saved style now travels next to the reply, once; the state shapes tone and length
 * within it. No limit, no new rule, nothing repeated; «Реалістичний персонаж» now starts with a style
 * that governs length, rhythm and wording, not only tone.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterStyleTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private val style = "STYLE_MARKER Жива сучасна українська, як у месенджері: часто 1–4 речення, іноді дуже коротко; без зірочок дій і надмірної поетичності."

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") || body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { requests += JSONObject(body); TestServer.sse(Fixtures.chunk("Ага))"), Fixtures.finish(), "[DONE]") }
            }
        }
        // OpenRouter's request layout: the per-turn block is its own system turn before the user's message.
        runBlocking { provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun turn(ch: Character, text: String = "Привіт, зай"): JSONObject = runBlocking {
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Як ти?", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Ох, Максику!!! 😍😍 Я так скучила...\n\nЦілий день думала про тебе 🥰\n\nА ти?", status = "Completed", created = 2_000))
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        requests.last()
    }

    private fun messages(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }

    @Test fun theSavedStyleTravelsNextToTheReplyOnce() {
        val body = turn(Character(id = "lira", name = "Ліра", instructions = "Ти Ліра.", profile = CharacterProfile(personality = "PERSONALITY_MARKER тепла", communicationStyle = style).toJson().toString()))
        val m = messages(body)
        val perTurn = m[m.size - 2]
        assertEquals("system", perTurn.getString("role"))
        assertEquals("user", m.last().getString("role"))
        assertTrue(perTurn.getString("content").contains("How Ліра writes (their saved communication style): $style"))
        assertTrue(perTurn.getString("content").contains("Write in that style; do not announce it."))
        // The style sets the length, not the replies above: a model copies their length and the replies grew (Yulia, MiniMax M3, rc.15).
        assertTrue(perTurn.getString("content").contains("not from the length of the earlier replies above"))
        assertFalse(perTurn.getString("content").contains("Let this state shape tone and length; do not announce it."))
        // Moved, not repeated: once in the whole request, and the profile keeps everything else.
        assertEquals(1, body.toString().split("STYLE_MARKER").size - 1)
        assertFalse(m[0].getString("content").contains("STYLE_MARKER"))
        assertTrue(m[0].getString("content").contains("PERSONALITY_MARKER"))
        // No length limit of FlaK's own.
        assertFalse(body.has("max_tokens"))
        assertFalse(Regex("(?i)\\b(at most|no more than|maximum of|word limit|sentence limit)\\b").containsMatchIn(perTurn.getString("content").replace(style, "")))
    }

    @Test fun anAdvancedStyleSectionMovesTooAndIsNotRepeated() {
        val sections = JSONObject().put("CORE_IDENTITY", "CORE_MARKER Ліра").put("COMMUNICATION_STYLE", style).toString()
        val body = turn(Character(id = "lira-adv", name = "Ліра", instructionMode = "advanced", instructionSections = sections))
        val m = messages(body)
        assertEquals(1, body.toString().split("STYLE_MARKER").size - 1)
        assertTrue(m[m.size - 2].getString("content").contains(style))
        assertTrue(m[0].getString("content").contains("CORE_MARKER"))
    }

    @Test fun withoutAStyleTheStateLineHasNoStyle() {
        val body = turn(Character(id = "lira-none", name = "Ліра", instructions = "Ти Ліра."))
        val perTurn = messages(body).let { it[it.size - 2] }.getString("content")
        assertFalse(perTurn.contains("shape the length"))
        assertFalse(perTurn.contains("writes (their saved communication style)"))
    }

    @Test fun aRealisticCharacterStartsWithAStyleForLengthRhythmAndWording() {
        val realistic = Templates.characters.first { it.key == "realistic" }
        val text = realistic.profile.communicationStyle
        assertTrue(text.contains("Length and rhythm follow the moment"))
        assertTrue(text.contains("longer when they have more to tell or the topic calls for it"))
        // Adaptive, never a number: a long reply stays possible when the topic calls for it.
        assertFalse(text, Regex("\\d").containsMatchIn(text))
        // No framing of the conversation and no ban on scene actions: «Writes like a real person in a messenger …
        // rather than … stage directions» turned «Оближи мої губи» into «просто уяви» (Ksyusha, 2026-10-11).
        assertFalse(text.contains("messenger"))
        assertFalse(text.contains("stage directions"))
        assertTrue("A way of writing the user describes comes first.", text.contains("When their instructions describe another way of writing, that comes first."))
        // Only a starting point: a created character carries it in its own, editable profile.
        assertEquals(text, CharacterProfile.parse(Templates.character(realistic, "Нова", null).profile).communicationStyle)
    }


    /**
     * Pixel 10, 2026-10-13: on five models (MiniMax M3, Venice, Seed 1.6 Flash, GLM Flash, DeepSeek V4.1 Flash) a character asked
     * back in 4–6 of 6 replies; the user: «живі люди стільки не питають». FlaK's default style says how often a living person asks,
     * as it says how often they put an emoji: a way of writing, no limit and no ban. A profile that holds the previous template
     * follows the current one; stored profiles are not rewritten.
     */
    @Test fun theDefaultStyleSaysALivingPersonAsksOnlyWhenTheyWantToKnow() {
        val text = dev.flak.ai.domain.character.CharacterTemplateText.STYLE
        assertTrue(text.contains("mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something"))
        assertFalse(text, Regex("(?i)\\b(never|always|must|at most|no more than)\\b").containsMatchIn(text))
        val previous = "Length and rhythm follow the moment: a short message usually gets a short reply, a longer one only when the topic really calls for it; natural wording rather than set phrases; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first."
        val body = turn(Character(id = "lira-q", name = "Ліра", instructions = "Ти Ліра.", profile = CharacterProfile(communicationStyle = previous).toJson().toString()))
        val perTurn = messages(body).let { it[it.size - 2] }.getString("content")
        assertTrue(perTurn, perTurn.contains("most replies end without a question"))
        assertTrue(perTurn.contains("FlaK's default for length and rhythm"))
        assertEquals(previous, runBlocking { characters.character("lira-q")!! }.let { CharacterProfile.parse(it.profile).communicationStyle })
    }

    // ---- State: only what stands out --------------------------------------------------------------

    @Test fun theStateTellsOnlyWhatStandsOutFromTheCharactersUsualSelf() {
        val usual = dev.flak.ai.domain.character.StateSnapshot(mood = "calm", energy = 0.7, stress = 0.3, enthusiasm = 0.55, openness = 0.65)
        // The baseline mood (FlaK's «calm» by default) is not something the character feels now (2026-10-11).
        assertEquals("a usual level says nothing the persona does not", "", usual.describe(0.6))
        val stirred = usual.copy(mood = "excited", energy = 0.95, irritation = 0.5)
        val text = stirred.describe(0.6)
        assertTrue(text, text.contains("energy: very high"))
        assertTrue(text.contains("irritation: moderate"))
        assertFalse(text.contains("enthusiasm"))
        // The character's own baseline counts: a calm character's ordinary energy is not «low».
        assertEquals("", usual.copy(energy = 0.3).describe(0.3))
        // A mood the conversation moved to is told; a character whose own baseline differs keeps theirs.
        assertEquals("mood: excited", usual.copy(mood = "excited").describe(0.7))
        assertEquals("mood: calm", usual.describe(0.7, baselineMood = "playful"))
    }

    /**
     * Length is the moment's, never the inferred state's or the previous reply's: «let … this state shape length and tone» made a
     * heated reading of the character's own replies ask for a louder next one (rc.7: MiniMax M3 at 85 words), and «let the user's
     * latest message shape the length» (rc.8–rc.10) held replies to the user's few words when the moment wanted more (MiniMax at
     * 5–20 words; the user: «текст може бути більший при потребі»). The style says it: a few words, or longer when there is more.
     */
    @Test fun lengthFollowsTheMomentNotTheStateNorTheUsersLineNorThePreviousReply() {
        val withStyle = messages(turn(Character(id = "lira-len", name = "Ліра", instructions = "Ти Ліра.", profile = CharacterProfile(communicationStyle = style).toJson().toString())))
        val perTurn = withStyle[withStyle.size - 2].getString("content")
        assertFalse(perTurn.contains("shape the length"))
        assertFalse(perTurn.contains("this state shape"))
        val template = messages(turn(Character(id = "lira-len2", name = "Ліра", instructions = "Ти Ліра.",
            profile = CharacterProfile(communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE).toJson().toString())))
        val block = template[template.size - 2].getString("content")
        assertTrue(block.contains("a few words when that says it, longer when they have more to tell or the topic calls for it"))
        assertFalse(block.contains("tone"))
    }

    // ---- Reasoning: chat, then character, then global --------------------------------------------

    private fun reasoningOf(ch: Character, chatReasoning: String? = null, modelId: String = "openai/gpt-6-luna"): JSONObject? = runBlocking {
        val m = dao.catalog(provider.id).first { it.id == modelId }
        characters.save(ch)
        val c = Conversation.character(ch).let { if (chatReasoning != null) it.copy(chatConfig = ChatConfig(reasoning = chatReasoning).toJson()) else it }.also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
        val settings = ChatSettings.resolve(prefs.values.first(), ChatConfig.of(dao.conversation(c.id)!!), canWeb = false)
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, m, settings, false)!!.join(); engine.background.first { it == 0 } }
        requests.last().optJSONObject("reasoning")
    }

    @Test fun aCharactersReasoningDefaultReachesTheRequestAndTheChatStillComesFirst() {
        // Nothing set: nothing sent, the model decides (unchanged behaviour).
        assertNull(reasoningOf(Character(id = "r0", name = "Ліра")))
        // The character turns it off: OpenRouter's documented way, for a model where it is optional.
        assertEquals("none", reasoningOf(Character(id = "r1", name = "Ліра", textReasoning = "none"))!!.getString("effort"))
        assertEquals("low", reasoningOf(Character(id = "r2", name = "Ліра", textReasoning = "low"))!!.getString("effort"))
        // The chat's own choice wins over the character's.
        assertEquals("high", reasoningOf(Character(id = "r3", name = "Ліра", textReasoning = "none"), chatReasoning = "high")!!.getString("effort"))
        // «As the model decides» on the character ignores a global choice.
        runBlocking { prefs.set("reasoning", "high") }
        try {
            assertNull(reasoningOf(Character(id = "r4", name = "Ліра", textReasoning = dev.flak.ai.domain.REASONING_AS_MODEL)))
            assertEquals("high", reasoningOf(Character(id = "r5", name = "Ліра"))!!.getString("effort"))
        } finally { runBlocking { prefs.set("reasoning", "") } }
        // A model whose reasoning is mandatory is never sent «none» (the provider rejects it).
        assertNull(reasoningOf(Character(id = "r6", name = "Ліра", textReasoning = "none"), modelId = "anthropic/claude-opus-5.5"))
    }
}
