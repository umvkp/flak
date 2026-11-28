package dev.flak.ai

import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.ToolCallShape
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** TOOL-01: a wrapped call of an offered tool is that tool's call (Pixel 10 rc.19 15:21, DeepSeek «tool» → generate_image). */
class ToolCallShapeTest {
    private val offered = setOf("generate_character_image", "generate_image", "web_search")

    @Test fun aWrappedCallOfAnOfferedToolIsThatTool() {
        val raw = """{"name":"generate_image","parameters":{"place":"bedroom, on the bed","pose":"lying on her stomach"}}"""
        val call = ToolCallShape.unwrap(ToolCall("c1", "tool", raw), offered)
        assertEquals("generate_image", call.name)
        assertEquals("bedroom, on the bed", JSONObject(call.arguments).getString("place"))
        assertEquals("c1", call.id)
    }

    @Test fun argumentsAsAStringAreUnwrappedToo() {
        val raw = JSONObject().put("tool", "web_search").put("arguments", """{"query":"погода London"}""").toString()
        assertEquals("web_search", ToolCallShape.unwrap(ToolCall("c2", "call", raw), offered).name)
    }

    @Test fun anOfferedCallOrAnUnknownInnerToolStaysAsCalled() {
        val plain = ToolCall("c3", "web_search", """{"query":"x"}""")
        assertEquals(plain, ToolCallShape.unwrap(plain, offered))
        val unknown = ToolCall("c4", "tool", """{"name":"delete_everything","parameters":{}}""")
        assertEquals(unknown, ToolCallShape.unwrap(unknown, offered))
    }
}
