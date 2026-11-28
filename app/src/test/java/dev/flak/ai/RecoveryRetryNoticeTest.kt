package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
 * Pixel 10 RC11: after a Stop while the generator was already waited on, the card offers
 * "Повторити", which the engine correctly refuses (no blind re-send). The tap used to do nothing
 * visible; the refusal reason must reach the user and still nothing may be sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class RecoveryRetryNoticeTest {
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
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun retryOfAPossiblyAcceptedImageExplainsTheRefusalAndSendsNothing() = runBlocking {
        val chat = Conversation().also { dao.save(it) }
        val user = Message(conversationId = chat.id, role = "user", text = "намалюй кота", created = 1_000)
        val failure = JSONObject().put("kind", "RecoveryRequired").put("message", "stopped").put("remoteRequestState", "UNKNOWN").put("userMessageId", user.id)
        val card = Message(conversationId = chat.id, role = "assistant", text = "", status = "Failed", created = 2_000,
            meta = JSONObject().put("mode", "image").put("imageFailure", failure).toString())
        dao.save(user)
        dao.save(card)
        jobDao.save(GenerationJob(conversationId = chat.id, messageId = card.id, requestMessageId = user.id, kind = GenerationJob.KIND_IMAGE, state = "RECOVERY_REQUIRED"))
        val vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))

        // Subscribed before the retry: a notice posted at once by the engine's thread was missed otherwise.
        val notice = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { notices.events.first() } }
        vm.retryPhoto(card)

        assertTrue(notice.await().text.contains(appText(R.string.retry_maybe_accepted)))
        assertEquals(card.meta, dao.message(card.id)!!.meta)
        assertTrue(TestServer.requests.none { it.path!!.contains("/images") })
    }
}
