package dev.flak.ai.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * Timeline of one answer: when the request was created and started, when DNS/connection/sending/
 * headers happened, when the first byte, first reasoning and first text arrived, when the stream
 * ended — plus every visible state change. Stored in the message details and logged in debug builds
 * ("FlaK/Timing"), so a slow answer can be attributed to the provider, the network, the stream
 * parser or the UI. Offsets only; no content.
 */
class RequestTrace(val created: Long = System.currentTimeMillis()) {
    private val marks = linkedMapOf<String, Long>()
    private val states = mutableListOf<Pair<String, Long>>()

    @Synchronized
    fun mark(name: String, at: Long = System.currentTimeMillis()) {
        marks.putIfAbsent(name, (at - created).coerceAtLeast(0))
    }

    /** A mark that moves to the latest time it is reached (a turn's last stream end, after its tool steps). */
    @Synchronized
    fun markLatest(name: String, at: Long = System.currentTimeMillis()) {
        marks[name] = (at - created).coerceAtLeast(0)
    }

    @Synchronized
    fun has(name: String) = name in marks

    @Synchronized
    fun state(name: String, at: Long = System.currentTimeMillis()) {
        if (states.lastOrNull()?.first != name) states += name to (at - created).coerceAtLeast(0)
    }

    @Synchronized
    fun stateNames(): List<String> = states.map { it.first }

    @Synchronized
    fun timings(): JSONObject = JSONObject().apply { marks.forEach { (k, v) -> put(k, v) } }

    @Synchronized
    fun statesJson(): JSONArray = JSONArray(states.map { (s, t) -> JSONObject().put("state", s).put("ms", t) })

    /** "request start +0 ms, connected +320 ms, headers +510 ms, first token +4300 ms, completed +8200 ms" */
    @Synchronized
    fun line(): String =
        LABELS.mapNotNull { (key, label) -> marks[key]?.let { "$label +$it ms" } }.joinToString(", ")

    /**
     * Time to first token split into T0…T7 stages (TASKS #6):
     * T0 [USER_ACTION] tap on Send → T1 [CREATED] engine job → T2 [CONTEXT_READY] context, summary,
     * routing done → T3 [STARTED] HTTP call → T4 [CONNECTED] → T5 [SENT] → T6 [HEADERS] /
     * [FIRST_CHUNK] → T7 [FIRST_TEXT] (or [FIRST_REASONING] when the model thinks first).
     * Returns each stage's own duration and the slowest one (the bottleneck).
     */
    @Synchronized
    fun ttft(): JSONObject? {
        val end = listOfNotNull(marks[FIRST_TEXT], marks[FIRST_REASONING]).minOrNull() ?: return null
        val points = TTFT_STAGES.mapNotNull { (key, label) -> marks[key]?.takeIf { it <= end }?.let { label to it } }.sortedBy { it.second }
        val stages = JSONObject()
        var previous = 0L
        var slowest: Pair<String, Long>? = null
        for ((label, at) in points) {
            val took = (at - previous).coerceAtLeast(0)
            stages.put(label, took)
            if (slowest == null || took > slowest.second) slowest = label to took
            previous = at
        }
        return JSONObject().put("totalMs", end).put("stages", stages).put("bottleneck", slowest?.first.orEmpty()).put("bottleneckMs", slowest?.second ?: 0)
    }

    companion object {
        const val USER_ACTION = "user_action"
        const val SEMANTIC_READY = "semantic_ready"
        const val CONTEXT_READY = "context_ready"
        const val CREATED = "request_created"
        const val STARTED = "request_started"
        const val DNS_STARTED = "dns_started"
        const val DNS_FINISHED = "dns_finished"
        const val CONNECTED = "connection_established"
        const val SENT = "request_sent"
        const val HEADERS = "headers_received"
        const val FIRST_CHUNK = "first_chunk_received"
        const val FIRST_REASONING = "first_reasoning"
        const val FIRST_TEXT = "first_text_token"
        /** The provider's last stream of the turn ended (its last word arrived); [FINISHED] is the turn's own end, after FlaK's checks. */
        const val STREAM_END = "stream_end"
        /** The reply's text was first on screen: right after [FIRST_TEXT] when it streams, later when a character's prose waited. */
        const val FIRST_SHOWN = "first_shown"
        const val FINISHED = "stream_finished"

        /** Stage name = what the time up to this mark was spent on. */
        val TTFT_STAGES =
            listOf(
                CREATED to "T1 ui_to_engine",
                SEMANTIC_READY to "T2a semantic_action",
                CONTEXT_READY to "T2 context",
                STARTED to "T3 dispatch",
                CONNECTED to "T4 connect",
                SENT to "T5 upload",
                HEADERS to "T6 provider_wait",
                FIRST_CHUNK to "T6 first_bytes",
                FIRST_REASONING to "T7 first_reasoning",
                FIRST_TEXT to "T7 first_text",
            )

        val LABELS =
            listOf(
                USER_ACTION to "tap",
                CREATED to "request created",
                SEMANTIC_READY to "semantic ready",
                CONTEXT_READY to "context ready",
                STARTED to "request start",
                DNS_FINISHED to "dns",
                CONNECTED to "connected",
                SENT to "sent",
                HEADERS to "headers",
                FIRST_CHUNK to "first chunk",
                FIRST_REASONING to "first reasoning",
                FIRST_TEXT to "first token",
                STREAM_END to "stream end",
                FIRST_SHOWN to "shown",
                FINISHED to "completed",
            )

        fun key(stage: NetStage) =
            when (stage) {
                NetStage.STARTED -> STARTED
                NetStage.DNS_STARTED -> DNS_STARTED
                NetStage.DNS_FINISHED -> DNS_FINISHED
                NetStage.CONNECTED -> CONNECTED
                NetStage.SENT -> SENT
                NetStage.HEADERS -> HEADERS
                NetStage.FIRST_BYTE -> FIRST_CHUNK
            }

        /** The recorded stages in time order, as (stage, ms), for the message details' timeline. */
        fun stages(timings: JSONObject?): List<Pair<String, Long>> {
            timings ?: return emptyList()
            return listOf(CREATED, CONTEXT_READY, STARTED, CONNECTED, SENT, HEADERS, FIRST_CHUNK, FIRST_REASONING, FIRST_TEXT, STREAM_END, FIRST_SHOWN, FINISHED)
                .filter { timings.has(it) }
                .map { it to timings.optLong(it) }
                .sortedBy { it.second }
        }
    }
}
