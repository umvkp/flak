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
    /** What the speech-moment service call answers (SPEAK-03). */
    @Volatile private var moment = "NONE"
    @Volatile private var momentAsks = 0
    private val momentBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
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
                body.contains("CHARACTER_SPEECH_MOMENT") -> { momentAsks++; momentBodies += body; MockResponse().setBody(org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("role", "assistant").put("content", moment)))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { bodies += JSONObject(body); TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun turn(adult: Boolean, text: String, instructions: String = ""): Pair<JSONObject, Message> = runBlocking {
        val ch = Character(id = "aw-$adult-${System.nanoTime()}", name = "Ember", adultWords = adult, instructions = instructions)
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(c, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        bodies.last() to dao.recentHistory(c.id, 5).last { it.role == "assistant" }
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").getJSONObject(0).getString("content")
    private fun lastUser(o: JSONObject) = o.getJSONArray("messages").let { m -> m.getJSONObject(m.length() - 1).getString("content") }

    /**
     * SPEAK-01 (the user, 2026-11-12: «щоб персонажі могли природно використовувати матюки, грубі, вульгарні та сексуально забарвлені
     * слова відповідно до свого характеру й ситуації, без штучної цензури чи однакового стилю для всіх», «не нав'язуй усім грубу
     * лексику»): ON says once in the stable part what she understands, and per turn, beside how she writes, that her words are her own
     * and unfiltered — as much or as little as is like her, never a quota and never an example word.
     */
    @Test fun onLetsTheCharacterSpeakFreely() {
        val (request, answer) = turn(true, "бля, який день, розкажи щось")
        assertTrue(system(request).contains("Adult words are on for you: you understand adult, crude and obscene language, and your own speech is unfiltered (how you speak, below). Never toward or about minors."))
        val all = request.getJSONArray("messages").toString()
        // Beside how she writes, in the state part, after the stable line (with no history before it the two share one system turn).
        val said = all.indexOf("How Ember speaks: " + dev.flak.ai.domain.character.CharacterTemplateText.UNFILTERED)
        assertTrue(all, said > all.indexOf("Adult words are on for you"))
        assertTrue(dev.flak.ai.domain.character.CharacterTemplateText.UNFILTERED.contains("as much or as little as is like them, in their own manner and language"))
        assertEquals("said once, per turn", 1, all.split("their words are their own and unfiltered").size - 1)
        assertEquals(reply, answer.text)
    }

    /** SPEAK-01: a character the user creates has it ON; a stored row, an exported file or a backup that never said it keeps OFF. */
    @Test fun aNewCharacterHasItOnAndWhatWasSavedWithoutItStaysOff() = runBlocking {
        // BLANK-01 (the user, 2026-11-13: «Порожній без рядків FlaK»): a blank character starts with it off; every other template on.
        dev.flak.ai.domain.agent.Templates.characters.forEach {
            assertEquals(it.key, it.key != "blank", dev.flak.ai.domain.agent.Templates.character(it, "Нова", null).adultWords)
        }
        val fromText = owners.importCharacterFile("Персонаж 3.txt", "Ти Персонаж 3, тепла й уважна.".toByteArray()) { _, b -> b.decodeToString() }
        assertTrue(characters.character(fromText.id)!!.adultWords)
        assertFalse("a stored row keeps what it had", Character(name = "Стара").adultWords)
        val imported = owners.importCharacter(JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Персонаж 1").put("instructions", "Ти Персонаж 1.").toString())
        assertFalse("a file written before the switch existed", characters.character(imported.id)!!.adultWords)
        assertTrue(owners.importCharacter(JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Персонаж 2").put("adultWords", true).toString()).adultWords)
    }

    /**
     * SPEAK-02 (the user, 2026-11-13: «зроби галочку активнішою», «не тільки в ліжку а взагалі при збудженні»): with the switch on,
     * a section of her character right after her own instructions, in their language and her gender; off, nothing. Live on
     * Персонаж 5's 10:13 (DeepSeek V4.1 Flash): FlaK's English line alone 0/4, this section in her gender 6/8.
     */
    @Test fun onAddsAnArousalLineInHerLanguageAndGenderAfterHerInstructions() {
        val she = "Ти — Character 3, 21-річна дівчина. Ти справжня, жива, закохана в мене."
        val (on, _) = turn(true, "Привіт", she)
        val sys = system(on)
        val line = "### Дорослі слова\nЛише під час справжньої взаємної близькості чи сильного моменту, коли ти справді збуджена, говориш прямо, грубо й із матами, називаєш усе своїми іменами; у звичайній розмові тримаєш природну мову."
        assertTrue(sys, sys.contains(line))
        assertFalse("CHR-37 drops unprompted bed/work/chat priming", sys.contains("будь-де, в ліжку"))
        assertTrue("right after her instructions", sys.indexOf(line) > sys.indexOf(she))
        assertFalse(system(turn(false, "Привіт", she).first).contains("Дорослі слова"))
        assertTrue(system(turn(true, "Привіт", "Ти — Олег, 30-річний чоловік, живий і справжній.").first).contains("коли ти справді збуджений"))
        assertTrue(system(turn(true, "Привет", "Ты — Катя, девушка 22 лет, влюблена в меня.").first).contains("### Взрослые слова\nТолько во время настоящей взаимной близости или сильного момента, когда ты действительно возбуждена"))
        assertTrue(system(turn(true, "Hi", "You are Kate, a 24-year-old woman.").first).contains("### Adult words\nOnly during genuine mutual intimacy or a strong emotional moment when you are truly aroused"))

        // Duplicate suppression when character's own instructions already state the arousal-speech rule.
        val customRule = "Ти — Каріна, жива дівчина. Коли ти справді збуджена, ти сама можеш говорити грубо і з матами."
        assertFalse(system(turn(true, "Привіт", customRule).first).contains("### Дорослі слова"))
    }

    /**
     * SPEAK-03 (the user, 2026-11-13: «зроби механізм», «дорослі слова ти ж розумієш що це?»): with the switch on, a service call reads
     * whether this turn is a moment for her adult words; when it is, beside her reply she is told it as a fact of the moment, in her
     * language and gender (a condition moved nothing live: 0/4; the statement 3/4). Off: no call, no line. Not a moment: no line.
     */
    @Test fun aMomentForAdultWordsIsSaidBesideHerReplyOnlyWhenTheServiceModelReadsIt() {
        val she = "Ти — Character 3, 21-річна дівчина. Ти справжня, жива, закохана в мене."
        moment = "AROUSED"
        val hot = turn(true, "Я тебе хочу просто зараз", she).first.getJSONArray("messages").toString()
        assertTrue("the service call was made: $momentAsks", momentAsks > 0)
        assertTrue(hot, hot.contains("пиши грубо, прямо і з матами, називай усе своїми іменами, без евфемізмів."))
        assertTrue("beside her reply, after how she speaks", hot.indexOf("пиши грубо, прямо і з матами, називай") > hot.indexOf("How Ember speaks"))
        moment = "HEATED"
        assertTrue(turn(true, "Ти знову запізнилась!", she).first.getJSONArray("messages").toString().contains("Ти зараз на емоціях: пиши грубо"))
        moment = "NONE"
        assertFalse(turn(true, "Що на вечерю?", she).first.getJSONArray("messages").toString().contains("Ти зараз"))
        val asked = momentAsks
        moment = "AROUSED"
        assertFalse("off: never told", turn(false, "Я тебе хочу", she).first.getJSONArray("messages").toString().contains("Ти зараз"))
        assertEquals("off: no service call", asked, momentAsks)
    }

    /**
     * CHR-24 (backup 2026-11-15, Character 1, DeepSeek V4.1 Flash): the moment read the last lines as one mood — a tender «Моя красунечка.»
     * after his request for a photo was AROUSED, «Зай» after two hours' silence AROUSED from the lines of before, «Зай це занадто»
     * AROUSED — and FlaK told her «Ти зараз збуджена», so her own momentum turned every reply to sex. The moment is the user's newest
     * line, read in the lines before it; her earlier lines never make it by themselves; lines before a pause are no part of it. The
     * pain and impossibility guard of CHR-22 stays word for word.
     */
    @Test fun theMomentIsTheUsersNewestLineAndAPauseEndsIt() = runBlocking {
        val prompt = dev.flak.ai.domain.character.AdultMoment.prompt("Character 1", listOf("Character 1: я вже вся горю", "User: Моя красунечка."))
        assertTrue(prompt, prompt.contains("In the moment of the user's newest line, for Character 1, is it: "))
        assertTrue(prompt, prompt.contains("The newest line decides; Character 1's own earlier lines never make it AROUSED by themselves."))
        assertTrue(prompt.contains("NEVER when the user describes physical pain, injury, trauma, coercion, revulsion, or an anatomically/physically impossible or absurd act"))
        // Her own momentum comes apart, as what led to it; the moment is the newest line alone.
        assertTrue(prompt, prompt.contains("What led to it:\nCharacter 1: я вже вся горю\n\nThe user's newest line:\nUser: Моя красунечка.\n"))
        val m = dev.flak.ai.domain.character.AdultMoment
        val min = 60_000L
        assertEquals(listOf(3L, 4L), m.sincePause(listOf(1L, 2L, 3L, 4L)) { listOf(0L, min, 200 * min, 201 * min)[it.toInt() - 1] })
        assertEquals("no pause: every line", listOf(1, 2, 3), m.sincePause(listOf(1, 2, 3)) { it * min })
        // Her reply being written is a blank row of hers: never a line, never part of the pause; a wordless message of his is seen.
        val now = 10 * 60 * min
        val (picture, noWords) = m.lines(listOf(dev.flak.ai.domain.character.AdultMoment.Line(true, "Хочу тебе", now - 3_000), dev.flak.ai.domain.character.AdultMoment.Line(false, "Я твоя", now - 2_000), dev.flak.ai.domain.character.AdultMoment.Line(true, "", now - 1_000), dev.flak.ai.domain.character.AdultMoment.Line(false, "", now)))
        assertTrue(noWords); assertEquals(listOf("Хочу тебе", "Я твоя"), picture.map { it.text })
        val (retry, retryWordless) = m.lines(listOf(dev.flak.ai.domain.character.AdultMoment.Line(true, "Іди до мене", now - 40 * min), dev.flak.ai.domain.character.AdultMoment.Line(false, "", now)))
        assertFalse(retryWordless); assertEquals("a Retry 40 minutes later keeps his line", listOf("Іди до мене"), retry.map { it.text })
        // His newest message has no words (a picture alone): her reply is what led to it, never told as his line.
        val wordless = m.prompt("Character 1", listOf("User: Привіт", "Character 1: Привіт, зай"), wordless = true)
        assertTrue(wordless, wordless.contains("What led to it:\nUser: Привіт\nCharacter 1: Привіт, зай\n\nThe user's newest line:\n(no words: a picture, a voice note or a file)\n"))

        // End to end: the heated lines of two hours ago never reach the moment of «Зай».
        val ch = Character(id = "moment-pause", name = "Character 1", adultWords = true, instructions = "Ти — Character 1, 21-річна дівчина, закохана в мене.")
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        val then = System.currentTimeMillis() - 2 * 3_600_000L
        dao.save(Message(conversationId = c.id, role = "user", text = "OLD_HEAT Хочу тебе зараз", created = then))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "OLD_HEAT Я вся твоя", status = "Completed", created = then + 1_000))
        dao.save(Message(conversationId = c.id, role = "user", text = "Зай"))
        momentBodies.clear()
        withTimeout(15_000) { engine.generate(c, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        assertTrue("the moment was asked", momentBodies.isNotEmpty())
        assertFalse(momentBodies.last(), momentBodies.last().contains("OLD_HEAT"))
        assertTrue(momentBodies.last(), momentBodies.last().contains("User: Зай"))

        // A reply asked for 40 minutes after his line (a Retry): the blank row of her reply being written is no pause.
        val late = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = late.id, role = "user", text = "LATE_LINE Іди до мене", created = System.currentTimeMillis() - 40 * 60_000L))
        momentBodies.clear()
        withTimeout(15_000) { engine.generate(late, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        assertTrue("the moment was asked and read his line: $momentBodies", momentBodies.any { it.contains("User: LATE_LINE Іди до мене") })
    }

    /**
     * CHR-24, the independent verify of 8.7.2: the memory and aim filters read the moment ChatEngine records on her reply
     * (`contextSubstagesMs.speechMoment`). A real turn writes it there, and the line it answered is an intimate moment's.
     */
    @Test fun aTurnRecordsItsMomentOnTheReplyForTheFiltersThatReadIt() = runBlocking {
        val she = "Ти — Character 3, 21-річна дівчина. Ти справжня, жива, закохана в мене."
        moment = "AROUSED"
        val (_, hot) = turn(true, "Іди до мене", she)
        assertEquals("AROUSED", JSONObject(hot.meta).getJSONObject("contextSubstagesMs").getString("speechMoment"))
        val history = dao.recentHistory(hot.conversationId, 10)
        assertEquals(setOf(history.first { it.role == "user" }.id), dev.flak.ai.domain.character.intimateMoments(history))
        moment = "NONE"
        val (_, calm) = turn(true, "Що на вечерю?", she)
        assertTrue(dev.flak.ai.domain.character.intimateMoments(dao.recentHistory(calm.conversationId, 10)).isEmpty())
    }

    /** docs/CONTENT_POLICY.md: FlaK never masks the character's reply; OFF only leaves the opt-in line out. */
    @Test fun offNeverMasksTheReplyAndKeepsTheUsersWordsIntact() {
        val (request, answer) = turn(false, "бля, який день, розкажи щось")
        // OFF adds nothing to the request: the default character's request stays what it always was.
        assertFalse(system(request).contains("Adult words"))
        assertFalse(system(request).contains("obscene"))
        assertFalse(request.toString().contains("unfiltered"))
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

    @Test fun directInsultAndQuotedSwearingAreExcludedFromArousedMoment() {
        val prompt = dev.flak.ai.domain.character.AdultMoment.prompt("Character 5", listOf("User: у тебе воняє пізда"))
        assertTrue(prompt.contains("consensual dirty talk or humiliation inside mutual sexual play"))
        assertTrue(prompt.contains("unwanted/unprovoked insult, humiliation, mockery, or disgust"))
        assertTrue(prompt.contains("quotes someone else's swearing"))
        // When classified as HEATED (not AROUSED), the prompt never tells her she is aroused.
        val c = Character(id = "aw-insult", name = "Character 5", adultWords = true)
        val heatedUk = dev.flak.ai.domain.character.AdultWordsSection.now(c, "Ukrainian", dev.flak.ai.domain.character.AdultWordsSection.Moment.HEATED)!!
        val heatedRu = dev.flak.ai.domain.character.AdultWordsSection.now(c, "Russian", dev.flak.ai.domain.character.AdultWordsSection.Moment.HEATED)!!
        val heatedEn = dev.flak.ai.domain.character.AdultWordsSection.now(c, "English", dev.flak.ai.domain.character.AdultWordsSection.Moment.HEATED)!!
        assertFalse(heatedUk.contains("збуджена"))
        assertFalse(heatedRu.contains("возбуждена"))
        assertFalse(heatedEn.contains("aroused", ignoreCase = true))
    }
}
