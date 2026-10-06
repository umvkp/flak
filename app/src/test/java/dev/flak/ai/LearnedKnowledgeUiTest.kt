package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.CharacterKnowledge
import dev.flak.ai.ui.characters.LearnedKnowledgeRow
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Web learning UI: view learned facts with source/date/confidence, delete one, clear all after confirmation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class LearnedKnowledgeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun viewDeleteAndClearLearnedKnowledge() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val items = listOf(
            CharacterKnowledge(id = "k1", characterId = "c", topic = "Perseids peak", content = "Peaks around 12-13 August.", sourceUrl = "https://www.astro.example.org/p", confidence = 0.9, retrievedAt = 1_790_000_000_000),
            CharacterKnowledge(id = "k2", characterId = "c", topic = "Moon phase", content = "Full moon on 26 October.", sourceUrl = "https://moon.example/x", confidence = 0.7, retrievedAt = 1_790_000_000_000),
        )
        val deleted = mutableListOf<String>()
        var cleared = 0
        compose.setContent { FlakTheme { Box(Modifier.width(411.dp)) { LearnedKnowledgeRow(items, { deleted += it }, { cleared++ }) } } }
        compose.onNodeWithTag("learned-knowledge").assertTextContains("2", substring = true).performClick()
        compose.onNodeWithText("Perseids peak").assertIsDisplayed()
        compose.onNodeWithText("astro.example.org", substring = true).assertIsDisplayed()
        compose.onNodeWithText("90%", substring = true).assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/outputs/learned-knowledge.png")
        compose.onAllNodesWithContentDescription(app.getString(R.string.char_learning_delete))[1].performClick()
        assertEquals(listOf("k2"), deleted)
        compose.onNodeWithText(app.getString(R.string.char_learning_clear)).performClick()
        assertEquals("clearing asks first", 0, cleared)
        compose.onNodeWithText(app.getString(R.string.char_learning_clear_confirm)).performClick()
        assertEquals(1, cleared)
    }
}
