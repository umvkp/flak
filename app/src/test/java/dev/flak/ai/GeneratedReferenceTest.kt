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
import dev.flak.ai.domain.character.GeneratedReferences
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.OwnPhotos
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.characters.CharacterDetailViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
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
 * IMG-49. Backup 2026-10-19 (rc.7): Character 2's only enabled reference «5550.jpg» was byte for byte an earlier Seedream 5.0 Pro street
 * selfie FlaK had generated; every new photo copied that generated look (a slim build over her «великі груди»). The profile's
 * photo tab says which of her identity photos FlaK generated; the references stay as the user set them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class GeneratedReferenceTest {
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

    private val check = IdentityImage.faceCheck
    private val dir = File(System.getProperty("java.io.tmpdir"), "generated-ref-" + System.nanoTime()).apply { mkdirs() }

    @Before fun setUp() {
        hilt.inject()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        IdentityImage.faceCheck = { true }
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        IdentityImage.faceCheck = check
        IdentityImage.forgetFaces()
        dir.deleteRecursively()
    }

    private fun file(name: String, bytes: ByteArray) = File(dir, name).apply { writeBytes(bytes) }

    private fun ref(id: String, path: String, enabled: Boolean = true, tags: List<ReferenceTag> = listOf(ReferenceTag.OTHER), mime: String = "image/jpeg") =
        CharacterReference(id = id, characterId = "character2", path = path, mime = mime, name = "$id.jpg", tags = ReferenceTag.json(tags), enabled = enabled)

    // The generator's file and the reference's own copy of it: other paths, the same bytes.
    private val seedream = ByteArray(4096) { (it * 31 % 251).toByte() }

    /** SCR-04 (audit 9.5.0): a notification tap closes the editor without asking; its unsaved edits wait for the user's return. */
    @Test fun unsavedEditsOutliveTheEditorsScreen() = runBlocking {
        val her = Character(id = "draft-her", name = "Оля").also { characters.save(it) }
        fun editor() = CharacterDetailViewModel(SavedStateHandle(mapOf("id" to her.id)), ApplicationProvider.getApplicationContext(), dao, characters, memory, owners,
            continuity, assembler, resolver, notices, deviceTools, referenceStore, models, preferences, voiceMedia, speech, textModels, goals, ingestor, study)
        val first = editor()
        first.updateDraft(her.copy(instructions = "Пише коротко, з гумором"))
        first.viewModelScope.cancel()
        val back = editor()
        assertEquals("Пише коротко, з гумором", back.currentDraft(her).instructions)
        back.clearDraft()
        assertEquals(her, back.currentDraft(her))
    }

    @Test fun aReferenceThatIsAGeneratedImageByteForByteIsFoundAndARealPhotoOfTheSameSizeIsNot() {
        val generated = file("1b10fc56.jpg", seedream)
        val copy = file("66532471.jpg", seedream.copyOf())
        val real = file("real.jpg", seedream.copyOf().also { it[100] = (it[100] + 1).toByte() })
        val set = IdentitySet.of(listOf(ref("5550", copy.path, tags = listOf(ReferenceTag.FACE)), ref("body", real.path, tags = listOf(ReferenceTag.BODY))))
        assertEquals(listOf("5550"), GeneratedReferences.among(set, listOf(generated.path)).map { it.id })
    }

    /**
     * IMG-101 (backup 2026-11-10): from 07.11 her PRIMARY face reference was FlaK's own photo of 06.11, and every photo copied a
     * generated face. A real photo is her face before a generated one, whatever its order or its PRIMARY mark; with no real one
     * enabled the generated one still is.
     */
    @Test fun aRealFaceComesBeforeAGeneratedOneWhateverItsMark() {
        val real = ref("6161", "/x/6161.jpg", tags = listOf(ReferenceTag.FACE)).copy(sortOrder = 1)
        val made = ref("6748", "/x/6748.jpg", tags = listOf(ReferenceTag.FACE)).copy(sortOrder = 0, role = "PRIMARY")
        val generated = { r: CharacterReference -> r.id == "6748" }
        val set = IdentitySet.of(listOf(made, real), generated)
        assertEquals("6161", set.primaryFace?.id)
        assertTrue("a generated face is not sent beside a real one", set.faces.none { it.id == "6748" })
        assertEquals("as before when FlaK does not know", "6748", IdentitySet.of(listOf(made, real)).primaryFace?.id)
        assertEquals("the only face she has", "6748", IdentitySet.of(listOf(made), generated).primaryFace?.id)
        assertEquals("6161", dev.flak.ai.domain.character.ReferenceSelection.forChat(listOf(made, real), dev.flak.ai.data.ChatConfig(), generated).identity.primaryFace?.id)
    }

    @Test fun onlyTheEnabledIdentityPhotosAreChecked() {
        val generated = file("g.jpg", seedream)
        val off = file("off.jpg", seedream.copyOf())
        val doc = file("doc.txt", seedream.copyOf())
        val set = IdentitySet.of(listOf(ref("off", off.path, enabled = false), ref("doc", doc.path, mime = "text/plain")))
        assertTrue("a disabled photo or a document is never sent as her", GeneratedReferences.among(set, listOf(generated.path)).isEmpty())
        assertTrue("nothing generated, nothing to say", GeneratedReferences.among(IdentitySet.of(listOf(ref("x", off.path))), emptyList()).isEmpty())
    }

    @Test fun herDeliveredPhotosAttachedBackStillMatchByTheSameBytes() {
        val delivered = file("d.jpg", seedream)
        val attached = file("a.jpg", seedream.copyOf())
        val other = file("o.jpg", ByteArray(4096))
        val match = OwnPhotos.match(listOf("image/jpeg|${other.path}", "image/jpeg|${attached.path}"), listOf(OwnPhotos.Delivered(delivered.path, "c", 1L)))
        assertEquals(setOf(1), match.keys)
    }

    @Test fun theProfileFlagsCharacter2sGeneratedSelfieAndLeavesItEnabled() = runBlocking {
        val generated = file("1b10fc56.jpg", seedream)
        val copy = file("66532471.jpg", seedream.copyOf())
        characters.save(Character(id = "character2", name = "Character 2"))
        characters.save(ref("5550", copy.path))
        dao.save(GeneratedImage(path = generated.path, prompt = "Subject: Character 2", model = "bytedance-seed/seedream-5-0-pro", metadata = "{}", mime = "image/jpeg"))
        val vm = CharacterDetailViewModel(SavedStateHandle(mapOf("id" to "character2")), ApplicationProvider.getApplicationContext(), dao, characters, memory, owners,
            continuity, assembler, resolver, notices, deviceTools, referenceStore, models, preferences, voiceMedia, speech, textModels, goals, ingestor, study)
        val flagged = withTimeout(10_000) { vm.generatedReferences.first { it.isNotEmpty() } }
        assertEquals(listOf("5550"), flagged.map { it.id })
        assertTrue("a warning only: the reference stays on", characters.referencesFlow("character2").first().single().enabled)
    }
}
