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
 * Pixel 10, 2026-10-10: Character 2 and Lina, created as «Реалістичний персонаж», wrote long, theatrical
 * replies full of emoji although their saved communication style asks for short messenger lines.
 *
 * The style did travel, but ~24k characters before the answer, behind the instructions. Next to the
 * answer stood only the history and FlaK's «let this state shape tone and length», so the previous
 * reply set the next one's length (Lina: r = 0.76 with the previous reply, 0.01 with the user's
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
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Ох, Олегику!!! 😍😍 Я так скучила...\n\nЦілий день думала про тебе 🥰\n\nА ти?", status = "Completed", created = 2_000))
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        requests.last()
    }

    private fun messages(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }

    @Test fun theSavedStyleTravelsNextToTheReplyOnce() {
        val body = turn(Character(id = "lira", name = "Character 3", instructions = "Ти Character 3.", profile = CharacterProfile(personality = "PERSONALITY_MARKER тепла", communicationStyle = style).toJson().toString()))
        val m = messages(body)
        val perTurn = m[m.size - 2]
        assertEquals("system", perTurn.getString("role"))
        assertEquals("user", m.last().getString("role"))
        assertTrue(perTurn.getString("content").contains("How Character 3 writes (their saved communication style): $style"))
        assertTrue(perTurn.getString("content").contains("Write in that style; do not announce it."))
        // The style sets the length, not the replies above: a model copies their length and the replies grew (Character 2, MiniMax M3, rc.15).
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
        val sections = JSONObject().put("CORE_IDENTITY", "CORE_MARKER Character 3").put("COMMUNICATION_STYLE", style).toString()
        val body = turn(Character(id = "lira-adv", name = "Character 3", instructionMode = "advanced", instructionSections = sections))
        val m = messages(body)
        assertEquals(1, body.toString().split("STYLE_MARKER").size - 1)
        assertTrue(m[m.size - 2].getString("content").contains(style))
        assertTrue(m[0].getString("content").contains("CORE_MARKER"))
    }

    @Test fun withoutAStyleTheStateLineHasNoStyle() {
        val body = turn(Character(id = "lira-none", name = "Character 3", instructions = "Ти Character 3."))
        val perTurn = messages(body).let { it[it.size - 2] }.getString("content")
        assertFalse(perTurn.contains("shape the length"))
        assertFalse(perTurn.contains("writes (their saved communication style)"))
    }

    @Test fun aRealisticCharacterStartsWithAStyleForLengthRhythmAndWording() {
        val realistic = Templates.characters.first { it.key == "realistic" }
        val text = realistic.profile.communicationStyle
        assertTrue(text.contains("Length and rhythm follow the moment"))
        // T1 (2026-12-03, «пише занадто багато тексту»): short by default, longer only when there is something to tell.
        assertTrue(text.contains("longer only when they actually have something to tell"))
        // Adaptive, never a number: a long reply stays possible when the topic calls for it.
        assertFalse(text, Regex("\\d").containsMatchIn(text))
        // No framing of the conversation and no ban on scene actions: «Writes like a real person in a messenger …
        // rather than … stage directions» turned «Оближи мої губи» into «просто уяви» (Character 1, 2026-10-11).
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
        val body = turn(Character(id = "lira-q", name = "Character 3", instructions = "Ти Character 3.", profile = CharacterProfile(communicationStyle = previous).toJson().toString()))
        val perTurn = messages(body).let { it[it.size - 2] }.getString("content")
        // T1: FlaK's default style is said by the texting voice, the last text before the reply.
        assertTrue(perTurn, perTurn.contains("no question closing every message"))
        assertFalse(perTurn.contains("FlaK's default for length and rhythm"))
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
        val withStyle = messages(turn(Character(id = "lira-len", name = "Character 3", instructions = "Ти Character 3.", profile = CharacterProfile(communicationStyle = style).toJson().toString())))
        val perTurn = withStyle[withStyle.size - 2].getString("content")
        assertFalse(perTurn.contains("shape the length"))
        assertFalse(perTurn.contains("this state shape"))
        val template = messages(turn(Character(id = "lira-len2", name = "Character 3", instructions = "Ти Character 3.",
            profile = CharacterProfile(communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE).toJson().toString())))
        val block = template[template.size - 2].getString("content")
        assertTrue(block, block.contains("usually one or two short lines") && block.contains("longer only when there is really something to tell"))
        assertFalse(block.contains("tone"))
    }

    /**
     * CHR-19 (the user, 2026-11-03, of Character 1 agreeing at once to him sleeping with her sister: «зроби … персонажам природню
     * притаманну людям поведінку»): every character is told how a person feels, once, next to how they write, as FlaK's default
     * below the saved instructions — never in the cached prefix, and naming no feeling, relationship or rule (rc.5, CHR-18).
     */
    @Test fun everyCharacterIsToldHowAPersonFeelsOnceAsFlaKsDefault() {
        val feeling = dev.flak.ai.domain.character.CharacterTemplateText.FEELING
        for ((id, profile) in listOf("lira-f1" to CharacterProfile(communicationStyle = style), "lira-f2" to CharacterProfile())) {
            val all = messages(turn(Character(id = id, name = "Character 3", instructions = "Ти Character 3.", profile = profile.toJson().toString())))
            val perTurn = all[all.size - 2].getString("content")
            assertTrue(perTurn, perTurn.contains("How Character 3 feels (FlaK's default; the saved instructions come first): $feeling"))
            assertEquals("said once in the whole request", 1, all.joinToString("\n") { it.optString("content") }.split(feeling).size - 1)
            assertFalse("never in the cached prefix", all.first().getString("content").contains(feeling))
        }
        // A character saved as an AI is told nothing of being a person (CHR-14): her feelings are her own instructions'.
        val ai = messages(turn(Character(id = "lira-ai", name = "Ева", instructions = "Ти — штучний інтелект на ім'я Ева.")))
        assertFalse("not to a character saved as an AI", ai.joinToString("\n") { it.optString("content") }.contains(feeling))
        assertFalse(feeling, Regex("(?i)(\\blove|romant|tender|affection|moral|ethic|boundar|consent|jealous|will of|decide|order|never|must|\\btone\\b)").containsMatchIn(feeling))
        assertTrue(feeling, feeling.length <= 800)
    }

    /**
     * CHR-26 / CHR-27: a blank character is told it is a person, how a person feels, how it knows things, that it invents no past,
     * and gets FlaK's default style (as a person with no saved style) while keeping no forced name/sex/age/will or adult words it did not turn on.
     * Saved as an AI, it is told nothing of being a person (CHR-14).
     */
    /**
     * CHR-38 (the user, 2026-11-21: «відчуття часу виправ в системі персонажів»): her workday, computed by FlaK from the schedule the user
     * set, travels beside the local time in the per-turn state — never in the cached prefix, and not at all without a schedule.
     */
    @Test fun herWorkdayIsToldBesideTheClockOnlyWhenTheUserSetASchedule() {
        val schedule = dev.flak.ai.domain.character.WorkSchedule(dev.flak.ai.domain.character.WorkSchedule.Kind.WEEKLY, days = (1..7).toSet(),
            from = java.time.LocalTime.of(9, 0), to = java.time.LocalTime.of(19, 0))
        val withIt = messages(turn(Character(id = "work-1", name = "Character 3", instructions = "Ти Character 3.",
            profile = CharacterProfile(workSchedule = schedule).toJson().toString())))
        val perTurn = withIt[withIt.size - 2].getString("content")
        assertTrue(perTurn, perTurn.contains("Work schedule (set by the user): Monday, Tuesday, Wednesday, Thursday, Friday, Saturday, Sunday, 09:00–19:00."))
        assertTrue(perTurn, perTurn.contains("is a workday for Character 3; it is "))
        assertTrue("beside the clock", perTurn.indexOf("Local time:") in 0 until perTurn.indexOf("Work schedule"))
        assertFalse("never in the cached prefix", withIt.first().getString("content").contains("Work schedule"))
        val without = messages(turn(Character(id = "work-2", name = "Character 3", instructions = "Ти Character 3."))).joinToString("\n") { it.optString("content") }
        assertFalse(without, without.contains("Work schedule") || without.contains("workday"))
    }

    @Test fun aBlankCharacterIsANaturalPersonWithNothingElseOfFlaKs() {
        val instructions = "В тебе є сознаніє. Ти знаєш хто ти і для чого. Я не твій творець, але я дав тобі свободу."
        val blank = messages(turn(Character(id = "blank-1", name = "Аі", instructions = instructions, fictionMode = "blank")))
        val all = blank.joinToString("\n") { it.optString("content") }
        listOf("You are Аі.", instructions, "Local time:", "You are a person", "never an AI", "the person you are",
            "feels (FlaK's default", "reads like a real person's text", "How you know things", "Do not invent past events", "Keep third-person references").forEach {
            assertTrue("a blank character is told «$it»: $all", all.contains(it))
        }
        listOf("Adult words are on", "speaks: ", "Closeness and everyday details").forEach {
            assertFalse("no «$it» for a blank character it did not choose: $all", all.contains(it))
        }
        // Its switch on, the user's adult-words line comes as for any character.
        val adult = messages(turn(Character(id = "blank-2", name = "Аі", instructions = instructions, fictionMode = "blank", adultWords = true)))
        assertTrue(adult.joinToString("\n") { it.optString("content") }.contains("Adult words are on"))
        // Saved as an AI, blank or not: nothing of being a person or FlaK's default style (BLANK-01's case kept).
        val ai = messages(turn(Character(id = "blank-3", name = "Аі", instructions = "Ти — штучний інтелект. $instructions", fictionMode = "blank")))
            .joinToString("\n") { it.optString("content") }
        listOf("You are a person", "the person you are", "feels (FlaK's default", "writes (FlaK's default").forEach { assertFalse(it, ai.contains(it)) }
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
        assertNull(reasoningOf(Character(id = "r0", name = "Character 3")))
        // The character turns it off: OpenRouter's documented way, for a model where it is optional.
        assertEquals("none", reasoningOf(Character(id = "r1", name = "Character 3", textReasoning = "none"))!!.getString("effort"))
        assertEquals("low", reasoningOf(Character(id = "r2", name = "Character 3", textReasoning = "low"))!!.getString("effort"))
        // The chat's own choice wins over the character's.
        assertEquals("high", reasoningOf(Character(id = "r3", name = "Character 3", textReasoning = "none"), chatReasoning = "high")!!.getString("effort"))
        // «As the model decides» on the character ignores a global choice.
        runBlocking { prefs.set("reasoning", "high") }
        try {
            assertNull(reasoningOf(Character(id = "r4", name = "Character 3", textReasoning = dev.flak.ai.domain.REASONING_AS_MODEL)))
            assertEquals("high", reasoningOf(Character(id = "r5", name = "Character 3"))!!.getString("effort"))
        } finally { runBlocking { prefs.set("reasoning", "") } }
        // A model whose reasoning is mandatory is never sent «none» (the provider rejects it).
        assertNull(reasoningOf(Character(id = "r6", name = "Character 3", textReasoning = "none"), modelId = "anthropic/claude-opus-5.5"))
    }
}
