package dev.flak.ai

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Refactor Stage 2.3 (STAGE2_TEST_PLAN_2026-12-11 § 4.2): the behaviour eval's scenarios, read from
 * app/src/test/resources/eval/scenarios/E*.json. A scenario is a character, a history with times relative to the evaluated turns, the
 * local time of those turns, and 1–3 turns, each with deterministic checks (decisive) and a rubric for the judge (advisory).
 */
/**
 * [state] (refactor stage 3.4, optional, on her lines): what the State Engine would have stored with that reply in a real chat, so a
 * scenario can span hours — phase, arousal, activity, hurt, sleepPressure and how many minutes ago a phase, activity or hurt began.
 */
internal data class EvalHistoryLine(val minutesAgo: Int, val role: String, val text: String, val state: JSONObject? = null)

internal data class EvalTurn(val text: String, val forbid: List<String>, val require: List<String>, val minChars: Int, val judge: String)

internal data class EvalScenario(
    val id: String,
    val title: String,
    val character: JSONObject,
    val userName: String,
    val localTime: String,
    val history: List<EvalHistoryLine>,
    val turns: List<EvalTurn>,
)

internal data class EvalCheck(val kind: String, val pattern: String, val ok: Boolean)

internal object BehaviorEvalScenarios {
    val dir = File("src/test/resources/eval/scenarios")

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    fun parse(o: JSONObject) = EvalScenario(
        id = o.getString("id"),
        title = o.getString("title"),
        character = o.getJSONObject("character"),
        userName = o.optString("userName"),
        localTime = o.getString("localTime"),
        history = o.getJSONArray("history").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
            .map { EvalHistoryLine(it.getInt("minutesAgo"), it.getString("role"), it.getString("text"), it.optJSONObject("state")) } },
        turns = o.getJSONArray("turns").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
            .map { EvalTurn(it.getString("text"), strings(it.optJSONArray("forbid")), strings(it.optJSONArray("require")), it.optInt("minChars", 0), it.optString("judge")) } },
    )

    /** The meta of a history reply carrying [EvalHistoryLine.state], written at [at] with the eval's clock [now]. */
    fun stateMeta(state: JSONObject, at: Long, now: Long): String {
        fun ago(key: String) = state.optInt(key, -1).takeIf { it >= 0 }?.let { now - it * 60_000L } ?: 0L
        val engine = dev.flak.ai.domain.character.state.StateTurn.engine
        val s = engine.start(at).copy(
            arousal = state.optDouble("arousal", 0.0),
            phase = dev.flak.ai.domain.character.state.Phase.valueOf(state.optString("phase", "NONE")),
            phaseSince = ago("phaseMinutesAgo").takeIf { it > 0 } ?: at,
            intimateSince = ago("intimateMinutesAgo"),
            lastStimulusAt = if (state.optString("phase", "NONE") == "NONE") 0L else at,
            hurt = state.optDouble("hurt", 0.0),
            hurtSince = ago("hurtMinutesAgo"),
            irritation = state.optDouble("irritation", 0.0),
            activity = dev.flak.ai.domain.character.state.Activity.valueOf(state.optString("activity", "AWAKE")),
            activitySince = ago("activityMinutesAgo").takeIf { it > 0 } ?: at,
        ).let { if (state.has("sleepPressure")) it.copy(sleepPressure = state.getDouble("sleepPressure")) else it }
        return JSONObject().put("contextSubstagesMs", JSONObject().put(dev.flak.ai.domain.character.state.StateTurn.META_KEY,
            dev.flak.ai.domain.character.state.EngineStateCodec.encode(s))).toString()
    }

    fun all(): List<EvalScenario> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .sortedBy { it.name }.map { parse(JSONObject(it.readText())) }

    /** The deterministic checks of one reply: every forbidden pattern absent, at least one required pattern present, long enough. */
    fun check(turn: EvalTurn, reply: String): List<EvalCheck> =
        turn.forbid.map { EvalCheck("forbid", it, !Regex(it).containsMatchIn(reply)) } +
            (if (turn.require.isEmpty()) emptyList() else listOf(EvalCheck("require", turn.require.joinToString(" | "), turn.require.any { Regex(it).containsMatchIn(reply) }))) +
            (if (turn.minChars > 0) listOf(EvalCheck("minChars", turn.minChars.toString(), reply.trim().length >= turn.minChars)) else emptyList()) +
            listOf(EvalCheck("nonEmpty", "", reply.isNotBlank()))
}
