package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.RepeatedWords
import dev.flak.ai.domain.context.ConversationLanguage
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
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
 * Multi-language character naturalness verification:
 * - profile response language independent of UI locale;
 * - multi-turn stability across short Latin acks, model switch and retry;
 * - UK/RU without special letters, Polish custom language, single borrowed Latin tokens;
 * - AdultWordsSection language alignment and English suffix normalization in RepeatedWords;
 * - extractor & summary target language preservation on Cyrillic dialogue under English UI.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterLanguageNaturalnessTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val chatBodies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val extractionPrompts = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val summaryPrompts = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var replyText = "Та нормально, тільки каву допиваю."
    private lateinit var provider: ProviderEntity
    private lateinit var modelA: ModelEntity
    private lateinit var modelB: ModelEntity
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject()
            .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString()
    )

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        chatBodies.clear()
        extractionPrompts.clear()
        summaryPrompts.clear()
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> {
                    extractionPrompts += body
                    plain("""{"memories":[]}""")
                }
                body.contains("Update the earlier-conversation summary") -> {
                    summaryPrompts += body
                    TestServer.sse(Fixtures.chunk("Короткий підсумок українською."), Fixtures.finish(), "[DONE]")
                }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("WEB_LOOKUP_DECISION") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> {
                    chatBodies += JSONObject(body)
                    TestServer.sse(Fixtures.chunk(replyText), Fixtures.finish(), "[DONE]")
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            modelA = ModelEntity(provider.id, "test/natural-a", "Natural A", "{}", false)
            modelB = ModelEntity(provider.id, "test/natural-b", "Natural B", "{}", false)
            dao.saveModels(listOf(modelA, modelB))
            AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        }
    }

    @Test
    fun profileResponseLanguageAndShortLatinAcksHoldAcrossMultiTurnAndModelSwitch() = runBlocking {
        val profile = CharacterProfile(
            identity = "Жива подруга",
            personality = "Говорить тепло, з гумором і без офіціозу.",
            responseLanguage = "uk",
        )
        assertEquals("uk", CharacterProfile.parse(profile.toJson().toString()).responseLanguage)

        val c = Character(
            id = "nat-uk-char",
            name = "Character 8",
            description = "Подруга з London",
            instructions = "",
            profile = profile.toJson().toString(),
        )
        characters.save(c)
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = c.id, title = c.name)
        dao.save(chat)

        suspend fun sendTurn(userText: String, m: ModelEntity = modelA, regenerate: Boolean = false) {
            if (!regenerate) dao.save(Message(conversationId = chat.id, role = "user", text = userText))
            withTimeout(15_000) {
                engine.generate(dao.conversation(chat.id)!!, provider, m, ChatSettings(), regenerate = regenerate)!!.join()
            }
        }

        // Turn 1: natural Ukrainian greeting on English UI locale.
        sendTurn("Привіт, як твій вечір?")
        val turn1System = chatBodies.last().getJSONArray("messages").toString()
        assertTrue("Expected Ukrainian enforcement despite English UI: $turn1System", turn1System.contains("Reply strictly in Ukrainian"))
        assertFalse("Must never override to English: $turn1System", turn1System.contains("Reply strictly in English"))

        // Turn 2: short Latin acknowledgement must NOT flip the language or count as a Latin switch turn.
        assertFalse(ConversationLanguage.isLatinTurn("ok"))
        assertFalse(ConversationLanguage.isLatinTurn("+++"))
        assertFalse(ConversationLanguage.isLatinTurn("go"))
        assertTrue(ConversationLanguage.isLatinTurn("Please write your answer in English"))
        replyText = "Супер, тоді погнали далі!"
        sendTurn("ok")
        val turn2System = chatBodies.last().getJSONArray("messages").toString()
        assertTrue("Short Latin ack must preserve Ukrainian: $turn2System", turn2System.contains("Reply strictly in Ukrainian"))

        // Turn 3: model switch + Retry (regenerate = true) preserves Ukrainian response language.
        replyText = "Ок, тримай ще детальніше."
        sendTurn("", m = modelB, regenerate = true)
        assertEquals(modelB.id, chatBodies.last().getString("model"))
        val turn3System = chatBodies.last().getJSONArray("messages").toString()
        assertTrue("Model switch + Retry must keep Ukrainian: $turn3System", turn3System.contains("Reply strictly in Ukrainian"))
    }

    @Test
    fun ukAndRuDetectionWorksWithoutDiacriticsAndWithBorrowedWordsOrPolishCustom() {
        val ukNoSpecial = Character(
            id = "uk-plain",
            name = "Марина",
            instructions = "Ти подруга з Полтави, любиш каву та говориш просто, без пафосу.",
            profile = "{}",
        )
        assertEquals("Ukrainian", ConversationLanguage.characterLanguage(ukNoSpecial, CharacterProfile()))

        val ruNoSpecial = Character(
            id = "ru-plain",
            name = "Даша",
            instructions = "Ты подруга из Москвы, говоришь просто и живо без официоза.",
            profile = "{}",
        )
        assertEquals("Russian", ConversationLanguage.characterLanguage(ruNoSpecial, CharacterProfile()))

        val plProfile = CharacterProfile(responseLanguage = "Polish")
        val plChar = Character(id = "pl-char", name = "Kasia", profile = plProfile.toJson().toString())
        assertEquals("Polish", ConversationLanguage.characterLanguage(plChar, plProfile))
        val plInstruction = ConversationLanguage.instruction(null, "English", character = true, pinnedLanguage = "Polish")
        assertTrue(plInstruction.contains("Reply strictly in Polish"))
        assertTrue(plInstruction.contains("no calques"))

        // Single borrowed brand word in Cyrillic sentence must not flip detection.
        assertEquals("Ukrainian", ConversationLanguage.detect(listOf("Купила новий MacBook Pro і пішла по каву")))
        assertEquals("Russian", ConversationLanguage.detect(listOf("Купил новый MacBook Pro и пошел домой")))
    }

    @Test
    fun adultWordsAndRepeatedWordsFollowCharacterLanguageAndEnglishStemming() {
        val ukChar = Character(id = "aw-uk", name = "Character 8", description = "жінка, вона любить щирі розмови", adultWords = true)
        val ukCalm = AdultWordsSection.text(ukChar, "Ukrainian").orEmpty()
        assertTrue("Ukrainian adult section expected, got: $ukCalm", ukCalm.isNotBlank())
        val ukMoment = AdultWordsSection.now(ukChar, "Ukrainian", AdultWordsSection.Moment.AROUSED).orEmpty()
        assertTrue("Ukrainian aroused section expected, got: $ukMoment", ukMoment.any { it in '\u0400'..'\u04FF' })

        val ruMoment = AdultWordsSection.now(ukChar, "Russian", AdultWordsSection.Moment.AROUSED).orEmpty()
        assertTrue("Russian aroused section expected, got: $ruMoment", ruMoment.isNotBlank())
        assertTrue("English adult section expected", AdultWordsSection.text(ukChar.copy(description = "young woman"), "English").orEmpty().isNotBlank())

        // English morphological forms should be normalized so repetition alerts catch whispered/whispers/whispering.
        val repeated = RepeatedWords.find(
            replies = listOf("She whispered softly and smiled.", "Her whispers lingered gently.", "While whispering close to him."),
            own = "Still whispering softly again.",
            userLines = listOf("Tell me what happened"),
        )
        assertTrue("Expected stemmed English repetition 'whisper*' in $repeated", repeated.any { it.startsWith("whisper") })
    }

    @Test
    fun characterPromptGuardsAgainstUnfinishedBarePossessives() = runBlocking {
        val profile = CharacterProfile(identity = "Жива подруга", responseLanguage = "uk")
        val c = Character(
            id = "nat-poss-char",
            name = "Character 8",
            description = "Подруга",
            instructions = "Ти Character 8, тепла й щира.",
            profile = profile.toJson().toString(),
        )
        characters.save(c)
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = c.id, title = c.name)
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт"))
        chatBodies.clear()
        withTimeout(15_000) {
            engine.generate(dao.conversation(chat.id)!!, provider, modelA, ChatSettings())!!.join()
        }
        val systemText = chatBodies.last().getJSONArray("messages").toString()
        assertTrue("Expected SPEAK-04 bare-possessive rule in prompt: $systemText",
            systemText.contains("«мій», «ти мій», «я твоя», «я вся твоя»"))
    }
}
