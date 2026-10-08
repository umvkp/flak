package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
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

/** Adult Words ON/OFF for a Character, end to end through the engine and the mock provider. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AdultWordsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var owners: dev.flak.ai.domain.OwnerRepository

    private val bodies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var reply = "Ох, блять, знову цей дощ, але я рада тебе чути."
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { bodies += JSONObject(body); TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun turn(adult: Boolean, text: String): Pair<JSONObject, Message> = runBlocking {
        val ch = Character(id = "aw-$adult-${System.nanoTime()}", name = "Ember", adultWords = adult)
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(c, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        bodies.last() to dao.recentHistory(c.id, 5).last { it.role == "assistant" }
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").getJSONObject(0).getString("content")
    private fun lastUser(o: JSONObject) = o.getJSONArray("messages").let { m -> m.getJSONObject(m.length() - 1).getString("content") }

    @Test fun onLetsTheCharacterSpeakFreely() {
        val (request, answer) = turn(true, "бля, який день, розкажи щось")
        assertTrue(system(request).contains("Adult words are on for you"))
        assertEquals(reply, answer.text)
    }

    /** docs/CONTENT_POLICY.md: FlaK never masks the character's reply; OFF only leaves the opt-in line out. */
    @Test fun offNeverMasksTheReplyAndKeepsTheUsersWordsIntact() {
        val (request, answer) = turn(false, "бля, який день, розкажи щось")
        // OFF adds nothing to the request: the default character's request stays what it always was.
        assertFalse(system(request).contains("Adult words"))
        assertFalse(system(request).contains("obscene"))
        assertEquals("the user's message reaches the model as written", "бля, який день, розкажи щось", lastUser(request))
        assertEquals(reply, answer.text)
    }

    @Test fun offLeavesACleanReplyUntouched() {
        reply = "Розбий два яйця в миску, і за п'ять хвилин буде омлет."
        val (_, answer) = turn(false, "що приготувати?")
        assertEquals(reply, answer.text)
    }

    /** Regression: "моя киска" / "мій котик" next to a possessive are an address, not obscenity. */
    @Test fun offKeepsAffectionateAddressesInTheCharactersReply() {
        reply = "Привіт, моя киска 😊 Скучила за тобою, котику, киць."
        val (_, answer) = turn(false, "Привіт, киць, як ти?")
        assertEquals(reply, answer.text)
        reply = "Покажи свою киску, хочу секс."
        assertEquals("no local censorship of an adult reply either", reply, turn(false, "ну?").second.text)
    }

    /**
     * Regression: «пізда» was shown and stored as «п***а». The reply streams in pieces that split
     * the word; with Adult Words ON and OFF the stored history and every saved state of the message
     * keep it exactly as the provider sent it.
     */
    @Test fun aCrudeWordStreamsAndIsStoredExactlyAsTheProviderSentIt() {
        for (adult in listOf(true, false)) {
            val parts = listOf("Ну ти й пі", "зда, ", "люблю тебе")
            TestServer.handler = { r ->
                val body = r.body.clone().readUtf8()
                when {
                    !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                    body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory") ->
                        TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                    else -> { bodies += JSONObject(body); TestServer.sse(*(parts.map { Fixtures.chunk(it) } + listOf(Fixtures.finish(), "[DONE]")).toTypedArray()) }
                }
            }
            val (_, answer) = turn(adult, "скажи щось")
            assertEquals("adult=$adult", "Ну ти й пізда, люблю тебе", answer.text)
            assertFalse(answer.text.contains("*"))
            assertFalse(JSONObject(answer.meta).has("adultWordsMasked"))
        }
    }

    @Test fun theSettingIsPerCharacterAndSurvivesExportImport() = runBlocking {
        val on = Character(id = "aw-on", name = "On", adultWords = true).also { characters.save(it) }
        val off = Character(id = "aw-off", name = "Off").also { characters.save(it) }
        assertTrue(characters.character(on.id)!!.adultWords)
        assertFalse(characters.character(off.id)!!.adultWords)
        val exported = owners.exportCharacter(on.id, includeMemory = false)
        assertTrue(exported, Regex("\"adultWords\"\\s*:\\s*true").containsMatchIn(exported))
    }
}
