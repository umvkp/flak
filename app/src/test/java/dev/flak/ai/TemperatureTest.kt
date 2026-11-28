package dev.flak.ai

import dev.flak.ai.domain.*
import dev.flak.ai.ui.chat.temperatureStep
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Temperature from every source (chat, agent, global setting, raw JSON) reaches the request through
 * one rule: the API's range, models that take none, Anthropic extended thinking. Other generation
 * parameters are not changed by it.
 */
class TemperatureTest {
    private fun messages() = turnsJson(listOf(Turn("system", "sys"), Turn("user", "hi")), false)
    private fun info(vararg params: String) = ModelInfo.parse(
        JSONObject().put("id", "m").put("supported_parameters", org.json.JSONArray(params.toList())).toString())
    private val withTemperature = info("temperature", "top_p", "max_tokens", "tools", "reasoning")
    private val withoutTemperature = info("max_tokens", "tools", "reasoning")

    private fun body(dialect: Dialect, t: Double?, model: String = "m", info: ModelInfo? = null, raw: String = "{}",
        stream: Boolean = true, effort: String? = null) =
        buildChatBody(dialect, ChatRequest(model, messages(), options = GenerationOptions(temperature = t, topP = 0.9, maxTokens = 500, reasoningEffort = effort),
            rawParameters = raw, info = info, stream = stream))

    @Test
    fun minimumAndMaximumReachThePayloadExactlyOnOpenAiAndOpenRouter() {
        for (dialect in listOf(Dialect.OPENROUTER, Dialect.OPENAI_COMPATIBLE)) {
            assertEquals(0.0, body(dialect, 0.0, info = withTemperature).getDouble("temperature"), 0.0)
            assertEquals(2.0, body(dialect, 2.0, info = withTemperature).getDouble("temperature"), 0.0)
            assertEquals(0.0, body(dialect, 0.0).getDouble("temperature"), 0.0)
            assertEquals(2.0, body(dialect, 2.0).getDouble("temperature"), 0.0)
            assertFalse("unset means the provider default", body(dialect, null, info = withTemperature).has("temperature"))
        }
    }

    @Test
    fun anthropicTakesZeroToOneAndNoneWithThinking() {
        assertEquals(0.0, body(Dialect.ANTHROPIC, 0.0).getDouble("temperature"), 0.0)
        assertEquals(1.0, body(Dialect.ANTHROPIC, 2.0).getDouble("temperature"), 0.0)
        assertEquals(0.7, body(Dialect.ANTHROPIC, 0.7).getDouble("temperature"), 0.0)
        assertFalse(body(Dialect.ANTHROPIC, 0.7, effort = "high").has("temperature"))
    }

    /** An agent's temperature lives in its raw parameters; it used to be merged in after every rule. */
    @Test
    fun aRawTemperatureFollowsTheSameRules() {
        assertEquals("over Anthropic's 1", 1.0, body(Dialect.ANTHROPIC, null, raw = """{"temperature":1.5}""").getDouble("temperature"), 0.0)
        assertFalse("with Anthropic thinking", body(Dialect.ANTHROPIC, null, raw = """{"temperature":1.5}""", effort = "high").has("temperature"))
        assertFalse("for a model without temperature", body(Dialect.OPENROUTER, null, info = withoutTemperature, raw = """{"temperature":1.5}""").has("temperature"))
        assertEquals("still wins over the typed value", 1.5, body(Dialect.OPENROUTER, 0.2, info = withTemperature, raw = """{"temperature":1.5,"provider":{"order":["x"]}}""").getDouble("temperature"), 0.0)
        assertTrue(body(Dialect.OPENROUTER, 0.2, info = withTemperature, raw = """{"temperature":1.5,"provider":{"order":["x"]}}""").has("provider"))
    }

    @Test
    fun aModelThatTakesNoTemperatureGetsNone() {
        assertFalse(body(Dialect.OPENROUTER, 1.2, info = withoutTemperature).has("temperature"))
        // Direct OpenAI publishes no parameter list: its reasoning models reject a temperature.
        for (id in listOf("o1", "o3", "o3-mini", "o4-mini", "gpt-5", "gpt-5-mini", "gpt-5-nano", "o3-2025-04-16"))
            assertFalse(id, body(Dialect.OPENAI_COMPATIBLE, 0.4, model = id).has("temperature"))
        for (id in listOf("gpt-4.1", "gpt-4o", "gpt-5-chat-latest", "llama-3.3-70b", "deepseek-chat"))
            assertEquals(id, 0.4, body(Dialect.OPENAI_COMPATIBLE, 0.4, model = id).getDouble("temperature"), 0.0)
    }

    @Test
    fun streamingAndNonStreamingSendTheSameTemperature() {
        for (dialect in Dialect.entries) {
            val streamed = body(dialect, 0.5, info = withTemperature, stream = true)
            val whole = body(dialect, 0.5, info = withTemperature, stream = false)
            assertEquals(dialect.name, streamed.getDouble("temperature"), whole.getDouble("temperature"), 0.0)
        }
    }

    @Test
    fun otherParametersAreUntouched() {
        for (dialect in Dialect.entries) {
            val a = body(dialect, 0.0, info = withTemperature)
            val b = body(dialect, 2.0, info = withTemperature)
            a.remove("temperature"); b.remove("temperature")
            assertEquals(dialect.name, a.toString(), b.toString())
            assertEquals(0.9, a.getDouble("top_p"), 0.0)
        }
    }

    /** The chat slider: 0.7 was 0.699999988 as a Double and truncated to 0.6. */
    @Test
    fun theSliderStepIsAnExactDecimal() {
        for (k in 0..20) {
            val f = k / 10f
            assertEquals("step $k", k / 10.0, temperatureStep(f), 0.0)
            assertEquals("step $k slightly below", k / 10.0, temperatureStep(f - 0.00001f), 0.0)
        }
        assertEquals("0.7", JSONObject().put("t", temperatureStep(0.7f)).get("t").toString())
    }

    @Test
    fun supportFollowsThePublishedParameters() {
        assertTrue(TemperatureRule.supported(Dialect.OPENROUTER, withTemperature, "m"))
        assertFalse(TemperatureRule.supported(Dialect.OPENROUTER, withoutTemperature, "m"))
        assertTrue(TemperatureRule.supported(Dialect.ANTHROPIC, null, "claude-opus-5-5"))
        assertEquals(0.0..1.0, TemperatureRule.range(Dialect.ANTHROPIC))
        assertEquals(0.0..2.0, TemperatureRule.range(Dialect.OPENROUTER))
    }
}
