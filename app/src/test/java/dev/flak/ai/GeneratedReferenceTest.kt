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
 * IMG-49. Backup 2026-10-19 (rc.7): Yulia's only enabled reference «5550.jpg» was byte for byte an earlier Seedream 5.0 Pro street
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
        CharacterReference(id = id, characterId = "yulia", path = path, mime = mime, name = "$id.jpg", tags = ReferenceTag.json(tags), enabled = enabled)

    // The generator's file and the reference's own copy of it: other paths, the same bytes.
    private val seedream = ByteArray(4096) { (it * 31 % 251).toByte() }

    @Test fun aReferenceThatIsAGeneratedImageByteForByteIsFoundAndARealPhotoOfTheSameSizeIsNot() {
        val generated = file("1b10fc56.jpg", seedream)
        val copy = file("66532471.jpg", seedream.copyOf())
        val real = file("real.jpg", seedream.copyOf().also { it[100] = (it[100] + 1).toByte() })
        val set = IdentitySet.of(listOf(ref("5550", copy.path, tags = listOf(ReferenceTag.FACE)), ref("body", real.path, tags = listOf(ReferenceTag.BODY))))
        assertEquals(listOf("5550"), GeneratedReferences.among(set, listOf(generated.path)).map { it.id })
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

    @Test fun theProfileFlagsYuliasGeneratedSelfieAndLeavesItEnabled() = runBlocking {
        val generated = file("1b10fc56.jpg", seedream)
        val copy = file("66532471.jpg", seedream.copyOf())
        characters.save(Character(id = "yulia", name = "Юля"))
        characters.save(ref("5550", copy.path))
        dao.save(GeneratedImage(path = generated.path, prompt = "Subject: Юля", model = "bytedance-seed/seedream-5-0-pro", metadata = "{}", mime = "image/jpeg"))
        val vm = CharacterDetailViewModel(SavedStateHandle(mapOf("id" to "yulia")), ApplicationProvider.getApplicationContext(), dao, characters, memory, owners,
            continuity, assembler, resolver, notices, deviceTools, referenceStore, models, preferences, voiceMedia, speech, textModels)
        val flagged = withTimeout(10_000) { vm.generatedReferences.first { it.isNotEmpty() } }
        assertEquals(listOf("5550"), flagged.map { it.id })
        assertTrue("a warning only: the reference stays on", characters.referencesFlow("yulia").first().single().enabled)
    }
}
