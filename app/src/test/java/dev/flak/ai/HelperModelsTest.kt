package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.HelperModels
import dev.flak.ai.domain.Turn
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A cheaper model for helper requests is verified on real requests before it answers any
 * (docs/COST_OPTIMIZATION.md): unset changes nothing; TRIAL keeps the chat's model's answer and
 * compares a shadow request (agreement only, no text kept), stopping after [HelperModels.TRIAL_SIZE];
 * ON uses the candidate and falls back to the chat's model; requests with images never move.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class HelperModelsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var helpers: HelperModels
    private lateinit var chat: Pair<ProviderEntity, ModelEntity>
    private val cheap = "deepseek/deepseek-v4.1-flash"
    @Volatile private var cheapAction = "TEXT_RESPONSE"
    @Volatile private var cheapFails = false

    private fun reply(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content))))
        .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 10).put("total_tokens", 110)).toString())

    private fun model(r: okhttp3.mockwebserver.RecordedRequest) = JSONObject(r.body.clone().readUtf8()).optString("model")
    private fun requests(id: String) = TestServer.requests.count { it.path!!.endsWith("/chat/completions") && model(it) == id }

    @Before fun setUp() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            when {
                model(r) == cheap && cheapFails -> MockResponse().setResponseCode(500).setBody("{}")
                model(r) == cheap -> reply("{\"action\":\"$cheapAction\",\"web_lookup\":false}")
                else -> reply("{\"action\":\"TEXT_RESPONSE\",\"web_lookup\":false}")
            }
        }
        val provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        chat = provider to dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
    }

    @After fun tearDown() = runBlocking { helpers.clear() }

    private val turns = listOf(Turn("user", "CHARACTER_TURN_DECISION SECRET-PROMPT-WORDS Latest user turn: давай"))

    private fun ask(purpose: String = CallCost.DECISION, images: Boolean = false) = runBlocking {
        withContext(CallCost("helper-chat", purpose = purpose)) {
            helpers.complete(purpose, chat, if (images) listOf(Turn("user", "x", listOf("data:image/png;base64,AAAA"))) else turns)
        }
    }

    private fun awaitResults(n: Int) = runBlocking {
        withTimeout(10_000) { while ((helpers.state()?.results?.size ?: 0) < n) delay(20) }
    }

    @Test fun unsetChangesNothing() {
        assertTrue(ask().contains("TEXT_RESPONSE"))
        assertEquals(1, requests(chat.second.id))
        assertEquals(0, requests(cheap))
    }

    @Test fun trialKeepsTheChatModelsAnswerAndRecordsOnlyAgreement() = runBlocking {
        prefs.set(ModelSlot.HELPER.key, "or|$cheap")
        cheapAction = "GENERATE_NEW"
        assertTrue("the chat's model answers during the check", ask().contains("TEXT_RESPONSE"))
        awaitResults(1)
        cheapAction = "TEXT_RESPONSE"
        ask()
        awaitResults(2)
        val results = helpers.state()!!.results
        assertEquals(listOf(false, true), results.map { it.agree })
        assertEquals(2, requests(cheap))
        assertFalse("no prompt text is stored", prefs.values.first()[HelperModels.TRIAL].orEmpty().contains("SECRET"))
        val usage = withTimeout(10_000) {
            var rows = emptyList<String>()
            while (rows.count { it == CallCost.HELPER_TRIAL } < 2) { delay(20); rows = dao.usage().first().filter { it.conversationId == "helper-chat" }.map { it.kind } }
            rows
        }
        assertEquals("shadow requests are recorded as the check", 2, usage.count { it == CallCost.HELPER_TRIAL })
        assertEquals("the chat model's requests keep their purpose", 2, usage.count { it == CallCost.DECISION })
    }

    @Test fun theCheckStopsPayingAfterItsSize() = runBlocking {
        prefs.set(ModelSlot.HELPER.key, "or|$cheap")
        repeat(HelperModels.TRIAL_SIZE) { i -> ask(); awaitResults(i + 1) }
        val shadows = requests(cheap)
        ask()
        delay(300)
        assertEquals("no shadow request once the check is complete", shadows, requests(cheap))
        assertTrue(helpers.state()!!.done)
    }

    @Test fun onUsesTheCandidateAndFallsBackToTheChatModel() = runBlocking {
        prefs.set(ModelSlot.HELPER.key, "or|$cheap")
        helpers.setOn(true)
        cheapAction = "IMAGE_LOOKUP"
        assertTrue(ask().contains("IMAGE_LOOKUP"))
        assertEquals(0, requests(chat.second.id))
        cheapFails = true
        assertTrue("the chat's model answers when the candidate fails", ask().contains("TEXT_RESPONSE"))
        assertEquals(1, requests(chat.second.id))
        // A purpose outside memory/summary/classification and anything with images never moves.
        val before = requests(cheap)
        cheapFails = false
        ask(CallCost.IMAGE_HELPER)
        ask(CallCost.DECISION, images = true)
        assertEquals(before + 1, requests(cheap))
    }

    @Test fun agreementIsJudgedOnTheDecisionNotTheWording() {
        assertEquals(true, HelperModels.agree(CallCost.DECISION, "{\"action\":\"TEXT_RESPONSE\"}", "Sure: {\"action\":\"TEXT_RESPONSE\",\"web_lookup\":false}"))
        assertEquals(false, HelperModels.agree(CallCost.DECISION, "{\"action\":\"TEXT_RESPONSE\"}", "not json"))
        assertEquals(null, HelperModels.agree(CallCost.DECISION, "", "{\"action\":\"TEXT_RESPONSE\"}"))
        assertEquals(null, HelperModels.agree(CallCost.SUMMARY, "a", "b"))
        assertEquals(true, HelperModels.agree(CallCost.EXTRACTION, "{\"memories\":[{\"content\":\"x\"}],\"out_of_character\":false}", "{\"memories\":[{\"content\":\"y\"}]}"))
        assertEquals(false, HelperModels.agree(CallCost.EXTRACTION, "{\"memories\":[],\"out_of_character\":true}", "{\"memories\":[],\"out_of_character\":false}"))
        assertEquals(false, HelperModels.agree(CallCost.VOICE_DECISION, "{\"modality\":\"VOICE\"}", "{\"modality\":\"TEXT\"}"))
    }
}
