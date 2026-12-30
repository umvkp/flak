package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.network.ProviderClient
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
 * Proves isolation at the provider boundary: every assertion inspects the exact JSON body that
 * would be sent over HTTPS for a conversation of each type.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ContextIsolationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var client: ProviderClient

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private val secrets = listOf("SECRET_PROJECT_A_123", "SECRET_PROJECT_B_456", "SECRET_CHARACTER_A_789", "SECRET_CHARACTER_B_000", "SECRET_AGENT_A_111", "SECRET_AGENT_B_222", "SECRET_MEMORY_A_333", "SECRET_KNOWLEDGE_B_444", "SECRET_MEMORY_AGENT_A_555", "SECRET_MEMORY_ORDINARY_666")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404)
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            dao.save(Project(id = "pa", name = "A", instructions = "Rule: SECRET_PROJECT_A_123"))
            dao.save(Project(id = "pb", name = "B", instructions = "Rule: SECRET_PROJECT_B_456"))
            dao.saveDocument(Document(projectId = "pb", name = "b.md", text = "coffee facts SECRET_KNOWLEDGE_B_444", source = "b.md"))
            dao.save(Agent(id = "ga", name = "AgentA", instruction = "Be A. SECRET_AGENT_A_111", tools = "", memoryMode = "MANUAL"))
            dao.save(Agent(id = "gb", name = "AgentB", instruction = "Be B. SECRET_AGENT_B_222", tools = "", projectId = "pb"))
            characters.save(Character(id = "ca", name = "Alice", canon = "Canon: SECRET_CHARACTER_A_789", memoryMode = "MANUAL"))
            characters.save(Character(id = "cb", name = "Bob", canon = "Canon: SECRET_CHARACTER_B_000", memoryMode = "MANUAL", projectId = "pa"))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "ca", content = "User loves coffee SECRET_MEMORY_A_333", importance = 5, pinned = true))
            memory.save(MemoryRecord(ownerType = "AGENT", ownerId = "ga", content = "coffee preference SECRET_MEMORY_AGENT_A_555", importance = 5, pinned = true))
        }
    }

    private var sent = 0

    private fun send(c: Conversation, text: String? = null): String = runBlocking {
        // The default words carry their own mark: a late background request of an earlier test or chat (same server, the same
        // «Tell me about coffee») is never read as this turn's request (a flaky «expected SECRET_PROJECT_A_123», CI 50354128575).
        // A text a test gives is sent as it is (one test reads it back word for word) and is its own mark.
        val words = text ?: "Tell me about coffee MARK_${++sent}_${System.nanoTime()}"
        // Only plain ASCII is looked for: a JSON body may write other letters escaped.
        val mark = words.takeLast(64).takeIf { m -> m.all { it.code in 32..126 && it != '"' && it != '\\' } }
        dao.save(c)
        dao.save(Message(conversationId = c.id, role = "user", text = words))
        val before = TestServer.requests.size
        withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        val request = TestServer.requests.drop(before).last {
            val body = it.body.clone().readUtf8()
            it.path!!.endsWith("/chat/completions") && (mark == null || body.contains(mark)) && !body.contains("CHARACTER_TURN_DECISION") &&
                !body.contains("RUNTIME_TRUTH_CHECK")
        }
        request.body.readUtf8()
    }

    private fun assertOnly(body: String, allowed: Set<String>) {
        secrets.forEach { s ->
            if (s in allowed) assertTrue("expected $s in request", body.contains(s))
            else assertFalse("leaked $s", body.contains(s))
        }
    }

    /**
     * BUG8 (device report): the character's own text could deny having just sent a photo. Root
     * cause: a direct photo request never asks the model for text, so that assistant message's
     * `text` is blank — and the context assembler only ever encodes IMAGES for `user`-role turns
     * (recency-limited, vision-only), never re-sends an old assistant photo. Left as a blank turn,
     * the model's own history shows nothing where it actually sent a photo, so it can deny it next
     * turn. `ContextAssembler` must now tell the model, in its own history, that it sent one.
     */
    @Test
    fun aPastPhotoOnlyTurnIsNeverBlankInTheModelsOwnHistory() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "скинь фото", created = 1000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "", images = org.json.JSONArray().put("image/png|/tmp/does-not-exist.png").toString(), status = "Completed", created = 2000))
        }
        val body = send(c, "Ти й справді щойно надіслала фото?")
        assertTrue("the model must be told, in its own history, that it delivered a photo", body.contains("FlaK delivered a successful photo"))
    }

    @Test
    fun failedImageNarrativeAndLegacyPrivateStateNeverBecomeFutureContext() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "намалюй кімнату", created = 1000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Планую намалювати кімнату з роутером", status = "Failed", meta = org.json.JSONObject().put("imageFailure", org.json.JSONObject().put("imageKind", "PROVIDER_ERROR")).toString(), created = 2000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "<internal_state>SECRET_PLAN_987</internal_state>\n\nОкей", status = "Completed", created = 3000))
        }
        val body = send(c, "перероби")
        assertFalse(body.contains("кімнату з роутером"))
        assertFalse(body.contains("SECRET_PLAN_987"))
        assertTrue(body.contains("No photo was actually sent"))
    }

    @Test
    fun criticalIsolationAcrossAllConversationTypes() {
        assertOnly(send(Conversation.project("pa")), setOf("SECRET_PROJECT_A_123"))
        assertOnly(send(Conversation.project("pb")), setOf("SECRET_PROJECT_B_456", "SECRET_KNOWLEDGE_B_444"))
        val alice = runBlocking { characters.character("ca")!! }
        assertOnly(send(Conversation.character(alice)), setOf("SECRET_CHARACTER_A_789", "SECRET_MEMORY_A_333"))
        assertOnly(send(Conversation.main()), emptySet())
    }

    /**
     * dev.20 architectural pass (sections 24-25): ORDINARY_CHAT_MEMORY is a new, opt-in namespace
     * for ordinary (non-Character, non-Agent) chats. Off by default: an ordinary chat must not leak
     * memory from ANY namespace, including its own, until the user turns the setting on — and once
     * on, it must only ever see the ORDINARY namespace, never CHARACTER/AGENT memory.
     */
    @Test
    fun ordinaryChatMemoryIsOffByDefaultAndScopedWhenEnabled() {
        runBlocking { memory.save(MemoryRecord(ownerType = "ORDINARY", ownerId = dev.flak.ai.domain.context.MemoryContextProvider.ORDINARY_OWNER, content = "User loves coffee SECRET_MEMORY_ORDINARY_666", importance = 5, pinned = true)) }
        // Off by default: no cross-chat memory of any kind reaches an ordinary chat.
        assertOnly(send(Conversation.main()), emptySet())
        // Once enabled, an ordinary chat sees ONLY its own ORDINARY namespace — never Character/Agent memory.
        runBlocking { prefs.set("ordinaryChatMemory", "true") }
        assertOnly(send(Conversation.main()), setOf("SECRET_MEMORY_ORDINARY_666"))
        // Turning it back off makes the stored memory dormant again, not deleted (the record itself still exists).
        runBlocking { prefs.set("ordinaryChatMemory", "false") }
        assertOnly(send(Conversation.main()), emptySet())
        assertEquals("disabling the setting must not delete stored memory", 1, runBlocking { memory.active("ORDINARY", dev.flak.ai.domain.context.MemoryContextProvider.ORDINARY_OWNER).size })
    }

    /**
     * A long current-thread conversation must still understand itself with cross-chat memory OFF —
     * memory OFF means no CROSS-CHAT retrieval, never "forget the current conversation".
     */
    @Test
    fun ordinaryMemoryOffNeverBreaksCurrentThreadContext() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            repeat(6) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "TURN_$i mentions a distinctive current-thread fact CURRENT_THREAD_MARKER_777", created = 1000L + i)) }
        }
        val body = send(c, "Що я щойно казав?")
        assertTrue("current-thread history must survive regardless of the cross-chat memory setting", body.contains("CURRENT_THREAD_MARKER_777"))
    }

    /**
     * dev.20 section 49: the expanded debug inspector needs a real turnId (the user message that
     * started the turn, not a random id) and, when scoped memory was actually used, which namespace
     * it came from and which exact records — a bare count is not provenance.
     */
    @Test
    fun contextReportExposesTurnIdAndMemoryNamespaceProvenance() {
        val alice = runBlocking { characters.character("ca")!! }
        val c = Conversation.character(alice)
        val triggeringUser = Message(conversationId = c.id, role = "user", text = "Привіт")
        runBlocking {
            dao.save(c)
            dao.save(triggeringUser)
        }
        val assembled = runBlocking { assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = "m")) }
        assertEquals("turnId must be the real triggering user message id, not a synthetic one", triggeringUser.id, assembled.report.turnId)
        assertEquals("this Character's own memory namespace, not a bare label", "CHARACTER:${alice.id}", assembled.report.memoryNamespace)
        assertTrue("the specific memory record id(s) actually selected must be reported, not just a count", assembled.report.memoryIds.isNotEmpty())
        assertEquals(assembled.report.memoryIds.size, assembled.report.memories)
    }

    @Test
    fun mainChatHasOnlyTheDefaultLanguageSystemContext() {
        val body = JSONObject(send(Conversation.main(), "Hello"))
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertTrue(messages.getJSONObject(0).getString("content").contains("Default response language"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("Hello", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun agentsDoNotSeeEachOther() {
        val a = runBlocking { dao.agent("ga")!! }
        val b = runBlocking { dao.agent("gb")!! }
        assertOnly(send(Conversation.agent(a)), setOf("SECRET_AGENT_A_111", "SECRET_MEMORY_AGENT_A_555"))
        // Agent B lives in project B: gets project B instructions and knowledge, nothing of A.
        assertOnly(send(Conversation.agent(b)), setOf("SECRET_AGENT_B_222", "SECRET_PROJECT_B_456", "SECRET_KNOWLEDGE_B_444"))
    }

    @Test
    fun charactersDoNotShareMemoryOrCanonAndProjectCharacterSeesOnlyOwnProject() {
        val bob = runBlocking { characters.character("cb")!! }
        assertOnly(send(Conversation.character(bob)), setOf("SECRET_CHARACTER_B_000", "SECRET_PROJECT_A_123"))
    }

    // P0-11: two chats of the SAME character must share the character's own canon/memory (that is
    // by design — it is the character's, not the chat's) while keeping each chat's own conversation
    // history completely separate from the other.
    @Test
    fun newChatOfTheSameCharacterSharesCanonAndMemoryButNotHistory() {
        val alice = runBlocking { characters.character("ca")!! }
        val chat1 = Conversation.character(alice).copy(id = "chat1")
        val chat2 = Conversation.character(alice).copy(id = "chat2")
        val body1 = send(chat1, "My secret code is CHAT1_ONLY_SECRET")
        assertOnly(body1, setOf("SECRET_CHARACTER_A_789", "SECRET_MEMORY_A_333"))
        val body2 = send(chat2, "Hi again")
        // Canon and memory are the character's own, shared across every chat with it.
        assertOnly(body2, setOf("SECRET_CHARACTER_A_789", "SECRET_MEMORY_A_333"))
        // CTX-03 (the user, 2026-10-16): chat 1 is the character's shared past with the user, told once in chat 2's system turn
        // as an earlier chat — never as chat 2's own turns.
        val turns2 = JSONObject(body2).getJSONArray("messages")
        val system2 = turns2.getJSONObject(0).getString("content")
        assertTrue("chat 1 is told as an earlier chat", system2.contains("## Earlier conversations with the user in other chats") && system2.contains("CHAT1_ONLY_SECRET"))
        assertFalse("never as chat 2's own conversation history", (1 until turns2.length()).any { turns2.getJSONObject(it).getString("content").contains("CHAT1_ONLY_SECRET") })
    }

    @Test
    fun finalProviderRequestKeepsTheUsersClosedTopicAboveOldCharacterProse() {
        val character = Character(id = "closed-topic", name = "Character 2", memoryMode = "MANUAL",
            instructions = "If the user cannot or does not want to call, the call topic is closed until the user reopens it.")
        val c = Conversation.character(character)
        runBlocking {
            characters.save(character)
            dao.save(c)
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = character.id, content = "An earlier call was discussed", importance = 5))
            // From an earlier part of the chat: a topic opened within the turns a request sends verbatim is there in their own words.
            characters.save(OpenLoop(characterId = character.id, conversationId = c.id, summary = "Discuss a call", created = System.currentTimeMillis() - 60_000, lastMentioned = System.currentTimeMillis() - 60_000))
            dao.save(Message(conversationId = c.id, role = "user", text = "Я не можу телефонувати. Більше не пропонуй дзвінки."))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Окей. Більше не згадую."))
            repeat(4) { n ->
                dao.save(Message(conversationId = c.id, role = "user", text = "Розкажи про тему $n"))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $n"))
            }
        }
        val body = JSONObject(send(c, "Порадь фільм"))
        val messages = body.getJSONArray("messages")
        val system = messages.getJSONObject(0).getString("content")
        assertTrue(system.contains(character.instructions))
        assertFalse("unrelated important memory must not reopen a closed topic", system.contains("An earlier call was discussed"))
        assertFalse("an unrelated request must not resurrect an inferred call agenda", system.contains("Discuss a call"))
        assertFalse(system.contains("earlier unresolved topics, not obligations"))
        assertTrue(system.contains("Earlier inferred character state, not a standing instruction"))
        assertTrue(messages.toString().contains("Я не можу телефонувати. Більше не пропонуй дзвінки."))
        assertEquals("Порадь фільм", messages.getJSONObject(messages.length() - 1).getString("content"))
        assertFalse(system.contains("How Character 2 responds:"))
        val advertisedTools = body.optJSONArray("tools")?.toString().orEmpty()
        assertFalse(advertisedTools.contains("place_call"))
        assertFalse(advertisedTools.contains("open_dialer"))
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "What about the call?", created = System.currentTimeMillis() + 1_000)) }
        val reopened = runBlocking { assembler.assemble(resolver.resolve(c), ContextAssembler.Options()) }
        assertTrue("a directly relevant user query may retrieve the old topic", reopened.system.contains("Discuss a call"))
        assertTrue("relevant important memory remains retrievable", reopened.system.contains("An earlier call was discussed"))
        val clipped = runBlocking { assembler.assemble(resolver.resolve(c), ContextAssembler.Options(
            strategy = dev.flak.ai.domain.ContextStrategy.LAST_N_MESSAGES, limit = 2, modelContext = 1024)) }
        assertTrue(clipped.system.contains(character.instructions))
        // A budget of 1 200 tokens since CHR-14 (2026-10-21): the required identity block says she is a person (~40 tokens), and the
        // summary had that much less room in the 1 024 the budget never goes below; the invariant — instructions and the summary both
        // fit a tiny window — stays. (A window under the 4 096-token output reserve is always 1 024: the reserve is left out here.)
        // 1 400 since CHR-19 (2026-11-03): the required state says how a person feels (~170 tokens).
        // 1 600 since FACT-01/04 (2026-11-12): the required identity block says how she knows things and whose the lines are (~160 tokens).
        // 1 650 since CHR-21 (2026-11-15): the reminder names her own side of the moment (~15 tokens).
        // 1 750 since CHR-23 (8.7.1, 2026-11-15): the identity block says her sex and body, and the state repeats it beside her reply
        // (~70 tokens for a woman); 8.7.1 left this at 1 650 and the test failed from then.
        // 1 950 since CHR-27 (9.2.6, 2026-11-18): a person with no saved style gets FlaK's default style in the state (~185 tokens).
        // 2 050 since CHR-39/SPEAK-04 (9.3.12, 2026-11-22): gradual arousal-wave guidance and unfinished bare-possessive guard (~85 tokens).
        // 2 150 since FACT-05 (9.3.22, 2026-12-01): realistic off-screen plan/gap shared-past guard (~70 tokens).
        // 2 350 since T1 (9.3.26, 2026-12-03): the texting voice is the last required text of the turn (~180 tokens).
        // 2 400 since 10.0.0-beta.8: concise casual reply reminder (~25 tokens).
        // 2 450 since 10.0.0-beta.10: no parenthetical stage directions / play-script dashes (~30 tokens).
        // 2 550 since 10.0.0: anti-AI-reveal guard and non-sycophantic texting voice (~50 tokens).
        val staleSummary = runBlocking { assembler.assemble(resolver.resolve(c), ContextAssembler.Options(
            summary = "User cannot call and closed that topic. Earlier model suggestion: call me first is superseded.", modelContext = 2550, reserveOutput = 0)) }
        assertTrue(staleSummary.system.contains("User cannot call and closed that topic"))
    }

    // Regression (Pixel 10, 2026-10-06): "Трохи втомився сьогодні" brought back an old
    // "did you eat today?" question on the single word "сьогодні", and the character asked again.
    @Test
    fun anOpenLoopDoesNotComeBackOnOneEverydayWord() {
        val character = Character(id = "loop-words", name = "Character 2", memoryMode = "OFF")
        val c = Conversation.character(character)
        runBlocking {
            characters.save(character)
            dao.save(c)
            characters.save(OpenLoop(characterId = character.id, conversationId = c.id, type = "QUESTION",
                summary = "Character 2 asked the user whether he ate properly today ('ти сьогодні нормально їв взагалі?'); he did not answer"))
        }
        fun systemFor(text: String): String {
            runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = text, created = System.currentTimeMillis() + 1_000)) }
            return runBlocking { assembler.assemble(resolver.resolve(c), ContextAssembler.Options()) }.system
        }
        assertFalse(systemFor("Трохи втомився сьогодні").contains("ate properly"))
        assertTrue("the user returning to the topic brings it back", systemFor("Так, я сьогодні нормально поїв, не хвилюйся").contains("ate properly"))
    }

    @Test
    fun thirtyTurnCharacterRequestStillUsesItsSavedInstructionsAndOwnHistory() = runBlocking {
        val character = Character(id = "long-owner", name = "Owner", memoryMode = "OFF",
            instructions = "Saved owner rule: LONG_OWNER_INSTRUCTION")
        characters.save(character)
        val c = Conversation.character(character)
        dao.save(c)
        repeat(30) { n ->
            dao.save(Message(conversationId = c.id, role = if (n % 2 == 0) "user" else "assistant",
                text = "OWN_TURN_$n", created = 1_000L + n))
        }
        val body = JSONObject(send(c, "Continue OWN_TURN_29"))
        val messages = body.getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).getString("content").contains("LONG_OWNER_INSTRUCTION"))
        val payload = messages.toString()
        assertTrue(payload.contains("OWN_TURN_0"))
        assertTrue(payload.contains("OWN_TURN_29"))
        assertFalse(payload.contains("SECRET_CHARACTER_A_789"))
        assertEquals(model.id, body.getString("model"))
    }

    @Test fun developerInspectorKeepsTheFullLongTextRequest() {
        client.clearInspections()
        val marker = "END_OF_LONG_CHARACTER_REQUEST"
        val c = Character(id = "inspector-owner", name = "Inspector", instructions = "Preserve this saved rule.")
        runBlocking { characters.save(c) }
        send(Conversation.character(c), "x".repeat(45_000) + marker)
        val inspected = client.inspections.value.first { it.endpoint.contains("chat/completions") }
        assertFalse(inspected.requestTruncated)
        assertTrue(inspected.request.contains(marker))
        assertTrue(inspected.request.contains("Preserve this saved rule."))
    }

    /** FlaK 3.0 E7 (13): a model chosen in this chat's settings wins over the character's; without it the character's applies again. */
    @Test
    fun aChatsOwnModelWinsOverTheCharactersAndClearingItReturnsToTheCharacters() = runBlocking {
        val character = Character(id = "switch-owner", name = "Owner", textModel = "${provider.id}|${model.id}")
        characters.save(character)
        val c = Conversation.character(character).copy(modelOverride = "${provider.id}|google/gemini-3.8-flash")
        dao.save(c)
        val chosen = modelResolver.text(resolver.resolve(c.id))!!
        assertEquals("conversation", chosen.source)
        assertEquals("google/gemini-3.8-flash", chosen.model.id)
        dao.save(c.copy(modelOverride = ""))
        val back = modelResolver.text(resolver.resolve(c.id))!!
        assertEquals("character", back.source)
        assertEquals(model.id, back.model.id)
    }

    @Test
    fun missingCharacterModelNeverFallsThroughToTheGlobalModel() = runBlocking {
        val character = Character(id = "model-owner", name = "Owner", textModel = "${provider.id}|removed-model")
        characters.save(character)
        val c = Conversation.character(character)
        dao.save(c)
        assertNull(modelResolver.text(resolver.resolve(c)))
        assertNotNull(modelResolver.text(resolver.resolve(Conversation.main())))
        val valid = character.copy(textModel = "${provider.id}|${model.id}")
        characters.save(valid)
        val resolved = modelResolver.text(resolver.resolve(c))!!
        assertEquals("character", resolved.source)
        assertEquals(model.id, resolved.model.id)
    }

    @Test fun invalidExplicitResearchModelDoesNotSilentlyUseTheTextModel() = runBlocking {
        val project = Project(id = "research-owner", name = "Research", researchModel = "${provider.id}|removed-research")
        dao.save(project)
        val scope = resolver.resolve(Conversation.project(project.id))
        assertNull(modelResolver.research(scope))
        dao.save(project.copy(researchModel = ""))
        assertEquals(model.id, modelResolver.research(resolver.resolve(Conversation.project(project.id)))?.model?.id)
    }

    @Test fun anUnsupportedSelectedVideoModelIsNotExecutableOrReplacedSilently() = runBlocking {
        val fakeVideo = ModelEntity(providerId = provider.id, id = "unavailable-video", name = "Unavailable video",
            raw = """{"id":"unavailable-video","architecture":{"input_modalities":["text"],"output_modalities":["video"]}}""")
        dao.saveModels(listOf(fakeVideo))
        prefs.set("videoModel", "${provider.id}|${fakeVideo.id}")
        assertNull(modelResolver.video(resolver.resolve(Conversation.main())))
        val realVideo = ModelEntity(providerId = provider.id, id = "working-video", name = "Working video",
            raw = """{"id":"working-video","_api":"videos","supported_durations":[4]}""")
        dao.saveModels(listOf(realVideo))
        prefs.set("videoModel", "${provider.id}|${realVideo.id}")
        assertEquals(realVideo.id, modelResolver.video(resolver.resolve(Conversation.main()))?.model?.id)
    }

    @Test
    fun legacyNullableFieldsCannotWidenScope() {
        // A MAIN conversation that happens to carry a stale projectId must not get project context.
        val tampered = Conversation(projectId = "pa")
        assertOnly(send(tampered), emptySet())
        // An AGENT conversation grouped under project A still uses its agent's own project (none).
        val a = runBlocking { dao.agent("ga")!! }
        assertOnly(send(Conversation.agent(a).copy(projectId = "pb")), setOf("SECRET_AGENT_A_111", "SECRET_MEMORY_AGENT_A_555"))
    }

    @Test
    fun deletedOwnerCannotSilentlyBecomeAGlobalChat() {
        val c = Conversation(type = ConversationType.CHARACTER.name, ownerId = "missing")
        runBlocking { dao.save(c) }
        val scope = runBlocking { resolver.resolve(c.id) }
        assertTrue(scope is ConversationScope.Orphaned)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Hello"))
            val before = TestServer.requests.size
            withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
            assertEquals(before, TestServer.requests.size)
            assertNull(modelResolver.text(scope))
        }
    }

    @Test
    fun conversationTypeSurvivesReload() {
        val alice = runBlocking { characters.character("ca")!! }
        val c = Conversation.character(alice)
        runBlocking { dao.save(c) }
        val reloaded = runBlocking { dao.conversation(c.id)!! }
        assertEquals(ConversationType.CHARACTER, reloaded.kind)
        assertEquals("ca", reloaded.characterId)
        assertNull(reloaded.agentId)
    }

    @Test
    fun effectiveModelPrefersConversationThenOwnerThenGlobal() {
        runBlocking {
            characters.save(characters.character("ca")!!.copy(textModel = "or|google/gemini-3.8-flash"))
            val c = Conversation.character(characters.character("ca")!!)
            dao.save(c)
            val resolverModels = dev.flak.ai.domain.context.ModelResolver(ModelRepository(dao, prefs, dev.flak.ai.network.ProviderClient(credentials, TestServer.client())), prefs)
            assertEquals("google/gemini-3.8-flash", resolverModels.text(resolver.resolve(c))!!.model.id)
            dao.save(c.copy(modelOverride = "or|x-ai/grok-4.7"))
            assertEquals("x-ai/grok-4.7", resolverModels.text(resolver.resolve(c.id))!!.model.id)
            assertEquals("anthropic/claude-opus-5.5", resolverModels.text(resolver.resolve(Conversation.main()))!!.model.id)
        }
    }

    @Test
    fun contextReportIsStoredWithAnswer() {
        val alice = runBlocking { characters.character("ca")!! }
        val c = Conversation.character(alice)
        send(c)
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        val report = JSONObject(answer.meta).getJSONObject("context")
        assertEquals("Character", report.getString("type"))
        assertTrue(report.getBoolean("characterCanon"))
        assertFalse(report.getBoolean("projectContext"))
        assertEquals(1, report.getInt("memories"))
    }
}
