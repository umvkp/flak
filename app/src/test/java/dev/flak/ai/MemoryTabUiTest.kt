package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The character's Memory tab at a phone's width: every badge of a record is on the card (they wrap, a scrolled
 * row cut the last ones off), badges share one height, and the record's actions still pin, disable, edit and
 * delete it. Memory data and its logic are untouched.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MemoryTabUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val record = MemoryRecord(id = "rec", ownerType = "CHARACTER", ownerId = "ch", type = "RELATIONSHIP", certainty = "TEMPORARY",
        content = "Олег п’є каву без цукру.", importance = 5, sourceConversationId = "chat-1", status = "DISABLED")

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored(); session.open(null)
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
            characters.save(Character(id = "ch", name = "Character 5", instructions = "Ти Character 5."))
            memory.save(record)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun waitFor(timeout: Long = 10_000, condition: () -> Boolean) = compose.waitUntil(timeout) { condition() }

    private fun openMemoryTab() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText("Персонажі").performClick()
        waitFor { compose.onAllNodesWithText("Character 5").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Character 5").onFirst().performClick()
        waitFor { compose.onAllNodes(hasText("Пам’ять") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("Пам’ять") and hasClickAction()).onFirst().performScrollTo().performClick()
        // The pager settles on the tab first: the profile tab's list is also scrollable (under load it was the first one found).
        val memoryList = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) and
            hasAnyDescendant(hasText("Пошук у пам’яті"))
        waitFor { compose.onAllNodes(memoryList).fetchSemanticsNodes().isNotEmpty() }
        // The records come from the database after the tab's header and search field: under the full suite's load the list had its
        // four header rows only when the scroll looked for the card, and the scroll does not wait (2026-10-19 full run).
        waitFor { runCatching { compose.onNode(memoryList).performScrollToNode(hasTestTag("memory-card-rec")) }.isSuccess }
        waitFor { compose.onAllNodesWithTag("memory-card-rec").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun everyBadgeIsOnTheCardAndTheyShareOneHeight() {
        openMemoryTab()
        val card = compose.onNodeWithTag("memory-card-rec").fetchSemanticsNode().boundsInRoot
        val badges = compose.onAllNodes(hasTestTag("memory-badge") and hasAnyAncestor(hasTestTag("memory-card-rec")), useUnmergedTree = true).fetchSemanticsNodes()
        // Kind, certainty, importance, from chat, disabled, and whom it is about (subject, rc.29).
        assertEquals(6, badges.size)
        for (b in badges) {
            val r = b.boundsInRoot
            assertTrue("badge $r inside the card $card", r.left >= card.left && r.right <= card.right && r.top >= card.top && r.bottom <= card.bottom)
        }
        val heights = badges.map { it.boundsInRoot.height }
        assertTrue("one height: $heights", heights.all { abs(it - heights.first()) < 1f })
        listOf("Стосунки", "Тимчасово", "★★★★★", "з чату", "вимкнено").forEach { compose.onNode(hasText(it) and hasAnyAncestor(hasTestTag("memory-card-rec")), useUnmergedTree = true).assertIsDisplayed() }
        compose.onNodeWithTag("memory-card-rec").captureRoboImage("build/outputs/memory-tab-card.png")
    }

    @Test fun theRecordsActionsStillWork() {
        openMemoryTab()
        compose.onNode(hasContentDescription("Закріпити") and hasAnyAncestor(hasTestTag("memory-card-rec"))).performClick()
        waitFor { runBlocking { memory.active("CHARACTER", "ch") + memory.disabled("CHARACTER", "ch") }.single().pinned }
        compose.onNode(hasContentDescription("Увімкнути") and hasAnyAncestor(hasTestTag("memory-card-rec"))).performClick()
        waitFor { runBlocking { memory.active("CHARACTER", "ch") }.singleOrNull()?.status == "ACTIVE" }
        compose.onNode(hasContentDescription("Редагувати") and hasAnyAncestor(hasTestTag("memory-card-rec"))).performClick()
        waitFor { compose.onAllNodesWithTag("memory-editor").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Скасувати") and hasAnyAncestor(hasTestTag("memory-editor"))).performScrollTo().performClick()
        waitFor { compose.onAllNodesWithTag("memory-editor").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasContentDescription("Видалити") and hasAnyAncestor(hasTestTag("memory-card-rec"))).performClick()
        waitFor { runBlocking { memory.active("CHARACTER", "ch") + memory.disabled("CHARACTER", "ch") }.isEmpty() }
    }
}
