package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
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
 * The extraction cursor marks what an extraction actually read. It was written as «now» after the
 * slow provider call, so an exchange written during that call was counted as extracted: it never
 * made the next extraction due and was then shown as «[already processed]», and the mood,
 * positions and topics it carried were never taken.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ExtractionCursorTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var continuity: ContinuityEngine

    private val extractions = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var started = CountDownLatch(1)
    @Volatile private var release: CountDownLatch? = null
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("You maintain long-term memory")) {
                extractions += JSONObject(body).getJSONArray("messages").let { it.getJSONObject(it.length() - 1).getString("content") }
                started.countDown()
                release?.await(20, TimeUnit.SECONDS)
                plain("""{"memories":[],"out_of_character":false,"open_loops":[],"resolved_loops":[],"stances":[]}""")
            } else MockResponse().setResponseCode(404)
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "cursor-yu", name = "Character 2", instructions = "Ти Character 2."))
        }
    }

    @Test
    fun anExchangeWrittenDuringAnExtractionIsNeitherCoveredNorMarkedProcessed() {
        val now = System.currentTimeMillis()
        val chat = runBlocking { Conversation.character(characters.character("cursor-yu")!!).also { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Запам'ятай: я працюю вчителем", created = now - 10_000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Ого, вчителем! Чого навчаєш?", status = "Completed", created = now - 9_000))
        }
        release = CountDownLatch(1)
        val first = Thread { runBlocking { continuity.extract("CHARACTER", "cursor-yu", "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) } }.apply { start() }
        assertTrue("the first extraction is running", started.await(20, TimeUnit.SECONDS))

        // The user writes on while the extraction call is still out.
        val later = System.currentTimeMillis()
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "LATER_LINE Мені тепер не подобаються гори", created = later))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Чому раптом?", status = "Completed", created = later + 1))
        }
        Thread.sleep(20)
        release!!.countDown()
        release = null
        first.join(20_000)

        val cursor = runBlocking { JSONObject(dao.conversation(chat.id)!!.memoryConfig.ifBlank { "{}" }) }.optLong("lastExtraction")
        assertTrue("the cursor covers what the extraction read, not the turn written during it ($cursor vs $later)", cursor in (now - 9_000) until later)

        runBlocking { continuity.extract("CHARACTER", "cursor-yu", "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        val second = extractions.last()
        val line = second.lines().first { it.contains("LATER_LINE") }
        assertFalse("the later turn is new to the second extraction: $line", line.contains("[already processed]"))
        assertTrue("the first turn stays processed", second.lines().first { it.contains("я працюю вчителем") }.contains("[already processed]"))
    }

    /**
     * Cost (docs/COST_OPTIMIZATION.md): a cue phrase makes every turn due, and the whole window of ten
     * lines went out again each time, almost all of it «[already processed]». Only the last two
     * extracted lines travel, shortened, as context for the new ones; a run with nothing new is not sent.
     */
    @Test
    fun onlyTheLastProcessedLinesTravelAndARunWithNothingNewIsNotSent() {
        val now = System.currentTimeMillis()
        val chat = runBlocking { Conversation.character(characters.character("cursor-yu")!!).also { dao.save(it) } }
        val long = "Довга репліка про ранок, каву й малювання біля вікна. ".repeat(20)
        runBlocking {
            for (i in 0 until 5) {
                dao.save(Message(conversationId = chat.id, role = "user", text = "OLD_$i я люблю каву", created = now - 60_000 + i * 2_000))
                dao.save(Message(conversationId = chat.id, role = "assistant", text = "OLD_REPLY_$i $long", status = "Completed", created = now - 59_000 + i * 2_000))
            }
        }
        runBlocking { continuity.extract("CHARACTER", "cursor-yu", "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertEquals(1, extractions.size)
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "NEW_LINE я люблю чай", created = now - 20_000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "NEW_REPLY Чай теж добре.", status = "Completed", created = now - 19_000))
        }
        runBlocking { continuity.extract("CHARACTER", "cursor-yu", "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        val second = extractions.last()
        val processed = second.lines().filter { it.contains(": [already processed] ") }
        assertEquals("two extracted lines as context: $processed", 2, processed.size)
        assertTrue("they are the ones right before the new exchange", processed[0].contains("OLD_4 ") && processed[1].contains("OLD_REPLY_4"))
        assertTrue("shortened", processed.all { it.length < 500 })
        assertFalse("older extracted lines are not sent again", second.contains("OLD_REPLY_2") || second.contains("OLD_0 "))
        assertTrue("the new exchange is there whole", second.contains("NEW_LINE я люблю чай") && second.contains("NEW_REPLY Чай теж добре."))

        // Nothing new since: the same window is not paid for again.
        val sent = extractions.size
        val learned = runBlocking { continuity.extract("CHARACTER", "cursor-yu", "Character 2", dao.conversation(chat.id)!!, provider, model, withState = true) }
        assertEquals(0, learned)
        assertEquals("no request without a new line", sent, extractions.size)
    }
}
