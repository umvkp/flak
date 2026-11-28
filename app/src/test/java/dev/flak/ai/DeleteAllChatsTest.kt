package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * Regression (Pixel 10, RC10): after Налаштування → «Видалити всі чати» the character chat
 * «Character 2» stayed in Недавні.
 *
 * Root cause: after a character or agent reply, memory extraction runs in the background. It read
 * the chat before the call and then saved that copy with an upsert (`dao.save(c.copy(memoryConfig
 * = …))`). When the chats were deleted while the call was still running, the upsert inserted the
 * deleted chat again, empty, under the character's name. Chat-settings writes from the open chat
 * did the same. Writes to an existing chat now only update it and never create one.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DeleteAllChatsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var cleanup: CleanupRepository
    @Inject lateinit var runs: RunDao
    @Inject lateinit var jobs: GenerationJobDao

    private val extractionStarted = CountDownLatch(1)
    private val deleted = CountDownLatch(1)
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
                body.contains("You maintain long-term memory") -> {
                    // The extraction is still in flight when the user deletes every chat.
                    extractionStarted.countDown()
                    deleted.await(20, TimeUnit.SECONDS)
                    MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant")
                        .put("content", JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "User loves strong coffee").put("type", "PREFERENCE").put("importance", 3))).toString())))).toString())
                }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk("Запам'ятала, котику."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    @Test
    fun deletedCharacterAndAgentChatsAreNotRecreatedByWorkStillRunning() = runBlocking {
        val character = Character(id = "character2", name = "Character 2", instructions = "Ти Character 2.", memoryMode = "AUTOMATIC")
        characters.save(character)
        dao.save(Agent(id = "helper", name = "Помічник", instruction = "Допомагай."))
        val chat = Conversation.character(character).also { dao.save(it) }
        val agentChat = Conversation.agent(dao.agent("helper")!!).also { dao.save(it) }
        dao.save(Conversation(title = "Звичайний чат"))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Запам'ятай: я люблю міцну каву"))
        withTimeout(20_000) { engine.generate(chat, provider, model, ChatSettings(), false)!!.join() }
        assertTrue("memory extraction is running", extractionStarted.await(20, TimeUnit.SECONDS))

        assertEquals(3, cleanup.deleteAllChats())
        // The open chat's settings write races the deletion too.
        dao.update(agentChat.copy(chatConfig = ChatConfig(memory = false).toJson()))
        deleted.countDown()
        withTimeout(20_000) { engine.background.first { it == 0 } }

        assertTrue("Недавні is empty", dao.conversations().first().isEmpty())
        assertTrue(dao.history(chat.id).isEmpty())
        assertNotNull("the character stays", characters.character("character2"))
        assertNotNull("the agent stays", dao.agent("helper"))
    }

    /** Concurrency audit №10: deleting one chat was three separate writes; it is one transaction, like «delete all». */
    @Test
    fun deletingOneChatTakesItsTopicsAndKeepsItsPhotosDetached() = runBlocking {
        val character = Character(id = "one-del", name = "Character 2", instructions = "Ти Character 2.")
        characters.save(character)
        val gone = Conversation.character(character).also { dao.save(it) }
        val kept = Conversation.character(character).also { dao.save(it) }
        listOf(gone, kept).forEach { c ->
            characters.save(CharacterPhoto(imageId = "img-${c.id}", characterId = character.id, conversationId = c.id, photoType = "SELFIE"))
            characters.save(OpenLoop(characterId = character.id, conversationId = c.id, summary = "topic ${c.id}"))
            runs.save(AgentRun(id = "run-${c.id}", agentId = null, conversationId = c.id, messageId = "m"))
            runs.save(AgentRunStep(runId = "run-${c.id}", type = "MODEL", name = "x", input = ""))
        }
        dao.deleteChat(gone.id)
        assertNull(dao.conversation(gone.id))
        assertNotNull(dao.conversation(kept.id))
        // PHOTO-OWN-01: her photo from the deleted chat stays hers, detached; its picture is still in the gallery.
        val photos = characters.recentPhotos(character.id, 50).associate { it.imageId to it.conversationId }
        assertEquals(mapOf("img-${gone.id}" to "", "img-${kept.id}" to kept.id), photos)
        assertEquals(listOf(kept.id), characters.openLoops(character.id, 50).map { it.conversationId })
        assertNotNull("the character stays", characters.character(character.id))
        assertNull("its agent runs go with it (no foreign key)", runs.run("run-${gone.id}"))
        assertNotNull(runs.run("run-${kept.id}"))
    }

    /** Data-layer audit: settled jobs and runs of deleted chats were kept forever. */
    @Test
    fun housekeepingDropsOldSettledJobsAndOrphanRunsOnly() = runBlocking {
        val chat = Conversation(title = "Jobs").also { dao.save(it) }
        val old = System.currentTimeMillis() - 40L * 24 * 3_600_000
        jobs.save(GenerationJob(id = "done-old", conversationId = chat.id, state = "COMPLETED", updated = old))
        jobs.save(GenerationJob(id = "failed-old", conversationId = chat.id, state = "FAILED", updated = old))
        jobs.save(GenerationJob(id = "done-new", conversationId = chat.id, state = "COMPLETED"))
        assertEquals(1, jobs.pruneSettled(System.currentTimeMillis() - 30L * 24 * 3_600_000))
        assertNull(jobs.job("done-old"))
        assertNotNull("a failure stays for its notice", jobs.job("failed-old"))
        assertNotNull(jobs.job("done-new"))
        runs.save(AgentRun(id = "orphan", agentId = null, conversationId = "deleted-long-ago", messageId = "m"))
        runs.save(AgentRun(id = "live", agentId = null, conversationId = chat.id, messageId = "m"))
        assertEquals(1, dao.deleteOrphanRuns())
        assertNull(runs.run("orphan"))
        assertNotNull(runs.run("live"))
    }
}
