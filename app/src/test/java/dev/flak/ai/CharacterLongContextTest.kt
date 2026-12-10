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
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CTX-01 (the user, 2026-10-16: «systematically fix character context loss in long conversations»). Every assertion reads
 * the request body the mock provider received. A long character chat keeps the whole saved character on every request
 * path (send, Regenerate, Continue, a reload from what is stored, the character's own proactive look, the request
 * preview), and no earlier turn is ever in neither the summary nor the verbatim history.
 *
 * To inspect a final request by hand: run one test with `--info`; [printRequest] writes the system turn and the role
 * sequence of the request it checks to standard output (also in the test report under build/reports/tests).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterLongContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** The summary model refuses (a provider's policy on an adult character chat). */
    @Volatile private var refuseSummary = false

    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")
    private fun isService(body: String) = isSummary(body) || body.contains("CHARACTER_TURN_DECISION") ||
        body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                isSummary(body) && refuseSummary -> TestServer.sse(Fixtures.chunk("I'm sorry, but I can't help with summarizing this conversation."), Fixtures.finish(), "[DONE]")
                isSummary(body) -> TestServer.sse(Fixtures.chunk("SUMMARY_TEXT " + Regex("FACT_[A-Z]+").findAll(body).map { it.value }.distinct().joinToString(" ")), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    /** A character whose every defining field carries a marker the request must contain. */
    private val definition = listOf("DESC_MARK", "INSTR_MARK", "CANON_MARK", "IDENTITY_MARK", "PERSONALITY_MARK", "STYLE_MARK", "BOUNDARY_MARK")

    private fun character(id: String) = Character(
        id = id, name = "Character 5", memoryMode = "OFF",
        description = "DESC_MARK: художниця з Подолу.",
        instructions = "INSTR_MARK: говори від першої особи, лагідно, без офіційності.",
        canon = "CANON_MARK: ви знайомі п'ять років, познайомились на виставці.",
        profile = dev.flak.ai.domain.character.CharacterProfile(
            identity = "IDENTITY_MARK: Character 5, 27 років",
            personality = "PERSONALITY_MARK: уважна, іронічна, тепла",
            communicationStyle = "STYLE_MARK: короткі репліки, жарти, без канцеляриту",
            boundaries = "BOUNDARY_MARK: не обговорює колишніх",
        ).toJson().toString(),
    )

    /** [n] earlier turns: the first carries a fact only it states. */
    private suspend fun seed(c: Conversation, n: Int) {
        repeat(n) { i ->
            dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant",
                text = if (i == 0) "FACT_BUBLYK мого пса звати Бублик" else "репліка $i", status = "Completed", created = 1_000L + i))
        }
    }

    private fun send(c: Conversation, text: String, regenerate: Boolean = false): JSONObject = runBlocking {
        if (text.isNotEmpty()) dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id) ?: c, provider, model, ChatSettings(), regenerate)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !isService(it) })
    }

    private fun system(body: JSONObject) = body.getJSONArray("messages").getJSONObject(0).also { assertEquals("system", it.getString("role")) }.getString("content")
    private fun everything(body: JSONObject) = body.getJSONArray("messages").let { a -> (0 until a.length()).joinToString("\n") { a.getJSONObject(it).getString("content") } }

    private fun printRequest(label: String, system: String, roles: List<String>) {
        println("=== $label: system (${system.length} chars) ===\n$system\n=== $label: ${roles.size} turns: ${roles.joinToString(" ")} ===")
    }

    private fun assertWholeCharacter(label: String, system: String) =
        definition.forEach { assertTrue("$label: the request carries $it", system.contains(it)) }

    /** The oldest turn is in the summary or verbatim, never in neither. */
    private fun assertOldestFactReached(label: String, request: String) =
        assertTrue("$label: the oldest turn reached the model (summary or verbatim)", request.contains("FACT_BUBLYK"))

    @Test
    fun aRefusedSummaryNeverLeavesAnOlderTurnInNeitherForm() {
        refuseSummary = true
        val ch = character("ctx-refused")
        val c = Conversation.character(ch)
        runBlocking { characters.save(ch); dao.save(c); seed(c, 120) }
        val first = send(c, "Як справи?")
        assertOldestFactReached("first request", everything(first))
        assertTrue("the summary model was asked", bodies.any(::isSummary))
        assertNull("a refusal is never stored as the summary", runBlocking { IncrementalSummary.decode(prefs.values.first()["summaryState.${c.id}"]) })
        val second = send(c, "А пам'ятаєш, як звати мого пса?")
        assertOldestFactReached("after the refusal", everything(second))
        assertWholeCharacter("after the refusal", system(second))
    }

    @Test
    fun everyRequestPathCarriesTheWholeCharacterAndTheOlderContextAfterSixtyMessages() {
        val ch = character("ctx-paths")
        val c = Conversation.character(ch)
        runBlocking { characters.save(ch); dao.save(c); seed(c, 120) }
        // The first turn starts the compaction; from the second on, the summary stands for the older turns.
        send(c, "Привіт")
        val sent = send(c, "Що нового?")
        printRequest("send", system(sent), sent.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("role") } })
        assertWholeCharacter("send", system(sent))
        assertTrue("send: the summary carries the oldest turn", system(sent).contains("SUMMARY_TEXT FACT_BUBLYK"))
        assertFalse("send: a summarized turn is not sent again", everything(sent).contains("FACT_BUBLYK мого пса"))

        // Regenerate: the reply is deleted, the same user turn is answered again.
        runBlocking { dao.history(c.id).last().also { assertEquals("assistant", it.role) }.let { dao.delete(it) } }
        val regenerated = send(c, "", regenerate = true)
        assertWholeCharacter("regenerate", system(regenerated))
        assertOldestFactReached("regenerate", everything(regenerated))

        // Continue: FlaK's «continue» prompt as a user turn.
        val continued = send(c, "Продовжуй.")
        assertWholeCharacter("continue", system(continued))
        assertOldestFactReached("continue", everything(continued))

        // A reload: nothing in memory, only what is stored. The proactive look and the request preview assemble from the
        // store too, without a summary handed to them.
        val scope = runBlocking { resolver.resolve(dao.conversation(c.id)!!) }
        val reloaded = runBlocking { assembler.assemble(scope, ContextAssembler.Options(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, model = model.id)) }
        printRequest("reload", reloaded.system, reloaded.turns.map { it.role })
        assertWholeCharacter("reload", reloaded.system)
        assertTrue("reload: the stored summary is part of the request", reloaded.system.contains("SUMMARY_TEXT FACT_BUBLYK"))
        assertEquals("the report says where the older context came from", "stored", reloaded.report.summarySource)
        assertTrue("and which message the summary covers", reloaded.report.summaryThroughMessageId.isNotBlank())
        assertFalse("reload: a summarized turn is not sent again", reloaded.turns.any { it.text.contains("FACT_BUBLYK мого пса") })
    }

    private fun dialogueText(body: JSONObject) = body.getJSONArray("messages").let { a -> (1 until a.length()).joinToString("\n") { a.getJSONObject(it).getString("content") } }

    /**
     * CTX-03 (the user, 2026-10-16): a character remembers what happened in its other chats with the user — as their shared
     * past, named and dated, never as this chat's turns. Another character, the main chat, an incognito chat and a character
     * whose memory is off see none of it; a deleted chat is not told again.
     */
    @Test
    fun aCharacterRemembersItsOtherChatsAndNoOneElseDoes() {
        val ch = character("ctx-cross").copy(memoryMode = "MANUAL")
        val other = character("ctx-other").copy(name = "Character 12", memoryMode = "MANUAL")
        val earlier = Conversation.character(ch).copy(title = "Пікнік")
        runBlocking {
            characters.save(ch); characters.save(other); dao.save(earlier)
            dao.save(Message(conversationId = earlier.id, role = "user", text = "FACT_PICNIC домовились: пікнік у суботу на Трухановому", status = "Completed"))
            dao.save(Message(conversationId = earlier.id, role = "assistant", text = "FACT_BASKET я візьму кошик і плед", status = "Completed"))
        }
        val next = Conversation.character(ch)
        runBlocking { dao.save(next) }
        val body = send(next, "Привіт, ти пам'ятаєш, що ми планували?")
        val sys = system(body)
        assertTrue("her other chat is told", sys.contains("FACT_PICNIC") && sys.contains("FACT_BASKET"))
        assertTrue("named and dated", sys.contains("### Chat «Пікнік», last message "))
        // CTX-18: when it ended, to the minute, as the local time line says it.
        val ended = java.text.SimpleDateFormat("EEEE, d MMMM yyyy 'at' HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(runBlocking { dao.conversation(earlier.id)!! }.updated))
        assertTrue("the other chat's last message has its hour", sys.contains("### Chat «Пікнік», last message $ended"))
        assertFalse("never as this chat's own turns", dialogueText(body).contains("FACT_PICNIC"))
        assertWholeCharacter("a new chat", sys)

        val olya = Conversation.character(other)
        val incognito = Conversation.character(ch).copy(incognito = true)
        val off = character("ctx-off").copy(memoryMode = "OFF")
        val offFirst = Conversation.character(off)
        val offNext = Conversation.character(off)
        runBlocking {
            dao.save(olya); dao.save(incognito); characters.save(off); dao.save(offFirst); dao.save(offNext)
            dao.save(Message(conversationId = offFirst.id, role = "user", text = "FACT_OFFCHAT секрет", status = "Completed"))
        }
        listOf(olya, Conversation.main().also { runBlocking { dao.save(it) } }, incognito).forEach { c ->
            assertFalse("${c.kind} ${c.incognito}: nothing of her chats", send(c, "Привіт").toString().contains("FACT_PICNIC"))
        }
        assertFalse("memory off: nothing between chats", send(offNext, "Привіт").toString().contains("FACT_OFFCHAT"))

        // A shared chat she is in, said before the clear (KON-07).
        val room = Conversation.room("Вечірка", listOf(ch.id)).also { runBlocking { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "FACT_ROOMCHAT давня таємниця", status = "Completed", created = System.currentTimeMillis() - 60_000)) } }
        // «Очистити пам'ять» of the character: what was said before it is not told in her other chats again.
        runBlocking { continuity.clearMemory("CHARACTER", ch.id) }
        val afterClear = send(next, "А зараз?").toString()
        assertFalse("after a memory clear the earlier chat is not told again", afterClear.contains("FACT_PICNIC"))
        assertFalse("nor the shared chat she is in (KON-07)", afterClear.contains("FACT_ROOMCHAT"))
        assertTrue("the room's mark is hers alone", runBlocking { dao.conversation(room.id)!! }.memoryConfig.contains("${dev.flak.ai.domain.character.MEMORY_CLEARED_AT}:${ch.id}"))
        runBlocking { dao.save(Message(conversationId = earlier.id, role = "user", text = "FACT_AFTERCLEAR нове після очищення", status = "Completed")) }
        assertTrue("what is said after the clear is", send(next, "А тепер?").toString().contains("FACT_AFTERCLEAR"))
        runBlocking { dao.deleteChat(earlier.id) }
        assertFalse("a deleted chat is not told again", send(next, "А зараз?").toString().contains("FACT_AFTERCLEAR"))
    }

    /** CTX-02: the extraction reads from its cursor in batches, so no stretch of the chat is skipped unread. */
    @Test
    fun theMemoryExtractionReadsFromItsCursorAndSkipsNothing() {
        val rows = (0 until 60).map { i -> Message(conversationId = "x", role = if (i % 2 == 0) "user" else "assistant", text = "m$i", created = 1_000L + i) }
        val since = rows[9].created
        val first = dev.flak.ai.domain.character.extractionWindow(rows, since)
        assertEquals("two processed lines as context, then the first unread", listOf("m8", "m9", "m10"), first.take(3).map { it.text })
        assertEquals(2 + dev.flak.ai.domain.character.EXTRACTION_BATCH, first.size)
        val next = dev.flak.ai.domain.character.extractionWindow(rows, first.last().created)
        assertEquals("the next run starts right after", "m${10 + dev.flak.ai.domain.character.EXTRACTION_BATCH}", next[2].text)
        assertEquals("a chat never extracted starts from its last ten", (50 until 60).map { "m$it" }, dev.flak.ai.domain.character.extractionWindow(rows, 0).map { it.text })
    }
}
