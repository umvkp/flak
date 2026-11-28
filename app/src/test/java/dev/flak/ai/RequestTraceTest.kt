package dev.flak.ai

import dev.flak.ai.domain.RequestTrace
import org.junit.Assert.*
import org.junit.Test

/** TASKS #6: time to first token is split into T0…T7 stages and the slowest one is named. */
class RequestTraceTest {
    @Test
    fun ttftSplitsIntoStagesAndNamesTheBottleneck() {
        val t = RequestTrace(created = 1_000)
        t.mark(RequestTrace.USER_ACTION, 1_000)
        t.mark(RequestTrace.CREATED, 1_040)
        t.mark(RequestTrace.CONTEXT_READY, 1_100)
        t.mark(RequestTrace.STARTED, 1_110)
        t.mark(RequestTrace.CONNECTED, 1_400)
        t.mark(RequestTrace.SENT, 1_420)
        t.mark(RequestTrace.HEADERS, 3_420)
        t.mark(RequestTrace.FIRST_CHUNK, 3_430)
        t.mark(RequestTrace.FIRST_TEXT, 3_500)
        t.mark(RequestTrace.FINISHED, 9_000)
        val ttft = t.ttft()!!
        assertEquals(2_500, ttft.getLong("totalMs"))
        val stages = ttft.getJSONObject("stages")
        assertEquals(40, stages.getLong("T1 ui_to_engine"))
        assertEquals(60, stages.getLong("T2 context"))
        assertEquals(290, stages.getLong("T4 connect"))
        assertEquals(2_000, stages.getLong("T6 provider_wait"))
        assertEquals(70, stages.getLong("T7 first_text"))
        assertEquals("waiting for the provider is the bottleneck", "T6 provider_wait", ttft.getString("bottleneck"))
        assertEquals(2_000, ttft.getLong("bottleneckMs"))
        assertEquals("stages add up to the total", 2_500, stages.keys().asSequence().sumOf { stages.getLong(it) })
    }

    @Test
    fun noFirstTokenMeansNoTtft() {
        val t = RequestTrace(created = 0)
        t.mark(RequestTrace.CREATED, 10)
        t.mark(RequestTrace.HEADERS, 500)
        assertNull(t.ttft())
    }

    @Test
    fun reasoningFirstEndsTheTtftAtTheFirstReasoning() {
        val t = RequestTrace(created = 0)
        t.mark(RequestTrace.CREATED, 10)
        t.mark(RequestTrace.FIRST_REASONING, 800)
        t.mark(RequestTrace.FIRST_TEXT, 5_000)
        assertEquals(800, t.ttft()!!.getLong("totalMs"))
    }
}
