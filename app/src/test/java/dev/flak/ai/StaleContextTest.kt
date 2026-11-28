package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.IncrementalSummary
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
 * Nothing the user removed comes back through stored context: a summary that told a deleted turn,
 * the summary text of a deleted chat, a character's state from replies an edit removed.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class StaleContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var cleanup: dev.flak.ai.domain.CleanupRepository

    private val chats = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val summaries = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var holdSummary = false
    private val summaryStarted = CountDownLatch(1)
    private val releaseSummary = CountDownLatch(1)
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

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
                body.contains("Update the earlier-conversation summary") -> {
                    summaries += body
                    summaryStarted.countDown()
                    if (holdSummary) releaseSummary.await(10, TimeUnit.SECONDS)
                    // The summary tells exactly the marked facts it was given.
                    TestServer.sse(Fixtures.chunk("SUMMARY " + Regex("FACT_[A-Z]+").findAll(body).map { it.value }.distinct().joinToString(" ")), Fixtures.finish(), "[DONE]")
                }
                body.contains("You maintain long-term memory") -> plain(JSONObject().put("memories", JSONArray())
                    .put("stances", JSONArray().put(JSONObject().put("topic", "кава").put("kind", "PREFERENCE").put("position", "STANCE_FROM_EDITED_AWAY_REPLY")))
                    .put("state", JSONObject().put("mood", "EDITED_AWAY_MOOD")).toString())
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { chats += body; TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    /** A long main chat whose turn 10 holds the fact the user will delete. */
    private fun longChat(): Pair<Conversation, Message> = runBlocking {
        val c = Conversation.main().also { dao.save(it) }
        var secret: Message? = null
        repeat(120) { i ->
            val m = Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", status = "Completed",
                text = when (i) { 0 -> "FACT_KEPT my dog is Bublyk"; 10 -> "FACT_DELETED my bank PIN hint is the cat's birthday"; else -> "chat line $i" })
            dao.save(m)
            if (i == 10) secret = m
        }
        c to secret!!
    }

    private suspend fun turn(c: Conversation, text: String) {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join() }
    }

    private suspend fun idle() = withTimeout(20_000) { engine.background.first { it == 0 } }

    /** [dev.flak.ai.ui.chat.ChatViewModel.delete], minus the parts unrelated to context. */
    private suspend fun deleteLikeTheChat(m: Message) {
        engine.forgetSummaryCovering(m)
        dao.delete(m)
    }

    @Test
    fun aTurnDeletedWhileARefreshReadItNeverReturnsThroughTheSummary() = runBlocking {
        holdSummary = true
        val (c, secret) = longChat()
        turn(c, "How are you?")
        assertTrue("a compaction read the history", summaryStarted.await(10, TimeUnit.SECONDS))
        assertTrue(summaries.first().contains("FACT_DELETED"))
        // The user deletes the message while that request is still running.
        deleteLikeTheChat(secret)
        releaseSummary.countDown()
        idle()

        turn(c, "What do you remember?")
        idle()
        assertFalse("the deleted turn does not come back as the summary", chats.last().contains("FACT_DELETED"))
        // Rebuilt from what is left: the next compaction tells the kept fact only.
        assertTrue(summaries.last().contains("FACT_KEPT"))
        assertFalse(summaries.last().contains("FACT_DELETED"))
    }

    @Test
    fun aCoveredTurnDeletedByAnyPathDropsTheSummaryThatToldIt() = runBlocking {
        val (c, secret) = longChat()
        turn(c, "How are you?")
        idle()
        val stored = IncrementalSummary.decode(prefs.values.first()["summaryState.${c.id}"])!!
        assertTrue(stored.coveredCount > 0)
        turn(c, "Still there?")
        idle()
        assertTrue("the summary is in use", chats.last().contains("FACT_DELETED"))

        // Deleted without the chat screen's own bookkeeping (another path, an older client).
        dao.delete(secret)
        turn(c, "And now?")
        idle()
        assertFalse(chats.last().contains("FACT_DELETED"))
    }

    /**
     * A reply the summary had read as the character's words is marked out of role later (the extraction,
     * or the user): the summary is rebuilt, so a refusal does not live on as «her limit» (Pixel 10, 2026-10-11).
     */
    @Test
    fun aReplyMarkedOutOfRoleAfterTheSummaryRebuildsIt() = runBlocking {
        val c = Conversation.main().also { dao.save(it) }
        var refusal: Message? = null
        repeat(120) { i ->
            val m = Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", status = "Completed",
                text = when (i) { 0 -> "FACT_KEPT my dog is Bublyk"; 11 -> "FACT_REFUSAL that is my limit, I hold it"; else -> "chat line $i" })
            dao.save(m)
            if (i == 11) refusal = m
        }
        turn(c, "How are you?")
        idle()
        turn(c, "Still there?")
        idle()
        assertTrue("the summary is in use", chats.last().contains("FACT_REFUSAL"))
        dao.messageMeta(refusal!!.id, JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "extraction")
            .put(dev.flak.ai.domain.OUT_OF_ROLE_AT, System.currentTimeMillis()).toString())
        turn(c, "And now?")
        idle()
        // The summary that told the refusal as the conversation is no longer sent. While it is rebuilt every turn travels
        // verbatim (CTX-01: no turn in neither form); in a main chat a refusal is the assistant's own reply, said as it was.
        assertFalse("the stale summary is not sent", chats.last().contains("SUMMARY FACT_KEPT FACT_REFUSAL"))
        assertTrue("rebuilt from what stays the conversation", summaries.last().contains("FACT_KEPT"))
        assertFalse("the rebuilt summary does not retell the refusal", summaries.last().contains("FACT_REFUSAL that is my limit"))
    }

    @Test
    fun aSummaryWrittenBeforeTheCountExistedIsStillUsed() = runBlocking {
        val (c, _) = longChat()
        val through = dao.history(c.id)[60]
        val legacyState = JSONObject().put("format", 4).put("text", "SUMMARY FACT_OLDFORMAT").put("cursor", dao.rowid(through.id)!!)
            .put("summaryThroughMessageId", through.id).toString()
        prefs.set("summaryState.${c.id}", legacyState)
        assertEquals(-1, IncrementalSummary.decode(legacyState)!!.coveredCount)
        turn(c, "Hello again")
        idle()
        assertTrue("compatible with summaries stored by earlier versions", chats.last().contains("FACT_OLDFORMAT"))
    }

    @Test
    fun deletedChatsLeaveNoSummaryTextOnTheDevice() = runBlocking {
        val kept = Conversation.main().also { dao.save(it) }
        val deleted = Conversation.main().also { dao.save(it) }
        val orphan = "gone-with-its-character"
        listOf(kept.id, deleted.id, orphan).forEach { id ->
            Preferences.CONVERSATION_KEYS.forEach { prefs.set(it + id, "SUMMARY of $id") }
        }
        prefs.set("catalogRefreshed.or", "1")

        // A single chat deleted from the drawer.
        dao.delete(deleted)
        prefs.forgetConversations(listOf(deleted.id))
        // Chats deleted with their owner, or by an older version: removed at the next start.
        // At least the orphan's four keys (earlier tests in this process may have left their own).
        assertTrue(prefs.pruneConversations(dao.conversations().first().map { it.id }.toSet()) >= 4)
        val left = prefs.values.first()
        assertTrue(Preferences.CONVERSATION_KEYS.all { left.containsKey(it + kept.id) })
        assertTrue(left.keys.none { it.endsWith(deleted.id) || it.endsWith(orphan) })
        assertEquals("other settings are untouched", "1", left["catalogRefreshed.or"])

        // «Видалити всі чати».
        cleanup.deleteAllChats()
        assertTrue(prefs.values.first().keys.none { k -> Preferences.CONVERSATION_KEYS.any { k.startsWith(it) } })
    }

    @Test
    fun anEditTakesBackTheCharacterStateOfTheRepliesItRemoves() = runBlocking {
        val ch = Character(id = "edit-undo", name = "Character 2", instructions = "Ти Character 2.")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"calm"}"""))
        val c = Conversation.character(ch).also { dao.save(it) }
        turn(c, "Запам'ятай: я люблю міцну каву")
        idle()
        assertTrue(StateSnapshot.parse(characters.state(ch.id)!!.state).stances.any { it.position == "STANCE_FROM_EDITED_AWAY_REPLY" })

        // ChatViewModel.edit: the edited user turn and every reply after it are replaced.
        val edited = dao.history(c.id).first { it.role == "user" }
        continuity.forgetReplies(ch.id, dao.history(c.id).filter { it.created >= edited.created })
        dao.deleteFrom(c.id, edited.created)

        val state = StateSnapshot.parse(characters.state(ch.id)!!.state)
        assertEquals("calm", state.mood)
        assertTrue(state.stances.none { it.position == "STANCE_FROM_EDITED_AWAY_REPLY" })
    }
}
