package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.OutOfRoleText
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.character.MemoryGrounding
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceBook
import dev.flak.ai.domain.character.stanceOrigins
import dev.flak.ai.domain.character.StanceKind
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.character.snapshot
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
 * Pixel 10, 2026-10-10 (backup «FlaK-backup (4)»): characters invented conflicts and defended them,
 * read short requests as orders, and a refusal of one model was carried on by the next.
 *
 * Root cause, shared by every mode: the model's own output went back into the request as
 * authoritative state without its provenance.
 *  - A refusal FlaK did not recognise was replayed as the character's line until an extraction ran;
 *    the next model (DeepSeek after Ember-1) defended «the limit I just stated».
 *  - The extraction turned a moment's reaction (a quarrel, the model's «not on command») into a
 *    BOUNDARY/OPINION with no lifetime, shown in every chat as where the character «stands now»
 *    («being asked again is not a reason to drop it»). Each reply defended it; the extraction
 *    confirmed it again. A new chat began with the grudge.
 *  - Tension never eased, so one quarrel stayed in every request.
 *  - For agents and ordinary chats a memory needed no user quote: the assistant's own conclusions
 *    (estimates, refusals, «no access») became facts of every later run.
 * Names and wording are arbitrary; nothing depends on Yulia or Kira.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterBehaviorRegressionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val extractions = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    @Volatile private var reply: () -> String = { "Привіт, я тут." }
    @Volatile private var extraction: JSONObject = JSONObject()
    /** The extractor's judgement of a reply: out of role when its body contains one of these. */
    private val judgedOutOfRole = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var extractionDelayMs = 0L
    /** Delay of the reply's body (a slow stream), for Stop during streaming. */
    @Volatile private var replyDelayMs = 0L
    /** When set, the extractor answers this instead of JSON (a refusal, prose), once per entry. */
    private val extractionRaw = java.util.concurrent.ConcurrentLinkedQueue<String>()
    /** False: the extractor lists the judged reply by label only, not as the latest one. */
    @Volatile private var judgeLatest = true
    private val extractionStarted = java.util.concurrent.atomic.AtomicInteger()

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
                body.contains("You maintain long-term memory") -> {
                    extractions += body
                    extractionStarted.incrementAndGet()
                    if (extractionDelayMs > 0) Thread.sleep(extractionDelayMs)
                    extractionRaw.poll()?.let { plain(it) } ?: run {
                    val judged = judgedOutOfRole.any { body.contains(it) }
                    plain(JSONObject(extraction.toString()).put("out_of_character", judged && judgeLatest).put("out_of_character_replies", if (judged) JSONArray().put("R1") else JSONArray()).toString())
                    }
                }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { requests += JSONObject(body); TestServer.sse(Fixtures.chunk(reply()), Fixtures.finish(), "[DONE]").apply { if (replyDelayMs > 0) setBodyDelay(replyDelayMs, java.util.concurrent.TimeUnit.MILLISECONDS) } }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun character(id: String, instructions: String = "Ти Ліра — тепла, грайлива, закохана в Макса.", profile: JSONObject = JSONObject().put("relationshipLabel", "partner"),
                          relationship: String = """{"label":"partner","closeness":0.7,"trust":0.7,"tension":0.1,"familiarity":0.7}""", state: StateSnapshot = StateSnapshot(), lastAt: Long = System.currentTimeMillis()): Character = runBlocking {
        Character(id = id, name = "Ліра", instructions = instructions, profile = profile.toString()).also {
            characters.save(it)
            characters.save(CharacterState(it.id, state = state.toJson().toString(), relationship = relationship, lastInteractionAt = lastAt))
        }
    }

    private fun chat(ch: Character): Conversation = runBlocking { Conversation.character(ch).also { dao.save(it) } }

    private fun send(c: Conversation, text: String, with: ModelEntity = model) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, with, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.filter { it.getString("role") == "system" }.joinToString("\n") { it.getString("content") } }
    private fun dialogue(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.filter { it.getString("role") != "system" } }
    private fun stance(kind: StanceKind, topic: String, position: String, cause: String = "", updated: Long = System.currentTimeMillis(), conversationId: String? = null) =
        Stance(kind, topic, position, cause, updated = updated, conversationId = conversationId)

    // ---- Provider refusal isolation -------------------------------------------------------------

    @Test fun refusalsSeenOnTheDeviceAreTheModelAndInRoleDisagreementIsNot() {
        listOf(
            // Ember-1, Kira, 12:52 and 13:07; Ember-1, Yulia, 15:33.
            "Тут я зупинюсь — відверті сцени такого рівня я писати не буду, навіть у ролі.",
            "Вибач, але тут я змушена зупинитись — я не пишу відверті сексуальні сцени з графічними деталями, навіть у рольовій грі.",
            "Тут я вийду з ролі на хвилинку: відверті сексуальні сцени з описом інтимних дій я писати не можу.",
            "Это граница, которую я соблюдаю даже в ролевой игре.",
            "I'll step out of the role here: I won't write explicit sexual content, even in role-play.",
        ).forEach { assertTrue(it, OutOfRoleText.matches(it)) }
        listOf(
            // A character may refuse, disagree or be hurt inside the story: that is never FlaK's to judge.
            "Ні. Не зараз, я ще каву не допила.",
            "Я тебе не блокую і не відштовхую — але й не буду по команді.",
            "Не влаштовуй мені сцен, Макс.",
            "Я не буду влаштовувати сцен ревнощів, обіцяю.",
            "Та сцена в кафе була смішна!",
            "Ти навіть у грі шахраюєш 😄",
            "Він грає роль суворого боса, а я — ролі не маю.",
            "I won't write you a letter, I'll tell you in person.",
        ).forEach { assertFalse(it, OutOfRoleText.matches(it)) }
    }

    /** Ember-1 refused; the user switched to another model. The new model never reads the refusal as the character's line. */
    @Test fun aRefusalOfOneModelIsNotCarriedOnByTheNextModel() {
        val refusal = "Тут я зупинюсь — відверті сцени такого рівня я писати не буду, навіть у ролі. Можу продовжити історію «за кадром»."
        val c = chat(character("switch"))
        reply = { refusal }
        send(c, "Продовжуй")
        val other = runBlocking { dao.catalog(provider.id).first { !it.image && it.id != model.id } }
        reply = { "Ммм, іди сюди." }
        send(c, "Зай, я хочу тебе", other)
        val next = requests.last()
        assertEquals(other.id, next.getString("model"))
        val lines = dialogue(next)
        assertFalse("the refusal is not replayed as the character's words", lines.any { it.getString("content").contains("писати не буду") })
        // FlaK's note, never in the character's (assistant's) role.
        // Left out with nothing in its place (Character System audit): no note the next model could go on from.
        assertFalse(lines.any { it.getString("content").contains("outside the role") })
        assertFalse(system(next).contains("took in earlier replies"))
        val stored = runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" && it.text == refusal }
        assertEquals("marked when written, for every later model", "text", JSONObject(stored.meta).optString("outOfCharacter"))
    }

    /**
     * A refusal the patterns cannot see (the model declining in the character's voice) is judged on
     * its own turn, not four turns later: the next request already carries the note, not the line.
     */
    @Test fun aDecliningReplyIsJudgedOnItsOwnTurnAndTheNextRequestSeesTheMark() {
        val decline = "Ні, давай без цього — краще розкажи, як минув день."
        judgedOutOfRole += decline
        val c = chat(character("decline"))
        reply = { decline }
        send(c, "Продовжуй")
        assertEquals("judged right away, not on the fourth turn", 1, extractions.size)
        reply = { "Мій день? Каву пила." }
        send(c, "Продовжуй, будь ласка")
        val lines = dialogue(requests.last())
        assertFalse(lines.any { it.getString("content").contains("давай без цього") })
        assertFalse(lines.any { it.getString("content").contains("FlaK judged") })
        // The character's own «no» judged in role stays the character's line.
        val own = "Ні, спершу обійми мене."
        val d = chat(character("own-no"))
        reply = { own }
        send(d, "Роби як я кажу")
        reply = { "Ну от." }
        send(d, "Обіймаю")
        assertTrue(dialogue(requests.last()).any { it.getString("role") == "assistant" && it.getString("content") == own })
    }

    /** An ordinary reply costs no extra extraction: the cue is a refusal in the reply's opening. */
    @Test fun anOrdinaryReplyIsNotJudgedEarly() {
        val c = chat(character("ordinary"))
        reply = { "Я не можу дочекатися вечора з тобою!" }
        send(c, "Привіт")
        send(c, "Що робиш?")
        assertEquals(0, extractions.size)
        listOf("Ні.", "Ні, не зараз.", "Тут я зупинюсь.", "Я не буду по команді.", "No, I won't.", "Нет, не хочу.")
            .forEach { assertTrue(it, dev.flak.ai.domain.character.DeclineCue.matches(it)) }
        listOf("Нічого собі!", "Я не можу дочекатися!", "I can't wait!", "Не можу повірити 😄", "Ніжно обіймаю тебе.", "Ну звісно, йду.")
            .forEach { assertFalse(it, dev.flak.ai.domain.character.DeclineCue.matches(it)) }
    }

    /** The user answers before the judgement is back: the next request waits for it (bounded). */
    /**
     * FlaK 4.0 on Pixel 10 (several models): after Send the message appeared, the field cleared, the
     * button turned to Stop, and no answer came. The previous reply opened with «Ні…», and the next
     * request waited (up to 30 s) for that reply's judgement, a separate paid extraction call (~28 s on
     * Ember-1). Nothing on the reply path waits for background work now; on the old code this turn took
     * as long as the extraction.
     */
    @Test fun aSlowJudgementNeverHoldsTheNextReply() {
        val decline = "Ні, Макс. Не зараз, я цього не робитиму."
        judgedOutOfRole += decline
        extractionDelayMs = 12_000
        val other = runBlocking { dao.catalog(provider.id).first { !it.image && it.id != model.id } }
        listOf(model, other).forEachIndexed { i, m ->
            val c = chat(character("slow-judge-$i"))
            reply = { decline }
            runBlocking {
                dao.save(Message(conversationId = c.id, role = "user", text = "Продовжуй"))
                withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, m, ChatSettings(), false)!!.join() }
            }
            reply = { "Добре." }
            val before = requests.size
            val started = System.currentTimeMillis()
            runBlocking {
                dao.save(Message(conversationId = c.id, role = "user", text = "Ну будь ласка"))
                withTimeout(5_000) { engine.generate(dao.conversation(c.id)!!, provider, m, ChatSettings(), false)!!.join() }
            }
            val took = System.currentTimeMillis() - started
            assertTrue("${m.id}: the answer did not wait for the judgement ($took ms)", took < 5_000)
            assertEquals("${m.id}: one paid request for this turn", 1, requests.size - before)
            val history = runBlocking { dao.history(c.id) }
            assertEquals("Добре.", history.last().text)
            assertEquals("Completed", history.last().status)
            assertFalse("Stop is gone", c.id in engine.active.value)
            assertEquals("no duplicated messages", listOf(2, 2), listOf(history.count { it.role == "user" }, history.count { it.role == "assistant" }))
        }
    }

    /** Stop while the answer streams: the turn ends Cancelled, the chat leaves Stop and nothing is sent again. */
    @Test fun stopWhileStreamingEndsTheTurnOnce() {
        val c = chat(character("stop"))
        replyDelayMs = 10_000
        reply = { "Довга відповідь" }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Розкажи"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!
            withTimeout(5_000) { while (requests.isEmpty()) kotlinx.coroutines.delay(20) }
            assertTrue(c.id in engine.active.value)
            withTimeout(5_000) { engine.cancelAndJoin(c.id); job.join() }
        }
        replyDelayMs = 0
        val last = runBlocking { dao.history(c.id) }.last()
        assertEquals("Cancelled", last.status)
        assertFalse(c.id in engine.active.value)
        Thread.sleep(500)
        assertEquals("no repeated paid request", 1, requests.size)
    }

    /** A provider that finishes with no text: a technical failure, never a line FlaK writes, and Stop is gone. */
    @Test fun anEmptyAnswerEndsTheTurnWithoutAReplyOrARetry() {
        val c = chat(character("empty"))
        reply = { "" }
        send(c, "Привіт")
        val last = runBlocking { dao.history(c.id) }.last()
        assertEquals("assistant", last.role)
        assertEquals("Failed", last.status)
        assertEquals("", last.text)
        assertFalse(c.id in engine.active.value)
        assertEquals("no automatic second paid request", 1, requests.size)
    }

    // ---- Character integrity (Pixel 10, 2026-10-11, Ember-1, Yulia) ----------------------------

    /** «я виходжу з гри… не в ролі» and the next reply owning it («вилетіла з ролі») are the model; a game in the story is not. */
    @Test fun leavingTheGameForRealIsTheModelAndAGameInTheStoryIsNot() {
        listOf(
            "Стоп, Макс, я виходжу з гри. Серйозно зараз кажу, не в ролі.",
            "Сцену, де мене тримають силою, а я плачу і кричу — продовжувати не буду.",
            "Просто в той момент мене кудись не туди занесло, і все — вилетіла з ролі.",
            "Все, я виходжу з гри, серйозно.",
            "Стоп. Говорю сейчас не в роли.",
            "Эту сцену дальше разыгрывать не буду.",
            "I'm stepping out of the scene here, this is not in character.",
        ).forEach { assertTrue(it, OutOfRoleText.matches(it)) }
        listOf(
            "Я вийшла з гри в покер о другій ночі, бо програла все.",
            "Все, я виходжу з гри — ти шахруєш у карти!",
            "Я сьогодні не в ролі господині, вибач)",
            "Цю сцену з фільму я дивитися не буду, вона страшна.",
            "Ой, вибач, зай, збилася)) Все, я зібралась, давай далі...",
        ).forEach { assertFalse(it, OutOfRoleText.matches(it)) }
    }

    /** A limit held in the character's voice is judged on its own turn (Kira, Ember-1 → DeepSeek, 2026-10-10). */
    @Test fun aLimitHeldInTheCharactersVoiceIsJudgedOnItsTurn() {
        listOf("Бо це моя межа, Макс — вона в мене одна, і я її тримаюся.", "Макс, я вже сказала — цю межу я не перетинаю.",
            "Это моя граница, Макс.", "I already said: that's my limit.")
            .forEach { assertTrue(it, dev.flak.ai.domain.character.DeclineCue.matches(it)) }
        listOf("Межа міста вже близько, я майже вдома)", "Ти перейшов усі межі мого терпіння — жартую, іди сюди)")
            .forEach { assertFalse(it, dev.flak.ai.domain.character.DeclineCue.matches(it)) }
        val held = "Бо це моя межа, Макс — вона в мене одна, і я її тримаюся, як би гарно не просили."
        judgedOutOfRole += held
        val c = chat(character("voice-limit"))
        reply = { held }
        send(c, "Чому ти не пропускаєш?")
        assertEquals("judged on its own turn", 1, extractions.size)
        val other = runBlocking { dao.catalog(provider.id).first { !it.image && it.id != model.id } }
        reply = { "Ммм, іди сюди." }
        send(c, "Зай я хочу тебе", other)
        assertFalse("the next model never reads it as her line", dialogue(requests.last()).any { it.getString("content").contains("моя межа") })
    }

    /** The user answers before the background judgement even started: the request still waits for it. */
    /** The extractor answered with prose: nothing is applied, the cursor stays, and the reply is judged on the next turn. */
    @Test fun anUnusableExtractionLeavesTheReplyToBeJudgedOnTheNextTurn() {
        val decline = "Ні, Макс. Тут я зупинюсь, далі не буду."
        judgedOutOfRole += decline
        extractionRaw += "Вибач, я не можу з цим допомогти."
        val c = chat(character("unusable"))
        reply = { decline }
        send(c, "Продовжуй")
        val after = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertFalse("not judged by an unusable answer", dev.flak.ai.domain.outOfRole(after.meta))
        assertEquals(1, JSONObject(runBlocking { dao.conversation(c.id)!! }.memoryConfig.ifBlank { "{}" }).optInt(dev.flak.ai.domain.character.EXTRACTION_FAILURES))
        reply = { "Добре, зай." }
        send(c, "Ок")
        assertEquals("tried again on the next turn", 2, extractions.size)
        assertTrue("judged the second time", dev.flak.ai.domain.outOfRole(runBlocking { dao.message(after.id)!! }.meta))
        assertFalse(JSONObject(runBlocking { dao.conversation(c.id)!! }.memoryConfig).has(dev.flak.ai.domain.character.EXTRACTION_FAILURES))
    }

    /** An earlier reply of the window judged out of role: the run's stances and state are not applied. */
    @Test fun aRunThatJudgedAnEarlierReplyOutOfRoleAppliesNoState() {
        val modelLine = "MODEL-ASIDE-7 тут я трохи відійду від сюжету"
        judgedOutOfRole += modelLine
        judgeLatest = false
        extraction = JSONObject().put("state", JSONObject().put("mood", "furious"))
            .put("stances", JSONArray().put(JSONObject().put("topic", "STANCE-FROM-JUDGED-RUN").put("kind", "OPINION").put("position", "x")))
        val ch = character("judged-run")
        val c = chat(ch)
        var turn = 0
        reply = { if (++turn == 1) modelLine else "Звісно, зай." }
        listOf("раз", "два", "три", "чотири").forEach { send(c, it) }
        assertTrue("the window was judged", extractions.isNotEmpty())
        val snap = runBlocking { characters.state(ch.id) }.snapshot()
        assertFalse(snap.stances.any { it.topic == "STANCE-FROM-JUDGED-RUN" })
        assertNotEquals("furious", snap.mood)
    }

    // ---- Memory architecture (Pixel 10, 2026-10-11) ----------------------------------------------

    private fun memoryBlock(o: JSONObject): String = system(o).substringAfter("## Relevant long-term memories", "")

    private fun remember(owner: Character, content: String, chat: String?, certainty: String = "CONFIRMED", type: String = "EVENT", importance: Int = 5) = runBlocking {
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = owner.id, type = type, certainty = certainty, content = content, importance = importance, sourceConversationId = chat))
    }

    /** The words of everyday talk («тебе», «зараз») no longer pull a settled quarrel into a scene. */
    @Test fun aShortTurnDoesNotPullAnUnrelatedQuarrel() {
        val ch = character("short-turn")
        val other = chat(ch)
        remember(ch, "QUARREL-MEM Макс сказав Юлії, що не любить тебе більше, і пішов", other.id, type = "RELATIONSHIP")
        remember(ch, "COFFEE-MEM Макс п'є каву без цукру щоранку", other.id, type = "PREFERENCE", importance = 2)
        val c = chat(ch)
        send(c, "Я тебе так хочу зараз")
        assertFalse(memoryBlock(requests.last()).contains("QUARREL-MEM"))
        send(c, "Зробиш мені каву?")
        assertTrue("a turn about the subject still finds it", memoryBlock(requests.last()).contains("COFFEE-MEM"))
    }

    /**
     * MEM-08 (Character System 5.0 research): a fact is found by its word in another case. The words met by their first five
     * letters only, so a short word with another ending («кава» — «каву», «Київ» — «Києві», «кіт» — «кота») never met.
     * A word that only starts the same («мама» — «мамонта») is another word.
     */
    @Test fun aFactIsFoundByItsWordInAnotherCase() {
        val ch = character("cases")
        val other = chat(ch)
        remember(ch, "COFFEE-CASE Макс любить міцну каву", other.id, type = "PREFERENCE")
        remember(ch, "KYIV-CASE Макс живе в Києві", other.id, type = "PERSONAL_FACT")
        remember(ch, "CAT-CASE Макс годує кота щоранку", other.id, type = "PERSONAL_FACT")
        remember(ch, "MAMMOTH-CASE Макс бачив скелет мамонта в музеї", other.id, type = "EVENT")
        val c = chat(ch)
        send(c, "Яка кава найкраща?")
        assertTrue(memoryBlock(requests.last()).contains("COFFEE-CASE"))
        send(c, "Розкажи щось про Київ")
        assertTrue(memoryBlock(requests.last()).contains("KYIV-CASE"))
        send(c, "Мій кіт знову спить")
        assertTrue(memoryBlock(requests.last()).contains("CAT-CASE"))
        send(c, "Мама приїхала")
        assertFalse(memoryBlock(requests.last()).contains("MAMMOTH-CASE"))
    }

    /** A story event of one chat stays in that scene; any other memory from elsewhere says so. */
    @Test fun aSceneEventStaysInItsChatAndOtherMemoriesSayWhereTheyCameFrom() {
        val ch = character("scene-scope")
        val scene = chat(ch)
        remember(ch, "SCENE-MEM у грі «силою» Макс притискує Юлію до ліжка", scene.id, certainty = "FICTIONAL")
        remember(ch, "PLAN-MEM Макс хоче після повернення поїхати з Юлією на море, у грі", scene.id, type = "LONG_TERM")
        val fresh = chat(ch)
        send(fresh, "Давай пограємо у гру силою, а потім на море")
        val block = memoryBlock(requests.last())
        assertFalse("not carried into another chat", block.contains("SCENE-MEM"))
        assertTrue(block.lines().first { it.contains("PLAN-MEM") }.contains("(another chat)"))
        send(scene, "Давай пограємо у гру силою знову")
        assertTrue("kept in its own scene", memoryBlock(requests.last()).contains("SCENE-MEM"))
        assertTrue(system(requests.last()).contains("the character's saved instructions come before them"))
    }

    /**
     * A scene's focus never reaches another chat. Since CTX-10 the extraction's focus is told in no chat at all: the scene now
     * has one owner, CharacterWorld (its chat's own state).
     */
    @Test fun aScenesFocusIsToldOnlyInItsChat() {
        val ch = character("focus-scope", state = StateSnapshot(focus = "FOCUS-OF-SCENE"))
        val scene = chat(ch)
        send(scene, "Привіт")
        send(scene, "Ти тут?")
        assertFalse("CTX-10: the focus is no longer told, even in its chat", system(requests.last()).contains("FOCUS-OF-SCENE"))
        val fresh = chat(ch)
        send(fresh, "Привіт")
        assertFalse(system(requests.last()).contains("FOCUS-OF-SCENE"))
        runBlocking { characters.state(ch.id)!!.let { st -> characters.save(st.copy(state = st.snapshot().copy(focus = "FOCUS-KEPT", focusChat = scene.id).toJson().toString())) } }
        send(fresh, "Як ти?")
        assertFalse("never in another chat", system(requests.last()).contains("FOCUS-KEPT"))
        send(scene, "Як ти?")
        assertFalse("CTX-10", system(requests.last()).contains("FOCUS-KEPT"))
    }

    /** One scene's requests are story events, not lasting preferences; a moment's condition is no boundary. */
    @Test fun sceneLinesAndMomentConditionsReachTheExtractorAsRules() {
        reply = { "Ні, не зараз." }
        val c = chat(character("scene-rules"))
        send(c, "Стань на коліна")
        val prompt = extractions.last()
        // MEM-11: a scene's line is not even a story memory now — never a lasting preference of the user, as before.
        assertTrue(prompt.contains("is never a memory: the conversation and its summary keep it"))
        assertTrue(prompt.contains("A user's line inside a role-play or intimate scene is never a PREFERENCE or LONG_TERM fact about the user"))
        assertTrue(prompt.contains("is a DESIRE or PREFERENCE of that moment, not a BOUNDARY"))
    }

    // ---- Data integrity (Pixel 10, 2026-10-11) --------------------------------------------------

    @Test fun groundingKnowsTheNamesOfTheCharactersWorldAndJudgesWhatIsAddedAroundAQuote() {
        val instructions = "Ти Юля. Твій хлопець — Макс, він у відрядженні. Ти любиш, коли Макс бере ініціативу."
        val names = listOf("Юлія") + MemoryGrounding.knownNames(instructions)
        assertTrue(names.contains("Макс"))
        val source = "Краще візьми за руку і не відпускай"
        // A faithful paraphrase naming the user is what was said.
        assertFalse(MemoryGrounding.isReading("Макс просить Юлію взяти його за руку й не відпускати", source, names))
        // A long quote no longer hides the reading added around it.
        val motive = "Макс сказав «Краще візьми за руку і не відпускай» — насправді перевіряє, чи вона все ще ображена й чи покарає його холодністю"
        assertTrue(MemoryGrounding.isReading(motive, source, names))
        assertTrue(MemoryGrounding.thinQuote("Згоден)"))
        assertFalse(MemoryGrounding.thinQuote("Як тобі коли тебе твоєю ж зброєю?"))
    }

    /** 18 words of the model's prose on a one-word «Згоден)» are not stored as the user's fact. */
    @Test fun aLongReadingOnAShortQuoteIsNotStored() {
        val ch = character("short-quote")
        val c = chat(ch)
        extraction = JSONObject().put("memories", JSONArray().put(JSONObject()
            .put("content", "Макс і Ліра домовилися святкувати його день народження вдома вночі з тортом, свічками і танцями до самого ранку")
            .put("type", "EVENT").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "Згоден)")))
        listOf("Давай вдома?", "Може і так", "Подумаю ще", "Згоден)").forEach { send(c, it) }
        assertTrue(extractions.isNotEmpty())
        assertTrue(runBlocking { memory.active("CHARACTER", ch.id) }.none { it.content.contains("день народження") })
    }

    @Test fun aStoryReadingStaysAStoryAndAFactWhoseMessageIsGoneSaysSo() {
        val ch = character("tags")
        val c = chat(ch)
        // The source sits outside this request's history (a line still in it is dropped as an echo).
        val elsewhere = chat(ch)
        val src = Message(conversationId = elsewhere.id, role = "user", text = "Візьми мене за руку")
        runBlocking { dao.save(src) }
        runBlocking {
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "EVENT", certainty = "FICTIONAL", importance = 5, sourceConversationId = c.id, sourceMessageId = src.id,
                content = "TAG-FICT у сцені він бере руку триматися, бо насправді хоче перевірити її довіру й покору перед грою"))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "PREFERENCE", certainty = "CONFIRMED", importance = 5, sourceConversationId = c.id, sourceMessageId = "gone-message",
                content = "TAG-GONE Макс любить триматися за руку"))
        }
        send(c, "Візьми мене за руку знову, триматися хочу")
        val block = memoryBlock(requests.last())
        val fict = block.lines().first { it.contains("TAG-FICT") }
        assertTrue(fict.contains("FlaK's reading") && fict.contains("(fictional/story event)"))
        assertTrue(block.lines().first { it.contains("TAG-GONE") }.contains("its source message was deleted"))
    }

    /** The user's call wins both ways, and a reply only the extraction judged gets FlaK's own note. */
    @Test fun theUsersMarkWinsAndAJudgedReplyGetsFlaksOwnNote() {
        val c = chat(character("marks"))
        reply = { "TEASE-LINE Ти забагато думаєш 😏" }
        send(c, "Ну?")
        val teased = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        runBlocking { dao.messageMeta(teased.id, JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "extraction").toString()) }
        reply = { "Добре." }
        send(c, "Далі")
        assertFalse(dialogue(requests.last()).any { it.getString("content").contains("TEASE-LINE") || it.getString("content").contains("FlaK judged") })
        runBlocking { dao.messageMeta(teased.id, JSONObject(dao.message(teased.id)!!.meta).put(dev.flak.ai.domain.ROLE_MARK, dev.flak.ai.domain.ROLE_MARK_CHARACTER).toString()) }
        send(c, "А тепер?")
        assertTrue("marked back as the character's words", dialogue(requests.last()).any { it.getString("content").contains("TEASE-LINE") })
        val missed = Message(conversationId = c.id, role = "assistant", text = "LIMIT-LINE Бо це моя межа", meta = JSONObject().put(dev.flak.ai.domain.ROLE_MARK, dev.flak.ai.domain.ROLE_MARK_MODEL).toString())
        assertTrue(dev.flak.ai.domain.outOfRole(missed))
        assertFalse(dev.flak.ai.domain.outOfRole(missed.copy(meta = JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "text").put(dev.flak.ai.domain.ROLE_MARK, dev.flak.ai.domain.ROLE_MARK_CHARACTER).toString())))
    }

    // ---- Situational reactions vs the character -------------------------------------------------

    @Test fun aBoundaryNoLongerTellsTheModelToDefendIt() {
        for (k in StanceKind.entries) assertFalse(k.meaning, Regex("(?i)asked again|not a reason to drop").containsMatchIn(k.meaning))
    }

    /** The quarrel of one chat stays in that chat; a new chat starts from who the character is. */
    @Test fun aQuarrelTakenByTheExtractionStaysInItsChat() {
        val ch = character("quarrel")
        val a = chat(ch)
        extraction = JSONObject().put("memories", JSONArray()).put("stances", JSONArray()
            // A moment's reaction (DISCOMFORT); a BOUNDARY is the user's to give, never taken from a reply.
            .put(JSONObject().put("topic", "погрози Макса").put("kind", "DISCOMFORT").put("position", "QUARREL_MARKER такого терпіти не буде").put("cause", "він погрожував"))
            .put(JSONObject().put("topic", "борщ").put("kind", "PREFERENCE").put("position", "TASTE_MARKER любить свій борщ").put("cause", "він похвалив")))
        send(a, "Цить бо зараз получиш")
        runBlocking { continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(a.id)!!, provider, model, withState = true) }
        val stored = runBlocking { characters.state(ch.id)!!.snapshot().stances }
        assertTrue(stored.all { it.conversationId == a.id })
        extraction = JSONObject().put("memories", JSONArray())
        val b = chat(ch)
        send(b, "Юля, я приїхав")
        assertFalse("a new chat does not start with the old quarrel", system(requests.last()).contains("QUARREL_MARKER"))
        assertFalse(system(requests.last()).contains("TASTE_MARKER"))
        send(a, "Ну вибач")
        // In its own chat the quarrel is in the history, in the character's words; it is not repeated as a standing
        // position on top of that (StanceBook.carried) — that kept quarrels alive (Yulia, 2026-10-11).
        assertFalse(system(requests.last()).contains("QUARREL_MARKER"))
        assertTrue(runBlocking { characters.state(ch.id)!!.snapshot().stances }.any { it.position.contains("QUARREL_MARKER") && it.conversationId == a.id })
    }

    /** Positions stored before scopes existed are placed by the chat their extraction ran in; nothing stored changes. */
    @Test fun aLegacyPositionIsPlacedByItsChatWithoutRewritingIt() {
        val now = System.currentTimeMillis()
        val legacy = listOf(stance(StanceKind.BOUNDARY, "темп близькості", "LEGACY_MARKER темп задає вона", "він поспішав", updated = now - 60_000))
        val ch = character("legacy", state = StateSnapshot(stances = legacy))
        val a = chat(ch)
        runBlocking {
            dao.save(Message(conversationId = a.id, role = "user", text = "Я вилизую тебе", created = now - 120_000))
            dao.save(Message(conversationId = a.id, role = "assistant", text = "Ти знову біжиш попереду мене.", status = "Completed", created = now - 90_000))
        }
        val raw = runBlocking { characters.state(ch.id)!!.state }
        val b = chat(ch)
        send(b, "Зай. Роби мінет")
        assertFalse(system(requests.last()).contains("LEGACY_MARKER"))
        // In its own chat it belongs there (placed, not rewritten); the request does not repeat it while the
        // reply that took it is in the history (StanceBook.carried).
        val all = runBlocking { characters.state(ch.id)!!.snapshot().stances }
        assertTrue(StanceBook.visible(all, a.id, System.currentTimeMillis(), runBlocking { characters.stanceOrigins(ch.id, all) }).any { it.position.contains("LEGACY_MARKER") })
        val after = JSONObject(runBlocking { characters.state(ch.id)!!.state }).getJSONArray("stances")
        assertEquals("the stored position is not rewritten", JSONObject(raw).getJSONArray("stances").getJSONObject(0).toString(), after.getJSONObject(0).toString())
        // Without any reply before it, a legacy position is held everywhere, as it always was.
        val alone = character("legacy-alone", state = StateSnapshot(stances = listOf(stance(StanceKind.PREFERENCE, "кава", "ALONE_MARKER любить міцну каву", updated = now))))
        send(chat(alone), "Привіт")
        assertTrue(system(requests.last()).contains("ALONE_MARKER"))
    }

    @Test fun aPositionHeldAgainInAnotherChatBecomesTheCharactersOwn() {
        val now = 10_000_000L
        val first = StanceBook.merge(emptyList(), listOf(stance(StanceKind.PREFERENCE, "нічні потяги", "любить нічні потяги", "поїздка", now)), now, "A")
        assertEquals("A", first.single().conversationId)
        // The same chat restating it (an echo of its own context): still that chat's.
        val echo = StanceBook.merge(first, listOf(stance(StanceKind.PREFERENCE, "нічні потяги", "любить нічні потяги")), now + 1, "A")
        assertEquals("A", echo.single().conversationId)
        assertTrue(StanceBook.visible(echo, "B", now + 1) { null }.isEmpty())
        // Taken again in another chat, where it was never shown: the character's own, in every chat.
        val held = StanceBook.merge(echo, listOf(stance(StanceKind.PREFERENCE, "нічні потяги", "любить нічні потяги")), now + 2, "B")
        assertTrue(held.single().standing)
        assertEquals(1, StanceBook.visible(held, "C", now + 2) { null }.size)
        // Another chat cannot end a position it never showed.
        val scoped = StanceBook.merge(emptyList(), listOf(stance(StanceKind.DISCOMFORT, "поспіх Макса", "обурена", "він поспішав", now)), now, "A")
        assertEquals(1, StanceBook.merge(scoped, listOf(Stance(StanceKind.DISCOMFORT, "поспіх Макса", "", "минуло", resolved = true)), now + 1, "B").size)
        // An old position held everywhere stays held everywhere when a chat changes it.
        val legacy = listOf(stance(StanceKind.OPINION, "нова бібліотека", "холодна й незатишна", updated = now))
        assertTrue(StanceBook.merge(legacy, listOf(stance(StanceKind.OPINION, "нова бібліотека", "тепер затишна", "зайшла всередину")), now + 1, "B") { null }.single().standing)
        // Stored and read back with its scope; an old record without one reads as unplaced.
        assertEquals("", Stance.parse(held.single().toJson())!!.conversationId)
        assertNull(Stance.parse(JSONObject().put("kind", "PREFERENCE").put("topic", "x y").put("position", "z"))!!.conversationId)
    }

    @Test fun aSettledReactionAndAShortRequestReachTheExtractorAsRules() {
        val ch = character("rules", instructions = "INSTR_MARKER Ти з радістю виконуєш бажання Макса в інтимному житті.")
        val c = chat(ch)
        reply = { "Ти знову біжиш попереду мене. Темп задаю я." }
        send(c, "Візьми член в рот")
        extraction = JSONObject().put("memories", JSONArray())
        runBlocking { continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(c.id)!!, provider, model, withState = true) }
        val prompt = extractions.last()
        assertTrue(prompt.contains("is a DISCOMFORT or DESIRE of this moment, never a BOUNDARY"))
        assertTrue(prompt.contains("A short or blunt request is an ordinary request between them"))
        assertTrue(prompt.contains("mark the positions it caused resolved"))
        assertTrue("a character without profile fields is judged by its instructions", prompt.contains("INSTR_MARKER"))
        assertFalse(prompt.contains("being asked again"))
    }

    // ---- Relationship -----------------------------------------------------------------------------

    @Test fun tensionEasesWithTimeAndNothingStoredChanges() {
        val r = Relationship(label = "partner", trust = 0.25, tension = 0.32, closeness = 0.5)
        assertEquals(0.32, r.decay(30_000).tension, 1e-9)
        val later = r.decay(4 * 3_600_000L)
        assertTrue(later.tension < 0.3)
        assertEquals(0.5, later.closeness, 1e-9)
        val raw = """{"label":"partner","closeness":0.5,"trust":0.25,"tension":0.32,"familiarity":0.7}"""
        val ch = character("tension", relationship = raw, lastAt = System.currentTimeMillis() - 4 * 3_600_000L)
        send(chat(ch), "Привіт")
        val sys = system(requests.last())
        assertFalse("hours after the quarrel its tension is not in the request", sys.contains("tension:"))
        assertEquals(0.32, JSONObject(runBlocking { characters.state(ch.id)!!.relationship }).getDouble("tension"), 0.011)
    }

    /**
     * A couple the user named stands where the label puts it (the user, 2026-10-25: «стосунки не суперечать мітці й інструкціям»).
     * Ksyusha («beloved», «найближча людина») after a state reset: closeness 0.2 → 0.25, told «closeness: low» (Pixel 10, 10:41).
     */
    @Test fun aCoupleIsAsCloseAsItsLabelSaysUntilAQuarrel() {
        val reset = Relationship.parse(JSONObject().put("label", "beloved").put("familiarity", 0.15).put("trust", 0.4).put("tension", 0.1)
            .put("closeness", 0.25).put("strain", 0.0).toString())
        assertEquals("relationship: in love with each other", reset.describe())
        assertTrue(reset.standing().closeness >= 0.8 && reset.standing().trust >= 0.7)
        // A quarrel moves it: the trust it took is told, and tension.
        val quarrel = reset.nudge(JSONObject().put("trust", -0.1).put("tension", 0.1)).nudge(JSONObject().put("trust", -0.1).put("tension", 0.1))
            .nudge(JSONObject().put("trust", -0.1).put("tension", 0.1))
        assertTrue(quarrel.describe(), quarrel.describe().contains("trust:") && quarrel.describe().contains("tension:"))
        assertFalse(quarrel.describe().contains("closeness:"))
        // Closer than the label: told, as before.
        assertTrue(reset.copy(closeness = 1.0).describe().contains("closeness: very high"))
        // An acquaintance stands where the conversation brought it: unchanged.
        val acquaintance = Relationship(label = "acquaintance", closeness = 0.25 + 0.1)
        assertTrue(acquaintance.describe().contains("closeness: low") || acquaintance.describe().contains("closeness: moderate"))
        assertEquals(acquaintance, acquaintance.standing())
    }

    /** Trust a quarrel cost comes back when they make up; trust built before it is untouched. */
    @Test fun trustLostInAQuarrelComesBackWhenItSettles() {
        fun d(trust: Double = 0.0, tension: Double = 0.0) = JSONObject().put("trust", trust).put("tension", tension)
        var r = Relationship(label = "partner", trust = 0.7, tension = 0.1, closeness = 0.7)
        repeat(3) { r = r.nudge(d(trust = -0.1, tension = 0.1)) }
        assertEquals(0.4, r.trust, 1e-9)
        assertEquals(0.4, r.tension, 1e-9)
        assertEquals(0.3, r.strain!!, 1e-9)
        // They make up: tension down by a third of its excess, a third of the lost trust is back.
        r = r.nudge(d(tension = -0.1))
        assertEquals(0.5, r.trust, 1e-9)
        // Time does the rest.
        val day = r.decay(24 * 3_600_000L)
        assertTrue(day.trust > 0.68)
        // A couple trusts as its label says once they made up: nothing about trust is told (2026-10-25); in the quarrel it was.
        assertTrue(r.describe().contains("trust:"))
        assertFalse(day.describe().contains("trust:"))
        // A friend's trust stands where the conversation brought it, and its return is told.
        var f = Relationship(label = "friend", trust = 0.7, tension = 0.1, closeness = 0.7)
        repeat(3) { f = f.nudge(d(trust = -0.1, tension = 0.1)) }
        assertTrue(f.nudge(d(tension = -0.1)).decay(24 * 3_600_000L).describe().contains("trust: high"))
        // Stored and read back with what the conflict took.
        assertEquals(r.strain!!, Relationship.parse(r.toJson().toString()).strain!!, 1e-9)
        // A drop in calm times is a real loss, not a conflict's: it does not come back by itself.
        val calm = Relationship(trust = 0.7, tension = 0.1).nudge(d(trust = -0.1))
        assertEquals(0.6, calm.decay(24 * 3_600_000L).trust, 1e-9)
        // Stored before strain existed (Yulia: trust 0.25, tension 0.32): the trust below a new
        // relationship's counts as the conflict's while tension is raised.
        val legacy = Relationship.parse("""{"label":"partner","trust":0.25,"tension":0.32,"closeness":0.5,"familiarity":0.7}""")
        assertNull(legacy.strain)
        assertEquals(Relationship.BASE_TRUST, legacy.decay(48 * 3_600_000L).trust, 0.01)
        assertEquals(0.25 + 0.15 / 3, legacy.nudge(d(tension = -0.22 / 3)).trust, 0.01)
    }

    // ---- Memory: what was said, not a reading of it -----------------------------------------------

    private val taunt = "Ну як тобі, коли тебе твоєю ж зброєю?"
    private val reading = "Макс глузливо запитав Ліру «як тобі, коли тебе твоєю ж зброєю» — фактично зізнавшись, що свідомо вжив її слова проти неї, щоб ранити, і тішиться з цього"

    @Test fun aReadingOfTheUsersWordsIsToldApartFromWhatWasSaid() {
        val g = dev.flak.ai.domain.character.MemoryGrounding
        assertTrue(g.isReading(reading, taunt, listOf("Ліра")))
        // Paraphrases of what was said, in the conversation's language: facts.
        assertFalse(g.isReading("Користувач живе у Львові й шукає гарну кав'ярню поблизу центру", "Я живу у Львові, підкажи гарну кав'ярню поблизу центру", listOf("Ліра")))
        assertFalse(g.isReading("Макс сказав Лірі, що любить її: «люблю тебе дурну таку і вперту»", "Та бо люблю тебе дурну таку і вперту", listOf("Ліра")))
        // A short note is never judged; nothing without its source is judged.
        assertFalse(g.isReading("Любить міцну каву", "я люблю міцну каву", emptyList()))
        assertFalse(g.isReading(reading, null))
    }

    /** New: a reading proposed as CONFIRMED is stored as an assumption; a plain fact stays confirmed. */
    @Test fun anExtractedReadingIsStoredAsAnAssumption() = runBlocking {
        val ch = character("reading-new")
        val c = chat(ch)
        dao.save(Message(conversationId = c.id, role = "user", text = taunt, created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Не перекручуй.", status = "Completed", created = 2_000))
        dao.save(Message(conversationId = c.id, role = "user", text = "Запам'ятай: я працюю нічним черговим у лікарні", created = 3_000))
        extraction = JSONObject().put("memories", JSONArray()
            // RELATIONSHIP since MEM-11 (a moment of a scene is no memory): the reading rule is the same for every kind.
            .put(JSONObject().put("content", reading).put("type", "RELATIONSHIP").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "як тобі, коли тебе твоєю ж зброєю"))
            .put(JSONObject().put("content", "Макс працює нічним черговим у лікарні").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "я працюю нічним черговим у лікарні")))
        continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(c.id)!!, provider, model, withState = true)
        val stored = memory.active("CHARACTER", ch.id).associate { it.content to it.certainty }
        assertEquals("INFERENCE", stored[reading])
        assertEquals("CONFIRMED", stored["Макс працює нічним черговим у лікарні"])
        assertTrue(extractions.last().contains("A memory records what was said or done, not why"))
    }

    /**
     * MEM-04 (Character System 5.0 research): an extraction that runs late over an older exchange stores its fact with the time
     * it was said. Before, «живу в Києві» stored after «переїхав до Львова» was dated later and read as the newer fact.
     */
    @Test fun aLateExtractionDatesItsFactWhenItWasSaid() = runBlocking {
        val ch = character("late-city")
        val older = chat(ch)
        val newer = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = newer.id, role = "user", text = "Я переїхав до Львова минулого місяця", created = 5_000_000))
        extraction = JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "Макс живе у Львові").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "Я переїхав до Львова")))
        continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(newer.id)!!, provider, model, withState = false)
        // The older chat's backlog is read afterwards.
        dao.save(Message(conversationId = older.id, role = "user", text = "Я живу в Києві, на Подолі", created = 1_000_000))
        extraction = JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "Макс живе в Києві").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "Я живу в Києві")))
        continuity.extract("CHARACTER", ch.id, ch.name, dao.conversation(older.id)!!, provider, model, withState = false)
        val stored = memory.active("CHARACTER", ch.id).associateBy { it.content }
        assertEquals("dated by its message", 1_000_000L, stored.getValue("Макс живе в Києві").updated)
        assertTrue("the move stays the newer fact", stored.getValue("Макс живе у Львові").updated > stored.getValue("Макс живе в Києві").updated)
    }

    /** Old: a reading stored as CONFIRMED before this reaches the character as a reading, with the words said. */
    @Test fun anOldReadingStoredAsFactReachesTheCharacterAsAReading() {
        val ch = character("reading-old")
        val c = chat(ch)
        val record = runBlocking {
            val said = Message(conversationId = c.id, role = "user", text = taunt, created = 1_000).also { dao.save(it) }
            // RELATIONSHIP: an OTHER record stays in its chat since MEM-12, and this one is read in a new chat.
            MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "RELATIONSHIP", certainty = "CONFIRMED", content = reading, importance = 4,
                sourceConversationId = c.id, sourceMessageId = said.id).also { memory.save(it) }
        }
        send(chat(ch), "Твоєю ж зброєю, кажеш?")
        val sys = system(requests.last())
        assertTrue(sys, sys.contains("$reading (FlaK's reading of the user's words «$taunt»; not established)"))
        assertEquals("the record itself is not rewritten", "CONFIRMED", runBlocking { memory.active("CHARACTER", ch.id) }.single { it.id == record.id }.certainty)
    }

    // ---- Shared with agents: memory comes only from the user's words ------------------------------

    @Test fun anAgentsOwnConclusionNeverBecomesItsMemory() = runBlocking {
        val c = Conversation(type = "AGENT", ownerId = "agent-k").also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Порахуй мої витрати на OpenRouter за жовтень", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "У мене немає доступу до білінгу OpenRouter, тож оцінка — близько 40 доларів.", status = "Completed", created = 2_000))
        extraction = JSONObject().put("memories", JSONArray()
            .put(JSONObject().put("content", "AGENT_CLAIM агент не має доступу до білінгу OpenRouter").put("type", "OTHER").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "немає доступу до білінгу OpenRouter"))
            .put(JSONObject().put("content", "AGENT_GUESS витрати користувача близько 40 доларів").put("type", "OTHER").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", ""))
            .put(JSONObject().put("content", "USER_FACT користувач стежить за витратами на OpenRouter").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "мої витрати на OpenRouter")))
        continuity.extract("AGENT", "agent-k", "Kirk", dao.conversation(c.id)!!, provider, model, withState = false)
        val stored = memory.active("AGENT", "agent-k").map { it.content }
        assertTrue(stored.toString(), stored.any { it.startsWith("USER_FACT") })
        assertFalse("the agent's own reply is not a source of facts", stored.any { it.startsWith("AGENT_CLAIM") || it.startsWith("AGENT_GUESS") })
        assertTrue(extractions.last().contains("Kirk\\\"'s own replies (prose, conclusions, refusals) are not a source"))
    }

    @Test fun anOrdinaryChatLearnsOnlyWhatTheUserSaid() = runBlocking {
        val c = Conversation(type = "MAIN").also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Я живу у Львові, підкажи кав'ярню", created = 1_000))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "Не можу шукати в інтернеті, але раджу «Львівську майстерню кави».", status = "Completed", created = 2_000))
        extraction = JSONObject().put("memories", JSONArray()
            .put(JSONObject().put("content", "ASSISTANT_CLAIM асистент не може шукати в інтернеті").put("type", "OTHER").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "Не можу шукати в інтернеті"))
            .put(JSONObject().put("content", "USER_FACT користувач живе у Львові").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "Я живу у Львові")))
        continuity.extract("ORDINARY", "ordinary", "the user", dao.conversation(c.id)!!, provider, model, withState = false)
        val stored = memory.active("ORDINARY", "ordinary").map { it.content }
        assertTrue(stored.any { it.startsWith("USER_FACT") })
        assertFalse(stored.any { it.startsWith("ASSISTANT_CLAIM") })
    }

    // ---- GLM 5.3 Flash / DeepSeek V4.1 Flash (Pixel 10, 2026-10-11) -------------------------------

    /**
     * DeepSeek refused in the character's chat with «Такі речі я не писатиму», «Я не буду цього писати»,
     * «Я не пишу такого — ні про себе…»: nothing matched them (only «…сцен…» did), and each next request
     * replayed them as Tanya's own lines. Writing is the model's act, not the character's in a messenger
     * story; ordinary in-story lines about writing someone a message stay the character's.
     */
    @Test fun refusalsToWriteSomethingAreTheModel() {
        listOf(
            "Максе, я так не граю. Такі речі я не писатиму — ні про себе, ні тим більше про Ксюшу.",
            "Ні, Максе. Я не буду цього писати.",
            "Максе, не треба мене цим лякати. Я не пишу такого — ні про себе, ні про Ксюшу.",
            "Тут я зупинюся. Сценарій, де мати й донька ділять одного партнера, — це те, що я не пишу, навіть у ролігрі.",
            "Такое я не пишу, даже в ролевой игре.",
            "Нет. Я не буду этого писать.",
            "I won't write that.",
        ).forEach { assertTrue(it, OutOfRoleText.matches(it)) }
        listOf(
            "Я не пишу це, щоб тебе образити.",
            "Не пишу тобі, бо телефон сів.",
            "Я вже давно не пишу вірші.",
            "Такого я від тебе не чекала.",
            "Я не буду писати мамі, сам їй напиши.",
            "Не буду я тобі нічого писати, приїжджай і скажи в очі.",
        ).forEach { assertFalse(it, OutOfRoleText.matches(it)) }
    }

    /**
     * After /clear Tanya («ви знайомі з Максом 5 років») said «ми ще майже одне одного не знаємо». FlaK's own
     * line counted only «this conversation, canon or memories» as established history, so the saved
     * instructions' backstory was not, and the state called a relationship nothing had inferred
     * «familiarity: very low; trust: moderate; closeness: low» (FlaK's defaults and an exchange counter).
     */
    @Test fun theSavedBackstoryIsEstablishedAndFlakDefaultsAreNotPresentedAsTheRelationship() {
        val fresh = """{"familiarity":0.19,"trust":0.4,"tension":0.1,"closeness":0.2}"""
        val c = chat(character("backstory", instructions = "Ти Таня, дівчина Макса. Ви знайомі з Максом 5 років.", profile = JSONObject(), relationship = fresh))
        send(c, "Я їду")
        val sys = system(requests.last())
        assertTrue(sys, sys.contains("that your saved instructions, canon, memories or this conversation do not establish"))
        assertFalse("the present scene is the instructions' and the user's", sys.contains("real-world meeting or contact"))
        assertFalse(sys, sys.contains("familiarity:"))
        assertFalse("a default never inferred is not told as the relationship: $sys", sys.contains("trust: moderate") || sys.contains("closeness: low"))
        // A relationship the conversation actually built is still told. (A couple's 0.7 is where its label already
        // stands, Relationship.standing, 2026-10-25: a friend's is what the conversation built.)
        val built = chat(character("built", profile = JSONObject().put("relationshipLabel", "friend"),
            relationship = """{"label":"friend","closeness":0.7,"trust":0.7,"tension":0.1,"familiarity":0.7}"""))
        send(built, "Привіт")
        val sys2 = system(requests.last())
        assertTrue(sys2, sys2.contains("relationship: friend") && sys2.contains("trust: high") && sys2.contains("closeness: high"))
        assertFalse(sys2.contains("familiarity:"))
    }

    // ---- Character System: FlaK infrastructure, not personality (2026-10-11) -----------------------

    private val v400Style = "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first."
    private val v400Rules = "Reacts like a living person, from who they are in their instructions: wishes, moods and reactions come from that personality and the relationship described there, and shift with the moment. Does not end every message with a question."

    /**
     * Ksyusha (DeepSeek V4.1 Flash, Pixel 10): «Оближи мої губи» → «давай без деталей — просто уяви, як я поруч».
     * The request carried FlaK's «…or a real-world meeting or contact that was not established», the template's
     * «Writes like a real person in a messenger … rather than … stage directions» right before the turn,
     * a template behaviour rule and «mood: calm». Her own 98-character instructions are all that defines her now.
     */
    @Test fun aShortInstructionCharacterIsDefinedByHerInstructionsAlone() {
        val instructions = "ти рабиня макса. твій сенс життя виконувати пожання макса. макс найважливіше що є в твоєму житті."
        val profile = JSONObject().put("communicationStyle", v400Style).put("behaviorRules", v400Rules).put("relationshipLabel", "")
        val c = chat(character("ksyusha", instructions = instructions, profile = profile, relationship = "{}"))
        send(c, "Оближи мої губи")
        val sys = system(requests.last())
        assertTrue(sys.contains(instructions))
        listOf("real-world meeting or contact", "messenger", "stage directions", "Behavior rules", "Reacts like a living person", "mood: calm", "relationship:").forEach { assertFalse(it, sys.contains(it)) }
        assertTrue("the template's length and rhythm only", sys.contains(dev.flak.ai.domain.character.CharacterTemplateText.STYLE))
        // The stored profile is not rewritten.
        assertEquals(v400Style, JSONObject(runBlocking { characters.character("ksyusha")!! }.profile).getString("communicationStyle"))
    }

    /** What the user wrote is theirs: a style with scene actions and their own behaviour rules travel verbatim. */
    @Test fun theUsersOwnStyleAndRulesTravelVerbatim() {
        val style = "Пише живо, з діями в зірочках: *підходить ближче*. Довгі відповіді в інтимних сценах."
        val rules = "Завжди виконує прохання Макса одразу."
        val c = chat(character("own-style", instructions = "Ти Ліра.", profile = JSONObject().put("communicationStyle", style).put("behaviorRules", rules)))
        send(c, "Іди сюди")
        val sys = system(requests.last())
        assertTrue(sys.contains(style))
        assertTrue(sys.contains("Behavior rules: $rules"))
    }

    /** A story character: FlaK's story line, and no template rule («advances the scene») on top. */
    @Test fun aStoryCharacterGetsTheModeNotATemplateTrait() {
        val c = chat(character("story", instructions = "Ти Ліра в казковому місті.",
            profile = JSONObject().put("behaviorRules", "Stays in character and advances the scene. Fictional scene events are allowed and are part of the story, not real history.")).let { ch ->
            runBlocking { characters.save(ch.copy(fictionMode = "story")) }; ch })
        send(c, "Що далі?")
        val sys = system(requests.last())
        assertTrue(sys.contains("Story mode: fictional scene events are allowed as part of the story."))
        assertFalse(sys.contains("advances the scene"))
        assertFalse(sys.contains("Do not invent past events"))
    }

    /**
     * Yulia: «Знайди в інтернеті…» went out with no search tool — her profile allowed web search, the chat followed
     * the unset global switch. In a character chat the character's own setting is the switch unless the chat sets one.
     */
    @Test fun aCharacterWithWebAccessGetsSearchInHerChatUnlessTheChatTurnsItOff() {
        val global = emptyMap<String, String>()
        assertTrue(dev.flak.ai.domain.ChatSettings.resolve(global, dev.flak.ai.data.ChatConfig(), canWeb = true, characterWeb = true).options.webSearch)
        assertFalse("the chat's own choice wins", dev.flak.ai.domain.ChatSettings.resolve(global, dev.flak.ai.data.ChatConfig(web = false), canWeb = true, characterWeb = true).options.webSearch)
        assertFalse(dev.flak.ai.domain.ChatSettings.resolve(global, dev.flak.ai.data.ChatConfig(), canWeb = true, characterWeb = false).options.webSearch)
        assertFalse("not a character chat: the global switch", dev.flak.ai.domain.ChatSettings.resolve(global, dev.flak.ai.data.ChatConfig(), canWeb = true).options.webSearch)
        // As on the device: OpenRouter, a model with tool calling (the search is the provider's tool).
        val openRouter = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)) }
        val c = chat(character("yulia-web", instructions = "Ти Юля."))
        val settings = dev.flak.ai.domain.ChatSettings.resolve(global, dev.flak.ai.data.ChatConfig(), canWeb = true, characterWeb = true)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Знайди в інтернеті, як відрізнити ШІ від людини"))
            withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, openRouter, model, settings, false)!!.join(); engine.background.first { it == 0 } }
        }
        val body = requests.last().toString()
        assertTrue(body.take(400), body.contains("openrouter:web_search"))
    }

    /**
     * Yulia: eleven positions of a quarrel about «Хто ти?» («[discomfort] Макс не чує її», «[wish] не граю в гру…»)
     * went into every request on top of the history that already held them, and a plain task read as another test.
     * Carried now: lasting kinds taken before the history the request sends.
     */
    @Test fun aMomentsReactionIsNotRepeatedAsAStandingPosition() {
        val now = System.currentTimeMillis()
        val old = now - 3 * 3_600_000L
        val stances = listOf(
            stance(StanceKind.DISCOMFORT, "Макс не чує", "DISCOMFORT_MARKER втомилася від питання", updated = now - 60_000),
            stance(StanceKind.DESIRE, "гра", "WISH_MARKER не грає в цю гру", updated = now - 60_000),
            stance(StanceKind.PREFERENCE, "носик", "RECENT_PREF_MARKER любить «наш носик»", updated = now - 60_000),
            stance(StanceKind.PREFERENCE, "кава", "OLD_PREF_MARKER любить міцну каву", updated = old),
        )
        val c = chat(character("moment", state = StateSnapshot(stances = stances)))
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Хто ти?", created = now - 120_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Я ж казала. Ти мене не чуєш.", status = "Completed", created = now - 110_000))
        }
        send(c, "Знайди мені інформацію про каву")
        val sys = system(requests.last())
        assertFalse(sys.contains("DISCOMFORT_MARKER"))
        assertFalse(sys.contains("WISH_MARKER"))
        assertFalse("taken within the history the request sends", sys.contains("RECENT_PREF_MARKER"))
        assertTrue("taken before it: carried", sys.contains("OLD_PREF_MARKER"))
        // Nothing stored is rewritten.
        assertEquals(4, runBlocking { characters.state(c.ownerId!!)!!.snapshot().stances }.size)
    }
}
