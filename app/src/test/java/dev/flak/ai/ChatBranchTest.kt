package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray
import okhttp3.mockwebserver.MockResponse
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * dev.20 section 46: "Branch into new chat" must be a REAL conversation branch — a new
 * conversationId that inherits valid history/state up to the branch point ONLY, never future
 * turns, and evolves independently. This covers the four invariants the spec calls out
 * explicitly: history cutoff, entity identity preserved, an in-flight job never resurrected as
 * still-running in the copy, and per-chat visual continuity carried over EXCEPT the pending
 * proposal (which names a specific failed action that belongs to the original conversation only).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ChatBranchTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Ok."), Fixtures.finish(), "[DONE]") }
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun chatViewModel() =
        ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))

    @Test
    fun aTypedCancellationStopsTheActiveImageBeforeItCanRevealAndAllowsTheNextTurn() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        credentials.put(provider.id, "sk-test")
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        TestServer.handler = { request ->
            val body = request.body.clone().readUtf8()
            when {
                request.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray()).toString()).setBodyDelay(12, TimeUnit.SECONDS)
                body.contains("VISUAL_BRIEF") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "{}")))).toString())
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        val chat = Conversation().also { dao.save(it) }
        session.open(chat.id)
        dao.save(Message(conversationId = chat.id, role = "user", text = "намалюй кота"))
        engine.generate(chat, provider, model, dev.flak.ai.domain.ChatSettings())!!
        withTimeout(8_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) }
        val vm = chatViewModel()
        vm.updateDraft("Забудь про фото")
        vm.send()
        withTimeout(8_000) { while (chat.id in engine.active.value || vm.draft.value.isNotEmpty()) kotlinx.coroutines.delay(20) }
        val history = dao.history(chat.id)
        // The typed cancellation lands after the image request reached the provider: AMBIGUOUS.
        assertTrue(history.any { it.role == "assistant" && it.status == GenerationState.Failed.name })
        assertTrue(history.any { it.role == "user" && it.text == "Забудь про фото" })
        assertTrue(visualDao.snapshots(chat.id, 10).isEmpty())
        vm.updateDraft("Привіт")
        vm.send()
        // The composer empties at the tap now (before the turn starts): wait for the reply to «Привіт» itself.
        withTimeout(8_000) {
            while (dao.history(chat.id).let { h -> h.indexOfLast { it.role == "user" && it.text == "Привіт" }.let { i -> i < 0 || h.drop(i + 1).none { it.role == "assistant" && it.status in setOf("Completed", "Failed") } } } || chat.id in engine.active.value)
                kotlinx.coroutines.delay(20)
        }
        assertEquals("Completed", dao.history(chat.id).last { it.role == "assistant" }.status)
    }

    @Test
    fun branchingCopiesHistoryOnlyUpToTheBranchPointPreservesIdentityCancelsInFlightJobsAndCarriesVisualStateButNotThePendingProposal() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        characters.save(Character(id = "A", name = "A", memoryMode = "OFF"))
        val old = Conversation.character(characters.character("A")!!).also { dao.save(it) }
        session.open(old.id)

        val m1 = Message(conversationId = old.id, role = "user", text = "перше").also { dao.save(it) }
        val m2 = Message(conversationId = old.id, role = "assistant", text = "відповідь на перше").also { dao.save(it) }
        // The branch point itself.
        val branchPoint = Message(conversationId = old.id, role = "user", text = "друге, тут гілка").also { dao.save(it) }
        // Still "running" at branch time — must never survive as a running clone in the new chat.
        val running = Message(conversationId = old.id, role = "assistant", text = "", status = GenerationState.Streaming.name).also { dao.save(it) }
        // Everything after the branch point must never appear in the branch.
        val future = Message(conversationId = old.id, role = "user", text = "третє, після гілки").also { dao.save(it) }
        dao.save(future)

        visualDao.save(
            VisualState(
                conversationId = old.id,
                characterId = "A",
                scene = """{"location":"пляж"}""",
                activeImage = "image/png|/tmp/x.png",
                activeImageId = "img-1",
                activeSnapshotId = "snap-1",
                lastIntent = "NEW",
                pendingProposal = JSONObject().put("failedMessageId", "fm-1").put("imageRequestId", "req-1").put("afterUserMessageId", branchPoint.id).toString(),
            )
        )

        val chatVm = chatViewModel()
        chatVm.branch(branchPoint)
        withTimeout(5_000) { while (session.current.value == old.id) kotlinx.coroutines.delay(20) }
        val newId = session.current.value!!
        assertNotEquals("a branch must be a genuinely new conversation, never the original reused", old.id, newId)

        val branched = dao.conversation(newId)!!
        assertEquals("the branch must keep the same Character identity as its origin", "A", branched.ownerId)

        val branchedHistory = dao.history(newId).sortedBy { it.created }
        assertTrue("history up to and including the branch point must be copied", branchedHistory.any { it.text == "перше" })
        assertTrue("history up to and including the branch point must be copied", branchedHistory.any { it.text == "відповідь на перше" })
        assertTrue("the branch point message itself must be copied", branchedHistory.any { it.text == "друге, тут гілка" })
        assertTrue("nothing after the branch point may leak into the new conversation", branchedHistory.none { it.text == "третє, після гілки" })
        assertTrue("nothing after the branch point may leak into the new conversation", branchedHistory.none { it.text == "" && it.status == GenerationState.Streaming.name })

        assertTrue("the ORIGINAL conversation's own history must be completely untouched by branching", dao.history(old.id).any { it.text == "третє, після гілки" })

        val copiedVisual = visualDao.state(newId)
        assertNotNull("per-chat visual continuity (scene/active image) must carry over into the branch, not reset to nothing", copiedVisual)
        assertEquals("""{"location":"пляж"}""", copiedVisual!!.scene)
        assertEquals("image/png|/tmp/x.png", copiedVisual.activeImage)
        assertEquals("snap-1", copiedVisual.activeSnapshotId)
        assertEquals("a pending proposal names a specific failed action in the ORIGINAL conversation and must never be carried into an independent branch", "{}", copiedVisual.pendingProposal)

        val originalVisual = visualDao.state(old.id)!!
        assertTrue("the ORIGINAL conversation must keep its own pending proposal untouched by branching", originalVisual.pendingProposal.contains("fm-1"))
    }
}
