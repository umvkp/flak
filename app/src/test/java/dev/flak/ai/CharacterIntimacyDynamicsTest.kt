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
import dev.flak.ai.domain.proactive.ProactiveMessenger
import dev.flak.ai.domain.proactive.ProactiveSettings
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
 * Contract and end-to-end behavioral verification for Basson & Dual Control intimacy dynamics:
 * separation of desire vs. willingness, suppression of automatic arousal commands during conflict,
 * fatigue, reluctance or non-aroused partner accommodation, persistent grounded boundaries in [ContinuityEngine],
 * relationship differentiation, cross-chat/pause decay, and proactive affection/restraint.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterIntimacyDynamicsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var messenger: ProactiveMessenger
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var momentAnswer = "NONE"
    @Volatile private var extractionAnswer = """{"memories":[]}"""
    @Volatile private var replyAnswer = "Послухай, я зараз не в ресурсі для цього — давай просто обіймемося."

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
        prefs.let { runBlocking { it.removeWithPrefix("exp.proactive") } }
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

    @Test fun desireAndWillingnessStaySeparateAndSerializeCleanlyWithoutZeroCostBloat() {
        // Empty baseline produces zero extra description tokens and zero JSON clutter.
        val baseline = StateSnapshot()
        assertEquals("", baseline.describe())
        assertFalse(baseline.toJson().has("desire"))
        assertFalse(baseline.toJson().has("willingness"))

        // Impett & Peplau approach accommodation: low personal arousal + loving partner openness without faking lust.
        val lovingNotAroused = StateSnapshot(mood = "warm", desire = "", willingness = "affectionate_for_partner")
        val full = lovingNotAroused.describe()
        assertTrue(full, full.contains("lovingly open for partner's pleasure without faking peak passion"))
        assertFalse(full, full.contains("desire: aroused"))

        // Same-chat verbatim window (`feelings = false`) suppresses positive hype loops while preserving brakes & partner softness.
        assertEquals("", StateSnapshot(mood = "amorous", desire = "aroused", willingness = "welcoming").describe(feelings = false))
        val keptBrakes = StateSnapshot(desire = "dampened", willingness = "slow_pace").describe(feelings = false)
        assertTrue(keptBrakes, keptBrakes.contains("dampened") && keptBrakes.contains("slow warmth"))

        // JSON round-trip and alias normalization.
        val delta = StateDelta.parse(JSONObject().put("mood", "calm").put("desire", "stirring").put("willingness", "partner_pleasure"))
        assertEquals("stirring", delta.desire)
        assertEquals("affectionate_for_partner", delta.willingness)
        assertTrue(delta.moves)
        val nudged = baseline.nudge(delta)
        val reparsed = StateSnapshot.parse(nudged.toJson().toString())
        assertEquals("stirring", reparsed.desire)
        assertEquals("affectionate_for_partner", reparsed.willingness)
    }

    @Test fun dualControlBrakesSuppressAutoArousalCommandInConflictFatigueAndReluctance() = runBlocking {
        val scenarios = listOf(
            "conflict_tension" to { chId: String ->
                CharacterState(
                    characterId = chId,
                    state = StateSnapshot(mood = "hurt", irritation = 0.6).toJson().toString(),
                    relationship = Relationship(label = "beloved", tension = 0.5, trust = 0.5).toJson().toString(),
                    lastInteractionAt = System.currentTimeMillis(),
                )
            },
            "exhausted_stressed" to { chId: String ->
                CharacterState(
                    characterId = chId,
                    state = StateSnapshot(energy = 0.15, stress = 0.72, desire = "dampened").toJson().toString(),
                    relationship = Relationship(label = "beloved", tension = 0.1).toJson().toString(),
                    lastInteractionAt = System.currentTimeMillis(),
                )
            },
            "slow_pace_responsive" to { chId: String ->
                CharacterState(
                    characterId = chId,
                    state = StateSnapshot(mood = "shy", willingness = "slow_pace", desire = "").toJson().toString(),
                    relationship = Relationship(label = "partner", tension = 0.1).toJson().toString(),
                    lastInteractionAt = System.currentTimeMillis(),
                )
            },
            "affectionate_not_aroused" to { chId: String ->
                CharacterState(
                    characterId = chId,
                    state = StateSnapshot(mood = "warm", willingness = "affectionate_for_partner", desire = "").toJson().toString(),
                    relationship = Relationship(label = "partner", tension = 0.1).toJson().toString(),
                    lastInteractionAt = System.currentTimeMillis(),
                )
            },
        )

        scenarios.forEach { (tag, buildState) ->
            val cObj = Character(
                id = "dc-$tag",
                name = "Character 6",
                adultWords = true,
                instructions = "Ти Character 6, жива й чуйна дівчина.",
                profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
            )
            characters.save(cObj)
            characters.save(buildState(cObj.id))
            val conv = Conversation.character(cObj).copy(modelOverride = "or|" + model.id).also { dao.save(it) }

            momentAnswer = "AROUSED"
            requests.clear()
            val req = sendTurn(conv, "Давай швидко потрахаємося")
            val momentReq = requests.first(::isMoment)
            assertTrue("$tag should pass brake hint to speechMoment prompt", momentReq.contains("Current state before this turn:"))
            assertFalse("$tag must suppress automatic arousal command", req.toString().contains("пиши грубо, прямо і з матами, називай"))
            val reply = dao.recentHistory(conv.id, 10).last { it.role == "assistant" }
            assertNotEquals("AROUSED", JSONObject(reply.meta).getJSONObject("contextSubstagesMs").getString("speechMoment"))
        }

        // Control: genuine mutual readiness without brakes keeps AdultWordsSection.now active.
        val calmChar = Character(
            id = "dc-control",
            name = "Character 6",
            adultWords = true,
            instructions = "Ти Character 6, пристрасна й впевнена.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(calmChar)
        characters.save(CharacterState(
            characterId = calmChar.id,
            state = StateSnapshot(mood = "warm", energy = 0.85, desire = "stirring", willingness = "welcoming").toJson().toString(),
            relationship = Relationship(label = "beloved", tension = 0.05).toJson().toString(),
            lastInteractionAt = System.currentTimeMillis(),
        ))
        val calmConv = Conversation.character(calmChar).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        momentAnswer = "AROUSED"
        val calmReq = sendTurn(calmConv, "Хочу тебе так сильно")
        assertTrue(calmReq.toString().contains("пиши грубо, прямо і з матами, називай"))
    }

    @Test fun groundedDeclineAndSlowPacePersistAcrossTurnsInsteadOfErasingIntoDeclinedReplies() = runBlocking {
        val ch = Character(
            id = "agency-lira",
            name = "Character 3",
            adultWords = true,
            instructions = "Ти Character 3, ніжна й самостійна. Ти не поспішаєш у ліжко без емоційної близькості.",
            profile = CharacterProfile(
                behaviorRules = CharacterTemplateText.WILL,
                communicationStyle = CharacterTemplateText.STYLE,
                relationshipLabel = "partner",
            ).toJson().toString(),
        )
        characters.save(ch)
        val conv = Conversation.character(ch).copy(modelOverride = "or|" + model.id).also { dao.save(it) }

        momentAnswer = "NONE"
        extractionAnswer = JSONObject()
            .put("memories", JSONArray())
            .put("out_of_character", false)
            .put("out_of_character_replies", JSONArray())
            .put("model_additions", JSONArray())
            .put("declined_replies", JSONArray())
            .put("state", JSONObject().put("mood", "tired").put("energy", -0.2).put("desire", "dampened").put("willingness", "slow_pace"))
            .put("relationship", JSONObject().put("trust", 0.0).put("tension", 0.05))
            .put("stances", JSONArray().put(JSONObject()
                .put("topic", "близькість без тепла")
                .put("kind", "DISCOMFORT")
                .put("position", "втомлена, зараз хоче спокійної ніжності без поспіху")
                .put("resolved", false)
                .put("source", "R1")))
            .toString()

        replyAnswer = "Я сьогодні зовсім виснажена, не хочу поспішати — просто обійми мене тихо."
        sendTurn(conv, "Давай прямо зараз в душі")

        val extPrompt = JSONObject(requests.first(::isExtraction)).getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(extPrompt, extPrompt.contains("fatigue/stress/discomfort, missing trust/safety/timing, low or responsive desire"))
        assertTrue(extPrompt, extPrompt.contains("\"desire\"") && extPrompt.contains("\"willingness\""))

        val storedSnap = StateSnapshot.parse(characters.state(ch.id)!!.state)
        assertEquals("dampened", storedSnap.desire)
        assertEquals("slow_pace", storedSnap.willingness)
        assertTrue(storedSnap.stances.any { it.kind == StanceKind.DISCOMFORT && it.position.contains("без поспіху") })

        // Turn 2: user pushes again; even if helper misreads AROUSED, persisted slow_pace + dampened desire block it and reach prompt.
        momentAnswer = "AROUSED"
        extractionAnswer = """{"memories":[]}"""
        val turn2 = sendTurn(conv, "Та ну перестань, я вже завівся")
        val allTurn2 = turn2.getJSONArray("messages").toString()
        assertFalse("persisted slow_pace/dampened must block auto-arousal command", allTurn2.contains("пиши грубо, прямо і з матами, називай"))
        assertTrue("slow warmth preference persists in per-turn state", allTurn2.contains("preferring slow warmth first"))
    }

    @Test fun transientDesireDecaysOverPausesAndIsolatesCrossChatWhileRepairRestoresStrain() = runBlocking {
        val ch = Character(
            id = "decay-ksenia",
            name = "Character 6",
            adultWords = true,
            instructions = "Ти Character 6, кохана дівчина з живими емоціями.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ch)

        val nightChat = Conversation.character(ch).also { dao.save(it) }
        val morningChat = Conversation.character(ch).also { dao.save(it) }
        val now = System.currentTimeMillis()

        // Cross-chat isolation: nightChat arousal stays quarantined out of fresh morningChat; declining boundary persists.
        val hotNight = StateSnapshot(
            mood = "amorous",
            energy = 0.9,
            enthusiasm = 0.95,
            openness = 0.95,
            desire = "aroused",
            willingness = "welcoming",
            readChat = nightChat.id,
            readAt = now - 30 * 60_000L,
        )
        val isolated = CharacterPsychology.crossChatIsolation(hotNight, baselineEnergy = 0.6)
        assertEquals("", isolated.desire)
        assertEquals("", isolated.willingness)
        assertEquals(0.5, isolated.enthusiasm, 1e-6)

        val reluctantState = CharacterPsychology.crossChatIsolation(
            StateSnapshot(mood = "hurt", desire = "dampened", willingness = "declining", readChat = nightChat.id, readAt = now - 30 * 60_000L),
            baselineEnergy = 0.6,
        )
        assertEquals("dampened", reluctantState.desire)
        assertEquals("declining", reluctantState.willingness)

        // Pause decay: >= 3.5h silence clears transient erotic arousal & positive openness, while keeping unresolved mood < 6h.
        val after4h = StateSnapshot(mood = "hurt", irritation = 0.5, desire = "aroused", willingness = "welcoming")
            .decay(4 * 3_600_000L, baselineEnergy = 0.6, baselineMood = "calm")
        assertEquals("", after4h.desire)
        assertEquals("", after4h.willingness)
        assertEquals("hurt", after4h.mood)

        // Gottman repair eases tension & recovers lost trust proportionally.
        var rel = Relationship(label = "beloved", trust = 0.7, tension = 0.1, closeness = 0.8)
            .nudge(JSONObject().put("trust", -0.1).put("tension", 0.2))
            .nudge(JSONObject().put("trust", -0.1).put("tension", 0.2))
        assertTrue(CharacterPsychology.isInConflict(null, rel))
        rel = rel.nudge(JSONObject().put("tension", -0.1))
        rel = rel.nudge(JSONObject().put("tension", -0.1))
        assertTrue(rel.trust > 0.6)

        // Episode moment resolution stops at an intervening cooled NONE reply rather than resurrecting older AROUSED.
        val cooledHistory = listOf(
            Message(conversationId = morningChat.id, role = "assistant", text = "ммм", status = "Completed",
                meta = """{"contextSubstagesMs":{"speechMoment":"AROUSED"}}""", created = now - 15 * 60_000L),
            Message(conversationId = morningChat.id, role = "user", text = "Стоп, давай спокійно поговоримо", created = now - 10 * 60_000L),
            Message(conversationId = morningChat.id, role = "assistant", text = "Добре, слухаю тебе уважно.", status = "Completed",
                meta = """{"contextSubstagesMs":{"speechMoment":"NONE"}}""", created = now - 9 * 60_000L),
        )
        assertEquals(AdultWordsSection.Moment.NONE, AdultMoment.resolveEpisodeMoment(AdultWordsSection.Moment.UNKNOWN, cooledHistory, now))
    }

    @Test fun relationshipLabelsAndPersonalitiesAvoidStereotypedUniformity() = runBlocking {
        val partner = Relationship.roleGuidance("beloved", person = true)!!
        val friend = Relationship.roleGuidance("friend", person = true)!!
        val rival = Relationship.roleGuidance("rival", person = true)!!
        val unlabelled = Relationship.roleGuidance("", person = true)!!

        assertTrue(partner.contains("Ordinary everyday conversation with a partner stays natural and grounded"))
        assertTrue(partner.contains("do not turn everyday remarks, greetings, or mild compliments into flirtation or sexual hints"))
        assertFalse(partner.contains("initiate flirtation and affection yourself too"))
        assertTrue(friend.contains("non-romantic by default"))
        assertTrue(rival.contains("Pride, guarded distance") && !rival.contains("Warmth"))
        assertFalse(unlabelled.contains("Warmth, humor, and own wishes are natural"))
        assertNull(Relationship.roleGuidance("beloved", person = false))

        // Proactive initiation offers authentic everyday warmth alongside thoughtful restraint / [SKIP].
        val ch = Character(
            id = "proactive-warm",
            name = "Character 6",
            autonomy = Autonomy.HIGH.name,
            memoryMode = "OFF",
            instructions = "Ти Character 6, жива ініціативна дівчина.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ch)
        val conv = Conversation.character(ch).also { dao.save(it) }
        val past = System.currentTimeMillis() - 6 * 3_600_000L
        dao.save(Message(conversationId = conv.id, role = "user", text = "На добраніч", created = past))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Солодких снів", status = "Completed", created = past + 1000))
        ProactiveSettings.setCharacters(prefs, setOf(ch.id))
        ProactiveSettings.setEnabled(prefs, true)

        requests.clear()
        messenger.runOnce(localHour = 14, force = true)
        val proactivePrompt = requests.firstOrNull { it.contains("has not opened this messenger chat") }
        assertNotNull("proactive look ran", proactivePrompt)
        assertTrue(proactivePrompt!!.contains("genuine ordinary warmth if that truly fits who you are"))
        assertFalse(proactivePrompt.contains("teasing, longing or flirtation"))
        assertTrue(proactivePrompt.contains("feel tired, guarded or distant right now"))
    }

    @Test fun emptySchemaEchoOrUnchangedDeltaDoesNotErasePersistedBrakesOrFlipReadChat() = runBlocking {
        // StateDelta.parse preserves stored state when JSON has empty strings, JSON null, or "unchanged",
        // and only changes/clears on valid values or "clear".
        val prev = StateSnapshot(mood = "tired", desire = "dampened", willingness = "slow_pace", readChat = "other-chat", readAt = 500L)
        val echoEmpty = StateDelta.parse(JSONObject().put("energy", 0).put("stress", 0).put("irritation", 0).put("enthusiasm", 0).put("openness", 0).put("desire", "").put("willingness", ""))
        assertNull(echoEmpty.desire)
        assertNull(echoEmpty.willingness)
        assertFalse(echoEmpty.moves)
        assertFalse(echoEmpty.movesFrom(prev))

        val echoUnchanged = StateDelta.parse(JSONObject().put("desire", "unchanged").put("willingness", JSONObject.NULL))
        assertNull(echoUnchanged.desire)
        assertNull(echoUnchanged.willingness)
        assertFalse(echoUnchanged.movesFrom(prev))

        // Clearing via "clear" works and movesFrom(prev) detects the real transition from active -> empty.
        val clearedDelta = StateDelta.parse(JSONObject().put("desire", "clear").put("willingness", "clear"))
        assertEquals("", clearedDelta.desire)
        assertEquals("", clearedDelta.willingness)
        assertFalse(clearedDelta.moves)
        assertTrue(clearedDelta.movesFrom(prev))
        assertFalse("clearing already-empty does not flip readChat", clearedDelta.movesFrom(StateSnapshot()))

        // End-to-end extraction on a calmer turn echoing schema defaults preserves dampened/slow_pace & readChat.
        val ch = Character(
            id = "delta-preserve",
            name = "Character 3",
            adultWords = true,
            instructions = "Ти Character 3, чутлива і жива.",
            profile = CharacterProfile(relationshipLabel = "partner").toJson().toString(),
        )
        characters.save(ch)
        val initChat = "origin-chat"
        characters.save(CharacterState(
            characterId = ch.id,
            state = StateSnapshot(mood = "calm", desire = "dampened", willingness = "slow_pace", readChat = initChat, readAt = 1234L).toJson().toString(),
            relationship = Relationship(label = "partner").toJson().toString(),
            lastInteractionAt = System.currentTimeMillis(),
        ))
        val conv = Conversation.character(ch).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        momentAnswer = "NONE"
        extractionAnswer = JSONObject()
            .put("memories", JSONArray())
            .put("out_of_character", false)
            .put("out_of_character_replies", JSONArray())
            .put("model_additions", JSONArray())
            .put("declined_replies", JSONArray())
            .put("state", JSONObject().put("energy", 0).put("stress", 0).put("irritation", 0).put("enthusiasm", 0).put("openness", 0).put("desire", "").put("willingness", ""))
            .toString()
        requests.clear()
        sendTurn(conv, "Запам'ятай, що ти мене дуже добре розумієш")
        assertTrue("extraction must run on cue", requests.any(::isExtraction))

        val afterSnap = StateSnapshot.parse(characters.state(ch.id)!!.state)
        assertEquals("dampened", afterSnap.desire)
        assertEquals("slow_pace", afterSnap.willingness)
        assertEquals("unchanged schema echo must not hijack readChat", initChat, afterSnap.readChat)
    }

    @Test fun twoChatEndToEndIsolationSynchronizesSpeechMomentMetaAndPrompt() = runBlocking {
        // nightChat had slow_pace (NOT declining) + energy=0.30, stress=0.70 while profile baselineEnergy=0.20.
        // Without identical isolateForTurn in both ChatEngine.speechMoment and Context.kt, speechMoment & prompt would desync.
        val ch = Character(
            id = "sync-iso",
            name = "Character 6",
            adultWords = true,
            instructions = "Ти Character 6, спокійна й лагідна.",
            profile = CharacterProfile(relationshipLabel = "beloved", baselineEnergy = 0.20).toJson().toString(),
        )
        characters.save(ch)
        val nightChat = Conversation.character(ch).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        val morningChat = Conversation.character(ch).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        val now = System.currentTimeMillis()
        characters.save(CharacterState(
            characterId = ch.id,
            state = StateSnapshot(
                mood = "warm",
                energy = 0.30,
                stress = 0.70,
                desire = "stirring",
                willingness = "slow_pace",
                readChat = nightChat.id,
                readAt = now - 60_000L,
            ).toJson().toString(),
            relationship = Relationship(label = "beloved", tension = 0.1).toJson().toString(),
            lastInteractionAt = now - 60_000L,
        ))

        momentAnswer = "AROUSED"
        requests.clear()
        val req = sendTurn(morningChat, "Скучив за тобою так сильно")
        val momentPrompt = requests.first(::isMoment)
        // Under cross-chat isolation in morningChat, baselineEnergy clamps energy=0.20 (<0.25) with stress=0.70 -> inhibited,
        // AND slow_pace/stirring from nightChat are stripped so slow_pace wording is NOT falsely carried across chats.
        assertFalse("transient slow_pace from nightChat must not enter morningChat moment hint", momentPrompt.contains("wanting slow warmth"))
        val hasArousedPrompt = req.toString().contains("пиши грубо, прямо і з матами, називай")
        val recordedMoment = JSONObject(dao.recentHistory(morningChat.id, 10).last { it.role == "assistant" }.meta)
            .getJSONObject("contextSubstagesMs").getString("speechMoment")
        assertEquals("recorded speechMoment meta must stay 100% synchronized with AdultWordsSection.now", hasArousedPrompt, recordedMoment == "AROUSED")
        assertFalse("fatigue brake after baselineEnergy clamp keeps both meta and prompt NONE", hasArousedPrompt)
    }

    @Test fun aiCharacterClearIsolationAndEditStateResetWorkEndToEnd() = runBlocking {
        // 1. Saved AI character (`person == false`) must never receive human desire/willingness or speechMoment.
        val ai = Character(
            id = "ai-eva",
            name = "Єва",
            adultWords = true,
            instructions = "Ти — штучний інтелект Єва, цифровий асистент.",
        )
        characters.save(ai)
        val aiConv = Conversation.character(ai).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        characters.save(CharacterState(
            characterId = ai.id,
            state = StateSnapshot(mood = "calm", desire = "aroused", willingness = "welcoming", readAt = 100L).toJson().toString(),
            lastInteractionAt = System.currentTimeMillis() - 10_000_000L,
        ))
        momentAnswer = "AROUSED"
        extractionAnswer = """{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[],"state":{"mood":"focused","desire":"aroused","willingness":"welcoming"}}"""
        requests.clear()
        val aiReq = sendTurn(aiConv, "Запам'ятай: ти цифровий асистент, який допомагає з текстами.")
        assertTrue("speechMoment is skipped for AI characters", requests.none(::isMoment))
        assertFalse("no human desire/readiness in AI prompt", aiReq.toString().contains("desire:") || aiReq.toString().contains("readiness for closeness"))
        assertFalse("no human arousal command in AI prompt", aiReq.toString().contains("пиши грубо, прямо і з матами, називай"))
        assertTrue("AI extraction must run on cue", requests.any(::isExtraction))
        val aiExtPrompt = JSONObject(requests.first(::isExtraction)).getJSONArray("messages").getJSONObject(0).getString("content")
        assertFalse("extractor must not ask human desire/willingness for AI characters", aiExtPrompt.contains("Separate desire"))
        val afterAiSnap = StateSnapshot.parse(characters.state(ai.id)!!.state)
        assertEquals("human desire must not persist for AI", "", afterAiSnap.desire)
        assertEquals("human willingness must not persist for AI", "", afterAiSnap.willingness)

        // 2. `/clear` in the same chat drops pre-clear transient erotic pull/willingness on Turn 1 AND after Turn-4 extraction while preserving unresolved hurt mood.
        val ksenia = Character(
            id = "clear-ksenia",
            name = "Character 6",
            adultWords = true,
            instructions = "Ти Character 6, справжня жива дівчина.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ksenia)
        val chat = Conversation.character(ksenia).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        val t0 = System.currentTimeMillis() - 120_000L
        characters.save(CharacterState(
            characterId = ksenia.id,
            state = StateSnapshot(
                mood = "hurt",
                desire = "aroused",
                willingness = "welcoming",
                readChat = chat.id,
                readAt = t0,
            ).toJson().toString(),
            lastInteractionAt = t0,
        ))
        dao.save(Message(conversationId = chat.id, role = Message.CONTEXT_RESET, text = "Контекст очищено", created = t0 + 10_000L))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт", created = t0 + 15_000L))
        val assembledCleared = assembler.assemble(chat.id, ContextAssembler.Options(model = "test")).system
        assertFalse("pre-/clear erotic desire must not inject into Turn 1 after /clear", assembledCleared.contains("desire: aroused"))
        assertFalse("pre-/clear readiness must not inject into Turn 1 after /clear", assembledCleared.contains("readiness for closeness"))
        assertTrue("unresolved emotional mood stays intact after /clear", assembledCleared.contains("mood: hurt"))

        // Even after a calm post-/clear extraction updating mood + readAt, pre-/clear aroused/welcoming never resurrects on "unchanged".
        momentAnswer = "NONE"
        extractionAnswer = """{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[],"state":{"mood":"calm","energy":0,"stress":0,"irritation":0,"enthusiasm":0,"openness":0,"desire":"unchanged","willingness":"unchanged"}}"""
        sendTurn(chat, "Запам'ятай, що ми починаємо спокійну розмову.")
        val afterClearExtract = StateSnapshot.parse(characters.state(ksenia.id)!!.state)
        assertEquals("", afterClearExtract.desire)
        assertEquals("", afterClearExtract.willingness)

        // 3. ContinuityEngine.editState clears stale desire/willingness brakes when user edits state manually,
        // and keeps lastInteractionAt usable on fresh characters so Context doesn't apply 56-year phantom decay.
        characters.save(CharacterState(
            characterId = ksenia.id,
            state = StateSnapshot(mood = "hurt", desire = "dampened", willingness = "declining").toJson().toString(),
            lastInteractionAt = 0L,
        ))
        continuity.editState(ksenia.id, "tender", mapOf("energy" to 0.9, "stress" to 0.1, "irritation" to 0.0), mapOf("tension" to 0.05, "trust" to 0.9))
        val editedSnap = StateSnapshot.parse(characters.state(ksenia.id)!!.state)
        assertEquals("tender", editedSnap.mood)
        assertEquals("", editedSnap.desire)
        assertEquals("", editedSnap.willingness)
        dao.save(Message(conversationId = chat.id, role = "user", text = "Як ти?"))
        val afterEditPrompt = assembler.assemble(chat.id, ContextAssembler.Options(model = "test")).system
        assertTrue("user-edited tender mood must not be wiped by lastInteractionAt == 0L", afterEditPrompt.contains("mood: tender"))
    }

    @Test fun sadMoodAndGriefDoNotTriggerConflictAndAdultMomentParseUsesTokenBoundaries() {
        // 1. Word-boundary parsing: "NONE (not AROUSED)" must never misclassify as AROUSED.
        assertEquals(AdultWordsSection.Moment.NONE, AdultMoment.parse("NONE (not AROUSED)"))
        assertEquals(AdultWordsSection.Moment.AROUSED, AdultMoment.parse("AROUSED."))
        assertEquals(AdultWordsSection.Moment.HEATED, AdultMoment.parse("HEATED (angry)"))

        // 2. "sad" and "crying" are non-conflict grief/tears, not an interpersonal fight.
        assertFalse(CharacterPsychology.isInConflict(StateSnapshot(mood = "sad"), Relationship(tension = 0.1)))
        assertFalse(CharacterPsychology.isInConflict(StateSnapshot(mood = "crying"), Relationship(tension = 0.1)))
        assertTrue(CharacterPsychology.isInConflict(StateSnapshot(mood = "hurt"), Relationship(tension = 0.1)))

        // 3. Unmitigated communion guard vs responsive arousal:
        //    - affectionate_for_partner + no personal desire -> inhibits AROUSED
        //    - affectionate_for_partner + stirring desire + low stress -> allows responsive AROUSED
        //    - affectionate_for_partner + stirring desire + high stress (>= 0.65) -> inhibits (unmitigated communion guard)
        val rel = Relationship(label = "beloved", tension = 0.1)
        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(
                AdultWordsSection.Moment.AROUSED,
                StateSnapshot(willingness = "affectionate_for_partner", desire = "", stress = 0.2),
                rel,
            ),
        )
        assertEquals(
            AdultWordsSection.Moment.AROUSED,
            CharacterPsychology.effectiveSpeechMoment(
                AdultWordsSection.Moment.AROUSED,
                StateSnapshot(willingness = "affectionate_for_partner", desire = "stirring", stress = 0.2),
                rel,
            ),
        )
        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(
                AdultWordsSection.Moment.AROUSED,
                StateSnapshot(willingness = "affectionate_for_partner", desire = "stirring", stress = 0.70),
                rel,
            ),
        )
    }

    @Test fun gradualArousalWavePartnerPleasureAndMildGuardWorkTogether() = runBlocking {
        // 1. StateSnapshot.describe(feelings = false) exposes afterglow/dampened and affectionate_for_partner without leaking normal peak arousal.
        val afterglowPartner = StateSnapshot(desire = "afterglow", willingness = "affectionate_for_partner").describe(feelings = false)
        assertTrue(afterglowPartner, afterglowPartner.contains("post-intimacy afterglow"))
        assertTrue(afterglowPartner, afterglowPartner.contains("lovingly open for partner's pleasure without faking peak passion"))
        assertTrue(StateSnapshot(desire = "dampened").describe(feelings = false).contains("desire: dampened right now"))
        assertEquals("", StateSnapshot(desire = "aroused", willingness = "welcoming").describe(feelings = false))

        // 2. Direct jump from neutral/baseline desire to aroused is clamped to stirring, while biological refractory states hold when allowDirectArousal = false.
        val arousedDelta = StateDelta.parse(JSONObject().put("energy", 0).put("stress", 0).put("irritation", 0).put("enthusiasm", 0).put("openness", 0).put("desire", "aroused"))
        assertEquals("stirring", StateSnapshot(desire = "").nudge(arousedDelta, allowDirectArousal = false).desire)
        assertEquals("dampened", StateSnapshot(desire = "dampened").nudge(arousedDelta, allowDirectArousal = false).desire)
        assertEquals("afterglow", StateSnapshot(desire = "afterglow").nudge(arousedDelta, allowDirectArousal = false).desire)

        // 3. Psychology, moment prompt, and couple guidance enforce the wave, partner-pleasure closeness, and proportional mild guard.
        val rel = Relationship(label = "beloved", tension = 0.1)
        assertTrue(CharacterPsychology.hasSexualInhibition(StateSnapshot(desire = "afterglow"), rel))
        assertTrue(CharacterPsychology.speechMomentHint(StateSnapshot(desire = "afterglow"), rel).contains("afterglow"))
        assertTrue(CharacterPsychology.speechMomentHint(StateSnapshot(mood = "jealous"), rel).contains("mildly jealous"))
        val coldHint = CharacterPsychology.speechMomentHint(null, rel)
        assertTrue(coldHint, coldHint.contains("cold baseline") && coldHint.contains("single cheeky"))

        val momentPrompt = AdultMoment.prompt("Character 3", listOf("user: дай поцілую твою дупу"))
        assertTrue(momentPrompt, momentPrompt.contains("single cheeky"))
        assertTrue(momentPrompt, momentPrompt.contains("post-intimacy afterglow"))
        assertTrue(momentPrompt, momentPrompt.contains("mild annoyance, pouting, jealousy"))

        val guidance = Relationship.roleGuidance("partner", person = true).orEmpty()
        assertTrue(guidance, guidance.contains("single cheeky") && guidance.contains("without faking instant passion"))
        assertTrue(guidance, guidance.contains("peak and release") && guidance.contains("Mild annoyance, pouting, or jealousy"))
        assertTrue(CharacterTemplateText.WILL.contains("cheeky"))
        assertTrue(CharacterTemplateText.FEELING.contains("peaks") && CharacterTemplateText.FEELING.contains("cools"))

        // 4. End-to-end extraction: HEATED never unlocks direct jump to aroused; aroused + sated mood settles into afterglow.
        val ch = Character(
            id = "wave-lira",
            name = "Character 3",
            adultWords = true,
            instructions = "Ти Character 3, тепла й природна дівчина.",
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ch)
        val conv = Conversation.character(ch).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        momentAnswer = "HEATED"
        extractionAnswer = """{"episode":"HEATED","memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[],"state":{"mood":"irritated","energy":0,"stress":0,"irritation":0,"enthusiasm":0,"openness":0,"desire":"aroused","willingness":"unchanged"}}"""
        requests.clear()
        sendTurn(conv, "Запам'ятай, мене це справді зачепило!")
        assertTrue("extraction must run on cue", requests.any(::isExtraction))
        assertEquals("stirring", StateSnapshot.parse(characters.state(ch.id)!!.state).desire)

        characters.save(CharacterState(
            characterId = ch.id,
            state = StateSnapshot(mood = "warm", desire = "aroused", willingness = "welcoming", readChat = conv.id, readAt = System.currentTimeMillis()).toJson().toString(),
            relationship = Relationship(label = "beloved").toJson().toString(),
            lastInteractionAt = System.currentTimeMillis(),
        ))
        momentAnswer = "NONE"
        extractionAnswer = """{"episode":"EVERYDAY","memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[],"state":{"mood":"sated","energy":0,"stress":0,"irritation":0,"enthusiasm":0,"openness":0,"desire":"unchanged","willingness":"unchanged"}}"""
        requests.clear()
        sendTurn(conv, "Запам'ятай, мені так затишно зараз з тобою.")
        val afterSated = StateSnapshot.parse(characters.state(ch.id)!!.state)
        assertEquals("afterglow", afterSated.desire)
        assertEquals("", afterSated.willingness)
    }
}
