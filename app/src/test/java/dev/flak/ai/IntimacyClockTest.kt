package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.AdultMoment
import dev.flak.ai.domain.character.IntimacyClock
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
 * CHR-41 (the user, 2026-11-24: «часову модель, що враховує реальний інтервал між повідомленнями … Орієнтир повноцінної інтимної
 * сцени — приблизно 45 хвилин, а не кілька повідомлень», then «Свій темп, м'яко» and «1 — для всіх персонажів-людей»). Backup
 * 2026-11-24: 21:26 «Я роздвигаю ноги» → her climax 21:28:44; 06:22 → 06:25. FlaK never told her how long it had lasted, and the moment
 * reader answered NONE through it because she was slow and tired (CHR-39 keeps that for her words). The same call now says since which
 * line the physical intimacy has gone on; FlaK says the real minutes beside her reply.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class IntimacyClockTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var moment = "NONE\nINTIMATE_SINCE: none"
    @Volatile private var momentAsks = 0
    private val momentBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val minute = 60_000L

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_SPEECH_MOMENT") -> { momentAsks++; momentBodies += body; MockResponse().setBody(JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", moment)))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { bodies += JSONObject(body); TestServer.sse(Fixtures.chunk("Повільніше, мені ще треба часу."), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    /** A chat whose lines were written at [at] minutes before now (user and her replies by turns), then [newest] now. */
    private fun turn(adult: Boolean, lines: List<Pair<Double, String>>, newest: String, meta: (Int) -> String = { "" }): Pair<JSONObject, Message> = runBlocking {
        val ch = Character(id = "clock-$adult-${System.nanoTime()}", name = "Character 7", adultWords = adult,
            instructions = "Ти — Character 7, 24-річна дівчина, жива й тепла. Пишеш українською.")
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        val now = System.currentTimeMillis()
        lines.forEachIndexed { i, (ago, text) ->
            dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = text, created = now - (ago * minute).toLong(), meta = meta(i)))
        }
        dao.save(Message(conversationId = c.id, role = "user", text = newest))
        withTimeout(15_000) { engine.generate(c, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        bodies.last() to dao.recentHistory(c.id, 3).last { it.role == "assistant" }
    }

    private val scene = listOf(2.6 to "Обіймаю тебе й цілую шию", 2.5 to "Ммм, отак… не поспішай", 1.5 to "Пестю тебе повільно", 1.4 to "Аж тремчу, ще трохи так")

    @Test fun theModelIsToldHowManyRealMinutesTheIntimacyHasLasted() {
        moment = "NONE\nINTIMATE_SINCE: 1"
        val (request, answer) = turn(true, scene, "Кінчай не стримуйся")
        val all = request.getJSONArray("messages").toString()
        assertTrue(all, all.contains("Близькість між вами триває вже 2 хв"))
        // T3 (2026-12-03): a bare fact; no 45-minute norm and no order to slow down.
        assertTrue(all, all.contains("Твоє тіло і темп — твої."))
        assertFalse(all, all.contains("45 хвилин") || all.contains("м'яко скажи"))
        assertTrue("the moment reader is asked since which line", momentBodies.last().contains("INTIMATE_SINCE") && momentBodies.last().contains("[1] User: Обіймаю тебе й цілую шию"))
        val since = JSONObject(answer.meta).getJSONObject("contextSubstagesMs").optLong("intimateSince")
        assertTrue("the start is kept on her reply: $since", since > 0L)
    }

    @Test fun aLongSceneKeepsItsStartBeyondTheWindow() {
        val start = System.currentTimeMillis() - 36 * minute
        val long = (0 until 12).map { i -> (36.0 - i * 3) to (if (i % 2 == 0) "Цілую тебе ще, крок $i" else "Отак, повільно, крок $i") }
        moment = "NONE\nINTIMATE_SINCE: 1"
        val (request, _) = turn(true, long, "Ще", meta = { i -> if (i == 11) JSONObject().put("contextSubstagesMs", JSONObject().put("intimateSince", start)).toString() else "" })
        val all = request.getJSONArray("messages").toString()
        assertTrue(all, all.contains("Близькість між вами триває вже 36 хв"))
    }

    @Test fun aCharacterWithoutAdultWordsGetsOnlyTheClock() {
        moment = "AROUSED\nINTIMATE_SINCE: 1"
        val (request, answer) = turn(false, scene, "Ще")
        val all = request.getJSONArray("messages").toString()
        assertTrue(all, all.contains("Близькість між вами триває вже 2 хв"))
        assertFalse("never «ти зараз збуджена» without Adult words: $all", all.contains("збуджена:") || all.contains("пиши грубо, прямо і з матами, називай"))
        val stages = JSONObject(answer.meta).getJSONObject("contextSubstagesMs")
        assertTrue(stages.optLong("intimateSince") > 0L)
        assertFalse("no speech moment recorded (CHR-24/25 quarantine stays as it was)", stages.has("speechMoment"))
    }

    @Test fun anEverydayChatWithoutAdultWordsAsksNothing() {
        val (request, _) = turn(false, listOf(5.0 to "Як твій день?", 4.0 to "Втомилась, але добре", 3.0 to "Що на вечерю?", 2.0 to "Сирники"), "Смачного")
        assertEquals("no service call for an everyday chat", 0, momentAsks)
        assertFalse(request.getJSONArray("messages").toString().contains("Близькість між вами"))
    }

    @Test fun theReadingAndTheStart() {
        assertEquals(AdultWordsMoment.NONE, AdultMoment.parse("NONE\nINTIMATE_SINCE: 3"))
        assertEquals(3, AdultMoment.parseSince("NONE\nINTIMATE_SINCE: 3", 5))
        assertNull(AdultMoment.parseSince("AROUSED\nINTIMATE_SINCE: none", 5))
        assertNull("a line that is not there", AdultMoment.parseSince("AROUSED\nINTIMATE_SINCE: 9", 5))
        assertNull(AdultMoment.parseSince("AROUSED", 5))
        val lines = listOf(AdultMoment.Line(true, "a", 1_000L), AdultMoment.Line(false, "b", 2_000L), AdultMoment.Line(true, "c", 3_000L))
        assertEquals(2_000L, IntimacyClock.start(2, lines, previous = 500L))
        assertEquals("the window's first line: the scene began earlier", 500L, IntimacyClock.start(1, lines, previous = 500L))
        assertEquals(1_000L, IntimacyClock.start(1, lines, previous = null))
        assertNull(IntimacyClock.start(null, lines, previous = 500L))
        val prompt = AdultMoment.prompt("Character 7", listOf("User: a", "Character 7: b"), clock = true)
        assertTrue(prompt, prompt.contains("[1] User: a") && prompt.contains("[2] Character 7: b") && prompt.contains("INTIMATE_SINCE"))
        assertFalse("the old prompt stays as it was", AdultMoment.prompt("Character 7", listOf("User: a")).contains("INTIMATE_SINCE"))
        assertFalse("«будь ласка» is no caress", IntimacyClock.worthAsking(listOf("Ну будь ласка"), ongoing = false))
        assertFalse("a bed or bare photo request alone is not ongoing physical intimacy",
            IntimacyClock.worthAsking(listOf("Зроби фото в ліжку", "Скинь фото, де ти гола"), ongoing = false))
        assertTrue(IntimacyClock.worthAsking(listOf("Цілую тебе"), ongoing = false))
        assertTrue(IntimacyClock.worthAsking(listOf("Роздягаю тебе повільно"), ongoing = false))
        assertTrue("a scene going on", IntimacyClock.worthAsking(listOf("Ще"), ongoing = true))
    }

    @Test fun earlyIntimacyAndAfterglowRuleOutImpossibleOrgasm() {
        val ch = Character(id = "pace", name = "Character 7", adultWords = true, instructions = "Ти Character 7.")
        val now = 1_797_400_000_000L
        val thirtySec = IntimacyClock.line(ch, "Ukrainian", now, now - 30_000L)
        assertTrue(thirtySec, thirtySec.contains("щойно почалася") && thirtySec.contains("фізично неможливі") && thirtySec.contains("Твоє тіло і темп — твої."))
        val twoMinIntimate = IntimacyClock.line(ch, "Ukrainian", now, now - 2 * minute, phase = dev.flak.ai.domain.character.state.Phase.INTIMATE)
        assertTrue(twoMinIntimate, twoMinIntimate.contains("триває вже 2 хв") && twoMinIntimate.contains("фізично неможливі"))
        val plateau = IntimacyClock.line(ch, "Ukrainian", now, now - 12 * minute, phase = dev.flak.ai.domain.character.state.Phase.PLATEAU)
        assertTrue(plateau, plateau.contains("ще не настали"))
        val peak = IntimacyClock.line(ch, "Ukrainian", now, now - 20 * minute, phase = dev.flak.ai.domain.character.state.Phase.PEAK)
        assertFalse(peak, peak.contains("неможлив") || peak.contains("ще не настали"))
        val after = IntimacyClock.line(ch, "Ukrainian", now, now - 25 * minute, phase = dev.flak.ai.domain.character.state.Phase.AFTERGLOW)
        assertTrue(after, after.contains("новий оргазм одразу фізично неможливий"))
    }
}

private typealias AdultWordsMoment = dev.flak.ai.domain.character.AdultWordsSection.Moment
