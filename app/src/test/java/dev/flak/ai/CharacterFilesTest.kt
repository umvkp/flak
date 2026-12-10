package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterPhotos
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Character reference files: photos stay images, TXT/MD/PDF become text reference context, the
 * user's instructions stay separate and first; everything is persisted with name/type/size.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class CharacterFilesTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var store: CharacterReferenceStore

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun png(w: Int = 4, h: Int = 4): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                body.contains("You maintain long-term memory") -> TestServer.sse(Fixtures.chunk("{\"memories\":[]}"), Fixtures.finish(), "[DONE]")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Привіт."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking { characters.save(Character(id = "C", name = "Mira", instructions = "INSTRUCTION: відповідай коротко.", memoryMode = "OFF")) }
    }

    @Test
    fun filesAreStoredWithTheirRealTypeNameAndSizeAndBadOnesAreRefusedClearly() = runBlocking {
        val txt = store.add("C", "biography.txt", "Mira was born in Lviv. LORE_TXT_42".toByteArray(), "text/plain")
        val md = store.add("C", "style.md", "# Style\n- speaks softly LORE_MD_77".toByteArray(), "text/markdown")
        val photo = store.add("C", "face.png", png(), "image/png")
        // A JPEG/PNG with a wrong extension is recognised by its bytes.
        val misnamed = store.add("C", "outfit.txt", png(), "text/plain")
        val refs = characters.references("C")
        assertEquals(4, refs.size)
        assertEquals("text/plain", txt.mime)
        assertEquals("DOCUMENT", txt.role)
        assertEquals("biography.txt", txt.name)
        assertEquals("Mira was born in Lviv. LORE_TXT_42".toByteArray().size.toLong(), txt.size)
        assertEquals("text/markdown", md.mime)
        assertEquals("PRIMARY", photo.role)
        assertEquals("image/png", misnamed.mime)
        assertFalse(misnamed.isDocument)
        assertEquals(listOf("TXT", "MD", "PNG", "PNG"), refs.map(CharacterReferenceStore::typeLabel))

        val unsupported = runCatching { store.add("C", "tool.exe", byteArrayOf(0x4D, 0x5A, 0, 1, 2), "application/octet-stream") }.exceptionOrNull()
        assertTrue(unsupported is CharacterReferenceStore.Rejected)
        assertEquals("Формат «exe» не підтримується. Додайте JPG, PNG, WEBP, TXT, MD або PDF.", unsupported!!.message)
        // Size alone decides rejection; a zero-filled array is enough and stays fast even at 100 MB.
        val huge = runCatching { store.add("C", "big.txt", ByteArray(CharacterReferenceStore.MAX_BYTES + 1), "text/plain") }.exceptionOrNull()
        assertTrue(huge!!.message!!.startsWith("Файл «big.txt» завеликий"))
        val gif = runCatching { store.add("C", "anim.gif", "GIF89a\u0001\u0000".toByteArray(), "image/gif") }.exceptionOrNull()
        assertEquals("Формат зображення «anim.gif» не підтримується. Додайте JPG, PNG або WEBP.", gif!!.message)
        assertEquals("refused files are not stored", 4, characters.references("C").size)

        // Replace keeps the id; remove deletes the row and the file.
        val replaced = store.add("C", "biography-v2.md", "New bio LORE_V2".toByteArray(), "text/markdown", replacing = txt)
        assertEquals(txt.id, replaced.id)
        assertFalse(File(txt.path).exists())
        assertEquals("biography-v2.md", characters.references("C").single { it.id == txt.id }.name)
        store.remove(md)
        assertFalse(File(md.path).exists())
        assertEquals(3, characters.references("C").size)
    }

    @Test
    fun textFilesReachContextWhileInternalPhotosStayOutOfUserMessage() {
        runBlocking {
            store.add("C", "biography.txt", "Mira was born in Lviv. LORE_TXT_42".toByteArray(), "text/plain")
            store.add("C", "face.png", png(), "image/png")
        }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val c = Conversation.character(runBlocking { characters.character("C")!! }).also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Розкажи про себе"))
            withTimeout(20_000) {
                engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
                engine.background.first { it == 0 }
            }
        }
        val request = JSONObject(bodies.first { it.contains("Розкажи про себе") })
        val messages = request.getJSONArray("messages")
        val system = messages.getJSONObject(0)
        assertEquals("system", system.getString("role"))
        val systemText = system.getString("content")
        assertTrue("reference file text is context", systemText.contains("[Файл: biography.txt]") && systemText.contains("LORE_TXT_42"))
        assertTrue("instructions come before reference files", systemText.indexOf("INSTRUCTION: відповідай коротко.") in 0 until systemText.indexOf("LORE_TXT_42"))
        val last = messages.getJSONObject(messages.length() - 1)
        assertEquals("internal face references belong to image execution, not a fresh user upload", "Розкажи про себе", last.getString("content"))
        assertFalse("file text never inside the user's message", last.getString("content").contains("LORE_TXT_42"))
    }

    @Test
    fun documentsAreNeverUsedAsIdentityPhotos() = runBlocking {
        val doc = store.add("C", "notes.md", "LORE".toByteArray(), "text/markdown")
        val face = store.add("C", "face.png", png(), "image/png")
        val all = characters.references("C")
        val selection = dev.flak.ai.domain.character.ReferenceSelection(all, explicit = false, identity = dev.flak.ai.domain.character.IdentitySet.of(all))
        val picked = dev.flak.ai.domain.character.CharacterImagePromptCompiler.pickReferences("SELFIE", selection)
        assertEquals(listOf(face.id), picked.map { it.id })
        assertTrue(doc.id !in picked.map { it.id })
    }

    /** SCR-11 (audit 9.5.0): five photos added at once — one PRIMARY face, each in its own place in the order. */
    @Test fun photosAddedTogetherGetOnePrimaryAndTheirOwnOrder() = kotlinx.coroutines.runBlocking {
        val bmp = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        characters.save(dev.flak.ai.data.Character(id = "many-photos", name = "Оля"))
        kotlinx.coroutines.coroutineScope {
            (1..5).map { n -> async(kotlinx.coroutines.Dispatchers.IO) { store.add("many-photos", "p$n.png", bytes, "image/png") } }.forEach { it.await() }
        }
        val refs = characters.references("many-photos")
        assertEquals(1, refs.count { it.role == "PRIMARY" })
        assertEquals(5, refs.map { it.sortOrder }.distinct().size)
    }
}
