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
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
 * dev.20 section 48: a deleted message/result must not remain accidentally selected as an active
 * referent later. [VisualEngine.forgetDeletedMessage] is the fix — called from
 * [dev.flak.ai.ui.chat.ChatViewModel.delete] right after the message row itself is removed.
 * Covers both concrete cases the spec calls out: the conversation's "active image" (what a bare
 * "це фото"/"зміни його" would resolve to next) and a pending blocked-image retry proposal, each
 * traced through real ownership (VisualSnapshot.messageId / GeneratedImage ids / proposal fields),
 * never string matching on message text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MessageDeleteReferentialSafetyTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var visual: VisualEngine

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun conversation(): Conversation = Conversation(type = ConversationType.MAIN.name, title = "c").also { dao.save(it) }

    @Test
    fun deletingTheMessageThatOwnsTheActiveImageClearsTheReferenceInsteadOfLeavingItSilentlyResolvable() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val c = conversation()
        dao.save(GeneratedImage(id = "img-1", path = "/tmp/a.png", prompt = "p", model = "m", metadata = "{}"))
        val photoMessage = Message(conversationId = c.id, role = "assistant", text = "", images = JSONArray(listOf("img-1")).toString()).also { dao.save(it) }
        visualDao.save(VisualSnapshot(id = "snap-1", conversationId = c.id, messageId = photoMessage.id, intent = "NEW", images = JSONArray(listOf("img-1")).toString()))
        visualDao.save(VisualState(conversationId = c.id, activeImage = "image/png|/tmp/a.png", activeImageId = "img-1", activeSnapshotId = "snap-1"))

        visual.forgetDeletedMessage(c.id, photoMessage.id, listOf("img-1"))

        val after = visualDao.state(c.id)!!
        assertEquals("the active-image reference must be cleared once its owning message is gone", "", after.activeImage)
        assertEquals("", after.activeImageId)
        assertEquals("", after.activeSnapshotId)
    }

    /** [dev.flak.ai.ui.chat.ChatViewModel.edit]: an edit above a photo removes it like a delete. */
    @Test
    fun anEditThatRemovesThePhotoMessageClearsTheActiveImageToo() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val c = conversation()
        val edited = Message(conversationId = c.id, role = "user", text = "Зроби фото", created = 1_000).also { dao.save(it) }
        dao.save(GeneratedImage(id = "img-2", path = "/tmp/b.png", prompt = "p", model = "m", metadata = "{}"))
        val photo = Message(conversationId = c.id, role = "assistant", text = "", images = JSONArray(listOf("img-2")).toString(), created = 2_000).also { dao.save(it) }
        visualDao.save(VisualSnapshot(id = "snap-2", conversationId = c.id, messageId = photo.id, intent = "NEW", images = JSONArray(listOf("img-2")).toString()))
        visualDao.save(VisualState(conversationId = c.id, activeImage = "image/png|/tmp/b.png", activeImageId = "img-2", activeSnapshotId = "snap-2"))

        val removed = dao.history(c.id).filter { it.created >= edited.created }
        dao.deleteFrom(c.id, edited.created)
        removed.forEach { m -> visual.forgetDeletedMessage(c.id, m.id, (0 until JSONArray(m.images).length()).map { JSONArray(m.images).getString(it) }) }

        assertEquals("", visualDao.state(c.id)!!.activeSnapshotId)
        assertEquals("", visualDao.state(c.id)!!.activeImage)
    }

    @Test
    fun deletingAnUnrelatedMessageNeverTouchesTheActiveImageReference() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val c = conversation()
        dao.save(GeneratedImage(id = "img-1", path = "/tmp/a.png", prompt = "p", model = "m", metadata = "{}"))
        val photoMessage = Message(conversationId = c.id, role = "assistant", text = "", images = JSONArray(listOf("img-1")).toString()).also { dao.save(it) }
        val unrelated = Message(conversationId = c.id, role = "user", text = "щось інше").also { dao.save(it) }
        visualDao.save(VisualSnapshot(id = "snap-1", conversationId = c.id, messageId = photoMessage.id, intent = "NEW", images = JSONArray(listOf("img-1")).toString()))
        visualDao.save(VisualState(conversationId = c.id, activeImage = "image/png|/tmp/a.png", activeImageId = "img-1", activeSnapshotId = "snap-1"))

        visual.forgetDeletedMessage(c.id, unrelated.id, emptyList())

        val after = visualDao.state(c.id)!!
        assertEquals("deleting unrelated history must never cascade into clearing a still-valid active reference", "image/png|/tmp/a.png", after.activeImage)
        assertEquals("img-1", after.activeImageId)
        assertEquals("snap-1", after.activeSnapshotId)
    }

    @Test
    fun deletingTheMessageAPendingRetryProposalPointsToClosesTheProposalInsteadOfLeavingItLive() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        val c = conversation()
        val failedMessage = Message(conversationId = c.id, role = "assistant", text = "", status = GenerationState.Failed.name).also { dao.save(it) }
        val proposal = JSONObject().put("failedMessageId", failedMessage.id).put("imageRequestId", "req-1").put("afterUserMessageId", "u-1")
        visualDao.save(VisualState(conversationId = c.id, pendingProposal = proposal.toString()))

        visual.forgetDeletedMessage(c.id, failedMessage.id, emptyList())

        assertEquals("a proposal naming a now-deleted failed action must never remain live", "{}", visualDao.state(c.id)!!.pendingProposal)
    }
}
