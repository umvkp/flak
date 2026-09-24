package dev.flak.ai

import dev.flak.ai.domain.*
import dev.flak.ai.network.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    @Test
    fun sseHandlesCommentsCrLfMultilineAndEof() {
        val frames = mutableListOf<String>()
        readSse(
            ": keepalive\r\nevent: message\r\ndata: first\r\ndata: second\r\n\r\ndata: [DONE]"
                .reader()
                .buffered()
        ) {
            frames += it
        }
        assertEquals(listOf("first\nsecond", "[DONE]"), frames)
    }

    @Test
    fun sseDoesNotEmitComments() {
        val frames = mutableListOf<String>()
        readSse(": hi\n\n".reader().buffered()) { frames += it }
        assertTrue(frames.isEmpty())
    }

    @Test
    fun openRouterCapabilitiesAreNormalized() {
        val m =
            normalizeModel(
                JSONObject(
                    """{"id":"vendor/model","name":"Model","context_length":128000,"architecture":{"input_modalities":["text","image"],"output_modalities":["text"]},"supported_parameters":["tools","reasoning","temperature"]}"""
                )
            )
        assertTrue(m.capabilities.vision)
        assertTrue(m.capabilities.tools)
        assertFalse(m.capabilities.images)
        assertEquals(128000, m.context)
    }

    @Test
    fun imageSchemaUsesObjectCapabilities() {
        val m =
            normalizeModel(
                JSONObject(
                    """{"id":"image","supported_parameters":{"seed":{"type":"boolean"},"resolution":{"type":"enum","values":["1K"]}}}"""
                ),
                true,
            )
        assertTrue(m.capabilities.images)
        assertEquals(setOf("seed", "resolution"), m.capabilities.parameters)
    }

    @Test
    fun errorsKeepTechnicalMeaning() {
        assertEquals("Unauthorized", errorKind(401, ""))
        assertEquals("RateLimited", errorKind(429, ""))
        assertEquals("ContextLengthExceeded", errorKind(400, "context_length_exceeded"))
        assertEquals("ServerError", errorKind(503, ""))
    }

    @Test
    fun recentContextKeepsInstructionsAndOriginalMessages() {
        val original =
            listOf(
                Turn("system", "project"),
                Turn("user", "one"),
                Turn("assistant", "two"),
                Turn("user", "three"),
            )
        val selected = contextTurns(original, ContextStrategy.LAST_N_MESSAGES, 1)
        assertEquals(listOf(original[0], original[3]), selected)
        assertEquals(4, original.size)
    }

    @Test
    fun tokenWindowDoesNotOverflow() {
        val turns =
            listOf(
                Turn("user", "a".repeat(9)),
                Turn("assistant", "b".repeat(9)),
                Turn("user", "c".repeat(9)),
            )
        // 9 chars ≈ 3 tokens + 1 per-message overhead → two messages fit in 8, three do not.
        assertEquals(turns.takeLast(2), contextTurns(turns, ContextStrategy.TOKEN_WINDOW, 8))
    }

    @Test
    fun promptIsNotRewritten() {
        val text = "  exact\n text\t<>  "
        val array = turnsJson(listOf(Turn("user", text)), false)
        assertEquals(text, array.getJSONObject(0).getString("content"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rawParametersCannotReplaceMessages() {
        mergeParameters(JSONObject(), """{"messages":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedImageParameterIsRejected() {
        mergeParameters(JSONObject(), """{"seed":1}""", setOf("quality"))
    }

    @Test
    fun secretsRedactedIncludingCustomHeaders() {
        assertEquals(
            "Bearer •••••••• header ••••••••",
            redact("Bearer private-key header other-secret", listOf("private-key", "other-secret")),
        )
    }

    @Test
    fun supportedParameterMerges() {
        assertEquals(
            0.7,
            mergeParameters(JSONObject(), """{"temperature":0.7}""").getDouble("temperature"),
            0.001,
        )
    }
}
