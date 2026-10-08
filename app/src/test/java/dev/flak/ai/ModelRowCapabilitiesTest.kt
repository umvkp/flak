package dev.flak.ai

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.domain.ModelAvailability
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.ui.models.MAX_CAPABILITY_ICONS
import dev.flak.ai.ui.models.ModelRow
import dev.flak.ai.ui.models.capabilityIconKeys
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FlaK 3.0 E7: a model row never hides capabilities silently — the ones past four are counted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h923dp")
class ModelRowCapabilitiesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun capabilitiesPastFourAreCounted() {
        val raw = """{"id":"vendor/omni","name":"Omni","architecture":{"input_modalities":["text","image","file"],"output_modalities":["text","image","audio"]},"supported_parameters":["tools","reasoning","include_reasoning"]}"""
        val info = ModelInfo.parse(raw, false)
        val count = capabilityIconKeys(info).size
        assertTrue("the fixture has more than $MAX_CAPABILITY_ICONS capabilities ($count)", count > MAX_CAPABILITY_ICONS)
        val entry = CatalogEntry(ModelEntity(providerId = "or", id = "vendor/omni", name = "Omni", raw = raw), info, "OpenRouter")
        compose.setContent { FlakTheme { ModelRow(entry, ModelAvailability.Available, local = false, selected = false, onClick = {}, onFavorite = {}, onInfo = {}) } }
        compose.onNodeWithTag("model-capabilities-more", useUnmergedTree = true).assertTextEquals("+${count - MAX_CAPABILITY_ICONS}")
    }
}
