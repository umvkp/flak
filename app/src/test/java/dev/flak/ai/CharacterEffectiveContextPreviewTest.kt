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
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.characters.CharacterDetailViewModel
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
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
 */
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

    @Before
    fun setUp() = hilt.inject()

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
        )

    private fun preview(id: String): String {
        var result: String? = null
        runBlocking { viewModel(id).preview { result = it }.join() }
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
}
