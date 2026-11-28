package dev.flak.ai

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.android.AndroidToolRegistry
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.domain.character.CharacterVoiceMedia
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.characters.CharacterDetailViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * Real-device crash: Character → State → "Переглянути ефективний контекст" for a character that
 * has no chat yet (or whose only chat has no user message yet — just the character's own
 * greeting). ContextAssembler.assemble requires a user turn to answer and throws otherwise;
 * CharacterDetailViewModel.preview() used to let that exception escape a bare viewModelScope.launch,
 * crashing the screen instead of showing "nothing to preview yet".
 *
 * `previewSucceedsOnceThereIsARealUserTurn` originally called the ViewModel's own preview() from a
 * plain runBlocking and hung indefinitely under Robolectric: viewModelScope.launch dispatches on
 * Dispatchers.Main, and nothing pumped the shadowed Looper for a continuation that had to resume
 * there after a suspending Room read — a test-harness gap (this codebase had no prior test driving
 * a ViewModel's own coroutine scope), not a production defect: on a real device the main Looper is
 * always running, so this exact pattern already works in every other ViewModel here. Every async
 * test below now installs a deterministic Main dispatcher (UnconfinedTestDispatcher, no real Looper
 * involved) and is wrapped in withTimeout, so a real regression fails fast instead of hanging.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterEffectiveContextPreviewTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var notices: Notices
    @Inject lateinit var deviceTools: AndroidToolRegistry
    @Inject lateinit var referenceStore: CharacterReferenceStore
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var voiceMedia: CharacterVoiceMedia
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech
    @Inject lateinit var textModels: dev.flak.ai.domain.context.ModelResolver
    @Inject lateinit var goals: dev.flak.ai.domain.character.GoalManager
    @Inject lateinit var ingestor: dev.flak.ai.domain.Ingestor
    @Inject lateinit var study: dev.flak.ai.domain.character.CharacterStudy

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        hilt.inject()
        // The preview's notices are app strings; this test reads the Ukrainian ones.
        dev.flak.ai.data.AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.UKRAINIAN)
        // Deterministic stand-in for the real main Looper: runs posted continuations eagerly on
        // whichever thread resumes them, so a ViewModel's viewModelScope.launch never depends on a
        // real Android message loop being pumped (Robolectric's is not, by default).
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(id: String) =
        CharacterDetailViewModel(
            SavedStateHandle(mapOf("id" to id)),
            ApplicationProvider.getApplicationContext(),
            dao,
            characters,
            memory,
            owners,
            continuity,
            assembler,
            resolver,
            notices,
            deviceTools,
            referenceStore,
            models,
            preferences,
            voiceMedia,
            speech,
            textModels,
            goals,
            ingestor,
            study,
        )

    /** Bounded: a real regression must fail with a clear timeout, never hang. */
    private fun preview(id: String): String {
        var result: String? = null
        runBlocking { withTimeout(10_000) { viewModel(id).preview { result = it }.join() } }
        return result ?: error("preview() never called its callback")
    }

    @Test
    fun previewDoesNotCrashForACharacterWithNoChatYet() {
        runBlocking { characters.save(Character(id = "fresh", name = "Fresh")) }
        val text = preview("fresh")
        assertFalse("must not be a stack trace / crash text", text.contains("Exception"))
        assertTrue(text, text.contains("після першого"))
    }

    @Test
    fun previewDoesNotCrashWhenTheChatHasOnlyTheCharactersOwnGreeting() {
        val c = Character(id = "greeter", name = "Greeter")
        runBlocking {
            characters.save(c)
            val conv = Conversation.character(characters.character(c.id)!!)
            dao.save(conv)
            dao.save(Message(conversationId = conv.id, role = "assistant", text = "Hi! I'm Greeter.", status = "Completed"))
        }
        val text = preview("greeter")
        assertFalse(text.contains("Exception"))
        assertTrue(text, text.contains("після першого"))
    }

    // Through the real UI entry point (CharacterDetailViewModel.preview), now with a deterministic
    // Main dispatcher instead of a real Looper. Proves the ViewModel-level guard code itself, on top
    // of the lower-level invariant proven below without any ViewModel/Main-dispatcher involvement.
    @Test
    fun previewSucceedsOnceThereIsARealUserTurn() {
        val c = Character(id = "chatty", name = "Chatty")
        runBlocking {
            characters.save(c)
            val conv = Conversation.character(characters.character(c.id)!!)
            dao.save(conv)
            dao.save(Message(conversationId = conv.id, role = "user", text = "hi", status = "Completed"))
            dao.save(Message(conversationId = conv.id, role = "assistant", text = "Hello!", status = "Completed"))
        }
        val text = preview("chatty")
        assertFalse(text.contains("Exception"))
        assertTrue(text, text.contains("Chatty"))
    }

    /** «Лише на прохання»: an ordinary turn carries no photo tool and so none of its rules; the preview shows the same. */
    @Test
    fun thePreviewOfAnOnRequestCharacterHasNoPhotoToolRules() {
        val c = Character(id = "onrequest", name = "Emilia", photoAutonomy = dev.flak.ai.data.PhotoAutonomy.OFF.name)
        runBlocking {
            characters.save(c)
            val conv = Conversation.character(characters.character(c.id)!!)
            dao.save(conv)
            dao.save(Message(conversationId = conv.id, role = "user", text = "hi", status = "Completed"))
        }
        val text = preview("onrequest")
        assertTrue(text, text.contains("Emilia"))
        assertFalse(text, text.contains(dev.flak.ai.domain.context.CHARACTER_PHOTO_TOOL_RULES.take(60)))
        // A character whose photos are its own choice is offered the tool on an ordinary turn: the rules travel then.
        runBlocking { characters.save(characters.character("onrequest")!!.copy(photoAutonomy = dev.flak.ai.data.PhotoAutonomy.NATURAL.name)) }
        assertTrue(preview("onrequest").contains(dev.flak.ai.domain.context.CHARACTER_PHOTO_TOOL_RULES.take(60)))
    }

    // Deterministic, ViewModel-free regression for the same invariant, at the level the rest of the
    // character test suite already uses successfully (ChatEngine/ContextAssembler, plain runBlocking,
    // no Dispatchers.Main involved at all — this is why CharacterContinuityTest etc. never hit the
    // dispatcher gap above). This is the primary, most reliable proof of the invariant; the
    // ViewModel test above is an additional check of the guard code that wraps it.
    @Test
    fun realUserTurnProducesAnEffectiveContextPreviewWithActualCharacterAndConversationContent() {
        val c = Character(id = "riley", name = "Riley", canon = "Grew up in Odesa.", instructions = "Speaks warmly.")
        val conversationId =
            runBlocking {
                characters.save(c)
                val conv = Conversation.character(characters.character(c.id)!!)
                dao.save(conv)
                dao.save(Message(conversationId = conv.id, role = "user", text = "hi Riley", status = "Completed"))
                dao.save(Message(conversationId = conv.id, role = "assistant", text = "Hey!", status = "Completed"))
                conv.id
            }
        val assembled =
            runBlocking { withTimeout(10_000) { assembler.assemble(resolver.resolve(conversationId), ContextAssembler.Options(model = "preview")) } }
        assertTrue("must carry the character's own name", assembled.system.contains("Riley"))
        assertTrue("must carry canon", assembled.system.contains("Odesa"))
        assertTrue("must carry custom instructions", assembled.system.contains("warmly"))
        assertTrue("report must mark character instructions as present", assembled.report.characterInstructions)
        assertTrue("report must mark canon as present", assembled.report.characterCanon)
        assertEquals("Riley", assembled.report.ownerName)
    }
}
