package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.ContextAssembler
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
 * CHR-37 behavioral & regression suite: ensures neutral talk, half-hints, and unrelated chats
 * never receive unprompted sexual/genitalia/flirt priming, while preserving genuine adult roleplay,
 * individuality, conflict/boundary realism, and cross-chat isolation.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterAntiSexualizationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var memories: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var momentAnswer = "NONE"
    @Volatile private var extractionAnswer = """{"memories":[]}"""
    @Volatile private var replyAnswer = "Звичайний вечір, варю макарони і думаю подивитися серіал."

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    private fun isMoment(b: String) = b.contains(AdultMoment.MARK)
    private fun isExtraction(b: String) = b.contains("You maintain long-term memory")
    private fun isDecision(b: String) = b.contains("CHARACTER_TURN_DECISION")
    private fun isSummary(b: String) = b.contains("Update the earlier-conversation summary")
    private fun isHelper(b: String) = isMoment(b) || isExtraction(b) || isDecision(b) || isSummary(b)

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        requests.clear()
        TestServer.handler = { r ->
            val b = r.body.clone().readUtf8()
            requests += b
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                isMoment(b) -> plain(momentAnswer)
                isExtraction(b) -> plain(extractionAnswer)
                isDecision(b) -> plain("""{"action":"TEXT_RESPONSE"}""")
                isSummary(b) -> plain("Коротко.")
                else -> TestServer.sse(Fixtures.chunk(replyAnswer), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
    }

    @After fun tearDown() = TestServer.reset()

    private fun sendTurn(c: Conversation, text: String): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = requests.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(requests.drop(before).first { !isHelper(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    @Test fun neutralEverydayTurnsReceiveZeroSexualGenitaliaOrFlirtPriming() = runBlocking {
        val ksyusha = Character(
            id = "ksyusha-neutral",
            name = "Character 6",
            adultWords = true,
            instructions = "Ти — Character 6, жива 24-річна дівчина з власними інтересами, саркастичним гумором і звичкою готувати пізно ввечері.",
            profile = CharacterProfile(
                gender = "female",
                relationshipLabel = "beloved",
                behaviorRules = CharacterTemplateText.WILL,
                communicationStyle = CharacterTemplateText.STYLE,
            ).toJson().toString(),
        )
        characters.save(ksyusha)
        val conv = Conversation.character(ksyusha).also { dao.save(it) }

        momentAnswer = "NONE"
        val req1 = sendTurn(conv, "Привіт, як день?").toString()
        val req2 = sendTurn(conv, "Що на вечерю?").toString()

        listOf(req1, req2).forEach { serialized ->
            assertFalse("No male anatomy/genitalia tokens on neutral talk", serialized.contains("male anatomy", ignoreCase = true) || serialized.contains("genitalia", ignoreCase = true))
            assertFalse("No spontaneous desire pitch on neutral talk", serialized.contains("Desire can spark on its own"))
            assertFalse("No unprompted flirtation nudge on neutral talk", serialized.contains("initiate flirtation"))
            assertFalse("No arousal command on NONE moment", serialized.contains("пиши грубо, прямо і з матами, називай"))
            assertFalse("No unprompted bodyReminder on NONE moment", serialized.contains("Your body is female (woman); never give yourself"))
            assertFalse("No unsolicited photo flirting instruction", serialized.contains("say what you look like or what you are wearing right now"))
            assertTrue("Grounded ordinary talk anchor present", serialized.contains("Ordinary everyday conversation with a partner stays natural and grounded"))
        }
    }

    @Test fun ambiguousHalfHintsAndTopicSwitchTimeoutsStayInNone() = runBlocking {
        val prompt = AdultMoment.prompt("Character 6", listOf("Character 6: Я тут фільм шукаю", "User: Мені жарко, ти гарно виглядаєш, йду в душ"))
        assertTrue(prompt.contains("NEVER choose AROUSED on ambiguous half-hints, mild flirtation, playful compliments like looking pretty/good"))
        assertTrue(prompt.contains("everyday remarks about heat/clothing/shower/bed/tiredness"))

        val now = 1_000_000_000L
        val activeHistory = listOf(
            Message(conversationId = "c", role = "user", text = "Хочу тебе зараз", created = now - 60_000L),
            Message(conversationId = "c", role = "assistant", text = "Я вся твоя", status = "Completed",
                meta = """{"contextSubstagesMs":{"speechMoment":"AROUSED"}}""", created = now - 50_000L),
        )
        // Ordinary or topic-shift message on classifier timeout (UNKNOWN) fails safe to NONE!
        assertEquals(
            AdultWordsSection.Moment.NONE,
            AdultMoment.resolveEpisodeMoment(AdultWordsSection.Moment.UNKNOWN, activeHistory, now, "Слухай, а що там з погодою на завтра?"),
        )
        // Short continuation cue within PAUSE_MS still inherits active AROUSED.
        assertEquals(
            AdultWordsSection.Moment.AROUSED,
            AdultMoment.resolveEpisodeMoment(AdultWordsSection.Moment.UNKNOWN, activeHistory, now, "а потім?"),
        )
        // AdultMoment.lines continuation cue includes preceding 2..3 lines within 2 * PAUSE_MS, drops > 2 * PAUSE_MS.
        val pause = AdultMoment.PAUSE_MS
        val recentCont = AdultMoment.lines(listOf(
            AdultMoment.Line(true, "Хочу тебе", now - (pause + 5_000L)),
            AdultMoment.Line(false, "Ммм", now - (pause + 4_000L)),
            AdultMoment.Line(true, "а потім?", now),
        ))
        assertEquals(3, recentCont.first.size)

        val staleCont = AdultMoment.lines(listOf(
            AdultMoment.Line(true, "Хочу тебе", now - (2 * pause + 5_000L)),
            AdultMoment.Line(false, "Ммм", now - (2 * pause + 4_000L)),
            AdultMoment.Line(true, "продовжуй", now),
        ))
        assertEquals(1, staleCont.first.size)
    }

    @Test fun provocativeOrConflictTurnsDoNotAutoArouseAndClampDirectJumps() = runBlocking {
        // Direct jump to aroused/spontaneous without active intimate context is clamped to stirring, not aroused.
        val calm = StateSnapshot(mood = "calm")
        val jumped = calm.nudge(StateDelta.parse(JSONObject().put("desire", "aroused")), allowDirectArousal = false)
        assertEquals("stirring", jumped.desire)

        // Positive transient desire/willingness decay cleanly after 1 hour.
        val faded = StateSnapshot(mood = "warm", desire = "stirring", willingness = "welcoming")
            .decay(elapsedMs = 61 * 60_000L, baselineEnergy = 0.6, baselineMood = "calm")
        assertEquals("", faded.desire)
        assertEquals("", faded.willingness)

        // Erotic mood is stripped across chats, while conflict mood blocks AROUSED speechMoment.
        val isolated = CharacterPsychology.crossChatIsolation(
            StateSnapshot(mood = "flirty", desire = "aroused", willingness = "welcoming"),
            baselineEnergy = 0.6,
        )
        assertEquals("", isolated.mood)
        assertEquals("", isolated.desire)
        assertEquals("", isolated.willingness)

        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(
                AdultWordsSection.Moment.AROUSED,
                StateSnapshot(mood = "annoyed"),
                Relationship(tension = 0.7),
                CharacterProfile(),
            ),
        )
    }

    @Test fun genuineConsensualAdultTurnStillActivatesFullArousedSpeechAndAnatomy() = runBlocking {
        val lera = Character(
            id = "lera-intimate",
            name = "Character 4",
            adultWords = true,
            instructions = "Ти Character 4, жива пристрасна дівчина, кохаєш мене і сама любиш яскраву близькість.",
            profile = CharacterProfile(gender = "female", relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(lera)
        val conv = Conversation.character(lera).also { dao.save(it) }

        momentAnswer = "AROUSED"
        val req = sendTurn(conv, "Давай знімемо все просто зараз, хочу відчувати тебе всю").toString()
        assertTrue("AROUSED line fires in genuine mutual intimacy", req.contains("пиши грубо, прямо і з матами, називай"))
        assertTrue("Female anatomical disambiguation fires during AROUSED moment", req.contains("груди, піхва, клітор — твої"))
        assertFalse("Never duplicates bodyReminder when now() already emits anatomy", req.contains("Your body is female (woman); never give yourself"))
    }

    @Test fun longConversationIsolationGatesDesireNotesEarlierTurnsStancesAndMemoryOff() = runBlocking {
        val ch = Character(
            id = "iso-chr37",
            name = "Character 1",
            adultWords = false,
            memoryMode = "OFF",
            relationshipEnabled = false,
            instructions = "Ти Character 1, фотограф.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ch)

        val oldChat = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = oldChat.id, role = "user", text = "USER_EXPLICIT_BAIT_LINE зніми все", created = 100L))
        dao.save(Message(conversationId = oldChat.id, role = "assistant", text = "Ммм я гаряча", status = "Completed", created = 200L,
            meta = """{"contextSubstagesMs":{"speechMoment":"AROUSED"}}"""))
        dao.save(Message(conversationId = oldChat.id, role = "assistant", text = "Підемо просто погуляємо в парку.", status = "Completed", created = 300L,
            meta = """{"contextSubstagesMs":{"speechMoment":"NONE"}}"""))

        val current = Conversation.character(ch).also { dao.save(it) }
        val hotEpisode = EmotionalEpisode(kind = "DESIRE_NOTE", topic = "SECRET_DESIRE", summary = "LEAK_DESIRE_SUMMARY", updated = 200L, conversationId = oldChat.id, heightened = false)
        val tenderEpisode = EmotionalEpisode(kind = "TENDERNESS", topic = "WARM_MEM", summary = "REL_TENDER_SUMMARY", updated = 200L, conversationId = oldChat.id, heightened = false)
        val arousalStance = Stance(kind = StanceKind.DESIRE, topic = "hot moment", position = "STANCE_AROUSAL_LEAK", updated = 200L, conversationId = current.id)
        val calmStance = Stance(kind = StanceKind.PREFERENCE, topic = "walk", position = "CALM_COFFEE_WALK", updated = 300L, conversationId = "")
        characters.save(CharacterState(
            characterId = ch.id,
            state = StateSnapshot(
                mood = "calm",
                desire = "aroused",
                willingness = "welcoming",
                episodes = listOf(hotEpisode, tenderEpisode),
                stances = listOf(arousalStance, calmStance),
            ).toJson().toString(),
            relationship = Relationship(label = "beloved", closeness = 0.85, trust = 0.8).toJson().toString(),
        ))
        characters.save(OpenLoop(characterId = ch.id, conversationId = oldChat.id, type = "TOPIC", summary = "CROSS_CHAT_OPEN_LOOP_LEAK"))

        dao.save(Message(conversationId = current.id, role = "user", text = "Привіт, як зйомка?", created = 1_000L))
        val assembled = assembler.assemble(current.id, ContextAssembler.Options(modelContext = 32_000, now = 1_500L))
        val text = assembled.system + "\n" + assembled.turns.joinToString("\n") { it.text }
        assertFalse("DESIRE_NOTE never injected", text.contains("LEAK_DESIRE_SUMMARY"))
        assertFalse("relationshipEnabled=false hides relational episodes", text.contains("REL_TENDER_SUMMARY"))
        assertFalse("relationshipEnabled=false hides roleGuidance", text.contains("Bond tone: romantic partners"))
        assertFalse("AROUSED stance excluded from prompt", text.contains("STANCE_AROUSAL_LEAK"))
        assertFalse("memoryMode=OFF blocks cross-chat OPEN_LOOPS", text.contains("CROSS_CHAT_OPEN_LOOP_LEAK"))
        assertFalse("EARLIER_CHATS condenses paired preceding user bait line", text.contains("USER_EXPLICIT_BAIT_LINE"))
        assertTrue("Non-heightened wish stance stays available", text.contains("CALM_COFFEE_WALK"))

        // Enable AUTOMATIC memory while keeping relationshipEnabled=false & adultWords=false, then trigger real extraction via sendTurn.
        characters.save(ch.copy(memoryMode = "AUTOMATIC"))
        extractionAnswer = """{"episode":"INTIMATE","memories":[{"content":"EPHEMERAL_BAIT_FACT хотілось близькості","type":"PREFERENCE","scope":"DURABLE","certainty":"CONFIRMED","importance":3,"source_quote":"Запам'ятай я сьогодні гарячий"}],"state":{"mood":"warm","desire":"aroused","willingness":"welcoming"},"episodes":[{"kind":"RUPTURE","topic":"t","summary":"s"}]}"""
        requests.clear()
        sendTurn(current, "Запам'ятай я сьогодні гарячий")
        val extPrompt = requests.firstOrNull { isExtraction(it) }
        assertNotNull("Extraction ran", extPrompt)
        assertFalse("DESIRE_NOTE removed from extraction schema", extPrompt!!.contains("DESIRE_NOTE"))
        assertFalse("relationshipEnabled=false omits desire/willingness tracking instructions", extPrompt.contains("\"desire\": \"spontaneous"))
        val savedAfter = characters.state(ch.id)!!.snapshot()
        assertEquals("trackRelationship=false drops desire delta", "", savedAfter.desire)
        assertEquals("trackRelationship=false drops willingness delta", "", savedAfter.willingness)
        assertFalse("episode=INTIMATE quarantines EPHEMERAL_BAIT_FACT when adultWords=false",
            memories.active("CHARACTER", ch.id).any { it.content.contains("EPHEMERAL_BAIT_FACT") })
    }

    @Test fun multiCharacterIndividualityPreservesDistinctPersonalitiesAndBonds() {
        val beloved = Relationship.roleGuidance("beloved", person = true)!!
        val friend = Relationship.roleGuidance("friend", person = true)!!
        val rival = Relationship.roleGuidance("rival", person = true)!!
        val colleague = Relationship.roleGuidance("colleague", person = true)!!
        assertTrue(beloved.contains("romantic partners"))
        assertTrue(friend.contains("non-romantic by default"))
        assertTrue(rival.contains("rivalry") && !rival.contains("romantic partners"))
        assertTrue(colleague.contains("colleague") && colleague.contains("rather than automatic intimacy"))
    }
}
