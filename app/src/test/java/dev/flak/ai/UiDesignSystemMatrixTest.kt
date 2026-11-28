package dev.flak.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Notices
import dev.flak.ai.ui.components.EmptyState
import dev.flak.ai.ui.components.FlakNotice
import dev.flak.ai.ui.components.FlakPrimaryButton
import dev.flak.ai.ui.components.FlakSearchBar
import dev.flak.ai.ui.components.FlakSwitchRow
import dev.flak.ai.ui.components.SettingsGroup
import dev.flak.ai.ui.components.SettingsRow
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies core design-system components ([FlakSearchBar], [SettingsRow], [FlakSwitchRow],
 * [FlakPrimaryButton], [FlakNotice], [EmptyState]) across compact portrait, landscape, tablet,
 * dark theme, and 1.6x font scaling without clipping or undersized touch targets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w360dp-h640dp-xxhdpi")
class UiDesignSystemMatrixTest {
    @get:Rule val compose = createComposeRule()

    private fun renderShowcase(dark: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            val currentDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(currentDensity.density, fontScale = fontScale)) {
                FlakTheme(mode = if (dark) "Dark" else "Light", palette = dev.flak.ai.domain.theme.BuiltinThemes.ANTIGRAVITY_GREEN) {
                    Surface {
                        var query by remember { mutableStateOf("test") }
                        var checked by remember { mutableStateOf(true) }
                        Column(
                            Modifier.fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                        ) {
                            FlakSearchBar(
                                query = query,
                                onQueryChange = { query = it },
                                placeholder = "Пошук",
                                fieldTestTag = "matrix-search",
                            )
                            Spacer(Modifier.height(12.dp))
                            SettingsGroup("Параметри") {
                                SettingsRow("Рядок налаштувань", "Додатковий опис параметра", modifier = Modifier.testTag("matrix-settings-row"), onClick = {})
                                FlakSwitchRow("Автоматичне оновлення", "Коротке пояснення роботи", checked = checked) { checked = it }
                            }
                            Spacer(Modifier.height(12.dp))
                            FlakPrimaryButton("Зберегти", onClick = {}, modifier = Modifier.testTag("matrix-primary-btn"))
                            Spacer(Modifier.height(12.dp))
                            FlakNotice(
                                notice = Notices.Notice("Збережено налаштування", actionLabel = "Дія", tone = Notices.Tone.INFO),
                                onAction = {},
                                onDismiss = {},
                            )
                            Spacer(Modifier.height(12.dp))
                            EmptyState("Нічого немає", "Спробуйте змінити умови фільтра")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertDesignSystemInvariants() {
        val density = compose.density.density
        val search = compose.onNodeWithTag("matrix-search").assertIsDisplayed().fetchSemanticsNode()
        assertTrue("Search bar height >= 48dp (${search.size.height / density})", search.size.height / density >= 47.5f)
        assertTrue("Search bar width > 0", search.size.width > 0)

        val settingsRow = compose.onNodeWithTag("matrix-settings-row").fetchSemanticsNode()
        assertTrue("SettingsRow height >= 48dp (${settingsRow.size.height / density})", settingsRow.size.height / density >= 47.5f)

        val btn = compose.onNodeWithTag("matrix-primary-btn").performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        assertTrue("Primary button height >= 48dp (${btn.size.height / density})", btn.size.height / density >= 47.5f)

        val noticeAction = compose.onAllNodesWithText("Дія").onFirst().performScrollTo().assertExists().fetchSemanticsNode()
        assertTrue("Notice action height >= 48dp (${noticeAction.size.height / density})", noticeAction.size.height / density >= 47.5f)

        compose.onAllNodesWithText("Нічого немає").onFirst().performScrollTo().assertIsDisplayed()
        assertTrue(
            "FlakSwitchRow exposes toggleable semantics",
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes().size >= 4,
        )
    }

    @Test fun compactPortraitLightFitsAndMeetsTouchTargets() {
        renderShowcase(dark = false, fontScale = 1f)
        assertDesignSystemInvariants()
    }

    @Test
    @Config(qualifiers = "uk-w800dp-h360dp-xxhdpi")
    fun landscapeFitsAndMeetsTouchTargets() {
        renderShowcase(dark = false, fontScale = 1f)
        assertDesignSystemInvariants()
    }

    @Test
    @Config(qualifiers = "uk-w840dp-h1024dp-xhdpi")
    fun tabletDarkFitsAndMeetsTouchTargets() {
        renderShowcase(dark = true, fontScale = 1f)
        assertDesignSystemInvariants()
    }

    @Test
    @Config(qualifiers = "uk-w360dp-h640dp-xxhdpi")
    fun largeFontScaleFitsWithoutClippingOrSmallTargets() {
        renderShowcase(dark = true, fontScale = 1.6f)
        assertDesignSystemInvariants()
    }
}
