package dev.flak.ai

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import dev.flak.ai.ui.components.FlakExtendedFab
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * D10 (Pixel 10, 8.2.11): Material3's extended FAB keeps its label under `clearAndSetSemantics`,
 * so «Новий персонаж» and five other buttons had no accessible name. The merged node — what
 * TalkBack reads — must carry the label.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExtendedFabNameTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theButtonIsNamedByItsLabel() {
        compose.setContent { FlakExtendedFab("Новий персонаж", Icons.Outlined.Add, onClick = {}) }
        compose.onNode(hasContentDescription("Новий персонаж") and hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assertExists()
    }

    @Test fun everyExtendedFabInFlakIsTheNamedOne() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        val raw = sources.filter { it.name != "FlakButton.kt" && it.readText().contains("ExtendedFloatingActionButton(") }
        assertTrue("Material3's extended FAB has no accessible name; use FlakExtendedFab: $raw", raw.isEmpty())
        val named = sources.sumOf { f -> Regex("""\bFlakExtendedFab\(""").findAll(f.readText()).count() } - 1
        assertEquals("the six screens' buttons: characters, agents, projects ×2, research, providers", 6, named)
    }
}
