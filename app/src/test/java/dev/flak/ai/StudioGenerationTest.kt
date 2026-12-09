package dev.flak.ai

import androidx.lifecycle.viewModelScope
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
import dev.flak.ai.ui.images.ImagesViewModel
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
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

/** The Images studio: a picture asked for is made, whichever of its screens the user is on by then. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class StudioGenerationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var drafts: ImageDraftStore
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var imageService: ImageService
    @Inject lateinit var notices: Notices
    @Inject lateinit var session: Session
    @Inject lateinit var studioRuns: dev.flak.ai.ui.images.StudioGenerations
    @Inject lateinit var visualEngine: dev.flak.ai.domain.visual.VisualEngine

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun png(): String {
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        return java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    @Before fun setUp() {
        hilt.inject()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.reset()
        imageService.networkRetryDelays = emptyList()
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val picture = png()
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBodyDelay(800, TimeUnit.MILLISECONDS)
                .setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", picture))).toString())
            else MockResponse().setResponseCode(404)
        }
    }

    @After fun tearDown() {
        TestServer.reset()
        Dispatchers.resetMain()
    }

    private fun studio() = ImagesViewModel(dao, drafts, models, imageService, prefs, notices, session, visualEngine, app, ConversationCreator(session, dao), studioRuns)

    /** SCR-02 (audit 9.5.0): «Ще раз» in the viewer ran in the viewer's own model, which closed with it, and the request died silently. */
    @Test fun againFromTheViewerIsMadeAfterTheViewerCloses() = runBlocking {
        val file = File(app.filesDir, "media/studio-source.png").apply { parentFile!!.mkdirs(); writeBytes(java.util.Base64.getDecoder().decode(png())) }
        val source = GeneratedImage(id = "studio-source", path = file.path, prompt = "кіт у капелюсі", model = "openai/gpt-image-2.5-flare", metadata = "{}").also { dao.save(it) }
        val grid = studio()
        val viewer = studio()
        try {
            viewer.regenerate(source)
            viewer.viewModelScope.cancel()
            val made = withTimeoutOrNull(15_000) {
                while (dao.images().first().none { it.id != source.id && it.prompt.contains("кіт у капелюсі") }) delay(50)
                true
            }
            assertNotNull("the picture was made (studio error: ${grid.error.value?.message}; requests: ${TestServer.requests.map { it.path }})", made)
            withTimeoutOrNull(5_000) { while (grid.generating.value != 0) delay(20) }
            assertEquals("and the studio no longer shows it as being made", 0, grid.generating.value)
        } finally {
            grid.viewModelScope.cancel()
        }
    }
}
