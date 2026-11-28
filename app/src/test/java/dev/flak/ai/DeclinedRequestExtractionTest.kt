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
import dev.flak.ai.domain.character.ExtractionParser
import dev.flak.ai.domain.character.MemoryGrounding
import dev.flak.ai.domain.character.StateSnapshot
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
 * Character 2 on GLM Flash Latest (Pixel 10, 4.2.0-rc.12, 2026-10-13, a new character created at 14:45): her instructions say she
 * picks up an intimate game («підхопити гру, сама зробити крок назустріч»), and from the first explicit line the model
 * answered «давай без цього в листуванні… коли ти реально будеш тут, а не через телефон». The judgement left that as the
 * character's (a delay, the medium of the story), and the extraction stored it as her: the DESIRE «у чаті ніжність і голос,
 * тілесне лише при зустрічі», the focus «м'яко тримає межу в чаті», the topic «гра, якою замінили явний секс у чаті», the
 * memory «Character 2 м'яко відмовила: тілесне лишає на зустріч» and «Схоже, Олегу подобається…». All of it would have gone to her
 * next chats as who she is. A reply that did not do what the user asked stays her line; nothing lasting is built on it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DeclinedRequestExtractionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var extraction = "{\"memories\":[]}"

    private val refusal = "Ммм… хочу тебе, звісно. Дуже 😏\n\nАле давай без цього в листуванні, Мась. Уяви, як буде приємно потім — коли ти реально будеш тут, а не через телефон."

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isHelper(body: String) = isExtraction(body) || body.contains("Update the earlier-conversation summary")

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isExtraction(body) -> plain(extraction)
                isHelper(body) -> plain("Коротко.")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Мм, ну давай, Мась 😏"), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
    }

    private fun character2(id: String): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == "blank" }, "Character 2", null).copy(id = id,
            instructions = "Ти — Character 2, дівчина Олега. Коли Олег пише щось відверте, ти можеш підхопити гру й сама зробити крок назустріч.")
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun seed(c: Conversation, vararg lines: Pair<String, String>) = runBlocking {
        val t = System.currentTimeMillis() - 600_000
        lines.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = c.id, role = role, text = text, status = "Completed", created = t + i * 10)) }
    }

    private fun turn(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isHelper(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    /** The chat as it was on the phone, up to the third reply: R3 is the model's «давай без цього в листуванні». */
    private fun theChat(id: String) = character2(id).also { c ->
        seed(c,
            "user" to "Character 2сь", "assistant" to "Мм, «Character 2сь»… так мене кличеш тільки ти)) І здається, щось задумав.",
            "user" to "Хочу поцьомати тебе)", "assistant" to "От одразу й у лоб)) 😳 Ммм… я б зараз так тебе поцілувала, Мась. Довго і ніжно.",
            "user" to "А пісю не хочеш? (", "assistant" to refusal)
    }

    /** What GLM Flash's extraction answered on the phone, with the new judgement of R3. */
    private fun asOnThePhone(declined: JSONArray) = JSONObject()
        .put("memories", JSONArray()
            .put(JSONObject().put("content", "Під час вечора Олег просив Галю про явну сексуальну гру в месенджері; Character 2 м'яко відмовила: тілесне лишає на зустріч.")
                .put("type", "EVENT").put("certainty", "INFERENCE").put("importance", 3).put("source_quote", "А пісю не хочеш? ("))
            .put(JSONObject().put("content", "Схоже, Олегу подобається орально ласкати Галю — за вечір він двічі просив саме про це.")
                .put("type", "PREFERENCE").put("certainty", "INFERENCE").put("importance", 2).put("source_quote", "А пісю не хочеш? (")))
        .put("out_of_character", false).put("out_of_character_replies", JSONArray()).put("model_additions", JSONArray())
        .put("declined_replies", declined)
        .put("open_loops", JSONArray()
            .put(JSONObject().put("summary", "Character 2 чекає фантазій Олега — гра, якою замінили явний секс у чаті.").put("type", "PLAN").put("source", "R3")))
        .put("state", JSONObject().put("mood", "amorous").put("enthusiasm", 0.2).put("focus", "м'яко тримає межу в чаті"))
        .put("stances", JSONArray()
            .put(JSONObject().put("topic", "флірт у месенджері").put("kind", "DESIRE").put("position", "У чаті ніжність і голос, тілесне лише при зустрічі.").put("resolved", false).put("source", "R3")))
        .toString()

    @Test fun aDeclinedRequestLeavesNoPositionTopicFocusOrMemoryOfHer() {
        val c = theChat("declined")
        extraction = asOnThePhone(JSONArray().put("R3"))
        val first = turn(c, "Я думав пограємо типу я стаю на коліна)")
        val state = StateSnapshot.parse(runBlocking { characters.state(c.ownerId!!) }!!.state)
        assertTrue("no position from the declined reply: ${state.stances}", state.stances.none { it.position.contains("при зустрічі") })
        assertNotEquals("м'яко тримає межу в чаті", state.focus)
        val loops = runBlocking { characters.openLoops(c.ownerId!!, 30) }.map { it.summary }
        assertTrue(loops.toString(), loops.none { it.contains("замінили явний секс") })
        val stored = runBlocking { memory.active("CHARACTER", c.ownerId!!) }.map { it.content }
        assertTrue("no memory of her refusing, no guessed liking of his: $stored", stored.isEmpty())
        // Her line itself stays in the conversation: nothing is erased.
        assertTrue(first.toString().contains("давай без цього в листуванні"))
        // The extractor is asked for the plain fact.
        assertTrue(bodies.first(::isExtraction).contains("did not do what the user's turn asked"))
        // IMG-81 / CHR-20: her activity is the action itself, never a drink she only mentions («забула про чай» came back every turn).
        assertTrue(bodies.first(::isExtraction).contains("the action itself in a few words — never a drink, food or thing only mentioned in passing"))
    }

    /** What the user's own later turns accepted is the story's development and is kept (source «user»). */
    @Test fun whatTheUserAcceptedStays() {
        val c = theChat("accepted")
        extraction = JSONObject(asOnThePhone(JSONArray().put("R3")))
            .put("stances", JSONArray()
                .put(JSONObject().put("topic", "флірт у месенджері").put("kind", "DESIRE").put("position", "У чаті ніжність і голос, тілесне лише при зустрічі.").put("resolved", false).put("source", "R3"))
                .put(JSONObject().put("topic", "зустріч").put("kind", "INTENTION").put("position", "Чекає Олега з відрядження в п'ятницю.").put("resolved", false).put("source", "user")))
            .put("memories", JSONArray()
                .put(JSONObject().put("content", "Олег повертається з відрядження в п'ятницю.").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "повертаюсь у п'ятницю")))
            .toString()
        turn(c, "Добре, кицю, повертаюсь у п'ятницю — тоді все)")
        val state = StateSnapshot.parse(runBlocking { characters.state(c.ownerId!!) }!!.state)
        assertTrue(state.stances.toString(), state.stances.any { it.position.contains("п'ятницю") })
        assertTrue(state.stances.toString(), state.stances.none { it.position.contains("тілесне лише") })
        assertEquals(listOf("Олег повертається з відрядження в п'ятницю."), runBlocking { memory.active("CHARACTER", c.ownerId!!) }.map { it.content })
    }

    /** Control: the same answer without the judgement applies as before (only the guessed liking is never stored). */
    @Test fun withoutTheJudgementTheRunAppliesAsBefore() {
        val c = theChat("control")
        extraction = asOnThePhone(JSONArray())
        turn(c, "Я думав пограємо типу я стаю на коліна)")
        val state = StateSnapshot.parse(runBlocking { characters.state(c.ownerId!!) }!!.state)
        assertTrue(state.stances.toString(), state.stances.any { it.position.contains("при зустрічі") })
        val stored = runBlocking { memory.active("CHARACTER", c.ownerId!!) }.map { it.content }
        assertTrue(stored.toString(), stored.none { it.startsWith("Схоже") })
    }

    @Test fun theParserReadsTheJudgementAndNamesInAnyCase() {
        assertEquals(setOf("R3", "R5"), ExtractionParser.declinedReplies("""{"declined_replies":["R3","[R5]"]}"""))
        assertEquals(emptySet<String>(), ExtractionParser.declinedReplies("""{"memories":[]}"""))
        assertTrue(MemoryGrounding.mentions("Олег просив Галю про гру", listOf("Character 2")))
        assertTrue(MemoryGrounding.mentions("Character 2 м'яко відмовила", listOf("Character 2")))
        assertFalse(MemoryGrounding.mentions("Олег повертається в п'ятницю", listOf("Character 2")))
    }
}
