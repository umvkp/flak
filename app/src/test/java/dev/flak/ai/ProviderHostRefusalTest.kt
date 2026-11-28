package dev.flak.ai

import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.ProviderRouting
import dev.flak.ai.domain.buildChatBody
import dev.flak.ai.ui.chat.retriesWithoutHost
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PROV-01 / MD-15 — the phone backup of 2026-11-20 20:31: DeepSeek V4.1 Flash, served through OpenRouter by Alibaba, ended twice
 * (20:08:49, 20:09:23) on an in-stream chunk at HTTP 200: `{"provider":"Alibaba","error":{"code":403,"message":"Output data may contain
 * inappropriate content.","metadata":{"error_type":"content_policy_violation"}}}`. The card said «OpenRouter: …» and it read as
 * DeepSeek's block; Retry went to Alibaba again. Then DeepSeek V3.1 (CoreWeave) opened its replies with six spaces or «\n\n».
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProviderHostRefusalTest {
    private val chunk = """{"id":"gen-1795198129-Kugskhp3n8P46TIJOXsO","object":"chat.completion.chunk","created":1795198129,"model":"deepseek/deepseek-v4.1-flash","provider":"Alibaba","choices":[],"error":{"code":403,"message":"Output data may contain inappropriate content.","metadata":{"error_type":"content_policy_violation"}}}"""
    private val refusal = NormalizedError(ErrorKind.InvalidRequest, "Output data may contain inappropriate content.", "OpenRouter",
        endpoint = "https://openrouter.ai/api/v1/chat/completions", status = 200, raw = chunk)

    @Test fun anOpenRouterHostsOutputFilterIsNamedAsThatHostNeverTheModelOrTheGateway() {
        val v = FailurePresenter.present(refusal, FailureOperation.ANSWER)
        assertEquals(FailureCategory.CONTENT_BLOCKED, v.category)
        assertEquals(FailureSource.PROVIDER, v.source)
        assertEquals("the host that served the model decided", "Alibaba", v.downstream)
        assertEquals("OpenRouter", v.gateway)
        assertTrue("the user is offered the same reply without that host", retriesWithoutHost(v))
    }

    @Test fun noHostIsInventedWhereTheChunkNamesNone() {
        // A provider's own refusal with no host in it (Google's PROHIBITED_CONTENT) offers no host to avoid.
        val google = NormalizedError(ErrorKind.EmptyResponse, "finish_reason: content_filter", "Google")
        val v = FailurePresenter.present(google, FailureOperation.ANSWER)
        assertEquals("", v.downstream)
        assertFalse(retriesWithoutHost(v))
        // A «provider» field outside OpenRouter is no host of a gateway.
        val other = NormalizedError(ErrorKind.InvalidRequest, "content_policy_violation", "Venice", raw = """{"provider":"x","error":{"message":"content_policy_violation"}}""")
        assertFalse(retriesWithoutHost(FailurePresenter.present(other, FailureOperation.ANSWER)))
        // A photo the host refused keeps «Альтернатива» and another generator, not a host retry of a text reply.
        assertFalse(retriesWithoutHost(FailurePresenter.present(refusal, FailureOperation.IMAGE)))
    }

    @Test fun theRetryAsksOpenRouterToSkipThatHostAndKeepsTheUsersOwnRouting() {
        val raw = ProviderRouting.ignoring("""{"provider":{"ignore":["Together"],"order":["Fireworks"]},"top_k":40}""", "Alibaba")
        val provider = JSONObject(raw).getJSONObject("provider")
        assertEquals(listOf("Together", "Alibaba"), (0 until provider.getJSONArray("ignore").length()).map { provider.getJSONArray("ignore").getString(it) })
        assertEquals("Fireworks", provider.getJSONArray("order").getString(0))
        assertEquals("never twice", raw, ProviderRouting.ignoring(raw, "alibaba"))
        val body = buildChatBody(Dialect.OPENROUTER, ChatRequest("deepseek/deepseek-v4.1-flash", JSONArray().put(JSONObject().put("role", "user").put("content", "Сосу")),
            rawParameters = ProviderRouting.ignoring("{}", "Alibaba")))
        assertEquals("Alibaba", body.getJSONObject("provider").getJSONArray("ignore").getString(0))
        // Without the user's tap FlaK sends no routing of its own.
        assertFalse(buildChatBody(Dialect.OPENROUTER, ChatRequest("deepseek/deepseek-v4.1-flash", JSONArray().put(JSONObject().put("role", "user").put("content", "x")))).has("provider"))
    }

    @Test fun aReplyNeverOpensWithBlankLinesOrAnIndentWhateverItContains() {
        // Without «<» or «[» the text took the fast path untrimmed: six spaces open an indented code block in Markdown.
        assertEquals("Ах ти ж... отак, зайчик.", HiddenBlocks.split("      Ах ти ж... отак, зайчик.").visible)
        assertEquals("Ах, зараз, рідний...", HiddenBlocks.split("\n\nАх, зараз, рідний...").visible)
        assertEquals("the same reply with a «[» in it is tidied alike", "Ммм [тихо] так тепло", HiddenBlocks.split("      Ммм [тихо] так тепло").visible)
        // Its end stays as it came on the fast path: prose before a tool call keeps the space the next part joins on.
        assertEquals("Зараз порахую. ", HiddenBlocks.split("Зараз порахую. ").visible)
        // Indentation inside the reply stays: a list or code after the first line is the reply's own.
        assertEquals("Код:\n\n    val x = 1", HiddenBlocks.split("Код:\n\n    val x = 1").visible)
        // A streamed prefix stays a prefix of the next one.
        val first = HiddenBlocks.split("      Ах ти", complete = false).visible
        val next = HiddenBlocks.split("      Ах ти ж... отак", complete = false).visible
        assertTrue(next.startsWith(first))
    }
}
