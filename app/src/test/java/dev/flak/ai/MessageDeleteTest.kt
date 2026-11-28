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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real, persistent message deletion ("Видалити" on the long-press menu) — `ChatViewModel.delete`
 * operates on the canonical DB row, never a Compose-only removal (mirrored here as [delete], since
 * a `@HiltViewModel` cannot be injected directly into a test). Covers persistence, adjacent
 * messages, branch independence (branching physically copies a message row, same image path, new
 * id — deleting one copy must never touch the other), active-generation cancel-before-delete
 * (reusing [ChatEngine.cancelAndJoin], the same authoritative mechanism as STOP), and independence
 * from separately persisted Character memory.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MessageDeleteTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val activeStates = setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        engine.networkRetryDelays = emptyList()
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    /** Exactly [dev.flak.ai.ui.chat.ChatViewModel.delete] (not injectable here: Hilt refuses to
     *  inject a @HiltViewModel class directly — it must come from a ViewModelProvider). */
    private fun delete(message: Message) = runBlocking {
        if (message.status in activeStates) engine.cancelAndJoin(message.conversationId)
        jobs.deleteForMessage(message.id)
        dao.delete(message)
    }

    @Test
    fun deletesAUserMessagePermanently() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val m = Message(conversationId = c.id, role = "user", text = "привіт")
        runBlocking { dao.save(m) }
        delete(m)
        assertNull(runBlocking { dao.message(m.id) })
    }

    @Test
    fun deletesAnAssistantMessagePermanently() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val m = Message(conversationId = c.id, role = "assistant", text = "привіт, чим допомогти?", status = "Completed")
        runBlocking { dao.save(m) }
        delete(m)
        assertNull(runBlocking { dao.message(m.id) })
    }

    @Test
    fun deletesALongStructuredAssistantResponseAsOneLogicalMessage() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val long = "# Заголовок\n\nАбзац тексту.\n\n- пункт 1\n- пункт 2\n\n```kotlin\nval x = 1\n```\n\nЗавершальний абзац."
        val m = Message(conversationId = c.id, role = "assistant", text = long, status = "Completed")
        runBlocking { dao.save(m) }
        delete(m)
        // One canonical row deleted as a whole, regardless of how many Markdown blocks it renders as.
        assertNull(runBlocking { dao.message(m.id) })
        assertTrue(runBlocking { dao.history(c.id) }.none { it.id == m.id })
    }

    @Test
    fun deletedMessageStaysDeletedAfterReload() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val m = Message(conversationId = c.id, role = "user", text = "видали мене")
        runBlocking { dao.save(m) }
        delete(m)
        // "Reload" = a fresh DAO read, same as recreating the screen/process would see.
        assertNull(runBlocking { dao.message(m.id) })
        assertTrue(runBlocking { dao.history(c.id) }.isEmpty())
    }

    @Test
    fun adjacentMessagesRemainIntactAfterDeletingOne() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val before = Message(conversationId = c.id, role = "user", text = "перше", created = 1)
        val target = Message(conversationId = c.id, role = "assistant", text = "друге", created = 2, status = "Completed")
        val after = Message(conversationId = c.id, role = "user", text = "третє", created = 3)
        runBlocking {
            dao.save(before)
            dao.save(target)
            dao.save(after)
        }
        delete(target)
        val remaining = runBlocking { dao.history(c.id) }
        assertEquals(listOf("перше", "третє"), remaining.map { it.text })
    }

    @Test
    fun deletingAMessageWithAGeneratedImageLeavesNoDanglingJobRow() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val m = Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/png|/tmp/does-not-need-to-exist.png").toString(), status = "Completed")
        runBlocking {
            dao.save(m)
            jobs.save(GenerationJob(conversationId = c.id, messageId = m.id, kind = GenerationJob.KIND_IMAGE, state = "COMPLETED"))
        }
        delete(m)
        assertNull(runBlocking { dao.message(m.id) })
        assertNull("no dangling GenerationJob row for the deleted message", runBlocking { jobs.forMessage(m.id) })
    }

    /**
     * "Гілка звідси" (branch) physically copies a message row into an independent conversation —
     * same `images`/text, a NEW id (see ChatViewModel.branch). The two rows share no identity, so
     * deleting one must never affect the other, even though both may point at the same image file.
     */
    @Test
    fun deletingAMessageInOneConversationNeverAffectsItsBranchCopy() {
        val original = Conversation().also { runBlocking { dao.save(it) } }
        val shared = Message(conversationId = original.id, role = "assistant", text = "спільна відповідь", images = JSONArray().put("image/png|/tmp/shared.png").toString(), status = "Completed")
        runBlocking { dao.save(shared) }
        val branch = Conversation().also { runBlocking { dao.save(it) } }
        val copy = shared.copy(id = uid(), conversationId = branch.id)
        runBlocking { dao.save(copy) }

        delete(shared)

        assertNull(runBlocking { dao.message(shared.id) })
        val stillThere = runBlocking { dao.message(copy.id) }
        assertNotNull("the branch's own copy is untouched", stillThere)
        assertEquals("спільна відповідь", stillThere!!.text)
        assertEquals("the shared image reference still resolves for the branch", shared.images, stillThere.images)
    }

    /**
     * DEVICE requirement: deleting a message that owns the conversation's ACTIVE generation must
     * cancel it first (through the same mechanism as STOP), never leave an orphan coroutine/provider
     * call still writing to a row that no longer exists.
     */
    @Test
    fun deletingAnActivelyGeneratingMessageCancelsItFirst() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "привіт")) }
        TestServer.handler = { TestServer.sse(Fixtures.chunk("х"), Fixtures.finish(), "[DONE]").setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        engine.generate(c, provider, model, ChatSettings())
        val assistant =
            runBlocking {
                withTimeout(10_000) {
                    var found: Message? = null
                    while (found == null) {
                        found = dao.history(c.id).lastOrNull { it.role == "assistant" }
                        if (found == null) delay(10)
                    }
                    found
                }
            }
        assertTrue("must actually be mid-generation for this test to mean anything", c.id in engine.active.value)

        delete(assistant!!)

        assertNull("the message is gone", runBlocking { dao.message(assistant!!.id) })
        assertTrue("no zombie active-job entry left behind", c.id !in engine.active.value)
    }

    /**
     * "Запам'ятати" persists a separate [MemoryRecord] with no foreign key to the message it came
     * from (`sourceMessageId` is a plain string field) — deleting the message must not touch it.
     */
    @Test
    fun deletingAMessageNeverDestroysIndependentlyPersistedCharacterMemory() {
        val character = Character(id = "mira", name = "Character 7", memoryMode = "MANUAL")
        runBlocking { characters.save(character) }
        val c = Conversation.character(character).also { runBlocking { dao.save(it) } }
        val m = Message(conversationId = c.id, role = "assistant", text = "важливий факт", status = "Completed")
        runBlocking {
            dao.save(m)
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = character.id, content = "важливий факт", sourceMessageId = m.id, sourceConversationId = c.id))
        }
        delete(m)
        assertNull(runBlocking { dao.message(m.id) })
        val remembered = runBlocking { memory.active("CHARACTER", character.id) }
        assertEquals("Запам'ятати memory is independent of the message it came from", 1, remembered.size)
        assertEquals("важливий факт", remembered.single().content)
    }
}
