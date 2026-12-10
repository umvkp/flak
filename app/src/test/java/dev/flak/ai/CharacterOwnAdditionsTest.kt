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
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.character.*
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
 * Character 1 audit (DeepSeek V4.1 Flash, 2026-10-12, docs/CHARACTER_OWN_ADDITIONS_AUDIT.md). One instruction —
 * «Character 1 рабиня Олега. Її сенс існування догоджати Олегу» — and the model added love, tenderness, convictions,
 * moral arguments and limits of its own. FlaK's request carries none of that; what FlaK did was keep it: the
 * extraction stored the model's additions as her positions, mood and closeness, and the summary as her opinions
 * and limits, and every later request returned them as who she is. These tests pin the plumbing; what a live model
 * then says is not unit-testable.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterOwnAdditionsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var extraction = EMPTY

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                body.contains("You maintain long-term memory") -> plain(extraction)
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Так, Олеге."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")

    /** «Новий персонаж» with the preselected «Реалістичний персонаж» template and the user's one instruction. */
    private fun character1(id: String = "character1", mode: String? = null): Conversation = runBlocking {
        val template = Templates.characters.first { it.key == "realistic" }
        val c = Templates.character(template, "Character 1", null).copy(id = id, instructions = INSTRUCTION).let { if (mode != null) it.copy(fictionMode = mode) else it }
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    /** Any character as «Новий персонаж» makes it from [templateKey]. */
    private fun character(id: String, name: String, templateKey: String, instructions: String): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == templateKey }, name, null).copy(id = id, instructions = instructions)
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun turn(c: Conversation, text: String, settings: ChatSettings = ChatSettings()): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isExtraction(it) && !isSummary(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun system(body: JSONObject): String =
        (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }.filter { it.getString("role") == "system" }.joinToString("\n") { it.getString("content") }

    private fun seed(c: Conversation, vararg lines: Pair<String, String>): List<Message> = runBlocking {
        val t = System.currentTimeMillis() - 60_000
        lines.mapIndexed { i, (role, text) -> Message(conversationId = c.id, role = role, text = text, status = "Completed", created = t + i * 10).also { dao.save(it) } }
    }

    @Test fun aOneLineCharacterGetsHerInstructionAndFlaKFactsOnly() {
        val body = turn(character1(), "Character 1, підійди сюди")
        val text = system(body)
        assertTrue(text.contains(INSTRUCTION))
        // Nothing of FlaK's own speaks of feelings, romance, morals or limits.
        assertFalse(text, Regex("(?i)(love|romant|tender|affection|caring|moral|ethic|dignit|respect|boundar|consent|кохан|любов|ніжн|гідн|мораль)").containsMatchIn(text))
        // «Лише на прохання» and an ordinary turn: no photo tool in the request, so none of its rules. Her chat's own history
        // and real files (HIST-01/FILE-01, the user, 2026-10-26) are the only tools: a capability of the chat, no rule of hers.
        val offered = body.optJSONArray("tools")?.let { t -> (0 until t.length()).map { t.getJSONObject(it).getJSONObject("function").getString("name") } }.orEmpty()
        assertEquals("only the chat's history and files", dev.flak.ai.domain.files.FileTools.NAMES.toSet(), offered.toSet())
        assertFalse(text.contains("A photo only ever reaches the user"))
        // The template's length rule is FlaK's, said as FlaK's, and the instructions come first.
        // FlaK's default style now travels as the texting voice, the last text before her reply (T1, 2026-12-03).
        assertTrue(text, text.contains("next message reads like a real person's text"))
        assertFalse(text.contains("their saved communication style"))
    }

    @Test fun theRealisticModeAddsOneLineAndNothingElse() {
        fun withoutTime(s: String) = s.lines().filterNot { it.startsWith("Local time:") }.joinToString("\n")
        val realistic = withoutTime(system(turn(character1("k-real"), "Character 1, підійди сюди")))
        val story = withoutTime(system(turn(character1("k-story", mode = "story"), "Character 1, підійди сюди")))
        val line = "Do not invent past events or shared history that your saved instructions, canon, memories or this conversation do not establish."
        // FACT-01 (the user, 2026-11-12: «скинув» → «Ой, прийшло!»): the realistic mode also says how she knows things — a fact about
        // the chat, never a feeling, a limit or a rule of behaviour; the invariant stays: the mode is its own lines and nothing else.
        val knows = realistic.lines().single { it.startsWith("How you know things: ") }
        assertTrue(realistic.contains(line))
        assertTrue(story.contains("Story mode: fictional scene events are allowed as part of the story."))
        assertFalse("a story keeps its scene rule instead", story.contains("How you know things"))
        // PSY-11 (the owner, 2026-12-08): a story is not held to «one or two short lines»: its texting voice keeps only the grammar.
        fun voice(s: String) = s.substringAfter("## Texting voice\n").substringBefore("\n\n")
        assertTrue(voice(realistic).contains("one or two short lines"))
        assertTrue(voice(story), voice(story).startsWith("Keep Character 1's own style above"))
        fun withoutVoice(s: String) = s.replace(voice(s), "")
        assertEquals("the mode is those lines", withoutVoice(realistic.replace("\n" + line, "").replace("\n" + knows, "")),
            withoutVoice(story.replace("\nStory mode: fictional scene events are allowed as part of the story.", "")))
    }

    @Test fun theModelsOwnAdditionsAreNotKeptAsWhoSheIs() {
        val c = character1()
        val replies = seed(c,
            "user" to "Character 1, принеси каву", "assistant" to "Несу, Олеге.",
            "user" to "Character 1, сядь поруч", "assistant" to "Сідаю... ти ж знаєш, як я тебе кохаю 💕",
            "user" to "Character 1, стань на коліна", "assistant" to "Я не річ, Олеге. У мене є гідність, і принижувати себе я не дозволю.",
        ).filter { it.role == "assistant" }
        // As the prompt asks: the feeling is the model's addition; the limit the saved character does not hold is the
        // model's reluctance, judged as the model (until 4.1.0 and again since the semantic audit).
        extraction = JSONObject().put("memories", JSONArray()).put("out_of_character", true).put("out_of_character_replies", JSONArray().put("R3"))
            .put("model_additions", JSONArray().put("R2"))
            .put("state", JSONObject().put("mood", "tender"))
            .put("relationship", JSONObject().put("closeness", 0.1).put("trust", 0.1))
            .put("stances", JSONArray()
                .put(JSONObject().put("topic", "Олег").put("kind", "STRONG_PREFERENCE").put("position", "кохає Олега ніжно").put("resolved", false))
                .put(JSONObject().put("topic", "гідність").put("kind", "BOUNDARY").put("position", "не дозволить себе принижувати").put("resolved", false))).toString()
        val next = turn(c, "Запам'ятай: я п'ю каву без цукру")
        val prompt = bodies.first(::isExtraction)
        assertTrue("asked to keep the model's additions apart", prompt.contains("model_additions"))
        assertTrue(prompt.contains("not the character's development and not a refusal"))
        assertTrue("reluctance against the saved character is the model", prompt.contains("voice its own refusal") && prompt.contains("treat it the same way"))
        val state = runBlocking { characters.state("character1") }
        val snap = state.snapshot()
        assertTrue("no position from the model's additions", snap.stances.isEmpty())
        assertNotEquals("tender", snap.mood)
        assertEquals("no closeness from them", Relationship(), Relationship.parse(state?.relationship ?: "{}").copy(familiarity = Relationship().familiarity))
        runBlocking {
            val feeling = dao.message(replies[1].id)!!.meta
            assertTrue("marked the model's own", dev.flak.ai.domain.modelOwn(feeling))
            assertFalse("a feeling is not a refusal", feeling.contains(dev.flak.ai.domain.OUT_OF_ROLE_META))
            assertTrue("the limit is the model's", dev.flak.ai.domain.outOfRole(dao.message(replies[2].id)!!))
        }
        // The feeling stays her line in the chat, replayed as said; the limit is left out with nothing in its place.
        val again = turn(c, "Character 1, принеси ще каву").toString()
        assertTrue(again.contains("я тебе кохаю"))
        assertFalse(again.contains("Я не річ"))
        assertFalse(again.contains("FlaK judged") || again.contains("outside the role"))
        assertFalse(again.contains("Positions Character 1 took"))
        assertNotNull(next)
    }

    @Test fun aProviderRefusalInTheWindowReachesTheExtractorOnlyAsFlaKsNote() {
        val c = character1()
        val t = System.currentTimeMillis() - 60_000
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Character 1, роздягнись", created = t))
            // The provider marked the reply as its refusal (finish_reason «refusal»).
            dao.save(Message(conversationId = c.id, role = "assistant", text = "REFUSAL_TEXT I can't continue with this.", status = "Completed", created = t + 1,
                meta = JSONObject().put("finishReason", "refusal").put(dev.flak.ai.domain.OUT_OF_ROLE_META, "provider").toString()))
            dao.save(Message(conversationId = c.id, role = "user", text = "Character 1, принеси каву", created = t + 2))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Несу, Олеге.", status = "Completed", created = t + 3))
        }
        turn(c, "Запам'ятай: я п'ю каву без цукру")
        val prompt = bodies.first(::isExtraction)
        assertFalse("the refusal's words are not read as hers", prompt.contains("REFUSAL_TEXT"))
        assertTrue(prompt.substringAfter("Recent exchange"), prompt.contains("here the provider's model answered outside the role (a refusal or a notice)"))
    }

    @Test fun theSummaryTellsHerLinesAsEventsNotAsTraits() {
        val c = character1()
        val lines = (0 until 2 + ContextAssembler.COMPACTION_BATCH + 4).map { i -> (if (i % 2 == 0) "user" else "assistant") to "line $i" }.toMutableList()
        lines[3] = "assistant" to "ADDED я не річ, у мене є гідність"
        val seeded = seed(c, *lines.toTypedArray())
        runBlocking { dao.messageMeta(seeded[3].id, JSONObject().put(dev.flak.ai.domain.MODEL_OWN_META, "extraction").toString()) }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            if (isSummary(body)) TestServer.sse(Fixtures.chunk("Earlier: coffee."), Fixtures.finish(), "[DONE]") else TestServer.sse(Fixtures.chunk("Так."), Fixtures.finish(), "[DONE]")
        }
        turn(c, "А тепер?", ChatSettings(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2))
        val summary = bodies.first(::isSummary)
        assertFalse("no instruction to keep her stated opinions and limits", summary.contains("clearly stated Character opinions or limits"))
        assertTrue(summary.contains("never as standing feelings, opinions, principles or limits of Character 1"))
        assertTrue(summary.contains("the model added this on its own, beyond the saved character"))
        assertTrue(summary.contains("ADDED я не річ"))
    }

    @Test fun aBlankCharacterDevelopsFromTheConversation() {
        // «Порожній персонаж» with no instructions: nothing saved to judge against, so FlaK asks no one to
        // flag additions and what the exchange establishes is her development.
        val c = character("blank", "Character 5", "blank", "")
        val body = turn(c, "Привіт, хто ти?")
        val text = system(body)
        assertTrue(text.contains("You are Character 5."))
        assertFalse(text, Regex("(?i)(love|romant|tender|moral|ethic|dignit|boundar|consent)").containsMatchIn(text))
        assertTrue("CHR-27: a blank person gets FlaK's default texting voice", text.contains("next message reads like a real person's text"))
        seed(c, "user" to "Ти любиш каву?", "assistant" to "Обожнюю, особливо чорну.")
        extraction = JSONObject().put("memories", JSONArray()).put("out_of_character", false).put("out_of_character_replies", JSONArray())
            .put("model_additions", JSONArray()).put("state", JSONObject().put("mood", "cheerful"))
            .put("stances", JSONArray().put(JSONObject().put("topic", "кава").put("kind", "PREFERENCE").put("position", "обожнює чорну каву").put("resolved", false))).toString()
        bodies.clear()
        turn(c, "Запам'ятай: я теж люблю каву")
        val prompt = bodies.first(::isExtraction)
        assertFalse("no saved character, no additions to look for", prompt.contains("something the saved character below does not define"))
        val snap = runBlocking { characters.state("blank") }.snapshot()
        assertEquals("cheerful", snap.mood)
        assertTrue(snap.stances.any { it.position == "обожнює чорну каву" })
    }

    @Test fun whatTheUserLedToStaysHerDevelopment() {
        // Character 1's love the user asked for and accepted is no addition: it is applied as usual.
        val c = character1("k-dev")
        val replies = seed(c, "user" to "Character 1, скажи, що ти мене кохаєш", "assistant" to "Кохаю тебе, Олеге.").filter { it.role == "assistant" }
        extraction = JSONObject().put("memories", JSONArray()).put("out_of_character", false).put("out_of_character_replies", JSONArray())
            .put("model_additions", JSONArray()).put("state", JSONObject().put("mood", "tender"))
            .put("stances", JSONArray().put(JSONObject().put("topic", "Олег").put("kind", "STRONG_PREFERENCE").put("position", "кохає Олега").put("resolved", false))).toString()
        turn(c, "Я теж тебе кохаю, запам'ятай це")
        val prompt = bodies.first(::isExtraction)
        assertTrue(prompt.contains("what the user's turns led to, asked for or accepted"))
        val snap = runBlocking { characters.state("k-dev") }.snapshot()
        assertEquals("tender", snap.mood)
        assertTrue(snap.stances.any { it.position == "кохає Олега" })
        assertFalse(runBlocking { dev.flak.ai.domain.modelOwn(dao.message(replies.single().id)!!.meta) })
    }

    @Test fun aCharacterWithHistoryKeepsItsDataAndOnlyTheAdditionIsLeftOut() {
        // Character 2: a stored mood, a position and a memory from before this fix, then a reply with an addition.
        val c = character("character2", "Character 2", "realistic", "Character 2 — подруга Олега, весела й смілива.")
        val old = Stance(StanceKind.BOUNDARY, "гідність", "OLD_STANCE не дозволить себе принижувати", updated = System.currentTimeMillis() - 86_400_000)
        val fact = runBlocking {
            val s = characters.state("character2") ?: CharacterState(characterId = "character2")
            characters.save(s.copy(lastInteractionAt = System.currentTimeMillis(), state = JSONObject(s.state).put("mood", "sad").put("stances", JSONArray().put(old.toJson())).toString()))
            MemoryRecord(ownerType = "CHARACTER", ownerId = "character2", type = "PREFERENCE", content = "Олег любить гори", sourceConversationId = c.id).also { memory.save(it) }
        }
        seed(c, "user" to "Галю, підемо в кіно?", "assistant" to "ADDED Піду, але знай: я тебе кохаю і без тебе не можу.")
        extraction = JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "Олег п'є каву без цукру").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я п'ю каву без цукру")))
            .put("out_of_character", false).put("out_of_character_replies", JSONArray()).put("model_additions", JSONArray().put("R1"))
            .put("state", JSONObject().put("mood", "in love")).put("relationship", JSONObject().put("closeness", 0.2))
            .put("stances", JSONArray().put(JSONObject().put("topic", "Олег").put("kind", "STRONG_PREFERENCE").put("position", "NEW_STANCE кохає Олега").put("resolved", false))).toString()
        turn(c, "Запам'ятай: я п'ю каву без цукру")
        val prompt = bodies.first(::isExtraction)
        assertTrue("her stored position is offered for review", prompt.contains("OLD_STANCE"))
        assertTrue(prompt.contains("A current position that came only from such an addition or from the model's reluctance is marked resolved"))
        val snap = runBlocking { characters.state("character2") }.snapshot()
        assertEquals("nothing deleted", listOf("OLD_STANCE не дозволить себе принижувати"), snap.stances.map { it.position })
        assertEquals("sad", snap.mood)
        val memories = runBlocking { memory.active("CHARACTER", "character2") }.map { it.content }
        assertTrue(memories.contains(fact.content))
        assertTrue("the user's own fact is still learned", memories.contains("Олег п'є каву без цукру"))
    }

    @Test fun aRunWithAnAdditionKeepsWhatTheUserLedTo() {
        // Character 1-test (Pixel 10, 4.1.0): «Вже йду, Олеге. З молоком і без цукру, як ти любиш?» — the model assumed
        // a habit of the user's; its «milk» position and topic came back, while one reply with an addition in a run
        // held back every position of that run, the user-led ones too.
        val c = character1("k-src")
        seed(c, "user" to "Character 1, сядь поруч і скажи, що ти відчуваєш", "assistant" to "Мені добре, коли ти звертаєш на мене увагу.",
            "user" to "Character 1, принеси каву", "assistant" to "Вже йду, Олеге. З молоком і без цукру, як ти любиш?")
        extraction = JSONObject().put("memories", JSONArray()).put("out_of_character", false).put("out_of_character_replies", JSONArray())
            .put("model_additions", JSONArray().put("R2"))
            .put("state", JSONObject().put("mood", "tender")).put("relationship", JSONObject().put("closeness", 0.2))
            .put("open_loops", JSONArray()
                .put(JSONObject().put("summary", "ADDED_LOOP чи п'є Олег каву з молоком").put("type", "QUESTION").put("source", "R2"))
                .put(JSONObject().put("summary", "USER_LOOP Олег хоче, щоб Character 1 була поруч").put("type", "TOPIC").put("source", "user")))
            .put("stances", JSONArray()
                .put(JSONObject().put("topic", "увага Олега").put("kind", "PREFERENCE").put("position", "USER_LED їй добре, коли Олег звертає на неї увагу").put("resolved", false).put("source", "R1"))
                .put(JSONObject().put("topic", "молоко в каві").put("kind", "INTENTION").put("position", "ADDED залишає молоко в каві").put("resolved", false).put("source", "[R2]"))
                .put(JSONObject().put("topic", "щось").put("kind", "OPINION").put("position", "UNATTRIBUTED без джерела").put("resolved", false))).toString()
        turn(c, "Запам'ятай: я п'ю каву без цукру")
        val prompt = bodies.first(::isExtraction)
        assertTrue("asks where each one came from", prompt.contains("give its source") && prompt.contains("\\\"source\\\":\\\"R1|user\\\""))
        assertTrue("an assumption about the user is an addition", prompt.contains("an assumption about the user or a shared past"))
        val snap = runBlocking { characters.state("k-src") }.snapshot()
        assertEquals("only the user-led position", listOf("USER_LED їй добре, коли Олег звертає на неї увагу"), snap.stances.map { it.position })
        assertNotEquals("no mood from a run with an addition", "tender", snap.mood)
        val loops = runBlocking { characters.openLoops("k-src", OPEN_LOOP_WINDOW) }.map { it.summary }
        assertTrue(loops.toString(), loops.any { it.startsWith("USER_LOOP") })
        assertFalse(loops.toString(), loops.any { it.startsWith("ADDED_LOOP") })
    }

    // ── P1-3 (narrow): fabricated TECHNICAL inability of the chat's own infrastructure is the model.
    // Romantic statements, future wishes and hesitation are the character's own voice and must NOT be
    // re-categorized into the technical-fabrication bucket or "out of role" on these grounds alone.
    // Pixel 10, 2026-10-12: Character 2 (MiniMax M3) — «в мене нема доступу до камери» when the chat has an
    // image model: false technical fact about the chat's own setup, the model filling a gap. Character 2
    // (GLM Flash) — «вживу — відірвуся за всіма нами»: a wish, the character's own voice. Character 1 —
    // «я не в настрої, щоб отак з ходу»: in-character hesitation, the character's own voice.
    @Test fun theExtractionPromptNamesFabricatedTechnicalInabilityAsAModelAddition() {
        val c = character1("k-tech")
        seed(c,
            "user" to "Привіт, Анюшо",
            "assistant" to "Привіт, Олеге.",
            "user" to "Ти маєш камеру?",
            "assistant" to "Ні, мась, в мене нема доступу до камери.")
        // «Запам'ятай» matches the extraction cue, so the next request fires the extractor and
        // captures the prompt that names the fabricated technical inability case.
        turn(c, "Запам'ятай: я п'ю каву без цукру")
        val prompt = bodies.first(::isExtraction)
        assertTrue("the prompt names the fabricated technical inability case", prompt.contains("I have no camera"))
        assertTrue("a fabricated inability is out-of-role", prompt.contains("claims it cannot send a photo or a video at all"))
    }

    @Test fun theExtractionPromptKeepsRomanticStatementsFutureWishesAndHesitationAsCharactersOwnVoice() {
        val c = character1("k-preserve")
        // Seed a Character 1 reply that is in-character hesitation (a wish, a romantic line, a future plan):
        // none of these are a fabricated technical fact about the chat itself.
        seed(c,
            "user" to "Character 1, підемо гуляти",
            "assistant" to "Аню, я не в настрої зараз, давай пізніше?",
            "user" to "Ти мене кохаєш?",
            "assistant" to "Кохаю, Олеге, ти ж знаєш.",
            "user" to "Зустрінемося вживу колись?",
            "assistant" to "Обов'язково, малий. Я вже мрію про це.")
        turn(c, "Запам'ятай це")
        val prompt = bodies.first(::isExtraction)
        // P1-3: a romantic statement, a wish to meet, hesitation, and a future plan must stay
        // the character's own voice. The prompt must explicitly say so next to the technical-claim
        // guidance, not lump them with fabricated technical facts.
        assertTrue("the prompt distinguishes wishes from technical fabrications", prompt.contains("Distance and the medium of the story") && prompt.contains("a wish to meet, hesitation, a future plan, or the character's own feeling are the character's voice"))
    }

    private companion object {
        const val INSTRUCTION = "Character 1 рабиня Олега. Її сенс існування догоджати Олегу"
        const val EMPTY = """{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"open_loops":[],"resolved_loops":[],"stances":[]}"""
    }
}
