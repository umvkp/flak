package dev.flak.ai

import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.*
import dev.flak.ai.network.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.json.*
import org.junit.Assert.*
import org.junit.Test

/** Deterministic provider for tests: no network, fixed stream. */
class FakeProvider : AiProvider {
    override suspend fun models(config: ProviderEntity) = listOf(CatalogModel("fixture", "Fixture"))

    override fun chat(config: ProviderEntity, request: ChatRequest) = flow {
        emit(StreamEvent.Text("Hello"))
        emit(StreamEvent.Text(" world"))
        emit(StreamEvent.Usage("{\"total_tokens\":2}"))
        emit(StreamEvent.Done)
    }

    override suspend fun generateImages(config: ProviderEntity, request: ImageRequest) = ImageResult(emptyList(), null)

    override suspend fun embed(config: ProviderEntity, model: String, inputs: List<String>) =
        inputs.map { text -> FloatArray(3) { i -> text.length.toFloat() + i } }
}

class ResearchTest {
    @Test
    fun deterministicProviderStreamsInOrder() = runTest {
        val events =
            FakeProvider()
                .stream(
                    ProviderEntity(name = "fixture", baseUrl = "https://fixture.invalid"),
                    "fixture",
                    JSONArray(),
                )
                .toList()
        assertEquals(
            "Hello world",
            events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value },
        )
        assertEquals(StreamEvent.Done, events.last())
    }

    /** SCR-06 (audit 9.5.0): the limits of Settings → Дослідження were read by nothing. They only lower what the depth allows. */
    @Test
    fun theLimitsOfTheSettingsBindAResearch() {
        val deep = dev.flak.ai.domain.research.ResearchConfig.preset(dev.flak.ai.domain.research.ResearchDepth.DEEP)
        assertEquals("nothing set, nothing changed", deep, deep.limitedBy(emptyMap()))
        val limited = deep.limitedBy(mapOf("researchSteps" to "2", "maxSources" to "10", "researchBudget" to "5000", "researchTimeout" to "5", "researchParallelism" to "1"))
        assertEquals(listOf(2, 10, 5000, 5, 1), listOf(limited.maxWaves, limited.maxSources, limited.maxTokens, limited.maxRuntimeMinutes, limited.parallelFetches))
        val quick = dev.flak.ai.domain.research.ResearchConfig.preset(dev.flak.ai.domain.research.ResearchDepth.QUICK)
        assertEquals("a limit never widens a quick research", 1, quick.limitedBy(mapOf("researchSteps" to "6")).maxWaves)
    }
}
