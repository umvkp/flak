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
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.proactive.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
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
 * Behavioral & contract tests for CHR-36 (P0/P1 tails, P2 & P3):
 * structured traits, grammatical gender detection, tensionAt decay integrity,
 * episodic emotional ledger (rupture/repair), extractAt rollback, active DISCOMFORT
 * brake vs historySince deduplication, continuation cues, GoalEvaluator trivial
 * confirmation rejection, smart proactivity gating/attachment scaling, and room isolation.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterPsychologyP2P3Test {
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
    private val requests = CopyOnWriteArrayList<String>()

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        requests.clear()
        runBlocking {
            prefs.removeWithPrefix("exp.proactive")
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
        TestServer.handler = { r ->
            val b = r.body.clone().readUtf8()
            requests += b
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                b.contains(AdultMoment.MARK) -> plain("NONE")
                b.contains("You maintain long-term memory") -> plain("""{"memories":[]}""")
                b.contains("CHARACTER_TURN_DECISION") -> plain("""{"action":"TEXT_RESPONSE"}""")
                else -> TestServer.sse(Fixtures.chunk("Зрозуміла тебе."), Fixtures.finish(), "[DONE]")
            }
        }
    }

    @After fun tearDown() = TestServer.reset()

    @Test fun characterProfileTraitFieldsZeroBloatWhenBlankAndRenderedWhenSet() {
        val blank = CharacterProfile()
        val blankJson = blank.toJson()
        listOf("gender", "attachmentStyle", "excitationLevel", "inhibitionLevel", "conflictStyle", "humorStyle", "eroticScript")
            .forEach { assertFalse("blank field $it must emit 0 bytes in JSON", blankJson.has(it)) }
        assertTrue(blank.sections().none { it.first == "Psychological & relational traits" })

        val rich = CharacterProfile(
            gender = "female",
            attachmentStyle = "anxious",
            excitationLevel = "high",
            inhibitionLevel = "low",
            conflictStyle = "direct",
            humorStyle = "wry",
            eroticScript = "Slow build with teasing eye contact.",
        )
        val roundTripped = CharacterProfile.parse(rich.toJson().toString())
        assertEquals(rich.gender, roundTripped.gender)
        assertEquals(rich.attachmentStyle, roundTripped.attachmentStyle)
        assertEquals(rich.excitationLevel, roundTripped.excitationLevel)
        assertEquals(rich.inhibitionLevel, roundTripped.inhibitionLevel)
        assertEquals(rich.conflictStyle, roundTripped.conflictStyle)
        assertEquals(rich.humorStyle, roundTripped.humorStyle)
        assertEquals(rich.eroticScript, roundTripped.eroticScript)

        val section = roundTripped.sections().firstOrNull { it.first == "Psychological & relational traits" }?.second
        assertNotNull(section)
        assertTrue(section!!, section.contains("attachment style: anxious") && section.contains("humor style: wry") && section.contains("intimacy script: Slow build"))

        val nullJson = JSONObject().put("gender", JSONObject.NULL).put("attachmentStyle", JSONObject.NULL).toString()
        val parsedNull = CharacterProfile.parse(nullJson)
        assertEquals("", parsedNull.gender)
        assertEquals("", parsedNull.attachmentStyle)
    }

    @Test fun adultWordsGenderUsesProfileOverrideLatinNamesAndAvoidsFalsePositives() {
        assertEquals(
            AdultWordsSection.Gender.FEMININE,
            AdultWordsSection.gender(Character(id = "g-f", name = "Alex", profile = CharacterProfile(gender = "female").toJson().toString())),
        )
        assertEquals(
            AdultWordsSection.Gender.MASCULINE,
            AdultWordsSection.gender(Character(id = "g-m", name = "Марина", profile = CharacterProfile(gender = "male").toJson().toString())),
        )
        assertEquals(
            AdultWordsSection.Gender.UNKNOWN,
            AdultWordsSection.gender(Character(id = "g-nb", name = "Марія", profile = CharacterProfile(gender = "nonbinary").toJson().toString())),
        )

        assertEquals(AdultWordsSection.Gender.FEMININE, AdultWordsSection.gender(Character(id = "l-f", name = "Elena")))
        assertEquals(AdultWordsSection.Gender.MASCULINE, AdultWordsSection.gender(Character(id = "l-m", name = "Marcus")))
        assertEquals(AdultWordsSection.Gender.UNKNOWN, AdultWordsSection.gender(Character(id = "l-u", name = "Alex", instructions = "Friendly companion.")))

        // False-positive guard: «мила», «модель», «її коханець» must not force feminine or masculine on a neutral persona.
        val falsePositiveHost = Character(
            id = "fp-host",
            name = "Taylor",
            instructions = "На столі лежить шматок мила, це модель поведінки, а не її коханець.",
        )
        assertEquals(AdultWordsSection.Gender.UNKNOWN, AdultWordsSection.gender(falsePositiveHost))

        val femaleAroused = Character(id = "f-ar", name = "Софія", adultWords = true)
        val withBody = AdultWordsSection.now(femaleAroused, "Ukrainian", AdultWordsSection.Moment.AROUSED, includeBody = true)!!
        val withoutBody = AdultWordsSection.now(femaleAroused, "Ukrainian", AdultWordsSection.Moment.AROUSED, includeBody = false)!!
        assertTrue(withBody.contains("Пам'ятай, що ти жінка"))
        assertFalse(withoutBody.contains("Пам'ятай, що ти жінка"))
    }

    @Test fun tensionAtPreventsTurn2ResurrectionWithoutMutatingStoredTension() = runBlocking {
        val now = System.currentTimeMillis()
        val sixHoursAgo = now - 6 * 3_600_000L
        val ch = Character(
            id = "tension-at",
            name = "Character 8",
            instructions = "Ти Character 8, жива дівчина.",
            relationshipEnabled = true,
            profile = CharacterProfile(relationshipLabel = "beloved").toJson().toString(),
        )
        characters.save(ch)
        val conv = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "Привіт", created = now - 1_000L))
        characters.save(
            CharacterState(
                characterId = ch.id,
                state = StateSnapshot(mood = "calm").toJson().toString(),
                relationship = Relationship(label = "beloved", tension = 0.50, trust = 0.50, strain = 0.30, tensionAt = 0L).toJson().toString(),
                lastInteractionAt = sixHoursAgo,
            ),
        )

        // Turn 1 afterAnswer stamps tensionAt = prevAt (6h ago) without erasing stored tension = 0.50.
        val scope = ConversationScope.CharacterChat(conv, ch, characters.state(ch.id), null)
        continuity.afterAnswer(scope, now - 1_000L, now)
        val afterTurn1 = Relationship.parse(characters.state(ch.id)!!.relationship)
        assertEquals(0.50, afterTurn1.tension, 1e-6)
        assertEquals(sixHoursAgo, afterTurn1.tensionAt)

        // Turn 2 (10 seconds later): projection uses tensionAt (6h+ elapsed -> 0.50 decays halfway to 0.10 => ~0.30).
        val turn2Now = now + 10_000L
        val (_, projectedRel) = CharacterPsychology.projectForConversation(
            characters.state(ch.id),
            CharacterProfile.parse(ch.profile),
            relationshipEnabled = true,
            conversationId = conv.id,
            clearedAt = 0L,
            incognito = false,
            now = turn2Now,
        )
        assertTrue("tension must stay decayed on Turn 2 instead of resurrecting 0.50: ${projectedRel.tension}", projectedRel.tension < 0.35)
    }

    /**
     * PSY-02, PSY-05 (audit 9.5.0): «запізнення» made up as «примирення» is repaired; a real quarrel (HEATED, not intimate) is a hurt
     * she carries; an unrepaired one is carried 3–4 days, not forever (the owner, 2026-12-08).
     */
    @Test fun reconciliationInOtherWordsClosesTheHurtAndAQuarrelIsNoScene() {
        val now = 1_000_000_000L
        val late = EmotionalEpisode.merge(emptyList(), listOf(EmotionalEpisode(kind = "RUPTURE", topic = "запізнення", summary = "запізнився на годину")), now, "chat-1", heightened = false)
        val madeUp = EmotionalEpisode.merge(late, listOf(EmotionalEpisode(kind = "REPAIR", topic = "примирення", summary = "вибачився, помирились")), now + 60_000L, "chat-1", heightened = false)
        assertTrue("made up: $madeUp", madeUp.first { it.kind == "RUPTURE" }.repaired)
        val otherWords = EmotionalEpisode.merge(late, listOf(EmotionalEpisode(kind = "REPAIR", topic = "квіти", summary = "приніс квіти")), now + 60_000L, "chat-1", heightened = false)
        assertTrue("a repair in this chat closes its open hurt", otherWords.first { it.kind == "RUPTURE" }.repaired)
        val quarrel = EmotionalEpisode.merge(emptyList(), listOf(EmotionalEpisode(kind = "RUPTURE", topic = "грубість", summary = "накричав")), now, "chat-1", heightened = true, intimate = false)
        assertFalse("a real quarrel is not set aside as a scene", quarrel.single().heightened)
        assertTrue(quarrel.single().openHurt(now + 3L * 24 * 3_600_000L))
        assertFalse("not carried past four days", quarrel.single().openHurt(now + 5L * 24 * 3_600_000L))
    }

    @Test fun emotionalEpisodeRuptureRepairRetainsHalfStrainAndQuarantinesHeightened() = runBlocking {
        val now = 1_000_000_000L
        val r1 = EmotionalEpisode(kind = "RUPTURE", topic = "грубість", summary = "різко обірвав розмову")
        val merged1 = EmotionalEpisode.merge(emptyList(), listOf(r1), now, "chat-1", heightened = false)
        assertEquals(1, merged1.size)
        assertFalse(merged1.single().repaired)

        // Repeating the same unresolved rupture topic increments repeatCount.
        val r2 = EmotionalEpisode(kind = "RUPTURE", topic = "грубість", summary = "знову нагрубив замість розмови")
        val merged2 = EmotionalEpisode.merge(merged1, listOf(r2), now + 60_000L, "chat-1", heightened = false)
        assertEquals(1, merged2.size)
        assertEquals(2, merged2.single().repeatCount)

        // Heightened scenes keep episode quarantined (`heightened = true`) and do not surface in private prompt or sustain rupture brake.
        val heightenedEpisode = EmotionalEpisode(kind = "RUPTURE", topic = "рольова гра", summary = "умовний конфлікт у грі")
        val mergedHeightened = EmotionalEpisode.merge(emptyList(), listOf(heightenedEpisode), now, "chat-1", heightened = true)
        assertTrue(mergedHeightened.single().heightened)

        // Decay with unrepaired rupture holds tension >= BASE_TENSION + 0.15 and returns only 50% of strain.
        val strained = Relationship(label = "beloved", trust = 0.50, tension = 0.70, strain = 0.40)
        val afterLongTimeUnrepaired = strained.decay(48 * 3_600_000L, hasUnrepairedRupture = true)
        assertEquals(Relationship.BASE_TENSION + 0.15, afterLongTimeUnrepaired.tension, 0.02)
        assertEquals(0.20, afterLongTimeUnrepaired.strain!!, 0.02)

        // Explicit REPAIR resolves the rupture and restores full healing on decay.
        val repaired = EmotionalEpisode.merge(merged2, listOf(EmotionalEpisode(kind = "REPAIR", topic = "грубість", summary = "щиро вибачився")), now + 120_000L, "chat-1", heightened = false)
        assertTrue(repaired.first { it.kind == "RUPTURE" }.repaired)
        val afterLongTimeRepaired = strained.decay(48 * 3_600_000L, hasUnrepairedRupture = false)
        assertEquals(Relationship.BASE_TENSION, afterLongTimeRepaired.tension, 0.02)
        assertEquals(0.0, afterLongTimeRepaired.strain!!, 0.02)

        // Context prompt surfaces non-heightened unrepaired rupture with repeatCount, while hiding heightened episode.
        val ch = Character(id = "ep-char", name = "Character 1", instructions = "Ти Character 1.")
        characters.save(ch)
        val conv = Conversation.character(ch).also { dao.save(it) }
        val snapWithBoth = StateSnapshot(mood = "hurt", episodes = merged2 + mergedHeightened)
        characters.save(CharacterState(characterId = ch.id, state = snapWithBoth.toJson().toString(), lastInteractionAt = now))
        dao.save(Message(conversationId = conv.id, role = "user", text = "Привіт", created = now + 5_000L))
        val systemPrompt = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", now = now + 10_000L)).system
        assertTrue(systemPrompt, systemPrompt.contains("Unresolved hurt (repeated ×2): знову нагрубив замість розмови"))
        assertFalse(systemPrompt, systemPrompt.contains("умовний конфлікт у грі"))
    }

    @Test fun forgetRepliesRollsBackViaExtractAtAfterLaterAfterAnswer() = runBlocking {
        val ch = Character(id = "undo-char", name = "Діна", instructions = "Ти Діна.")
        characters.save(ch)
        val conv = Conversation.character(ch).also { dao.save(it) }
        val tExtract = 1_700_000_000_000L
        val tAnswerLater = tExtract + 5_000L
        val beforeState = StateSnapshot(mood = "calm").toJson().toString()
        val beforeRel = Relationship(label = "partner", trust = 0.7).toJson().toString()

        // Continuity extract ran at tExtract and stamped extractAt = tExtract on StateSnapshot.
        characters.save(
            CharacterState(
                characterId = ch.id,
                state = StateSnapshot(mood = "angry", irritation = 0.8, extractAt = tExtract).toJson().toString(),
                relationship = Relationship(label = "partner", trust = 0.4, tension = 0.5, tensionAt = tExtract).toJson().toString(),
                lastInteractionAt = tExtract,
                updated = tExtract,
            ),
        )
        val undoMeta = JSONObject().put(
            CONTINUITY_UNDO,
            JSONObject()
                .put("at", tExtract)
                .put("conversationId", conv.id)
                .put("state", beforeState)
                .put("relationship", beforeRel)
                .put("loops", JSONArray())
                .put("resolved", JSONArray()),
        ).toString()
        val reply = Message(conversationId = conv.id, role = "assistant", text = "Ні.", status = "Completed", meta = undoMeta, created = tExtract - 100L)
        dao.save(reply)

        // Later bookkeeping afterAnswer bumps CharacterState.updated to tAnswerLater without touching extractAt.
        val scope = ConversationScope.CharacterChat(conv, ch, characters.state(ch.id), null)
        continuity.afterAnswer(scope, tAnswerLater - 50L, tAnswerLater)
        assertNotEquals(tExtract, characters.state(ch.id)!!.updated)

        continuity.forgetReplies(ch.id, listOf(reply))
        val rolledBack = characters.state(ch.id)!!.snapshot()
        assertEquals("calm", rolledBack.mood)
    }

    @Test fun discomfortStanceBrakeAndActiveMomentRespectHistorySince() = runBlocking {
        val now = 1_700_000_500_000L
        val historySince = now - 600_000L
        val withinHistoryDiscomfort = Stance(
            kind = StanceKind.DISCOMFORT,
            topic = "тиск",
            position = "STILL_IN_HISTORY не хоче поспішати зараз",
            cause = "втома",
            updated = historySince + 10_000L,
            conversationId = "chat-disc",
        )
        val olderThanHistoryDiscomfort = Stance(
            kind = StanceKind.DISCOMFORT,
            topic = "межі",
            position = "SCROLLED_OUT тримає дистанцію сьогодні",
            cause = "різкість",
            updated = historySince - 60_000L,
            conversationId = "chat-disc",
        )

        // 1. Fresh (< 6h) DISCOMFORT inhibits AROUSED even while inside historySince.
        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(
                AdultWordsSection.Moment.AROUSED,
                StateSnapshot(stances = listOf(withinHistoryDiscomfort)),
                Relationship(),
                conversationId = "chat-disc",
                now = now,
            ),
        )

        // 2. activeMoment skips stances still inside verbatim historySince and surfaces only scrolled-out ones within 6h.
        val active = StanceBook.activeMoment(
            listOf(withinHistoryDiscomfort, olderThanHistoryDiscomfort),
            conversationId = "chat-disc",
            now = now,
            historySince = historySince,
        )
        assertTrue(active.none { it.position.contains("STILL_IN_HISTORY") })
        assertTrue(active.any { it.position.contains("SCROLLED_OUT") })
    }

    @Test fun adultMomentContinuationCuesGoalGroundingAndEmotionalCueExtractionDue() {
        val t0 = 1_000_000_000L
        val afterLongPause = t0 + AdultMoment.PAUSE_MS + 60_000L
        val baseRows = listOf(
            AdultMoment.Line(fromUser = true, text = "Обіймаю тебе міцно", created = t0),
            AdultMoment.Line(fromUser = false, text = "Ммм, мені добре поруч", created = t0 + 10_000L),
        )

        // Short continuation cue after >30m pause keeps up to 3 lines for classifier context.
        val (withCue, wordlessCue) = AdultMoment.lines(baseRows + AdultMoment.Line(true, "Давай", afterLongPause))
        assertFalse(wordlessCue)
        assertEquals(3, withCue.size)

        // Normal non-continuation message after >30m pause drops stale lines cleanly.
        val (withoutCue, _) = AdultMoment.lines(baseRows + AdultMoment.Line(true, "Як спалося?", afterLongPause))
        assertEquals(1, withoutCue.size)
        assertEquals("Як спалося?", withoutCue.single().text)

        // GoalEvaluator rejects trivial 1-word confirmations while accepting substantive grounded quotes.
        val lines = listOf("Так, я справді працюю інженером у Львові вже п'ять років")
        assertFalse(GoalEvaluator.grounded("так", lines))
        assertFalse(GoalEvaluator.grounded("ok", listOf("ok")))
        assertFalse(GoalEvaluator.grounded("yes", listOf("yes, sure")))
        assertTrue(GoalEvaluator.grounded("працюю інженером у Львові", lines))

        // ContinuityEngine.extractionDue cuts lag from 4 to 2 user turns on emotional rupture/repair cues,
        // and to 1 user turn when an explicit agreement or promise appears.
        assertFalse(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Вибач мені, будь ласка"))
        assertTrue(continuity.extractionDue(userTurnsSinceLast = 2, lastUserText = "Вибач мені, будь ласка"))
        assertFalse(continuity.extractionDue(userTurnsSinceLast = 2, lastUserText = "Що на вечерю?"))
        assertFalse(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Моя наречена приїде"))
        assertFalse(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Ок", lastReplyText = "Обіцяю, котику, не забудь"))
        assertTrue(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Не забудь купити каву"))
        assertTrue(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Ок", lastReplyText = "Домовились, вдягатиму частіше)"))
    }

    @Test fun proactiveAttachmentScalingLocalPreGateAndClearResetWorkAsDesigned() = runBlocking {
        // 1. Attachment style timing scaling.
        val secure = ProactivePolicy.silence(Autonomy.NORMAL.name, pauseHours = 4, attachmentStyle = "secure")
        val anxious = ProactivePolicy.silence(Autonomy.NORMAL.name, pauseHours = 4, attachmentStyle = "anxious")
        val avoidant = ProactivePolicy.silence(Autonomy.NORMAL.name, pauseHours = 4, attachmentStyle = "avoidant")
        assertEquals(secure * 3 / 4, anxious)
        assertEquals(secure * 3 / 2, avoidant)

        // 2. Local zero-cost pre-gate.
        val pulse = ChatPulse(lastUserAt = 100L, lastMessageAt = 200L, unanswered = 1, sentToday = 0, lastConsideredAt = 0L)
        assertTrue(ProactivePolicy.shouldSkipLocally(Autonomy.NORMAL.name, pulse, StateSnapshot(willingness = "declining"), false, false))
        assertTrue(ProactivePolicy.shouldSkipLocally(Autonomy.LOW.name, pulse, StateSnapshot(), hasOpenPromiseOrConflict = false, physicallyTogether = false))
        assertFalse(ProactivePolicy.shouldSkipLocally(Autonomy.LOW.name, pulse, StateSnapshot(), hasOpenPromiseOrConflict = true, physicallyTogether = false))

        // 3. Newest chat explicitly /clear'ed stops proactive look from falling back to an older chat.
        val ch = Character(id = "pro-clear", name = "Character 7", autonomy = Autonomy.HIGH.name, instructions = "Ти Character 7.")
        characters.save(ch)
        val oldConv = Conversation.character(ch).copy(modelOverride = "or|" + model.id, updated = 1000L).also { dao.save(it) }
        val now = System.currentTimeMillis()
        val sixHoursAgo = now - 6 * 3_600_000L
        dao.save(Message(conversationId = oldConv.id, role = "user", text = "Бувай", created = sixHoursAgo))
        dao.save(Message(conversationId = oldConv.id, role = "assistant", text = "До зустрічі", status = "Completed", created = sixHoursAgo + 1000L))
        val clearedNewest = Conversation.character(ch).copy(modelOverride = "or|" + model.id, updated = now - 60_000L).also { dao.save(it) }
        dao.save(Message(conversationId = clearedNewest.id, role = Message.CONTEXT_RESET, text = "Очищено", created = now - 30_000L))

        ProactiveSettings.setCharacters(prefs, setOf(ch.id))
        ProactiveSettings.setEnabled(prefs, true)
        val statuses = messenger.statuses(now, localHour = 14)
        assertEquals(ProactivePolicy.Verdict.NO_CONVERSATION, statuses.single().verdict)

        // 4. Local pre-gate skips calling the flagship provider when willingness == "declining" and !force.
        val chSkip = Character(id = "pro-skip", name = "Character 5", autonomy = Autonomy.HIGH.name, instructions = "Ти Character 5.")
        characters.save(chSkip)
        val convSkip = Conversation.character(chSkip).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
        dao.save(Message(conversationId = convSkip.id, role = "user", text = "Добраніч", created = sixHoursAgo))
        dao.save(Message(conversationId = convSkip.id, role = "assistant", text = "На добраніч", status = "Completed", created = sixHoursAgo + 500L))
        characters.save(CharacterState(characterId = chSkip.id, state = StateSnapshot(willingness = "declining").toJson().toString(), lastInteractionAt = now))
        ProactiveSettings.setCharacters(prefs, setOf(chSkip.id))
        requests.clear()
        val skipped = messenger.runOnce(now = now, localHour = 14, force = false)
        assertTrue("expected Skipped(CHARACTER_SKIPPED) but was $skipped", skipped is ProactiveMessenger.Outcome.Skipped && skipped.reason == ProactiveLook.Result.CHARACTER_SKIPPED)
        assertTrue("local pre-gate must skip without calling provider", requests.isEmpty())
    }

    @Test fun roomIsolationDropsPrivateConflictDesireEpisodesAndSurfacesRoomVibe() = runBlocking {
        val now = System.currentTimeMillis()
        val ch1 = Character(id = "rm-1", name = "Character 1", instructions = "Ти Character 1.")
        val ch2 = Character(id = "rm-2", name = "Character 2", instructions = "Ти Character 2.")
        characters.save(ch1)
        characters.save(ch2)

        characters.save(
            CharacterState(
                characterId = ch1.id,
                state = StateSnapshot(
                    mood = "hurt",
                    desire = "aroused",
                    willingness = "welcoming",
                    episodes = listOf(EmotionalEpisode(kind = "RUPTURE", topic = "приватна сварка", summary = "SECRET_PRIVATE_HURT", updated = now - 10_000L)),
                    readChat = "some-other-private-chat",
                    readAt = now - 10_000L,
                ).toJson().toString(),
                lastInteractionAt = now - 10_000L,
            ),
        )

        val isolated = CharacterPsychology.isolateForRoom(
            StateSnapshot(mood = "hurt", desire = "dampened", willingness = "declining", episodes = listOf(EmotionalEpisode(kind = "RUPTURE", topic = "t", summary = "s"))),
            baselineEnergy = 0.6,
        )
        assertEquals("", isolated.mood)
        assertEquals("", isolated.desire)
        assertEquals("", isolated.willingness)
        assertTrue(isolated.episodes.isEmpty())

        val room = Conversation.room("Character 1, Character 2", listOf(ch1.id, ch2.id))
            .copy(memoryConfig = JSONObject().put("roomVibe", "дружня й грайлива розмова").toString())
            .also { dao.save(it) }
        dao.save(Message(conversationId = room.id, role = "user", text = "Привіт дівчата", created = now))

        val scope = ConversationScope.CharacterChat(room, ch1, characters.state(ch1.id), null)
        val assembled = assembler.assemble(scope, ContextAssembler.Options(model = "test", now = now + 1000L)).system
        assertFalse("private hurt must stay out of room context", assembled.contains("SECRET_PRIVATE_HURT"))
        assertFalse("private mood: hurt must stay out of room context", assembled.contains("mood: hurt"))
        assertTrue("roomVibe must surface in ROOM context", assembled.contains("Room mood so far: дружня й грайлива розмова"))
    }
}
