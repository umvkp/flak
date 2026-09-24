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

    companion object {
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
        const val FINISHED = "stream_finished"

        val LABELS =
            listOf(
                CREATED to "request created",
                STARTED to "request start",
                DNS_FINISHED to "dns",
                CONNECTED to "connected",
                SENT to "sent",
                HEADERS to "headers",
                FIRST_CHUNK to "first chunk",
                FIRST_REASONING to "first reasoning",
                FIRST_TEXT to "first token",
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

        /** Human-readable timeline for the message details ("Підключено +320 мс · …"). */
        fun describe(timings: JSONObject?): String {
            timings ?: return ""
            val names =
                listOf(
                    STARTED to "Запит",
                    CONNECTED to "Підключено",
                    SENT to "Надіслано",
                    HEADERS to "Заголовки",
                    FIRST_CHUNK to "Перші дані",
                    FIRST_REASONING to "Міркування",
                    FIRST_TEXT to "Перший текст",
                    FINISHED to "Готово",
                )
            return names.filter { timings.has(it.first) }.joinToString(" · ") { (k, label) -> "$label +${timings.optLong(k)} мс" }
        }
    }
}
