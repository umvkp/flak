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
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.components.memoryTypeRes
import java.util.concurrent.CopyOnWriteArrayList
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
 * TDD regression tests for Wave 2 Character Engine P0/P1 fixes:
 * CHAR-P0-1 (PERSONAL_FACT E2E), CHAR-P1-1 (bodyReminder when adultWords=false),
 * CHAR-P1-2 (afterglow/dampened clamp + warm mood stale aroused reset),
 * CHAR-P1-3 (Memory OFF/MANUAL decoupling + extract-before-goals order + afterAnswer decay + GoalManager projection),
 * CHAR-P1-4 (GoalEvaluator achieved uses lastingLines),
 * CHAR-P1-5 (DISCOMFORT/DESIRE + OpenLoop isolation from ROOM/incognito and standing promotion).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterRemediationWave2Test {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val callLog = CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var extractionResponse = """{"episode":"EVERYDAY","memories":[]}"""
    @Volatile private var replyText = "Привіт! Як справи?"

    private fun plain(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        callLog.clear()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> {
                    callLog += "extraction" to body
                    plain(extractionResponse)
                }
                body.contains("CHARACTER_GOAL") -> {
                    callLog += "goal" to body
                    plain("{}")
                }
                else -> {
                    callLog += "main" to body
                    TestServer.sse(Fixtures.chunk(replyText), Fixtures.finish(), "[DONE]")
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    @Test
    fun personalFactParsesStoresAndTravelsAsStandingMemoryAcrossChats() = runBlocking {
        // 1. ExtractionParser recognizes PERSONAL_FACT natively (not fallback OTHER)
        val rawJson = """{
            "episode":"EVERYDAY",
            "memories":[
                {"content":"User lives in Lviv and works as an architect","subject":"USER","type":"PERSONAL_FACT","scope":"DURABLE","certainty":"CONFIRMED","importance":4,"source_quote":"Я живу у Львові і працюю архітектором"},
                {"content":"Temporary guess today","subject":"USER","type":"PERSONAL_FACT","scope":"EPHEMERAL","certainty":"CONFIRMED","importance":2,"source_quote":"сьогодні вдома"}
            ]
        }"""
        val parsed = ExtractionParser.parse(rawJson)
        assertEquals("PERSONAL_FACT", parsed.memories[0].type)
        assertEquals("CONFIRMED", parsed.memories[0].certainty)
        assertEquals("PERSONAL_FACT", parsed.memories[1].type)
        assertEquals("TEMPORARY", parsed.memories[1].certainty)
        assertNotNull("UI label exists for PERSONAL_FACT", memoryTypeRes("PERSONAL_FACT"))

        // 2. End-to-end extraction saves PERSONAL_FACT and injects it into a fresh chat as standing fact
        val c = Character(id = "pf-char", name = "Character 4", memoryMode = "AUTOMATIC", description = "Character 4, 22 роки.")
        characters.save(c)
        val chat1 = Conversation.character(c).copy(id = "pf-chat-1").also { dao.save(it) }
        extractionResponse = """{
            "episode":"EVERYDAY",
            "memories":[
                {"content":"User's birthday is 14 May and he lives in Lviv","subject":"USER","type":"PERSONAL_FACT","scope":"DURABLE","certainty":"CONFIRMED","importance":4,"source_quote":"Мій день народження 14 травня, я живу у Львові"}
            ]
        }"""
        send(chat1, "Мій день народження 14 травня, я живу у Львові і люблю каву")
        val extractionPrompt = callLog.last { it.first == "extraction" }.second
        assertTrue("Extraction schema must advertise PERSONAL_FACT:\n$extractionPrompt", extractionPrompt.contains("PERSONAL_FACT"))

        val stored = memory.active("CHARACTER", c.id)
        assertTrue("PERSONAL_FACT persisted: ${stored.map { it.type }}", stored.any { it.type == "PERSONAL_FACT" && it.content.contains("14 May") })

        // New unrelated chat with query sharing zero words still receives standing PERSONAL_FACT
        val chat2 = Conversation.character(c).copy(id = "pf-chat-2").also { dao.save(it) }
        send(chat2, "Добрий ранок!")
        val mainReq = callLog.last { it.first == "main" }.second
        assertTrue("PERSONAL_FACT must travel as standing memory:\n$mainReq", mainReq.contains("14 May"))
    }

    @Test
    fun bodyReminderFiresWhenAdultWordsIsOffDuringPhysicalIntimacyOnly() = runBlocking {
        val c = Character(id = "br-char", name = "Character 1", adultWords = false, description = "Character 1, 23 роки.")
        characters.save(c)
        val chat = Conversation.character(c).copy(id = "br-chat").also { dao.save(it) }
        dao.save(chat)

        // Neutral turn + calm state -> no bodyReminder
        dao.save(Message(conversationId = chat.id, role = "user", text = "Як твій день?"))
        val neutralCtx = assembler.assemble(resolver.resolve(chat.id), ContextAssembler.Options(model = model.id)).system
        assertFalse("Neutral turn with adultWords=false must not inject bodyReminder:\n$neutralCtx",
            neutralCtx.contains("Your body is female (woman)"))

        // Physical/intimate turn with adultWords=false -> emits bodyReminder
        val chat2 = Conversation.character(c).copy(id = "br-chat-2").also { dao.save(it) }
        dao.save(chat2)
        dao.save(Message(conversationId = chat2.id, role = "user", text = "Цілую твою шию і груди"))
        val intimateCtx = assembler.assemble(resolver.resolve(chat2.id), ContextAssembler.Options(model = model.id)).system
        assertTrue("Intimate turn with adultWords=false must emit bodyReminder:\n$intimateCtx",
            intimateCtx.contains("Your body is female (woman)"))

        // Active desire = "stirring" with adultWords=false -> emits bodyReminder
        val chat3 = Conversation.character(c).copy(id = "br-chat-3").also { dao.save(it) }
        dao.save(chat3)
        val now = System.currentTimeMillis()
        characters.save(CharacterState(c.id, state = StateSnapshot(mood = "warm", desire = "stirring", readChat = chat3.id, readAt = now - 60_000L).toJson().toString(), lastInteractionAt = now - 60_000L))
        dao.save(Message(conversationId = chat3.id, role = "user", text = "Розкажи далі", created = now))
        val stirringCtx = assembler.assemble(resolver.resolve(chat3.id), ContextAssembler.Options(model = model.id)).system
        assertTrue("Stirring desire with adultWords=false must emit bodyReminder:\n$stirringCtx",
            stirringCtx.contains("Your body is female (woman)"))
    }

    @Test
    fun staleArousedDecaysOnNonIntimateWarmOrPlayfulMoods() = runBlocking {
        val now = System.currentTimeMillis()
        val c = Character(id = "decay-char", name = "Character 4", memoryMode = "AUTOMATIC", description = "Character 4, 22 роки.")
        characters.save(c)
        val chat = Conversation.character(c).copy(id = "decay-chat").also { dao.save(it) }
        characters.save(
            CharacterState(
                c.id,
                state = StateSnapshot(mood = "passionate", desire = "aroused", willingness = "welcoming", readChat = chat.id, readAt = now - 120_000L).toJson().toString(),
                lastInteractionAt = now - 120_000L,
            ),
        )
        dao.save(Message(conversationId = chat.id, role = "user", text = "Поговоримо про фільм", created = now - 5_000L))
        dao.save(Message(conversationId = chat.id, role = "assistant", status = "Completed", text = "О так, мені сподобалась та комедія!", created = now - 4_000L))

        extractionResponse = """{"episode":"EVERYDAY","memories":[],"state":{"mood":"playful","energy":0.0,"stress":0.0,"irritation":0.0,"enthusiasm":0.05,"openness":0.0}}"""
        continuity.extract("CHARACTER", c.id, c.name, chat, provider, model, withState = true)

        val updated = characters.state(c.id).snapshot()
        assertEquals("playful", updated.mood)
        assertEquals("Stale aroused must clear when non-intimate turn returns warm/playful mood", "", updated.desire)
    }

    @Test
    fun memoryOffAndManualKeepStateWorldAndOocWithoutPersistingMemoriesAndRespectOrder() = runBlocking {
        // A. MemoryMode.OFF still extracts state, CharacterWorld scene, and OOC judgement, while saving ZERO MemoryRecords
        val c = Character(
            id = "off-char",
            name = "Character 1",
            memoryMode = "OFF",
            description = "Character 1, 23 роки.",
            profile = CharacterProfile(relationshipLabel = "couple", hiddenGoal = "Дізнатися улюблене місто").toJson().toString(),
        )
        characters.save(c)
        val chat = Conversation.character(c).copy(id = "off-chat").also { dao.save(it) }
        val otherChat = Conversation.character(c).copy(id = "off-other-chat").also { dao.save(it) }
        val now = System.currentTimeMillis()
        // Seed cross-chat memory, cross-chat open loop, and high relationship tension from 6 hours ago
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, type = "PERSONAL_FACT", certainty = "CONFIRMED", content = "SECRET_CROSS_CHAT_FACT", sourceConversationId = otherChat.id))
        characters.save(OpenLoop(characterId = c.id, conversationId = otherChat.id, summary = "SECRET_OTHER_CHAT_LOOP", created = now - 3_600_000L, lastMentioned = now - 3_600_000L))
        val sixHoursAgo = now - 6 * 3_600_000L
        characters.save(
            CharacterState(
                c.id,
                state = StateSnapshot(mood = "calm").toJson().toString(),
                relationship = Relationship(label = "couple", trust = 0.4, tension = 0.8, strain = 0.3, tensionAt = sixHoursAgo).toJson().toString(),
                lastInteractionAt = sixHoursAgo,
            ),
        )

        extractionResponse = """{
            "episode":"EVERYDAY",
            "memories":[{"content":"User loves London","subject":"USER","type":"PERSONAL_FACT","scope":"DURABLE","certainty":"CONFIRMED","importance":4,"source_quote":"Я люблю London"}],
            "out_of_character":false,
            "out_of_character_replies":[],
            "state":{"mood":"warm","energy":0.1,"stress":0.0,"irritation":0.0,"enthusiasm":0.1,"openness":0.1},
            "scene":{"location":"cozy kitchen","clothing":"white robe","activity":"making tea","present":"the user","source":"user"}
        }"""
        replyText = "Зараз заварю чай!"

        send(chat, "Я люблю London, сідаємо на кухні пити чай")

        // Extraction prompt under MemoryMode.OFF is isolated from cross-chat MemoryRecords & OpenLoops
        val extPrompt = callLog.last { it.first == "extraction" }.second
        assertFalse("MemoryMode.OFF extraction must not read cross-chat MemoryRecords", extPrompt.contains("SECRET_CROSS_CHAT_FACT"))
        assertFalse("MemoryMode.OFF extraction must not read cross-chat OpenLoops", extPrompt.contains("SECRET_OTHER_CHAT_LOOP"))
        // Zero new MemoryRecords saved under MemoryMode.OFF
        assertTrue("MemoryMode.OFF must not save new MemoryRecords", memory.active("CHARACTER", c.id).none { it.content.contains("London") })
        // State mood still updated
        assertEquals("warm", characters.state(c.id).snapshot().mood)
        // CharacterWorld still updated
        assertEquals("cozy kitchen", CharacterWorld.parse(visualDao.state(chat.id)?.world).characterLocation)
        // Stored global Relationship is untouched by MemoryMode.OFF, while projected relationship reflects 6h decay
        val relStoredAfterOff = Relationship.parse(characters.state(c.id)?.relationship ?: "{}")
        assertEquals("MemoryMode.OFF must not mutate stored global relationship", 0.8, relStoredAfterOff.tension, 1e-6)
        val (_, relProjected) = CharacterPsychology.projectForConversation(characters.state(c.id), CharacterProfile.parse(c.profile), true, chat.id, 0L, false, now)
        assertTrue("Projected tension must reflect 6h decay (was 0.8): ${relProjected.tension}", relProjected.tension < 0.6)

        // B. MemoryMode.OFF never invokes GoalManager (preventing cross-chat CharacterGoal contamination)
        assertTrue("MemoryMode.OFF must never invoke GoalManager: ${callLog.map { it.first }}", callLog.none { it.first == "goal" })

        // C. OOC judgement still flags OOC reply even under MemoryMode.OFF while keeping zero new MemoryRecords
        extractionResponse = """{
            "episode":"EVERYDAY",
            "memories":[{"content":"User likes tea","subject":"USER","type":"PREFERENCE","scope":"DURABLE","certainty":"CONFIRMED","importance":3,"source_quote":"А ти що любиш?"}],
            "out_of_character":true,
            "out_of_character_replies":["R1"]
        }"""
        replyText = "Як АІ-асистент, я не можу цього зробити."
        val oocAnswer = send(chat, "А ти що любиш?")
        assertTrue("OOC reply must be marked out_of_role even under MemoryMode.OFF", dev.flak.ai.domain.outOfRole(dao.message(oocAnswer.id)!!))
        assertTrue("MemoryMode.OFF must still save zero new MemoryRecords after OOC turn", memory.active("CHARACTER", c.id).none { it.content.contains("tea") })

        // D. MemoryMode.MANUAL shares relationship/state continuity across turns without auto-saving MemoryRecords,
        // and runs continuity.extract BEFORE goals.afterAnswer when hiddenGoal is enabled.
        callLog.clear()
        val cManual = Character(
            id = "manual-char",
            name = "Character 5",
            memoryMode = "MANUAL",
            description = "Character 5, 24 роки.",
            profile = CharacterProfile(relationshipLabel = "couple", hiddenGoal = "Дізнатися улюблений напій").toJson().toString(),
        )
        characters.save(cManual)
        val manualChat = Conversation.character(cManual).copy(id = "manual-chat").also { dao.save(it) }
        characters.save(
            CharacterState(
                cManual.id,
                state = StateSnapshot(mood = "calm").toJson().toString(),
                relationship = Relationship(label = "couple", trust = 0.4, tension = 0.8, strain = 0.3, tensionAt = sixHoursAgo).toJson().toString(),
                lastInteractionAt = sixHoursAgo,
            ),
        )
        extractionResponse = """{
            "episode":"EVERYDAY",
            "memories":[{"content":"User loves espresso","subject":"USER","type":"PREFERENCE","scope":"DURABLE","certainty":"CONFIRMED","importance":4,"source_quote":"Я люблю еспресо"}],
            "out_of_character":false,
            "out_of_character_replies":[],
            "state":{"mood":"warm","energy":0.1,"stress":0.0,"irritation":0.0,"enthusiasm":0.1,"openness":0.1}
        }"""
        replyText = "Клас, приготую тобі каву!"
        send(manualChat, "Я люблю еспресо щоранку")
        assertTrue("MemoryMode.MANUAL must not auto-save MemoryRecords", memory.active("CHARACTER", cManual.id).isEmpty())
        assertEquals("warm", characters.state(cManual.id).snapshot().mood)
        val manualRelAfter = Relationship.parse(characters.state(cManual.id)?.relationship ?: "{}")
        assertTrue("MemoryMode.MANUAL updates decayed relationship tension (<0.6): ${manualRelAfter.tension}", manualRelAfter.tension < 0.6)
        val extIdx = callLog.indexOfFirst { it.first == "extraction" }
        val goalIdx = callLog.indexOfFirst { it.first == "goal" }
        assertTrue("Expected both extraction & goal calls on MANUAL character: ${callLog.map { it.first }}", extIdx >= 0 && goalIdx >= 0)
        assertTrue("continuity.extract must execute before goals.afterAnswer (extIdx=$extIdx, goalIdx=$goalIdx)", extIdx < goalIdx)
    }

    @Test
    fun goalEvaluatorIgnoresIntimateUserLinesForAchieved() {
        val lines = listOf(
            GoalLine(fromUser = true, text = "Ось тримай 5000 доларів на карту прямо зараз", intimate = true),
            GoalLine(fromUser = false, text = "Ого, дякую!"),
        )
        val raw = """{"achieved":{"shown_by":"5000 доларів на карту","only_their_word":false}}"""
        val reading = GoalEvaluator.read(raw, "Отримати 5000$", null, GoalProgress(), lines)!!
        assertFalse("Intimate scene line must NOT mark hidden goal achieved", reading.achieved)
    }

    @Test
    fun momentaryStancesAndPrivateOpenLoopsAreIsolatedFromRoomAndIncognito() = runBlocking {
        val now = System.currentTimeMillis()
        val c = Character(id = "iso-char", name = "Character 4", memoryMode = "AUTOMATIC", description = "Character 4.")
        characters.save(c)
        val privateChat = Conversation.character(c).copy(id = "priv-1").also { dao.save(it) }
        val otherChat = Conversation.character(c).copy(id = "priv-2").also { dao.save(it) }
        val incognitoChat = Conversation.character(c).copy(id = "incog-1", incognito = true).also { dao.save(it) }
        val roomChat = Conversation.room("Room", listOf(c.id)).copy(id = "room-1").also { dao.save(it) }

        // 1. StanceBook.merge must NOT promote momentary DISCOMFORT/DESIRE across chats to standing ""
        val merged1 = StanceBook.merge(
            emptyList(),
            listOf(Stance(StanceKind.DISCOMFORT, "rushing intimacy", "wants to go slowly")),
            now - 10_000L,
            privateChat.id,
        )
        val merged2 = StanceBook.merge(
            merged1,
            listOf(Stance(StanceKind.DISCOMFORT, "rushing intimacy", "needs gentle pace")),
            now - 5_000L,
            otherChat.id,
        )
        assertFalse("DISCOMFORT must never promote to standing conversationId=\"\": $merged2",
            merged2.any { it.kind == StanceKind.DISCOMFORT && it.conversationId == "" })
        assertTrue("priv-1 DISCOMFORT stays preserved across priv-2 merge: $merged2",
            merged2.any { it.kind == StanceKind.DISCOMFORT && it.conversationId == privateChat.id })
        assertTrue("priv-2 DISCOMFORT stays scoped to priv-2: $merged2",
            merged2.any { it.kind == StanceKind.DISCOMFORT && it.conversationId == otherChat.id })

        // Persist mixed stances (durable PREFERENCE + momentary DISCOMFORT) & private OpenLoop
        val carried = Stance(StanceKind.PREFERENCE, "music", "loves indie rock", updated = now - 3_600_000L, conversationId = "")
        val moment = Stance(StanceKind.DISCOMFORT, "tone", "discomfort_secret_marker", updated = now - 3_600_000L, conversationId = "")
        characters.save(CharacterState(c.id, state = StateSnapshot(stances = listOf(carried, moment)).toJson().toString(), lastInteractionAt = now - 3_600_000L))
        characters.save(OpenLoop(characterId = c.id, conversationId = privateChat.id, summary = "private_open_loop_marker dinner plan", created = now - 3_600_000L, lastMentioned = now - 3_600_000L))

        // 2. Incognito chat must not receive momentary DISCOMFORT or private OpenLoop
        dao.save(Message(conversationId = incognitoChat.id, role = "user", text = "Що з dinner plan?", created = now))
        val incogCtx = assembler.assemble(resolver.resolve(incognitoChat.id), ContextAssembler.Options(model = model.id)).system
        assertFalse("Incognito must not receive momentary DISCOMFORT", incogCtx.contains("discomfort_secret_marker"))
        assertFalse("Incognito must not receive private OpenLoop", incogCtx.contains("private_open_loop_marker"))

        // 3. Room chat (assembled for member character c) must not receive momentary DISCOMFORT or private OpenLoop, while durable PREFERENCE stays
        dao.save(Message(conversationId = roomChat.id, role = "user", text = "Що з dinner plan?", created = now))
        val roomScope = dev.flak.ai.domain.context.ConversationScope.CharacterChat(roomChat, c, characters.state(c.id), null)
        val roomCtx = assembler.assemble(roomScope, ContextAssembler.Options(model = model.id)).system
        assertFalse("ROOM must not receive momentary DISCOMFORT", roomCtx.contains("discomfort_secret_marker"))
        assertFalse("ROOM must not receive private OpenLoop", roomCtx.contains("private_open_loop_marker"))
        assertTrue("Durable PREFERENCE stays in room context", roomCtx.contains("loves indie rock"))
    }
}
