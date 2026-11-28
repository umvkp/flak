package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-48 (the user, 2026-10-31, of the empty main chat whose «Deep Research» chip was cut at the right edge: «зроби тут 2 рідки по 2
 * пункти в кожному. вибрати модель фото зробити дослідження і код зроби компактно вирівняй всее»): the start screen offers four
 * equal cells in two rows — the chat's model and a photo, then research and code — every one inside the screen.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class LandingGridUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences

    private var scenario: ActivityScenario<MainActivity>? = null

    // The activity is closed and the theme put back to its default: left open, the next class in the same JVM hung in its setUp's
    // runBlocking (MainChatSmoothStreamingUiTest, twice in the full suite and with this class alone before it).
    @After fun tearDown() {
        scenario?.close()
        runBlocking { prefs.set("theme", "System") }
        TestServer.reset()
    }

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    private fun start(language: AppLanguage) {
        hilt.inject()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), language)
        TestServer.reset()
        TestServer.handler = { MockResponse().setResponseCode(404) }
        runBlocking {
            prefs.set("theme", "Dark")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            Fixtures.seedProvider(dao, prefs)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            idle()
            compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag("landing-code").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun twoRowsOfTwoInsideTheScreen() {
        val model = bounds("landing-model"); val image = bounds("landing-image")
        val research = bounds("landing-research"); val code = bounds("landing-code")
        val screen = compose.onRoot().fetchSemanticsNode().size.width.toFloat()
        // Two rows: a row's cells share their top; the second row is under the first.
        assertEquals(model.top, image.top, 0.5f)
        assertEquals(research.top, code.top, 0.5f)
        assertTrue("the second row is under the first", research.top >= model.bottom)
        // Two columns: the same left edges and widths, the same height everywhere.
        assertEquals(model.left, research.left, 0.5f)
        assertEquals(image.left, code.left, 0.5f)
        listOf(image, research, code).forEach { assertEquals(model.width, it.width, 1.5f); assertEquals(model.height, it.height, 0.5f) }
        assertTrue("the second column is right of the first", image.left > model.right)
        // Nothing is cut at the edge, and the grid is centred under the mark.
        listOf(model, image, research, code).forEach { assertTrue(it.left >= 0f && it.right <= screen) }
        assertEquals(model.left, screen - code.right, 1.5f)
        assertEquals(4, listOf("landing-model", "landing-image", "landing-research", "landing-code").count { compose.onAllNodesWithTag(it).fetchSemanticsNodes().size == 1 })
    }

    private fun shot(name: String) {
        val dir = File(System.getProperty("flak.screenshots") ?: "build/screenshots").apply { mkdirs() }
        // The window drawn as it is (captureToImage waits for an idle screen, and the composer's cursor never idles).
        scenario!!.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            File(dir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun theStartScreenIsTwoRowsOfTwoEqualCells() {
        start(AppLanguage.UKRAINIAN)
        twoRowsOfTwoInsideTheScreen()
        shot("landing-grid-uk.png")
    }

    @Test fun theRussianLabelsStayInTheirCells() {
        start(AppLanguage.RUSSIAN)
        twoRowsOfTwoInsideTheScreen()
        shot("landing-grid-ru.png")
    }

    @Test fun codePutsItsPromptInTheField() {
        start(AppLanguage.UKRAINIAN)
        compose.onNodeWithTag("landing-code").performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("Напиши код, який", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Повідомлення").assertIsFocused()
    }
}
