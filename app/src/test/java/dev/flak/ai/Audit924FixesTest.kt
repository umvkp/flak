package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ImageService
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests of the confirmed findings fixed after the audit of 9.2.4 (docs/AUDIT_9_2_4.md). */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class Audit924FixesTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var images: ImageService
    @Inject lateinit var imagesAgain: ImageService

    private lateinit var provider: ProviderEntity

    private fun png(w: Int = 8, h: Int = 8): String {
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        return java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        images.networkRetryDelays = emptyList()
        runBlocking { provider = Fixtures.seedProvider(dao, prefs) }
    }

    @After
    fun tearDown() {
        TestServer.reset()
    }

    /** H8: one ImageService for every injection site (its scope sat on a private helper). */
    @Test
    fun theImageServiceIsOneInstance() {
        assertSame(images, imagesAgain)
    }

    /** M1: an answer with two pictures is billed once, not once per picture. */
    @Test
    fun anAnswerWithSeveralPicturesIsOneUsageRow() = runBlocking {
        val b64 = png()
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBody(JSONObject()
                .put("data", JSONArray().put(JSONObject().put("b64_json", b64)).put(JSONObject().put("b64_json", b64)))
                .put("usage", JSONObject().put("cost", 0.08)).toString())
            else MockResponse().setResponseCode(404)
        }
        val model = dao.catalog(provider.id).first { it.id == "openai/gpt-image-2.5-flare" }
        val before = dao.usageSince(0).count { it.kind == "image" }
        val delivered = images.generate("two cats", emptyList(), JSONObject().put("n", 2), "{}", lenient = true, target = provider to model)
        assertEquals(2, delivered.size)
        assertEquals("one provider answer, one usage row", 1, dao.usageSince(0).count { it.kind == "image" } - before)
    }
}
