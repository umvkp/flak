package dev.flak.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.ui.chat.ChatCallbacks
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.chat.Landing
import dev.flak.ai.ui.chat.LocalImeBottom
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-50 (the user's recording of 8.2.1 on Pixel 10, 2026-11-01: «дивись як пригає»): with the keyboard up, the start screen's
 * model cell opened the model list; the sheet took the focus, the keyboard went down under it and came back up once it closed,
 * so the whole start screen fell to the bottom and rose again. The cell clears the composer's focus for good and opens the list
 * once the keyboard is down, as a message menu does (`rememberImeSafeOpener`). Robolectric has no touch mode, so the focus
 * manager is recorded rather than the TextField.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class LandingKeyboardUiTest {
    @get:Rule val compose = createComposeRule()

    private class Recorder : FocusManager {
        val clears = mutableListOf<Boolean>()
        override fun clearFocus(force: Boolean) { clears += force }
        override fun moveFocus(focusDirection: FocusDirection) = false
    }

    private val model = JSONObject().put("id", "vendor/text").put("name", "Text").let {
        CatalogEntry(ModelEntity("or", it.getString("id"), it.getString("name"), it.toString(), true), ModelInfo.parse(it), "OpenRouter")
    }

    private fun show(ime: Int, picked: MutableList<String>): Pair<Recorder, MutableIntState> {
        val focus = Recorder()
        val keyboard = mutableIntStateOf(ime)
        compose.setContent {
            FlakTheme(mode = "Dark") {
                CompositionLocalProvider(LocalImeBottom provides keyboard, LocalFocusManager provides focus) {
                    Box(Modifier.size(411.dp, 500.dp)) {
                        Landing(ChatUiState(hasProviders = true, model = model), ChatCallbacks(null, {}, { picked += it }, {}, {}, {}, {}, {}, {}, {}), { _, _ -> })
                    }
                }
            }
        }
        compose.waitForIdle()
        return focus to keyboard
    }

    private fun opensOnceTheKeyboardIsDown(cell: String, slot: String) {
        val picked = mutableListOf<String>()
        val (focus, keyboard) = show(800, picked)
        compose.onNodeWithTag(cell).performClick()
        compose.runOnIdle {
            assertEquals("the composer's focus is cleared for good, so closing the list brings no keyboard back", listOf(true), focus.clears)
            assertEquals("the list waits while the keyboard is still up", emptyList<String>(), picked)
            keyboard.intValue = 0
        }
        compose.waitUntil(2_000) { picked == listOf(slot) }
    }

    @Test fun theModelCellOverTheKeyboardLetsItGoForGoodBeforeTheListOpens() = opensOnceTheKeyboardIsDown("landing-model", "text")

    @Test fun thePhotoCellWithoutAGeneratorOpensItsListTheSameWay() = opensOnceTheKeyboardIsDown("landing-image", "image")

    @Test fun withoutTheKeyboardTheListOpensAtOnceAndFocusIsLeftAlone() {
        val picked = mutableListOf<String>()
        val (focus, _) = show(0, picked)
        compose.onNodeWithTag("landing-model").performClick()
        compose.runOnIdle { assertEquals(listOf("text"), picked); assertEquals(emptyList<Boolean>(), focus.clears) }
    }
}
