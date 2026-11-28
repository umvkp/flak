package dev.flak.ai

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.AppInfo
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.IncognitoChats
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.domain.android.ConfirmationGate
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatEffect
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.shell.ShellViewModel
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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A new chat with a character opened on the character's profile model (Character 2 → Ember-1) without the
 * user choosing it. A new character chat now has no text model until the user picks one; nothing is
 * sent before that. Chats made before keep resolving their model as they did.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class NewChatModelChoiceTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var gate: ConfirmationGate
    @Inject lateinit var appInfo: AppInfo
    @Inject lateinit var incognitoChats: IncognitoChats
    @Inject lateinit var updates: UpdateChecker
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

    private val viewModels = mutableListOf<androidx.lifecycle.ViewModel>()

    private fun <T : androidx.lifecycle.ViewModel> track(vm: T): T = vm.also { synchronized(viewModels) { viewModels += it } }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Ok."), Fixtures.finish(), "[DONE]") }
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        synchronized(viewModels) { viewModels.forEach { it.viewModelScope.cancel() }; viewModels.clear() }
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { engine.background.first { it == 0 } } }
        Dispatchers.resetMain()
    }

    private fun chatViewModel() = track(
        ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))).also { vm -> vm.viewModelScope.launch { vm.state.collect {} } }

    private fun shell() = track(ShellViewModel(dao, prefs, ThemeRepository(ApplicationProvider.getApplicationContext(), prefs), session, engine, characters, notices, gate, appInfo, incognitoChats, updates, dev.flak.ai.domain.background.AppVisibility(), ApplicationProvider.getApplicationContext()))

    /** Character 2's profile model plays Ember-1; the app default is Opus. */
    private suspend fun seed(): Character {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        return Character(id = "character2", name = "Character 2", memoryMode = "OFF", textModel = "or|x-ai/grok-4.7").also { characters.save(it) }
    }

    private suspend fun entry(id: String) = models.catalog.first { list -> list.any { it.entity.id == id } }.first { it.entity.id == id }

    private suspend fun openNewChat(incognito: Boolean = false): String {
        val shell = shell()
        if (incognito) shell.newIncognito(ShellViewModel.Target.Character("character2")) else shell.newChat(ShellViewModel.Target.Character("character2"))
        withTimeout(5_000) { while (session.current.value?.let { dao.conversation(it)?.ownerId } != "character2") delay(20) }
        return session.current.value!!
    }

    private fun chatRequests() = TestServer.requests.map { it.body.clone().readUtf8() }.filter { "\"messages\"" in it }

    @Test fun aNewCharacterChatOpensWithoutAModel() = runBlocking {
        seed()
        val vm = chatViewModel()
        val id = openNewChat()
        val c = dao.conversation(id)!!
        assertEquals(true, c.config.chooseModel)
        assertEquals("no model is written into the new chat", "", c.modelOverride)
        assertNull("neither the profile model nor the app default stands in", modelResolver.text(resolver.resolve(c)))
        withTimeout(5_000) { while (vm.state.value.conversation?.id != id) delay(20) }
        delay(200)
        assertNull("the top bar shows no model", vm.state.value.model)
    }

    @Test fun sendingWithoutAModelSendsAndSavesNothingAndAsksForOne() = runBlocking {
        seed()
        val vm = chatViewModel()
        val id = openNewChat()
        val effects = java.util.concurrent.CopyOnWriteArrayList<ChatEffect>()
        val listening = launch(Dispatchers.Unconfined) { vm.effects.collect { effects += it } }
        vm.updateDraft("привіт")
        withTimeout(5_000) { vm.send().join() }
        // The effect is emitted on a Room thread and reaches this Unconfined collector through its event loop:
        // delivered, but not necessarily before join() returns (under load it was not).
        withTimeout(5_000) { while (effects.none { it == ChatEffect.PickModel }) delay(10) }
        listening.cancel()
        assertTrue("no request reached a provider", chatRequests().isEmpty())
        assertTrue("no message is saved", dao.history(id).isEmpty())
        assertEquals("the text stays in the composer", "привіт", vm.draft.value)
        assertTrue("the model picker opens", effects.any { it == ChatEffect.PickModel })
    }

    @Test fun theChosenModelIsTheOneUsed() = runBlocking {
        seed()
        val vm = chatViewModel()
        val id = openNewChat()
        withTimeout(5_000) { while (vm.state.value.conversation?.id != id) delay(20) }
        vm.chooseModel(entry("deepseek/deepseek-v4.1-flash")).join()
        withTimeout(5_000) { while (vm.state.value.model?.entity?.id != "deepseek/deepseek-v4.1-flash") delay(20) }
        vm.updateDraft("привіт")
        withTimeout(5_000) { vm.send().join() }
        withTimeout(10_000) { while (dao.history(id).none { it.role == "assistant" && it.status == "Completed" }) delay(20) }
        val bodies = chatRequests()
        assertTrue(bodies.isNotEmpty())
        assertTrue("the reply used the chosen model: ${bodies.map { org.json.JSONObject(it).optString("model") }}",
            bodies.any { org.json.JSONObject(it).optString("model") == "deepseek/deepseek-v4.1-flash" })
        assertTrue("never the profile model", bodies.none { org.json.JSONObject(it).optString("model") == "x-ai/grok-4.7" })
        assertTrue(dao.history(id).any { it.role == "user" && it.text == "привіт" })
    }

    /**
     * Pixel 10, 6.0.0-rc.1, 07:20: a new main chat with no default model; the user picks a model, writes, taps Send — and the
     * picker opened again, every time. The pick of a chat not created yet waited for the first message, but Send looked only at
     * the global default before creating the chat. UI-13.
     */
    @Test fun aNewMainChatSendsWithTheModelPickedBeforeItsFirstMessage() = runBlocking {
        seed()
        prefs.set(ModelSlot.TEXT.key, "")
        session.open(null)
        val vm = chatViewModel()
        val effects = java.util.concurrent.CopyOnWriteArrayList<ChatEffect>()
        val listening = launch(Dispatchers.Unconfined) { vm.effects.collect { effects += it } }
        vm.chooseModel(entry("deepseek/deepseek-v4.1-flash")).join()
        withTimeout(5_000) { while (vm.state.value.model?.entity?.id != "deepseek/deepseek-v4.1-flash") delay(20) }
        vm.updateDraft("привіт")
        withTimeout(5_000) { vm.send().join() }
        withTimeout(10_000) { while (session.current.value == null) delay(20) }
        val id = session.current.value!!
        withTimeout(10_000) { while (dao.history(id).none { it.role == "assistant" && it.status == "Completed" }) delay(20) }
        listening.cancel()
        assertTrue("the picker does not open again", effects.none { it == ChatEffect.PickModel })
        assertTrue("the reply used the picked model", chatRequests().any { org.json.JSONObject(it).optString("model") == "deepseek/deepseek-v4.1-flash" })
        assertEquals("the chat keeps the pick as its own", true, dao.conversation(id)!!.modelOverride.contains("deepseek/deepseek-v4.1-flash"))
    }

    @Test fun aTemporaryCharacterChatAlsoOpensWithoutAModel() = runBlocking {
        seed()
        chatViewModel()
        val c = dao.conversation(openNewChat(incognito = true))!!
        assertTrue(c.incognito)
        assertEquals(true, c.config.chooseModel)
        assertNull(modelResolver.text(resolver.resolve(c)))
    }

    @Test fun aChatMadeBeforeKeepsItsModel() = runBlocking {
        val character2 = seed()
        val old = Conversation.character(character2).also { dao.save(it) }
        assertEquals("a chat without the flag still uses the profile model", "x-ai/grok-4.7", modelResolver.text(resolver.resolve(old))?.model?.id)
        val picked = Conversation.character(character2).copy(modelOverride = "or|deepseek/deepseek-v4.1-flash").also { dao.save(it) }
        assertEquals("deepseek/deepseek-v4.1-flash", modelResolver.text(resolver.resolve(picked))?.model?.id)
        session.open(old.id)
        val vm = chatViewModel()
        withTimeout(5_000) { while (vm.state.value.model?.entity?.id != "x-ai/grok-4.7") delay(20) }
        assertEquals("opening a chat writes nothing into it", dao.conversation(old.id)!!.chatConfig, old.chatConfig)
    }

    @Test fun returningToTheChatKeepsTheChoice() = runBlocking {
        seed()
        val vm = chatViewModel()
        val id = openNewChat()
        withTimeout(5_000) { while (vm.state.value.conversation?.id != id) delay(20) }
        vm.chooseModel(entry("deepseek/deepseek-v4.1-flash")).join()
        val other = Conversation.main().also { dao.save(it) }
        session.open(other.id)
        withTimeout(5_000) { while (vm.state.value.conversation?.id != other.id) delay(20) }
        session.open(id)
        withTimeout(5_000) { while (vm.state.value.conversation?.id != id) delay(20) }
        withTimeout(5_000) { while (vm.state.value.model?.entity?.id != "deepseek/deepseek-v4.1-flash") delay(20) }
        assertEquals("or|deepseek/deepseek-v4.1-flash", dao.conversation(id)!!.modelOverride)
        assertEquals("deepseek/deepseek-v4.1-flash", modelResolver.text(resolver.resolve(dao.conversation(id)!!))?.model?.id)
    }

    @Test fun globalDefaultsKeepTheChatsOwnChoiceRule() = runBlocking {
        seed()
        val vm = chatViewModel()
        val id = openNewChat()
        withTimeout(5_000) { while (vm.state.value.conversation?.id != id) delay(20) }
        vm.useGlobalDefaults().join()
        val c = dao.conversation(id)!!
        assertEquals("«as in settings» does not turn the app default into this chat's model", true, c.config.chooseModel)
        assertNull(modelResolver.text(resolver.resolve(c)))
    }

    @Test fun theFlagSurvivesTheConfigJson() {
        val c = ChatConfig(chooseModel = true)
        assertEquals(c, ChatConfig.parse(c.toJson()))
        assertTrue("the flag is how the chat was made, not a setting", c.inheritsEverything)
        assertNull(ChatConfig.parse(ChatConfig().toJson()).chooseModel)
    }
}
