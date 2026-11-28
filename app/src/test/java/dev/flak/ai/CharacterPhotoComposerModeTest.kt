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
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.chat.ComposerMode
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A character's photo (its own pipeline, or a failed one whose generator the user changes) never
 * switches the composer into manual Image Mode or carries a mode into another chat. Choosing the
 * chat's generator is configuration («photo» slot); only the explicit «Створити зображення» pick
 * («image» slot: Tools, start screen) enters Image Mode, which stays as it was.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterPhotoComposerModeTest {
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
        TestServer.handler = { okhttp3.mockwebserver.MockResponse().setResponseCode(500) }
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))

    @After
    fun resetPrefs() = runBlocking { listOf("textModel", "imageModel", dev.flak.ai.data.ImageRoutingMode.KEY, "currentConversation").forEach { prefs.set(it, "") } }

    private suspend fun ChatViewModel.mode() = withTimeout(10_000) { state.first { it.conversation != null } }.let { state.value.mode }

    @Test
    fun aGeneratorChangeOutsideImageModeKeepsTheComposerInChat() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        characters.save(Character(id = "yu", name = "Character 2"))
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = "yu").also { dao.save(it) }
        val failedPhoto = Message(conversationId = chat.id, role = "assistant", text = "", status = "Failed", meta = """{"mode":"image","imageFailure":{"kind":"ProviderError"}}""")
        dao.save(Message(conversationId = chat.id, role = "user", text = "Скинь фото", created = 1))
        dao.save(failedPhoto.copy(created = 2))
        session.open(chat.id)
        val vm = vm()
        assertEquals(ComposerMode.CHAT, vm.mode())
        val entry = withTimeout(10_000) { models.catalog.first { list -> list.any { it.ref == "or|openai/gpt-image-2.5-flare" } } }.first { it.ref == "or|openai/gpt-image-2.5-flare" }

        // The failed character photo's «Змінити генератор»: the request repeats, the mode stays.
        vm.beginGeneratorChange(failedPhoto)
        withTimeout(10_000) { vm.chooseImageModel(entry).join() }
        assertEquals("a failed photo's generator change is not Image Mode", ComposerMode.CHAT, vm.state.value.mode)
        withTimeout(10_000) { engine.active.first { chat.id !in it } }

        // Chat settings → «Генератор зображень»: configuration only.
        withTimeout(10_000) { vm.chooseImageModel(entry).join() }
        assertEquals("the chat's generator setting is not Image Mode", ComposerMode.CHAT, vm.state.value.mode)
        assertEquals(entry.ref, dao.conversation(chat.id)!!.config.imageModel)

        // Manual Image Mode stays as it is: «Створити зображення» enters it.
        withTimeout(10_000) { vm.chooseImageModel(entry, enterImageMode = true).join() }
        assertEquals(ComposerMode.IMAGE, withTimeout(10_000) { vm.state.first { it.mode == ComposerMode.IMAGE } }.mode)

        // Opening another chat never carries that mode into it.
        val other = Conversation(type = ConversationType.CHARACTER.name, ownerId = "yu").also { dao.save(it) }
        session.open(other.id)
        assertEquals("a new selection starts in chat mode", ComposerMode.CHAT,
            withTimeout(10_000) { vm.state.first { it.conversation?.id == other.id } }.mode)
    }

    /**
     * The review of 2026-11-15: a failed photo's «Модель опису фото» wrote only the user's default, which ModelResolver.photoBrief
     * reads after hers — for a character with her own brief model the pick changed nothing. It is hers now; the default stays.
     */
    @Test
    fun aBriefModelPickedInHerChatIsHersWhenSheHasOne() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        characters.save(Character(id = "br", name = "Character 2").withPhotoBriefModel("or|some/slow-model"))
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = "br").also { dao.save(it) }
        session.open(chat.id)
        val vm = vm()
        assertEquals("or|some/slow-model", withTimeout(10_000) { vm.characterBriefModel.first { it != null } })
        val entry = withTimeout(10_000) { models.catalog.first { list -> list.any { it.ref == "or|openai/gpt-image-2.5-flare" } } }.first { it.ref == "or|openai/gpt-image-2.5-flare" }
        val before = prefs.values.first()[ModelSlot.PHOTO_BRIEF.key].orEmpty()
        withTimeout(10_000) { vm.chooseCharacterBriefModel(entry).join() }
        assertEquals(entry.ref, characters.character("br")!!.photoBriefModel)
        assertEquals("the user's default is not touched", before, prefs.values.first()[ModelSlot.PHOTO_BRIEF.key].orEmpty())
        assertEquals(entry.ref, withTimeout(10_000) { vm.characterBriefModel.first { it == entry.ref } })
    }
}
