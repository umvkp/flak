package dev.flak.ai

import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ModelSlot
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.ui.models.providerTabs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FlaK 3.0 E7: «Усі моделі» and one tab per provider, each with the number of its models. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProviderTabsTest {
    private fun entry(provider: String, providerName: String, id: String, image: Boolean = false): CatalogEntry {
        val raw = if (image) """{"id":"$id","name":"$id","architecture":{"input_modalities":["text"],"output_modalities":["image"]}}"""
            else """{"id":"$id","name":"$id","architecture":{"input_modalities":["text"],"output_modalities":["text"]}}"""
        return CatalogEntry(ModelEntity(providerId = provider, id = id, name = id, image = image, raw = raw), ModelInfo.parse(raw, image), providerName)
    }

    private val catalog = listOf(
        entry("or", "OpenRouter", "deepseek/v4"), entry("or", "OpenRouter", "qwen/max"), entry("or", "OpenRouter", "seedream", image = true),
        entry("oa", "OpenAI", "gpt-5"), entry("cf", "Cloudflare", "@cf/llama"),
    )

    @Test fun allModelsComesFirstAndEveryProviderHasItsCountForTheSlot() {
        val tabs = providerTabs(catalog, ModelSlot.TEXT, "", "All")
        assertEquals(listOf(null to 4, "cf" to 1, "oa" to 1, "or" to 2), tabs.map { it.id to it.count })
        assertEquals("Cloudflare", tabs[1].name)
    }

    @Test fun theSearchIsCountedAcrossEveryProvider() {
        val tabs = providerTabs(catalog, ModelSlot.TEXT, "deepseek", "All")
        assertEquals(listOf(null to 1, "or" to 1), tabs.map { it.id to it.count })
    }

    @Test fun theOpenTabStaysWhenTheSearchHasNoMatchInIt() {
        val tabs = providerTabs(catalog, ModelSlot.TEXT, "deepseek", "All", selected = "oa")
        assertEquals(listOf(null to 1, "oa" to 0, "or" to 1), tabs.map { it.id to it.count })
    }
}
