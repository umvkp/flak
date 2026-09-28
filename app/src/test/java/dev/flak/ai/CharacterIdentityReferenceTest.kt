package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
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
 * Regression coverage for the "це ти" bug: a reference photo the user attaches IN CHAT and
 * explicitly marks as the character ("це ти" / "this is you" / "same face") must become a durable
 * [CharacterReference] — not just a hint used for the one photo it was attached to — and it must
 * never do so for a photo attached without that explicit statement. See [dev.flak.ai.domain.character.CharacterPhotos.promoteIdentityReference].
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterIdentityReferenceTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    private lateinit var media: File
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun png(size: Int = 4): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "SELFIE").put("emotional", "calm").toString())
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Добре, я тебе бачу."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            credentials.put(provider.id, "sk-secret-key-123")
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            media = File(context.filesDir, "media").apply { mkdirs() }
            characters.save(Character(id = "mira", name = "Mira", memoryMode = "AUTOMATIC", description = "Mira, 27 years old."))
        }
    }

    private fun send(c: Conversation, text: String, images: String = "[]", settings: ChatSettings = ChatSettings()): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = images))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun attach(name: String, bytes: ByteArray = png(6)) = File(media, name).apply { writeBytes(bytes) }

    private fun newChat(): Conversation = runBlocking { Conversation.character(characters.character("mira")!!).also { dao.save(it) } }

    // ---- A: explicit "це ти" + attached photo becomes a durable reference ----

    @Test
    fun anAttachedPhotoMarkedCeTyBecomesADurableCharacterReference() = runBlocking {
        assertTrue("no reference yet", characters.references("mira").isEmpty())
        val c = newChat()
        val photo = attach("face.png")
        val answer = send(c, "Це ти! Ось моє фото. Скинь селфі", images = JSONArray().put("image/png|${photo.absolutePath}").toString())
        assertTrue("the photo request produced a photo", JSONArray(answer.images).length() > 0)
        val refs = characters.references("mira")
        assertEquals("the attachment was promoted to a reference", 1, refs.size)
        assertTrue("tagged as a face reference", ReferenceTag.FACE in refs.first().tagList)
        assertEquals("the only reference becomes PRIMARY", "PRIMARY", refs.first().role)
        // The copy is independent of the ephemeral chat attachment (survives even if it is deleted).
        assertNotEquals(photo.absolutePath, refs.first().path)
        assertTrue(File(refs.first().path).exists())

        // The NEXT turn, with no attachment at all, must still use that identity — this is the
        // actual bug: before this fix, identity was lost the moment the attachment left the message.
        val next = send(c, "Скинь ще одне фото")
        val v = JSONObject(next.meta).getJSONObject("visual")
        assertTrue("a face reference is now used automatically", v.getJSONObject("identity").getJSONArray("references").length() > 0)
        assertEquals("FACE_REFERENCES", v.getJSONObject("identity").getString("mode").let { if (it.startsWith("FACE")) "FACE_REFERENCES" else it })
    }

    // ---- B: an attached photo with no explicit identity statement never becomes a reference ----

    @Test
    fun anAttachedPhotoWithoutAnExplicitStatementIsNeverPromoted() = runBlocking {
        val cat = attach("cat.png")
        send(newChat(), "Ось фото, зроби щось схоже. Скинь фото", images = JSONArray().put("image/png|${cat.absolutePath}").toString())
        assertTrue("no reference was created from an unrelated attachment", characters.references("mira").isEmpty())
    }

    // ---- C: a character with a reference sends its actual bytes in the outbound image request ----

    @Test
    fun aCharacterWithAReferenceSendsItsBytesInTheOutboundImageRequest() = runBlocking {
        val bytes = png(9)
        referenceStore.add("mira", "face.png", bytes, "image/png", tags = listOf(ReferenceTag.FACE))
        send(newChat(), "Скинь селфі")
        val imageRequests = bodies.filter { it.first.contains("/images") }
        assertTrue("an image request was made", imageRequests.isNotEmpty())
        // The reference bytes are attached as a real image (multipart "image" field), not just
        // described in the text prompt.
        assertTrue("the request carries an actual image part, not text only", imageRequests.any { it.second.contains("name=\"image") })
    }

    // ---- D: an image model that cannot take references never silently drops identity ----

    @Test
    fun aModelThatCannotAcceptReferencesIsNotUsedForTheCharactersPhoto() = runBlocking {
        referenceStore.add("mira", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        val c = newChat().let { it.copy(chatConfig = ChatConfig(imageModel = "or|inclusionai/ming-image-0.1-design").toJson()) }
        dao.save(c)
        val answer = send(c, "Скинь селфі")
        // Before: the reference was dropped and a text-only photo of a DIFFERENT person was
        // returned as the character. Now nothing is generated and the card says why.
        assertTrue("no image request was sent", bodies.none { it.first.contains("/images") })
        assertEquals(0, JSONArray(answer.images).length())
        val f = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertEquals("REFERENCE_NOT_SUPPORTED", f.getString("imageKind"))
        val view = dev.flak.ai.domain.FailurePresenter.present(dev.flak.ai.domain.NormalizedError.from(f)!!, dev.flak.ai.domain.FailureOperation.IMAGE)
        assertEquals(dev.flak.ai.domain.FailureCategory.REFERENCE_NOT_SUPPORTED, view.category)
        assertEquals("Ця модель не підтримує референс-фото персонажа", view.title)
        assertEquals("Оберіть сумісну модель.", view.explanation)
    }

    // ---- E: a generated photo never itself becomes a reference (guards the earlier fix stays true) ----

    @Test
    fun aGeneratedPhotoNeverBecomesAReferenceByItself() = runBlocking {
        referenceStore.add("mira", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        val c = newChat()
        send(c, "Скинь селфі")
        send(c, "ще одне фото")
        assertEquals("only the one manually-added reference exists", 1, characters.references("mira").size)
    }

    // ---- G: persistence — a reference added in one session is still there after "restart" ----

    @Test
    fun aPromotedReferenceSurvivesAFreshRead() = runBlocking {
        val photo = attach("face.png")
        send(newChat(), "Це ти на фото. Скинь селфі", images = JSONArray().put("image/png|${photo.absolutePath}").toString())
        val id = characters.references("mira").single().id
        // Re-reading from the DAO (as a fresh app start would) still finds it, tagged and enabled.
        val reread = characters.references("mira").single { it.id == id }
        assertTrue(reread.enabled)
        assertTrue(ReferenceTag.FACE in reread.tagList)
        assertTrue(File(reread.path).exists())
    }
}
