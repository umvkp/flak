package dev.flak.ai

import androidx.lifecycle.viewModelScope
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
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
 * MODEL-01 (the user, 2026-10-22: «MiniMax M3 встановлений як модель за замовчуванням. Після вибору іншої моделі галочка у списку
 * моделей продовжує відображатися біля MiniMax M3», «Виключи ситуації, коли інтерфейс показує одну модель, а запит надсилається
 * іншій»). The picker checked the app's default whatever the chat used; the chat's screen and its requests chose the model by two
 * chains that disagreed on a missing model and on the chat's research model. One owner now: ModelResolver, for both.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ModelChoiceTest {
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

    private val viewModels = mutableListOf<ChatViewModel>()
    private val minimax = "or|minimax/minimax-m3"
    private val deepseek = "or|deepseek/deepseek-v4.1-flash"

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Ok."), Fixtures.finish(), "[DONE]") }
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            // MiniMax M3 is the app's default text model, as on the user's phone.
            val raw = JSONObject(Fixtures.openRouterModels().first { it.getString("id") == "deepseek/deepseek-v4.1-flash" }.toString())
                .put("id", "minimax/minimax-m3").put("name", "MiniMax: MiniMax M3")
            dao.saveModels(listOf(ModelEntity("or", "minimax/minimax-m3", "MiniMax: MiniMax M3", raw.toString(), false)))
            prefs.set(ModelSlot.TEXT.key, minimax)
            session.awaitRestored()
        }
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { engine.background.first { it == 0 } } }
        Dispatchers.resetMain()
    }

    /** A chat view model with its state collected, as the chat screen collects it (it is shared while subscribed). */
    private fun vm() = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver,
        research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))
        .also { viewModels += it; it.viewModelScope.launch { it.state.collect {} } }

    private suspend fun entry(ref: String) = models.catalog.first { list -> list.any { it.ref == ref } }.first { it.ref == ref }

    private suspend fun ChatViewModel.shows(ref: String?, chat: String?) {
        kotlinx.coroutines.withTimeoutOrNull(5_000) { while (state.value.conversation?.id != chat || state.value.model?.ref != ref) delay(20) }
            ?: fail("expected $ref in $chat, shown ${state.value.model?.ref} in ${state.value.conversation?.id}; catalog ${models.catalog.first().count { it.entity.providerId == "or" }}")
    }

    private fun sentModels() = TestServer.requests.map { it.body.clone().readUtf8() }.filter { "\"messages\"" in it }.map { JSONObject(it).getString("model") }

    @Test fun theChatShowsSendsAndKeepsTheModelChosenInIt() = runBlocking {
        val a = Conversation(title = "A").also { dao.save(it) }
        val b = Conversation(title = "B").also { dao.save(it) }
        session.open(a.id)
        val chat = vm()
        chat.shows(minimax, a.id)
        chat.chooseModel(entry(deepseek)).join()
        chat.shows(deepseek, a.id)
        assertEquals("the choice is this chat's", deepseek, dao.conversation(a.id)!!.modelOverride)
        assertEquals("the app's default stays", minimax, prefs.values.first()[ModelSlot.TEXT.key])
        chat.updateDraft("Привіт")
        chat.send().join()
        withTimeout(10_000) { while (sentModels().isEmpty()) delay(20) }
        assertEquals("the request goes to the model the chat shows", listOf("deepseek/deepseek-v4.1-flash"), sentModels())
        // Another chat follows the default; coming back shows the chat's own again.
        session.open(b.id)
        chat.shows(minimax, b.id)
        session.open(a.id)
        chat.shows(deepseek, a.id)
        // After a restart (a new view model reading the stored chat) the same.
        vm().shows(deepseek, a.id)
    }

    @Test fun aChosenModelThatIsGoneIsNeverShownOrSentAsTheDefault() = runBlocking {
        val c = Conversation(title = "Gone", modelOverride = "or|vendor/removed-model").also { dao.save(it) }
        session.open(c.id)
        val chat = vm()
        withTimeout(5_000) { while (chat.state.value.conversation?.id != c.id) delay(20) }
        delay(300)
        assertNull("not MiniMax in its place: the request would not go to MiniMax either", chat.state.value.model)
        assertNull(modelResolver.text(resolver.resolve(c)))
        chat.updateDraft("Привіт")
        chat.send().join()
        delay(300)
        assertTrue("nothing went to the default under the chat's choice: ${sentModels()}", sentModels().isEmpty())
    }

    @Test fun theChatsResearchModelIsTheOneResearchUses() = runBlocking {
        val c = Conversation(title = "R", chatConfig = ChatConfig(researchModel = deepseek).toJson()).also { dao.save(it) }
        assertEquals("deepseek/deepseek-v4.1-flash", modelResolver.research(resolver.resolve(c))!!.model.id)
        session.open(c.id)
        val chat = vm()
        withTimeout(5_000) { while (chat.state.value.researchModel?.ref != deepseek) delay(20) }
    }

    /** MODEL-01: a research model the chat chose and the catalog lost never sends Deep Research to the text model. */
    @Test fun aGoneResearchModelIsNeverReplacedByTheTextModel() = runBlocking {
        val c = Conversation(title = "R", chatConfig = ChatConfig(researchModel = "or|vendor/removed-model").toJson()).also { dao.save(it) }
        assertNull(modelResolver.research(resolver.resolve(c)))
        session.open(c.id)
        val chat = vm()
        withTimeout(5_000) { while (chat.state.value.conversation?.id != c.id) delay(20) }
        chat.setMode(dev.flak.ai.ui.chat.ComposerMode.RESEARCH)
        chat.updateDraft("Що нового в Android 17?")
        chat.send().join()
        delay(300)
        // Before the fix the turn went on under the text model: the question was written as a research turn.
        assertTrue("nothing was sent or written under another model: ${dao.history(c.id).map { it.meta }}", dao.history(c.id).isEmpty())
    }

    @Test fun aChatNotCreatedYetKeepsItsChoiceIntoItsFirstMessage() = runBlocking {
        val chat = vm()
        chat.shows(minimax, null)
        chat.chooseModel(entry(deepseek)).join()
        chat.shows(deepseek, null)
        chat.updateDraft("Перше повідомлення")
        chat.send().join()
        withTimeout(10_000) { while (sentModels().isEmpty()) delay(20) }
        assertEquals(listOf("deepseek/deepseek-v4.1-flash"), sentModels())
        assertEquals(deepseek, dao.conversation(session.current.value!!)!!.modelOverride)
    }
}
