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
 * so no more of a character's conversation is retold by the summary.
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

    private fun send(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id) ?: c, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !isSummary(it) })
    }

    /** Before/after on the same chat: 60 turns with long answers, the default settings, two requests. */
    @Test fun aLongMainChatSendsTheSummaryAndATokenSizedTail() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            repeat(60) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = if (i % 2 == 0) "Питання $i" else longAnswer, status = "Completed")) }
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
}
