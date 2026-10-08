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
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression for the model picker "jump" at the bottom of the list. Reproduced on 0.9.0-dev.4:
 * flinging past the last row moved the whole sheet by ~124 dp and sprang back, because leftover
 * scroll/fling from the list was handed to the bottom sheet. Also checks async catalog updates.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ModelPickerStabilityTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences

    private fun zeta(n: Int) =
        ModelEntity("or", "zeta/model-%03d".format(n), "Zeta Model %03d".format(n), JSONObject().put("id", "zeta/model-%03d".format(n)).put("name", "Zeta Model %03d".format(n)).put("_api", "chat").put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text"))).toString())

    @Test
    fun bottomRowStaysPut() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        TestServer.reset()
        runBlocking {
            prefs.set("theme", "Light")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            Fixtures.seedProvider(dao, prefs)
            dao.saveModels((1..130).map(::zeta))
        }
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        // MainActivity shows nothing until the app-lock setting is read from DataStore (IO).
        compose.waitUntil(15_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                // …and the app is on screen: a laid-out root with content (an empty 0×0 root also has no app-starting).
                compose.onAllNodes(isRoot()).fetchSemanticsNodes().any { it.children.isNotEmpty() && it.size.height > 0 }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText("Zeta Model 130"))
        compose.waitForIdle()
        val before = compose.onNodeWithText("Zeta Model 130", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        runBlocking {
            dao.favorite("or", "zeta/model-005", true)
            dao.touchModel("or", "zeta/model-010", System.currentTimeMillis())
            dao.saveModels(listOf(zeta(0).copy(id = "zeta/model-000", name = "Aaa Zeta New")))
        }
        repeat(10) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        compose.waitForIdle()
        val nodes = compose.onAllNodesWithText("Zeta Model 130", useUnmergedTree = true).fetchSemanticsNodes()
        val after = nodes.firstOrNull()?.boundsInRoot
        println("PICKER before=$before after=$after newVisible=${compose.onAllNodesWithText("Aaa Zeta New", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()}")
        assertNotNull("last row scrolled away", after)
        assertEquals(before.top, after!!.top, 0.5f)

        // Fling past the end of the list, frame by frame: nothing may bounce.
        // Measure the sheet's own scroll viewport; Material's drag-handle description is localized.
        fun handleTop() = compose.onAllNodes(hasScrollToNodeAction()).onLast().fetchSemanticsNode().boundsInRoot.top
        fun rowTop() = compose.onAllNodesWithText("Zeta Model 130", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top ?: -1f
        val handle0 = handleTop()
        val row0 = rowTop()
        compose.mainClock.autoAdvance = false
        var maxHandle = 0f
        var maxRow = 0f
        repeat(3) {
            compose.onAllNodes(hasScrollToNodeAction()).onLast().performTouchInput { swipeUp(startY = bottom - 10f, endY = top + 10f, durationMillis = 80) }
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                maxHandle = maxOf(maxHandle, kotlin.math.abs(handleTop() - handle0))
                maxRow = maxOf(maxRow, kotlin.math.abs(rowTop() - row0))
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        println("PICKER fling maxHandleShift=$maxHandle maxRowShift=$maxRow finalHandle=${handleTop() - handle0} finalRow=${rowTop() - row0}")
        assertEquals("sheet moved while flinging at the end", 0f, maxHandle, 1f)
        assertEquals("last row moved while flinging at the end", 0f, maxRow, 1f)
    }
}
