package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.DEFAULT_CONTEXT_STRATEGY
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.domain.estimateTokens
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
 * Global context-pipeline audit (2026-10-05). Every assertion reads the body the mock provider
 * actually received, never an intermediate structure: system/instructions, the current request,
 * chronological role order, compaction of long chats, memory priority, media/tool turns, chat and
 * character isolation, retry and model switches, and service-only runtime facts.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ContextPipelineTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var reply = "Ok."

    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")
    private fun isService(body: String) = isSummary(body) || body.contains("CHARACTER_TURN_DECISION") ||
        body.contains("RUNTIME_TRUTH_CHECK") || body.contains("You maintain long-term memory")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                // The summarizer tells what the new turns add (CTX-13): a marker plus every FACT_ token of its NEW TURNS.
                isSummary(body) -> TestServer.sse(Fixtures.chunk("SUMMARY_TEXT " + Regex("FACT_[A-Z]+").findAll(body.substringAfter("NEW TURNS:")).map { it.value }.distinct().joinToString(" ")), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    /** Sends [text] as the user and returns the answer request the provider received. */
    private fun send(c: Conversation, text: String, settings: ChatSettings = ChatSettings(), with: ModelEntity = model, regenerate: Boolean = false): JSONObject = runBlocking {
        if (text.isNotEmpty()) dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id) ?: c, provider, with, settings, regenerate)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).last { !isService(it) })
    }

    private fun messages(body: JSONObject): List<JSONObject> = body.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun system(body: JSONObject) = messages(body).first().also { assertEquals("system", it.getString("role")) }.getString("content")
    private fun dialogue(body: JSONObject) = messages(body).drop(1)

    private suspend fun seed(c: Conversation, n: Int, text: (Int) -> String = { "chat line $it" }) {
        dao.save(c)
        repeat(n) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = text(i), status = "Completed")) }
    }

    private suspend fun storedSummary(c: Conversation) = IncrementalSummary.decode(prefs.values.first()["summaryState.${c.id}"])

    @Test
    fun compactionIsTheDefaultStrategy() {
        assertEquals(ContextStrategy.SUMMARY_PLUS_RECENT, DEFAULT_CONTEXT_STRATEGY)
        assertEquals(DEFAULT_CONTEXT_STRATEGY, ChatSettings().strategy)
        assertEquals(DEFAULT_CONTEXT_STRATEGY, ChatSettings.resolve(emptyMap(), ChatConfig(), canWeb = false).strategy)
        assertEquals("an explicit choice is kept", ContextStrategy.LAST_N_MESSAGES,
            ChatSettings.resolve(mapOf("context" to "LAST_N_MESSAGES"), ChatConfig(), canWeb = false).strategy)
    }

    @Test
    fun shortChatSendsSystemThenTheDialogueInOrderEndingWithTheRequest() {
        val c = Conversation.main()
        runBlocking { seed(c, 6) }
        val body = send(c, "What did we say first?")
        assertTrue(system(body).contains("## Default response language\nReply in the language of the user's latest message"))
        val dialogue = dialogue(body)
        assertEquals(listOf("user", "assistant", "user", "assistant", "user", "assistant", "user"), dialogue.map { it.getString("role") })
        assertEquals((0 until 6).map { "chat line $it" } + "What did we say first?", dialogue.map { it.getString("content") })
        assertTrue("a short chat needs no compaction request", bodies.none(::isSummary))
    }

    @Test
    fun aLongChatCompactsOlderTurnsAndKeepsEveryLaterTurnVerbatim() {
        val c = Conversation.main()
        runBlocking { seed(c, 120) { i -> if (i == 0) "FACT_BUBLYK my dog is named Bublyk" else "chat line $i" } }
        val first = send(c, "How are you?")
        // The first turn of a long chat does not wait for compaction; it starts in the background. Until the summary stands
        // for the older turns they travel verbatim (CTX-01): before, the window cut them and they were in neither form.
        assertTrue("the oldest turn travels verbatim until it is summarized", first.toString().contains("FACT_BUBLYK my dog is named Bublyk"))
        val summaryRequest = bodies.first(::isSummary)
        assertTrue("the oldest fact goes into the summary", summaryRequest.contains("FACT_BUBLYK my dog is named Bublyk"))
        val stored = runBlocking { storedSummary(c) }!!
        assertEquals("the oldest fact opens the account", "SUMMARY_TEXT FACT_BUBLYK", stored.parts.first())

        val second = send(c, "What is my dog called?")
        assertEquals(1, Regex("SUMMARY_TEXT FACT_BUBLYK").findAll(system(second)).count())
        val texts = dialogue(second).map { it.getString("content") }
        val through = runBlocking { dao.message(stored.summaryThroughMessageId) }!!
        assertFalse("a summarized turn is never sent twice", texts.contains(through.text))
        val history = runBlocking { dao.history(c.id) }
        val firstAfter = history[history.indexOfFirst { it.id == through.id } + 1]
        assertTrue("the turn right after the summary cursor is still sent", texts.contains(firstAfter.text))
        assertEquals("What is my dog called?", texts.last())
    }

    @Test
    fun aPendingCompactionNeverLeavesAGapAndCostsNoRequestPerTurn() {
        val c = Conversation.main()
        runBlocking {
            seed(c, 30)
            // A summary that covers turns 0..9; the window is 4 messages.
            val row = dao.summaryWindow(c.id, 30).first { it.message.text == "chat line 9" }
            prefs.set("summaryState.${c.id}", IncrementalSummary("SUMMARY_TEXT earlier", cursor = row.seq, summaryThroughMessageId = row.message.id).encode())
        }
        val body = send(c, "Next?", ChatSettings(limit = 4))
        val texts = dialogue(body).map { it.getString("content") }
        assertTrue(system(body).contains("SUMMARY_TEXT earlier"))
        assertFalse(texts.contains("chat line 9"))
        // Before: only the last 3 turns travelled, so turns 10..26 were in neither place.
        (10 until 30).forEach { assertTrue("chat line $it must travel verbatim", texts.contains("chat line $it")) }
        assertTrue("fewer than a full batch of new turns does not start a summary request", bodies.none(::isSummary))
    }

    @Test
    fun aSummaryOfDeletedTurnsIsNotSentAfterAnEdit() {
        val c = Conversation.main()
        runBlocking {
            seed(c, 8)
            val row = dao.summaryWindow(c.id, 8).first { it.message.text == "chat line 3" }
            prefs.set("summaryState.${c.id}", IncrementalSummary("SUMMARY_TEXT stale edited history", cursor = row.seq, summaryThroughMessageId = row.message.id).encode())
            // Edit deletes the edited turn and everything after it.
            dao.history(c.id).drop(3).forEach { dao.delete(it) }
        }
        val body = send(c, "Edited question")
        assertFalse(system(body).contains("stale edited history"))
        assertEquals(listOf("chat line 0", "chat line 1", "chat line 2", "Edited question"), dialogue(body).map { it.getString("content") })
    }

    @Test
    fun theSummarySourceSkipsStoppedRepliesAndServiceBlocks() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "FACT_KEEP the budget is 500"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "PARTIAL_STOPPED_PROSE the budget is 900", status = "Cancelled"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Noted <runtime>[FlaK internal note]</runtime>", status = "Completed"))
            repeat(70) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "chat line $i", status = "Completed")) }
        }
        send(c, "Continue")
        val summaryRequest = bodies.first(::isSummary)
        assertTrue(summaryRequest.contains("FACT_KEEP the budget is 500"))
        assertFalse("a stopped reply is not a fact", summaryRequest.contains("PARTIAL_STOPPED_PROSE"))
        assertTrue(summaryRequest.contains("reply was not completed"))
        assertFalse("service blocks never reach the summarizer", summaryRequest.contains("FlaK internal note"))
    }

    @Test
    fun videoTurnsAreRuntimeFactsInHistoryAndNeverSpokenBack() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Make a video of the sea", meta = "{\"mode\":\"video\"}"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "", status = "Completed", meta = JSONObject().put("mode", "video").put("video", "video/mp4|/tmp/sea.mp4").toString()))
            dao.save(Message(conversationId = c.id, role = "user", text = "And one of the forest", meta = "{\"mode\":\"video\"}"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "", status = "Failed", meta = JSONObject().put("mode", "video").put("error", JSONObject().put("kind", "ProviderError")).toString()))
        }
        reply = "<runtime>[FlaK delivered a generated video in this turn.]</runtime>Glad you liked the sea."
        val body = send(c, "The sea one was great!")
        val dialogue = dialogue(body)
        // FlaK's notes, never the assistant's turns (an OpenAI-compatible server: a user turn that says whose it is).
        assertEquals(listOf("user", "user", "user", "user", "user"), dialogue.map { it.getString("role") })
        assertEquals("(FlaK, the app — not the user's words) [FlaK delivered a generated video in this turn.]", dialogue[1].getString("content"))
        assertTrue(dialogue[3].getString("content").startsWith("(FlaK, the app — not the user's words) [No video was delivered in this turn: the video request failed."))
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("the runtime channel never becomes the visible or stored reply", "Glad you liked the sea.", answer.text)
    }

    @Test
    fun conflictingMemoriesAreOrderedByWhenTheyWereRecorded() {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val ch = Character(id = "mem-order", name = "Lia", memoryMode = "MANUAL")
        val c = Conversation.character(ch)
        runBlocking {
            characters.save(ch)
            dao.save(c)
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "User moved to Lviv", importance = 3, created = now - day, updated = now - day))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "User lives in London", importance = 5, created = now - 40 * day, updated = now - 40 * day))
        }
        val system = system(send(c, "Do you remember where I live, London or Lviv?"))
        val london = system.indexOf("User lives in London")
        val lviv = system.indexOf("User moved to Lviv")
        assertTrue(london >= 0 && lviv >= 0)
        assertTrue("older fact first, newer fact last", london < lviv)
        assertTrue(system.contains("the later-recorded one is current"))
        assertTrue(Regex("- \\[\\d{4}-\\d{2}-\\d{2}] User moved to Lviv").containsMatchIn(system))
    }

    @Test
    fun aReplyThatLandedAfterTheRequestNeverPrecedesIt() {
        val c = Conversation.main()
        runBlocking {
            seed(c, 2)
            dao.save(Message(conversationId = c.id, role = "user", text = "Current question"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "LATE_MEDIA_MESSAGE", status = "Completed"))
        }
        val dialogue = dialogue(send(c, ""))
        assertEquals("Current question", dialogue.last().getString("content"))
        assertFalse(dialogue.any { it.getString("content") == "LATE_MEDIA_MESSAGE" })
    }

    @Test
    fun chatsAndCharactersNeverSeeEachOthersHistoryOrSummary() {
        val a = Character(id = "iso-a", name = "Ann", memoryMode = "OFF")
        val b = Character(id = "iso-b", name = "Ben", memoryMode = "OFF")
        val chatA = Conversation.character(a)
        val chatB = Conversation.character(b)
        val chatA2 = Conversation.character(a)
        val main = Conversation.main()
        runBlocking {
            characters.save(a); characters.save(b)
            seed(chatA, 4) { "HISTORY_A_$it" }
            seed(chatB, 2) { "history b $it" }
            seed(chatA2, 2) { "second chat $it" }
            seed(main, 2) { "main $it" }
            val row = dao.summaryWindow(chatA.id, 4).first { it.message.text == "HISTORY_A_1" }
            prefs.set("summaryState.${chatA.id}", IncrementalSummary("SUMMARY_A_PRIVATE", cursor = row.seq, summaryThroughMessageId = row.message.id).encode())
        }
        assertTrue(send(chatA, "hi").toString().contains("SUMMARY_A_PRIVATE"))
        listOf(chatB, chatA2, main).forEach { other ->
            val body = send(other, "hello").toString()
            assertFalse(body.contains("HISTORY_A_"))
            assertFalse(body.contains("SUMMARY_A_PRIVATE"))
        }
        assertFalse("another character's identity never leaks", send(chatB, "who?").toString().contains("You are Ann"))
    }

    @Test
    fun aModelSwitchKeepsTheSameCompactedContext() {
        val c = Conversation.main()
        val other = runBlocking { dao.catalog(provider.id).first { it.id == "openai/gpt-6-luna" } }
        runBlocking {
            seed(c, 10)
            val row = dao.summaryWindow(c.id, 10).first { it.message.text == "chat line 3" }
            prefs.set("summaryState.${c.id}", IncrementalSummary("SUMMARY_TEXT before switch", cursor = row.seq, summaryThroughMessageId = row.message.id).encode())
        }
        val before = send(c, "First model")
        val after = send(c, "Second model", with = other)
        assertEquals("openai/gpt-6-luna", after.getString("model"))
        assertTrue(system(after).contains("SUMMARY_TEXT before switch"))
        val earlier = dialogue(before).map { it.getString("content") }
        val later = dialogue(after).map { it.getString("content") }
        assertEquals("the same history continues after the switch", earlier, later.take(earlier.size))
        assertEquals("Second model", later.last())
    }

    @Test
    fun retrySendsTheRequestOnceWithoutTheReplacedAnswer() {
        val c = Conversation.main()
        runBlocking {
            seed(c, 2)
            dao.save(Message(conversationId = c.id, role = "user", text = "Retry me"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "OLD_ANSWER", status = "Completed"))
        }
        val dialogue = dialogue(send(c, "", regenerate = true))
        assertEquals(1, dialogue.count { it.getString("content") == "Retry me" })
        assertEquals("Retry me", dialogue.last().getString("content"))
        assertFalse(dialogue.any { it.getString("content") == "OLD_ANSWER" })
    }

    @Test
    fun toolRecordsAndFailedRepliesStayOutOfLaterTurns() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Search the weather"))
            dao.save(Message(conversationId = c.id, role = "tool", text = "{\"name\":\"web_search\",\"result\":\"TOOL_PAYLOAD_RAW\"}"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "It is sunny.", status = "Completed"))
            dao.save(Message(conversationId = c.id, role = "user", text = "Thanks"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "FAILED_PARTIAL", status = "Failed"))
        }
        val body = send(c, "And tomorrow?").toString()
        assertFalse(body.contains("TOOL_PAYLOAD_RAW"))
        assertFalse(body.contains("FAILED_PARTIAL"))
        assertTrue(body.contains("It is sunny."))
    }

    /** «Продовжити» after Stop or a broken stream: the model goes on from the text the user sees, and only from that one. */
    @Test
    fun continueCarriesTheReplyItContinuesAndNoOtherStoppedOne() {
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "First question"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "OLD_STOPPED_PARTIAL", status = "Cancelled"))
            dao.save(Message(conversationId = c.id, role = "user", text = "Write the plan"))
            val broken = Message(conversationId = c.id, role = "assistant", text = "BROKEN_PARTIAL step one", status = "Failed")
            dao.save(broken)
            dao.save(Message(conversationId = c.id, role = "user", text = "Продовжуй", meta = JSONObject().put(dev.flak.ai.domain.context.CONTINUES_META, broken.id).toString()))
        }
        val turns = dialogue(send(c, ""))
        assertEquals(listOf("user", "user", "assistant", "user"), turns.map { it.getString("role") })
        assertEquals("BROKEN_PARTIAL step one", turns[2].getString("content"))
        assertEquals("Продовжуй", turns[3].getString("content"))
        assertFalse(turns.toString().contains("OLD_STOPPED_PARTIAL"))
    }

    @Test
    fun explicitLastNKeepsItsWindowWithoutCompaction() {
        val c = Conversation.main()
        runBlocking { seed(c, 100) }
        val body = send(c, "Q", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 10))
        assertEquals(10, dialogue(body).size)
        assertTrue(bodies.none(::isSummary))
    }


    // ---- Follow-up retrieval and budget-aware fitting (post-RC12) ----

    /** A text model with a small window; max output is unknown, so 4096 tokens are reserved. */
    private fun smallWindowModel(window: Int): ModelEntity = runBlocking {
        val raw = JSONObject().put("id", "test/small-window").put("name", "Small Window").put("_api", "chat").put("context_length", window)
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text")))
        ModelEntity(provider.id, "test/small-window", "Small Window", raw.toString(), false).also { dao.saveModels(listOf(it)) }
    }

    private fun requestTokens(body: JSONObject) = messages(body).sumOf { estimateTokens(it.get("content").toString()) }

    private fun attachment(name: String, text: String): String {
        val file = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, name).apply { writeText(text) }
        return JSONObject().put("files", JSONArray().put(JSONObject().put("name", name).put("path", file.absolutePath).put("mime", "text/plain"))).toString()
    }

    /** About [chars] of filler that shares no terms with the test questions. */
    private fun filler(chars: Int) = (0 until chars / 60).joinToString("\n\n") { "Lorem ipsum dolor sit amet, consectetur adipiscing elit $it." }

    @Test
    fun aShortFollowUpRetrievesMemoryThroughThePreviousTurn() {
        val ch = Character(id = "follow-mem", name = "Lia", memoryMode = "MANUAL")
        val c = Conversation.character(ch)
        runBlocking {
            characters.save(ch)
            dao.save(c)
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "Сестра користувача Character 8 живе у Львові й працює лікаркою", importance = 3))
            dao.save(Message(conversationId = c.id, role = "user", text = "Розкажи, що ти знаєш про мою сестру Олену"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Вона дуже турботлива.", status = "Completed"))
        }
        assertTrue("«а чому?» retrieves the memory of the topic it follows", system(send(c, "а чому?")).contains("Сестра користувача Character 8"))
        // A self-contained new topic is retrieved for on its own, without the previous turn.
        assertFalse(system(send(c, "Порадь хороший фільм на сьогоднішній вечір")).contains("Сестра користувача Character 8"))
    }

    @Test
    fun aFollowUpRetrievesProjectFilesThroughThePreviousTurn() {
        val project = Project(id = "follow-proj", name = "Coffee")
        val c = Conversation.project(project.id)
        runBlocking {
            dao.save(project)
            dao.saveDocument(Document(projectId = project.id, name = "roasting.md", text = "Roasting coffee beans: ROAST_GUIDE_777 keep the drum at 200 degrees.", source = "roasting.md"))
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "How do I roast coffee beans?"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Start with green beans.", status = "Completed"))
        }
        assertTrue(system(send(c, "and then?")).contains("ROAST_GUIDE_777"))
    }

    @Test
    fun aLargeEarlierAttachmentIsExcerptedToItsRelevantPassagesWithinTheWindow() {
        val small = smallWindowModel(8_000)
        val budget = 8_000 - 4_096
        val c = Conversation.main()
        val contract = filler(60_000) + "\n\nPENALTY_CLAUSE_17: a late delivery penalty is five percent per week.\n\n" + filler(60_000)
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Here is the contract.", meta = attachment("contract.txt", contract)))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "I have read it.", status = "Completed"))
        }
        val body = send(c, "What does the contract say about the late delivery penalty?", with = small)
        val text = body.toString()
        assertTrue("the relevant passage survives", text.contains("PENALTY_CLAUSE_17"))
        assertTrue(text.contains("[Excerpt: passages most relevant to this request"))
        assertTrue("the request fits the window: ${requestTokens(body)} > $budget", requestTokens(body) <= budget)
        assertEquals("What does the contract say about the late delivery penalty?", dialogue(body).last().getString("content"))
        val report = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.meta
        assertTrue(report.contains("attached file(s) shortened to fit"))
    }

    @Test
    fun theCurrentRequestTextStaysWholeWhenItsOwnAttachmentIsTooLarge() {
        val small = smallWindowModel(8_000)
        val c = Conversation.main().also { runBlocking { dao.save(it) } }
        val question = "Summarize the section about WARRANTY_TERMS_42 and nothing else. " + "Keep it short. ".repeat(20)
        val manual = filler(80_000) + "\n\nWARRANTY_TERMS_42: the warranty lasts two years.\n\n" + filler(80_000)
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = question, meta = attachment("manual.txt", manual))) }
        val body = send(c, "", with = small)
        val last = dialogue(body).last().getString("content")
        assertTrue("the request text is sent whole", last.endsWith(question))
        assertTrue(last.contains("WARRANTY_TERMS_42: the warranty lasts two years."))
        assertTrue(requestTokens(body) <= 8_000 - 4_096)
    }

    @Test
    fun aSmallWindowDropsRecentTurnsThatDoNotFitInsteadOfOverflowing() {
        val small = smallWindowModel(6_000)
        val budget = 6_000 - 4_096
        val c = Conversation.main()
        runBlocking { seed(c, 8) { i -> "RECENT_$i " + "words ".repeat(400) } }
        val body = send(c, "Short question?", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 40), with = small)
        val texts = dialogue(body).map { it.getString("content") }
        assertTrue("before: the last 4 turns were forced in at ~${4 * 800} tokens", requestTokens(body) <= budget)
        assertEquals("Short question?", texts.last())
        assertTrue("the newest earlier turn is kept", texts.any { it.startsWith("RECENT_7") })
        assertFalse("an older turn is not kept while a newer one was dropped", texts.any { it.startsWith("RECENT_0") })
    }
}
