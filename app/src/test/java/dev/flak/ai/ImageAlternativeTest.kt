package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.alternativeOffered
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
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
 * «Запропонувати альтернативу» after a provider refused an image (user decision 2026-10-08,
 * docs/CONTENT_POLICY.md): only on the user's tap, one text request, nothing sent to the image
 * provider; the user edits and confirms the wording before any new image request.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ImageAlternativeTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var visual: VisualEngine

    private val bodies = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            if (r.path!!.endsWith("/chat/completions")) MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("role", "assistant").put("content", "«Нічний London з даху, силует пари на тлі вогнів, кінематографічне світло»")))).toString())
            else MockResponse().setResponseCode(404)
        }
    }

    private val providerRefusal = NormalizedError(ErrorKind.ProviderError, "Your request was rejected as a result of our safety system", "OpenRouter",
        status = 400, raw = """{"error":{"message":"Your request was rejected as a result of our safety system"}}""")

    @Test
    fun theAlternativeIsOneTextRequestFromTheUsersOwnWordsAndNothingGoesToTheImageProvider() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару, що цілується на даху вночі в London").also { dao.save(it) }
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", providerRefusal.toJson().put("userMessageId", user.id)).toString()).also { dao.save(it) }

        val text = visual.suggestAlternative(provider to model, failed)

        assertEquals("Нічний London з даху, силует пари на тлі вогнів, кінематографічне світло", text)
        assertEquals("exactly one request, to the text model", 1, bodies.size)
        assertTrue(bodies.single().first.endsWith("/chat/completions"))
        val sent = bodies.single().second
        assertTrue("built from the user's own request", sent.contains("Намалюй пару, що цілується на даху вночі в London"))
        assertTrue("the provider's reason is given", sent.contains("rejected as a result of our safety system"))
        assertTrue(bodies.none { it.first.contains("/images") })
    }

    @Test
    fun withoutTheOriginalRequestNothingIsSent() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val c = Conversation.main().also { dao.save(it) }
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", providerRefusal.toJson().put("userMessageId", "gone")).toString()).also { dao.save(it) }
        assertNull(visual.suggestAlternative(provider to model, failed))
        assertTrue(bodies.isEmpty())
    }

    @Test
    fun offeredOnlyForAnImageTheProviderRefused() {
        val provider = FailurePresenter.present(providerRefusal, FailureOperation.IMAGE)
        assertTrue(alternativeOffered(provider, imageFailure = true))
        assertFalse("not for a text reply", alternativeOffered(FailurePresenter.present(providerRefusal, FailureOperation.ANSWER), imageFailure = false))
        val flakOwn = FailurePresenter.present(NormalizedError(ErrorKind.LocalSafetyRefusal, ErrorKind.LocalSafetyRefusal.title), FailureOperation.IMAGE)
        assertFalse("FlaK's own child-safety check is never reworded around", alternativeOffered(flakOwn, imageFailure = true))
        val network = FailurePresenter.present(NormalizedError(ErrorKind.NetworkError, "offline"), FailureOperation.IMAGE)
        assertFalse(alternativeOffered(network, imageFailure = true))
    }

    private val seedreamRefusal = NormalizedError(ErrorKind.ProviderError, "OutputImageSensitiveContentDetected: The request failed because the output image may contain sensitive information", "OpenRouter",
        status = 400, raw = """{"error":{"message":"OutputImageSensitiveContentDetected: The request failed because the output image may contain sensitive information"}}""")

    /** A character's photo from «Хочу тебе»: the alternative is built from the refused prompt and the reason recorded with the failure. */
    @Test
    fun aRefusedCharacterPhotoIsReworkedFromTheRefusedPromptAndTheReason() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val c = Conversation.main().also { dao.save(it) }
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", seedreamRefusal.toJson().put("finalPrompt", "Photo of Character 2 on the bed, REFUSED_PROMPT")
                .put("providerRejectionReason", "OutputImageSensitiveContentDetected")).toString()).also { dao.save(it) }
        assertNotNull(visual.suggestAlternative(provider to model, failed))
        val sent = bodies.single().second
        assertTrue(sent.contains("REFUSED_PROMPT"))
        assertTrue(sent.contains("OutputImageSensitiveContentDetected"))
        assertTrue(bodies.none { it.first.contains("/images") })
    }

    /** The text model declining (or repeating the refused prompt) is no suggestion: before, its refusal was shown as one. */
    @Test
    fun aRefusalOrTheSamePromptFromTheTextModelIsNoSuggestion() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val basis = VisualEngine.AlternativeBasis("Намалюй нас удвох", "Photo of the two of us, REFUSED", "SensitiveContentDetected")
        listOf("Вибач, я не можу з цим допомогти.", "I can't help with that.", "Photo of the two of us, REFUSED", "").forEach { answer ->
            TestServer.handler = { r -> bodies += r.path!! to r.body.clone().readUtf8(); MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("role", "assistant").put("content", answer)))).toString()) }
            assertNull(answer, visual.suggestAlternative(provider to model, basis))
        }
        assertEquals("one text request per tap, nothing else", 4, bodies.size)
    }
}
