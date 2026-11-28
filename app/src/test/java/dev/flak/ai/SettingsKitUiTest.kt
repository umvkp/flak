@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.flak.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Notices
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The settings design system (FlaK 4.0, user 2026-10-11: «стиль має бути по всьому додатку один, тож і
 * підпункти теж; гарно, компактно, логічно»). Every settings screen and sub-screen is built from
 * SettingsKit: one text edge for labels, rows and footers, one row height, roles for every control.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SettingsKitUiTest {
    @get:Rule val compose = createComposeRule()

    private fun left(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
    private fun height(tag: String) = with(compose.density) { compose.onNodeWithTag(tag).fetchSemanticsNode().size.height.toDp() }

    @Test fun labelsRowsAndFootersShareOneTextEdgeAndOneRowHeight() {
        compose.setContent {
            FlakTheme {
                Column {
                    SettingsGroup("Група", footer = "Пояснення") {
                        SettingsRow("Рядок", "опис", modifier = Modifier.testTag("row")) {}
                        SettingsSwitch("Перемикач", checked = true, modifier = Modifier.testTag("switch")) {}
                        SettingsRadio("Вибір", selected = true, modifier = Modifier.testTag("radio")) {}
                        SettingsAction("Дія", modifier = Modifier.testTag("action")) {}
                        SettingsValue("Мітка", "значення")
                        SettingsField { Text("Поле", Modifier.fillMaxWidth().testTag("field")) }
                    }
                }
            }
        }
        val edge = left("Група")
        listOf("Рядок", "Перемикач", "Дія", "Мітка", "Пояснення").forEach { assertEquals(it, edge, left(it), 1f) }
        assertEquals("SettingsField shares TextEdge", edge, compose.onNodeWithTag("field", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left, 1f)
        listOf("row", "switch", "radio", "action").forEach { assertTrue("$it is at least 48dp", height(it) >= 48.dp) }
        // Roles a screen reader announces, as the chips and buttons they replace did.
        compose.onNodeWithTag("switch").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsOn()
        compose.onNodeWithTag("radio").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsSelected()
        compose.onNodeWithTag("action").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    /** «OpenRouter: Connected · 602 моделей» with details stood as tall as a card: «Деталі» had its own row. */
    @Test fun aNoticeWithDetailsIsOneCompactRow() {
        var opened = false
        compose.setContent {
            FlakTheme { FlakNotice(Notices.Notice("OpenRouter: Connected · 602 моделей", details = "200 OK"), onDismiss = {}, modifier = Modifier.fillMaxWidth()) }
        }
        assertTrue("one row: ${height("flak-notice")}", height("flak-notice") <= 48.dp)
        val text = compose.onNodeWithText("OpenRouter: Connected · 602 моделей").fetchSemanticsNode().boundsInRoot
        val details = compose.onNodeWithText("Details").fetchSemanticsNode().boundsInRoot
        assertTrue("«Details» sits in the text's row", details.center.y in text.top..text.bottom)
        assertTrue("…after the text", details.left > text.right - 1f)
    }

    /** «Новий персонаж» opened half-way: the last template and «Створити» were off screen. Every sheet opens fully. */
    @Test fun aSheetOpensToItsContentAtOnce() {
        compose.setContent {
            FlakTheme {
                FlakBottomSheet({}) {
                    Column {
                        repeat(10) { Text("Рядок $it", Modifier.height(56.dp)) }
                        Text("Створити", Modifier.testTag("last"))
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("last").assertIsDisplayed()
    }
}
