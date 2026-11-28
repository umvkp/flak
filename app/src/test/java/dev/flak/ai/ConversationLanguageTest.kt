package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceBook
import dev.flak.ai.domain.character.StanceKind
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.ConversationLanguage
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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The interface, the dialogue and the stored context each keep their own language.
 *
 * Root causes (2026-10-08, ERNIE 4.5 VL most visibly, but the request is the same for every model):
 * - the reply language came from the app's interface language: a Ukrainian talk on an interface that
 *   resolves to English was told «otherwise respond in English», and the model translated in its head;
 * - the extractor wrote the character's positions in forced English («stances; English») and memories
 *   and summaries in whatever language, and those English paraphrases came back into every request.
 *
 * FlaK changes none of the text that travels: the user's words go as typed, the reply is stored as
 * the provider sent it, and no extra request, translator or corrector is added.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ConversationLanguageTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val chats = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val extractions = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val summaries = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var reply = "Ой, сонце, день був шалений — розповім за кавою."
    @Volatile private var extraction = JSONObject().put("memories", JSONArray())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> { extractions += body; plain(extraction.toString()) }
                body.contains("Update the earlier-conversation summary") -> { summaries += body; TestServer.sse(Fixtures.chunk("Підсумок."), Fixtures.finish(), "[DONE]") }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("WEB_LOOKUP_DECISION") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { chats += JSONObject(body); TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            // ERNIE 4.5 VL: the model of the user's own character chats; vision, no tool calling.
            dao.saveModels(listOf(ModelEntity(provider.id, ERNIE, "Baidu: ERNIE 4.5 VL 424B A47B", JSONObject().put("id", ERNIE).put("_api", "chat")
                .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "image"))).put("output_modalities", JSONArray(listOf("text"))))
                .put("supported_parameters", JSONArray(listOf("max_tokens", "temperature"))).toString(), false)))
            model = dao.catalog(provider.id).first { it.id == ERNIE }
        }
    }

    @After fun resetLanguage() = AppLanguageSettings.set(context, AppLanguage.SYSTEM)

    private fun character(id: String, instructions: String = "Ти Character 2 — тепла, іронічна, говориш коротко.", state: String? = null): Conversation = runBlocking {
        val ch = Character(id = id, name = "Character 2", instructions = instructions,
            profile = JSONObject().put("personality", "тепла, іронічна").put("relationshipLabel", "кохана").toString())
        characters.save(ch)
        state?.let { characters.save(CharacterState(ch.id, state = it)) }
        Conversation.character(ch).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String, with: ModelEntity = model): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, with, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        chats.last()
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").getJSONObject(0).getString("content")
    private fun lastUser(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.last { it.getString("role") == "user" }.getString("content") }
    private fun languageSection(o: JSONObject) = system(o).substringAfter("## Default response language\n").substringBefore("\n\n")

    // ---- Detection: the dialogue, never the interface ----------------------------------------

    @Test
    fun theDialogueLanguageIsReadFromTheUsersOwnTurnsNewestFirst() {
        assertEquals("Ukrainian", ConversationLanguage.detect(listOf("Привіт! Як минув твій день?")))
        assertEquals("Russian", ConversationLanguage.detect(listOf("Привет! Как прошёл твой день?")))
        assertNull("English and other Latin-script languages are the model's own reading", ConversationLanguage.detect(listOf("Hi! How was your day?")))
        assertEquals("an emoji says nothing; the earlier turn does", "Ukrainian", ConversationLanguage.detect(listOf("😘", "Дякую, ти неймовірна")))
        assertEquals("a Cyrillic turn without distinctive letters looks one turn back", "Russian", ConversationLanguage.detect(listOf("да", "Ты сегодня занята?")))
        assertNull("switching to English is never overruled by older Ukrainian turns", ConversationLanguage.detect(listOf("Let's switch to English, please", "Привіт, як ти?")))
        assertEquals("switching from Russian to Ukrainian follows the newest turn", "Ukrainian", ConversationLanguage.detect(listOf("Давай краще українською", "Привет, как ты?")))
        assertEquals("a Ukrainian line quoting an English title stays Ukrainian", "Ukrainian", ConversationLanguage.detect(listOf("Дивилась «The Office»? Мені сподобалось")))
        assertEquals("Ukrainian without distinctive letters uses Ukrainian lexemes", "Ukrainian", ConversationLanguage.detect(listOf("привіт, як справи?")))
        assertEquals("Russian without distinctive letters uses Russian lexemes", "Russian", ConversationLanguage.detect(listOf("привет, как дела?")))
        assertEquals("Ukrainian thanks without distinctive letters uses Ukrainian lexemes", "Ukrainian", ConversationLanguage.detect(listOf("Дякую, ти найкраща")))
        assertNull("Ambiguous Cyrillic without distinctive letters or lexemes is left to the model, never guessed", ConversationLanguage.detect(listOf("Нормально, супер")))
        assertNull(ConversationLanguage.detect(emptyList()))
    }

    @Test
    fun theInstructionNamesTheDialogueLanguageAndKeepsTheInterfaceOnlyAsFallback() {
        val uk = ConversationLanguage.instruction("Ukrainian", "English", character = true)
        assertTrue(uk, uk.startsWith("Reply in the language of the user's latest message (Ukrainian)"))
        assertTrue(uk.contains("or else use English"))
        assertFalse("the interface language is never an order to switch", uk.contains("respond in English"))
        assertTrue(uk.contains("Write it natively, not as a translation."))
        assertTrue(uk.contains("Keep the character's saved voice and style."))
        val main = ConversationLanguage.instruction(null, "Ukrainian", character = false)
        assertFalse(main.contains("(Ukrainian)"))
        assertTrue(main.contains("A language the owner instructions set, or one the user asks for, comes first."))
        assertFalse(main.contains("character"))
        // No more tokens than a short paragraph: the section replaced the old one, it did not grow a style guide.
        assertTrue(uk.length < 330)
    }

    // ---- The actual request, for every model --------------------------------------------------

    @Test
    fun aUkrainianTalkOnAnEnglishInterfaceIsAnsweredInUkrainianAndTravelsUnchanged() {
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        val c = character("uk-on-en")
        val typed = "Привіт! Як минув твій день? Я сьогодні дуже втомився."
        val body = send(c, typed)
        val language = languageSection(body)
        assertTrue(language, language.startsWith("Reply in the language of the user's latest message (Ukrainian)"))
        assertFalse(system(body).contains("respond in English"))
        assertFalse(system(body).contains("configured response language"))
        assertEquals("the user's words travel as typed", typed, lastUser(body))
        val stored = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("the reply is stored exactly as the provider sent it: no translation, no rewrite", reply, stored.text)
        assertEquals("Completed", stored.status)
    }

    @Test
    fun russianAndEnglishTalksFollowTheirOwnLanguageOnAUkrainianInterface() {
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        val ru = languageSection(send(character("ru-on-uk"), "Привет! Чем ты сегодня занималась?"))
        assertTrue(ru, ru.startsWith("Reply in the language of the user's latest message (Russian)"))
        val en = languageSection(send(character("en-on-uk"), "Hi! What did you do today?"))
        assertTrue(en, en.startsWith("Reply in the language of the user's latest message;"))
        assertFalse("an English talk is not told to answer in the interface's Ukrainian", en.contains("(Ukrainian)"))
        assertTrue(en.contains("or else use Ukrainian"))
    }

    @Test
    fun switchingLanguageMidConversationFollowsTheNewestTurn() {
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        val c = character("switch")
        assertTrue(languageSection(send(c, "Привіт, як ти?")).contains("(Ukrainian)"))
        val en = languageSection(send(c, "Let's talk in English now. How are you?"))
        assertFalse(en, en.contains("(Ukrainian)"))
        val back = languageSection(send(c, "Добре, повернімося до української"))
        assertTrue(back, back.contains("(Ukrainian)"))
        assertTrue("an emoji keeps the conversation's language", languageSection(send(c, "😘")).contains("(Ukrainian)"))
    }

    @Test
    fun theLanguageSectionIsTheSameForEveryModel() {
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        val models = listOf(ERNIE, "anthropic/claude-opus-5.5", "deepseek/deepseek-v4.1-flash", "google/gemini-3.8-flash")
            .map { id -> runBlocking { dao.catalog(provider.id).first { it.id == id } } }
        val sections = models.mapIndexed { i, m -> languageSection(send(character("model-$i"), "Привіт! Розкажи, як минув день?", m)) }
        assertEquals(1, sections.distinct().size)
        assertTrue(sections.first().contains("(Ukrainian)"))
    }

    @Test
    fun aSavedCharacterLanguageAndAMainChatKeepTheirPriority() {
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        val polish = send(character("polish", instructions = "Always respond in Polish."), "Привіт!")
        assertTrue(system(polish).contains("Always respond in Polish."))
        assertTrue(languageSection(polish).contains("A language the character's saved instructions set, or one the user asks for, comes first."))
        val main = runBlocking { Conversation.main().also { dao.save(it) } }
        val body = send(main, "Поясни, будь ласка, як працює фотосинтез")
        assertTrue(languageSection(body).startsWith("Reply in the language of the user's latest message (Ukrainian)"))
        assertTrue(languageSection(body).contains("owner instructions"))
    }

    // ---- Stored context: memory, positions, summary ------------------------------------------

    @Test
    fun theExtractorWritesFreeTextInTheExchangesLanguageAndKeepsOldEnglishRecordsAsTheyAre() {
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        val now = System.currentTimeMillis()
        val oldStance = Stance(StanceKind.PREFERENCE, "coffee", "likes strong coffee in the morning", updated = now - 3_600_000)
        val c = character("old-records", state = StateSnapshot.parse("{}").copy(mood = "calm", stances = listOf(oldStance)).toJson().toString())
        val oldMemory = MemoryRecord(ownerType = "CHARACTER", ownerId = c.ownerId!!, type = "PREFERENCE", content = "User loves strong coffee", importance = 4)
        runBlocking { memory.save(oldMemory) }
        // The model reuses the listed English topic, as it is told, and writes the new position in Ukrainian.
        extraction = JSONObject()
            .put("memories", JSONArray().put(JSONObject().put("content", "Користувач хоче поїхати до Львова в листопаді").put("type", "LONG_TERM")
                .put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "хочу поїхати до Львова в листопаді")))
            .put("state", JSONObject().put("mood", "playful").put("focus", "поїздка до Львова"))
            .put("stances", JSONArray().put(JSONObject().put("topic", "coffee").put("kind", "PREFERENCE")
                .put("position", "тепер п'є каву без цукру").put("cause", "вирішила менше солодкого").put("resolved", false)))
        send(c, "Запам'ятай: хочу поїхати до Львова в листопаді. А ти все ще п'єш каву з цукром?")
        val prompt = extractions.last()
        assertFalse("no forced English for the character's positions", prompt.contains("stances; English"))
        assertTrue(prompt.contains("in the language of the exchange, as a native speaker would; keep JSON keys, enum values and the one-word mood in English."))
        assertTrue("an old English topic is reused as written, never translated", prompt.contains("reuse its topic exactly as written here, in whatever language"))
        assertTrue(prompt.contains("- [PREFERENCE] coffee: likes strong coffee in the morning"))

        val state = runBlocking { StateSnapshot.parse(characters.state(c.ownerId!!)!!.state) }
        val coffee = state.stances.filter { StanceBook.sameTopic(it.topic, "coffee") }
        assertEquals("one position per subject: the old English record is updated in place, not duplicated", 1, coffee.size)
        assertEquals("тепер п'є каву без цукру", coffee.single().position)
        assertEquals("the mood stays the one English word the app and the photo pipeline read", "playful", state.mood)
        val memories = runBlocking { memory.active("CHARACTER", c.ownerId!!) }
        assertTrue("old memory is neither cleared nor translated", memories.any { it.id == oldMemory.id && it.content == "User loves strong coffee" })
        assertTrue(memories.any { it.content == "Користувач хоче поїхати до Львова в листопаді" })

        val next = system(send(c, "А що ти зараз робиш?"))
        // Taken within the history this request sends: the reply itself carries it, not repeated as state (StanceBook.carried).
        assertFalse(next.contains("likes strong coffee in the morning\n"))
        val later = StanceBook.render(StanceBook.carried(state.stances, historySince = Long.MAX_VALUE), System.currentTimeMillis())
        assertTrue("the new Ukrainian position travels in its language once older than the history", later.contains("coffee: тепер п'є каву без цукру"))
    }

    @Test
    fun ukrainianAndRussianPositionsMeetAcrossCaseEndingsWhileEnglishMatchingIsUnchanged() {
        assertTrue(StanceBook.sameTopic("міцна кава зранку", "міцну каву зранку"))
        assertTrue(StanceBook.sameTopic("поїздка до Львова", "поїздку до Львова"))
        assertTrue(StanceBook.sameTopic("крепкий кофе по утрам", "крепкого кофе по утрам"))
        assertTrue(StanceBook.sameTopic("розмови з користувачем про роботу", "розмова про роботу"))
        assertFalse("one shared word is still not the same subject", StanceBook.sameTopic("нічні поїзди", "нічні зміни"))
        assertFalse(StanceBook.sameTopic("кава", "гостра їжа"))
        assertFalse("different scripts never meet by letters", StanceBook.sameTopic("coffee", "кава"))
        // English is matched exactly as before (CharacterContinuityTest holds the full English set).
        assertFalse(StanceBook.sameTopic("food", "spicy food"))
        assertFalse(StanceBook.sameTopic("night trains", "night shifts"))
        assertFalse("English keeps its five-letter stems: no new last-letter matches", StanceBook.sameTopic("mind games", "mine games"))
        assertTrue(StanceBook.sameTopic("Spicy Food", "spicy food"))
        val merged = StanceBook.merge(listOf(Stance(StanceKind.PREFERENCE, "міцна кава зранку", "любить міцну каву", updated = 1)),
            listOf(Stance(StanceKind.PREFERENCE, "міцну каву зранку", "тепер п'є з молоком", updated = 2)), now = 3)
        assertEquals("a Ukrainian paraphrase updates the position instead of piling up", 1, merged.size)
    }

    @Test
    fun theSummaryIsWrittenInTheConversationsLanguage() {
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        val c = character("summary")
        runBlocking { repeat(70) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "рядок розмови $i", status = "Completed")) } }
        send(c, "Як справи?")
        assertTrue("a long chat starts a compaction", summaries.isNotEmpty())
        assertTrue(summaries.first().contains("Write it in the language of the conversation."))
    }

    private companion object { const val ERNIE = "baidu/ernie-4.5-vl-424b-a47b" }
}
