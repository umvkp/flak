package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.RequestBreakdown
import dev.flak.ai.domain.context.ContextAssembler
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
 * The verbatim tail is chosen by tokens within the user's count of turns (4.2.0-rc.13). Forty long answers of the main chat
 * went verbatim with every request (~24 000 tokens); forty messenger lines of a character are ~2 400 and are kept as before,
 * so no more of a character's conversation is retold by the summary. The last two days of a conversation are kept whole within
 * the user's count up to RECENT_DAYS_TOKENS (2026-10-26).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class RecentWindowTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())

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
                isSummary(body) -> TestServer.sse(Fixtures.chunk("Вони обговорили міграцію бази, резервні копії й тести."), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private val longAnswer = "Ось докладна відповідь із кроками, прикладами коду й поясненнями до кожного пункту. ".repeat(22)

    @Test fun theWindowFollowsTokensWithinTheUsersCount() {
        val long = (0 until 40).map { (if (it % 2 == 0) "user" else "assistant") to if (it % 2 == 0) "Питання $it" else longAnswer }.reversed()
        val short = (0 until 40).map { (if (it % 2 == 0) "user" else "assistant") to "коротко $it" }.reversed()
        val k = ContextAssembler.recentWindow(long, 40)
        assertTrue("long answers: $k turns", k in ContextAssembler.MIN_RECENT_TURNS..20)
        // A character's messenger lines of ~100 tokens: forty of them fit, nothing more is summarized than before.
        assertEquals(40, ContextAssembler.recentWindow((0 until 40).map { (if (it % 2 == 0) "user" else "assistant") to "Ммм, Мась, ".repeat(25) }, 40))
        assertEquals("the oldest kept turn is a question", "user", long[k - 1].first)
        assertEquals("short lines stay as they were", 40, ContextAssembler.recentWindow(short, 40))
        assertEquals("never more than the user's count", 2, ContextAssembler.recentWindow(short, 2))
        val huge = (0 until 20).map { (if (it % 2 == 0) "user" else "assistant") to "x".repeat(60_000) }.reversed()
        assertTrue("at least the floor, with its question", ContextAssembler.recentWindow(huge, 40) in 8..9)
    }

    private val hour = 60L * 60 * 1000

    /**
     * The user, 2026-10-26, of Волхв: «самарі + контекст останніх днів. просто щоб розумів про що ми говорили». His chat was 52
     * messages of one evening (~1 300 characters each); 6 000 tokens kept ~15 of them and the summary told the rest.
     */
    @Test fun theLastDaysOfTheConversationTravelVerbatim() {
        val now = 1_800_000_000_000L
        val answer = "Відповідь Волхва про обряд, травні збори й місячний календар, з поясненнями до кожного кроку. ".repeat(14)
        val evening = (0 until 52).map { (if (it % 2 == 0) "user" else "assistant") to if (it % 2 == 0) "Питання $it про обряд" else answer }.reversed()
        val times = (0 until 52).map { now - 70 * 60_000L + it * 80_000L }.reversed()
        assertEquals("an evening of 52 messages is all verbatim within the user's count", 52, ContextAssembler.recentWindow(evening, 60, times))
        assertEquals("never more than the user's count", 40, ContextAssembler.recentWindow(evening, 40, times))
        val tokenSized = ContextAssembler.recentWindow(evening, 60)
        assertTrue("without times it is the token-sized tail of before: $tokenSized", tokenSized < 30)
        // Days before the recent ones are told by the summary, as before.
        val spread = (0 until 52).map { now - it * 6 * hour }
        val k = ContextAssembler.recentWindow(evening, 60, spread)
        assertTrue("turns older than two days are the token-sized tail: $k", k <= tokenSized + 1)
        // Measured from the newest earlier message: a chat opened again after a week still carries the evening it ended with.
        val reopened = listOf(now + 7 * 24 * hour) + times.drop(1)
        assertEquals(52, ContextAssembler.recentWindow(evening, 60, reopened))
        // A quarter of a small model's context is all the recent days may take.
        assertTrue(ContextAssembler.recentWindow(evening, 60, times, modelContext = 16_000) <= tokenSized + 1)
        val huge = (0 until 60).map { (if (it % 2 == 0) "user" else "assistant") to "x".repeat(9_000) }.reversed()
        val hugeK = ContextAssembler.recentWindow(huge, 60, (0 until 60).map { now - it * 1000L })
        assertTrue("the recent days stop at their ceiling: $hugeK", hugeK * (3_000 + 4) <= ContextAssembler.RECENT_DAYS_TOKENS + 3_004 * 2)
    }

    private fun send(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id) ?: c, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !isSummary(it) })
    }

    /** Before/after on the same chat: 60 turns with long answers over a week, the default settings, two requests. */
    @Test fun aLongMainChatSendsTheSummaryAndATokenSizedTail() {
        val c = Conversation.main()
        val start = System.currentTimeMillis() - 8 * 24 * hour
        runBlocking {
            dao.save(c)
            // Three hours apart: older than the recent days but for the last few, which the token-sized tail would keep anyway.
            repeat(60) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = if (i % 2 == 0) "Питання $i" else longAnswer, status = "Completed", created = start + i * 3 * hour)) }
        }
        val first = RequestBreakdown.of(send(c, "Що далі?").toString())!!
        val second = RequestBreakdown.of(send(c, "А тести?").toString())!!
        // Count-based (before): the 40 newest turns stayed verbatim after the summary, ~20 of them long answers.
        val countBased = 20 * (dev.flak.ai.domain.estimateTokens(longAnswer) + 4)
        println("RECENT_WINDOW before=$countBased first=${first.recent} second=${second.recent} summary=${second.summary}")
        assertTrue("the summary arrived: $second", second.summary > 0)
        assertTrue("the tail is token-sized: ${second.recent} vs $countBased", second.recent < countBased * 0.6)
        assertTrue("and still carries the newest turns", second.messages >= ContextAssembler.MIN_RECENT_TURNS)
    }

    /** The same chat when its turns are of the last evening: no summary yet, every turn verbatim within the user's count. */
    @Test fun aChatOfTheLastEveningTravelsWhole() {
        val c = Conversation.main()
        val start = System.currentTimeMillis() - 3 * hour
        runBlocking {
            dao.save(c)
            repeat(40) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = if (i % 2 == 0) "Питання $i" else longAnswer, status = "Completed", created = start + i * 60_000L)) }
        }
        send(c, "Що далі?")
        val second = RequestBreakdown.of(send(c, "А тести?").toString())!!
        assertEquals("no summary of an evening that fits: $second", 0, second.summary)
        assertTrue("the evening is verbatim: $second", second.messages >= 40)
        assertTrue("the first question of the evening is in the request", bodies.last { !isSummary(it) }.contains("Питання 0"))
    }
}
