package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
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
 * Character file attachments (`CharacterReferenceStore`, `isDocument=true` references): a genuine
 * per-character attachment distinct from "Імпортувати текст" (which pastes extracted text into
 * `Character.instructions` and never touches this store at all). Proves: persistence across a fresh
 * DB read, reaching effective context through the normal role-budgeted file pipeline (never pasted
 * into CHARACTER_INSTRUCTIONS), never leaking to another character, and clean removal.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterFileAttachmentTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var referenceStore: CharacterReferenceStore
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    @Before
    fun setUp() {
        hilt.inject()
    }

    private fun conversationOf(characterId: String): Conversation = runBlocking {
        Conversation.character(characters.character(characterId)!!).also { dao.save(it) }
    }

    private fun context(conversationId: String): String = runBlocking {
        dao.save(Message(conversationId = conversationId, role = "user", text = "привіт"))
        assembler.assemble(resolver.resolve(conversationId), ContextAssembler.Options(model = "test")).system
    }

    @Test
    fun anAttachedFileIsDistinctFromImportedInstructionTextAndSurvivesReload() {
        runBlocking { characters.save(Character(id = "attachA", name = "A", memoryMode = "OFF", instructions = "Original instructions, untouched.")) }
        val bytes = "The lake house has three bedrooms and a red door.".toByteArray()
        val saved = runBlocking { referenceStore.add("attachA", "notes.txt", bytes, "text/plain") }
        assertTrue("a text file becomes a document reference, not image content", saved.isDocument)

        // Reload from a fresh query (simulates app restart): the row and its file must both still exist.
        val reloaded = runBlocking { characters.references("attachA") }.single()
        assertEquals(saved.id, reloaded.id)
        assertEquals("notes.txt", reloaded.name)
        assertTrue("the underlying file content must survive", java.io.File(reloaded.path).readText().contains("red door"))

        // Import-text vs attach-file: attaching a file must never modify Character.instructions.
        val character = runBlocking { characters.character("attachA") }!!
        assertEquals("Original instructions, untouched.", character.instructions)

        // The attachment reaches effective context through the normal file pipeline, not pasted
        // into CHARACTER_INSTRUCTIONS's own section.
        val system = context(conversationOf("attachA").id)
        assertTrue("the attachment's content must reach effective context", system.contains("red door"))
        assertTrue("it must be its own context part, not folded into custom instructions", system.contains("Reference files from"))
    }

    @Test
    fun anAttachmentOnOneCharacterNeverLeaksIntoAnothers() {
        runBlocking {
            characters.save(Character(id = "attachB1", name = "B1", memoryMode = "OFF"))
            characters.save(Character(id = "attachB2", name = "B2", memoryMode = "OFF"))
            referenceStore.add("attachB1", "secret.txt", "B1's private lore: the hidden garden.".toByteArray(), "text/plain")
        }
        val ownSystem = context(conversationOf("attachB1").id)
        assertTrue(ownSystem.contains("hidden garden"))
        val otherSystem = context(conversationOf("attachB2").id)
        assertFalse("Character B2 must never see B1's attached file", otherSystem.contains("hidden garden"))
    }

    @Test
    fun removingAnAttachmentDropsItFromEffectiveContext() {
        runBlocking { characters.save(Character(id = "attachRemove", name = "R", memoryMode = "OFF")) }
        val saved = runBlocking { referenceStore.add("attachRemove", "temp.txt", "a fact about a floating castle".toByteArray(), "text/plain") }
        val conv = conversationOf("attachRemove")
        assertTrue(context(conv.id).contains("floating castle"))
        runBlocking { referenceStore.remove(saved) }
        assertTrue("removed reference row must be gone", runBlocking { characters.references("attachRemove") }.isEmpty())
        assertFalse("removed attachment must no longer reach effective context", context(conv.id).contains("floating castle"))
    }
}
