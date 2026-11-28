package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.IncrementalSummary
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
 * The conversation's summary is an account written part by part (CTX-13, the user, 2026-10-21: «Так, виправляй підсумок
 * розмови»). Asked to rewrite the whole summary with every batch, DeepSeek told only the new turns, and FlaK kept that as the
 * summary: Character 1's, said to cover 417 messages, told the last 20 of them and she forgot the evening. The scripted summary
 * model here does what DeepSeek did — it tells only the NEW TURNS — and its script reads nothing but the request it is sent.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ConversationAccountTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** How long each part the summary model writes is. */
    @Volatile private var pad = 0
    /** What the condensation answers for the account it is given. */
    @Volatile private var condense: (String) -> String = { older -> "CONDENSED " + facts(older) + " " + "c".repeat(1000) }

    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary") || body.contains("Update the summary of a shared chat")
    private fun isCondense(body: String) = body.contains("Condense the earlier part of a conversation summary")
    private fun isService(body: String) = isSummary(body) || isCondense(body) || body.contains("CHARACTER_TURN_DECISION") ||
        body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory")
    private fun facts(text: String) = Regex("FACT_[A-Z]+").findAll(text).map { it.value }.distinct().joinToString(" ")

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
                // Tells only the new turns, the way DeepSeek did on 2026-10-21.
                isSummary(body) -> TestServer.sse(Fixtures.chunk("PART " + facts(body.substringAfter("NEW TURNS:")) + " " + "p".repeat(pad)), Fixtures.finish(), "[DONE]")
                isCondense(body) -> TestServer.sse(Fixtures.chunk(condense(body.substringAfter("EARLIER ACCOUNT:"))), Fixtures.finish(), "[DONE]")
                body.contains("You maintain long-term memory") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                    JSONObject().put("role", "assistant").put("content", "{\"memories\":[]}")))).toString())
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun character1(): Conversation {
        val c = Character(id = "ksy-account", name = "Character 1", memoryMode = "AUTOMATIC", instructions = "Дівчина Олега, 22 роки.")
        return runBlocking { characters.save(c); Conversation.character(c).also { dao.save(it) } }
    }

    /**
     * 199 lines and the user's next one: the 40 newest travel verbatim and the 160 before them are read in four batches of 40,
     * one fact in each: FACT_FIRST, FACT_SECOND, FACT_THIRD, FACT_FOURTH.
     */
    private fun seed(c: Conversation) = runBlocking {
        dao.save(c)
        val start = System.currentTimeMillis() - 400_000
        val marks = mapOf(0 to "FACT_FIRST", 50 to "FACT_SECOND", 90 to "FACT_THIRD", 130 to "FACT_FOURTH")
        repeat(199) { i ->
            dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = marks[i]?.let { "$it рядок $i" } ?: "рядок $i",
                status = "Completed", created = start + i * 1000L))
        }
    }

    private fun send(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !isService(it) })
    }

    private fun stored(c: Conversation) = runBlocking { IncrementalSummary.decode(prefs.values.first()["summaryState.${c.id}"]) }

    @Test fun theAccountKeepsTheEarlierEventsWhenTheModelTellsOnlyTheNewTurns() {
        val c = character1()
        seed(c)
        send(c, "Ти пам'ятаєш вечір?")
        val summaries = bodies.filter(::isSummary)
        assertTrue("the older turns were read in batches: ${summaries.size}", summaries.size >= 3)
        val account = stored(c)!!
        listOf("FACT_FIRST", "FACT_SECOND", "FACT_THIRD").forEach { assertTrue("the account still tells $it: ${account.text}", account.text.contains(it)) }
        assertEquals("one part per batch, oldest first", summaries.size, account.parts.size)
        assertTrue(account.parts.first().contains("FACT_FIRST"))
        // The next answer is told the whole evening, not only its end.
        assertTrue(send(c, "А що було спочатку?").toString().contains("FACT_FIRST"))
        // Asked for the next part only, as events: never her lines quoted back to her.
        val ask = summaries.last()
        assertTrue(ask.contains("FlaK keeps the earlier summary as it is and puts your part after it"))
        assertTrue(ask.contains("never quote their lines or retell them line by line"))
        // FACT-05: what one of them only says happened elsewhere stays what they said once its lines leave the history.
        assertTrue(ask, ask.contains("is told as what they said, never as what happened; a line in which one of them says such a thing reached them, or that they saw or checked it, is told as their saying so."))
        assertTrue("the earlier account is given for reference", ask.contains("EARLIER SUMMARY (FlaK keeps it; for reference only):"))
        assertFalse(ask.contains("Return only the revised concise summary"))
    }

    @Test fun theOldestPartsAreCondensedAndTheNewestStayAsWritten() {
        val c = Conversation.main()
        seed(c)
        pad = 2_500
        send(c, "Що ми вирішили?")
        val condensations = bodies.filter(::isCondense)
        assertTrue("an account longer than ${IncrementalSummary.ACCOUNT_CHARS} characters is condensed", condensations.isNotEmpty())
        val account = stored(c)!!
        assertEquals("the condensed part and the ${IncrementalSummary.CONDENSE_KEEP} newest", 1 + IncrementalSummary.CONDENSE_KEEP, account.parts.size)
        assertTrue(account.parts.first().startsWith("CONDENSED"))
        assertEquals("the newest part is kept as it was written", "PART FACT_FOURTH " + "p".repeat(2_500), account.parts.last())
        listOf("FACT_FIRST", "FACT_SECOND", "FACT_THIRD", "FACT_FOURTH").forEach { assertTrue("the account still tells $it", account.text.contains(it)) }
        // Only the oldest parts are given to condense; the newest two never are.
        val last = condensations.last().substringAfter("EARLIER ACCOUNT:")
        assertTrue(last.contains("FACT_FIRST") && last.contains("FACT_SECOND"))
        assertFalse(last.contains("FACT_THIRD") || last.contains("FACT_FOURTH"))
    }

    /** FACT-05: a character's account condensed keeps what it tells as only said as said (the independent verify of 8.6.1). */
    @Test fun aCharactersCondensationKeepsWhatWasOnlySaidAsSaid() {
        val c = character1()
        seed(c)
        pad = 2_500
        send(c, "Що ми вирішили?")
        val ask = bodies.filter(::isCondense).lastOrNull()
        assertTrue("a long account is condensed", ask != null)
        assertTrue(ask, ask!!.contains("between the user and Character 1"))
        assertTrue(ask, ask.contains("what the account tells as only said stays only said"))
    }

    @Test fun aCondensationThatLosesTheAccountIsNotKept() {
        val c = Conversation.main()
        seed(c)
        pad = 2_500
        condense = { "Коротко." }
        send(c, "Що ми вирішили?")
        assertTrue(bodies.any(::isCondense))
        val account = stored(c)!!
        assertEquals("every part stays as it was written", bodies.count(::isSummary), account.parts.size)
        listOf("FACT_FIRST", "FACT_SECOND", "FACT_THIRD", "FACT_FOURTH").forEach { assertTrue("the account still tells $it", account.text.contains(it)) }
        assertFalse(account.text.contains("Коротко."))
    }

    @Test fun aCharactersRewrittenSummaryIsToldAgainFromItsTurns() {
        val c = character1()
        seed(c)
        val through = runBlocking { dao.summaryWindow(c.id, 200).first { it.message.text == "рядок 151" } }
        // A summary of the old format: one text the model rewrote, which told only the end.
        runBlocking { prefs.set("summaryState.${c.id}", JSONObject().put("format", 4).put("text", "OLD_REWRITTEN тільки кінець").put("cursor", through.seq)
            .put("summaryThroughMessageId", through.message.id).put("summaryVersion", 19).toString()) }
        val answer = send(c, "Ти пам'ятаєш вечір?")
        assertFalse("the rewritten summary is not told", answer.toString().contains("OLD_REWRITTEN"))
        val first = bodies.first(::isSummary)
        assertTrue("it is told again from the first turn", first.substringAfter("NEW TURNS:").contains("FACT_FIRST"))
        // CTX-19: the turns go with their times and the model is asked to say when things happened.
        assertTrue("the batch opens with its time: ${first.substringAfter("NEW TURNS:").take(80)}", Regex("NEW TURNS:\\\\n\\[\\w+ \\d{1,2} \\w+, \\d\\d:\\d\\d]").containsMatchIn(first))
        assertTrue(first.contains("say when each thing happened"))
        assertFalse(first.contains("OLD_REWRITTEN"))
        val account = stored(c)!!
        assertEquals(IncrementalSummary.FORMAT, account.format)
        assertTrue(account.text.contains("FACT_FIRST"))
        assertFalse(account.text.contains("OLD_REWRITTEN"))
    }

    @Test fun aMainChatsSummaryOfTheOldFormatIsTheAccountsFirstPart() {
        val c = Conversation.main()
        seed(c)
        val through = runBlocking { dao.summaryWindow(c.id, 200).first { it.message.text == "рядок 101" } }
        runBlocking { prefs.set("summaryState.${c.id}", JSONObject().put("format", 4).put("text", "OLD_MAIN рішення про сервер").put("cursor", through.seq)
            .put("summaryThroughMessageId", through.message.id).put("summaryVersion", 3).toString()) }
        val answer = send(c, "Що далі?")
        assertTrue("its summary is told as before", answer.toString().contains("OLD_MAIN"))
        val account = stored(c)!!
        assertEquals("OLD_MAIN рішення про сервер", account.parts.first())
        assertTrue("the next part comes after it", account.parts.size >= 2 && account.text.contains("FACT_FOURTH"))
        assertFalse("nothing before its cursor is read again", bodies.filter(::isSummary).any { it.substringAfter("NEW TURNS:").contains("FACT_FIRST") })
    }
}
