package dev.flak.ai.domain

import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.Usage
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Who pays for a model call: the chat, the reply it belongs to and why it was made. Carried in the
 * coroutine context, so every request a turn makes — the reply itself and each helper call
 * (action decision, memory extraction, summary, voice decision…) — is attributed without passing
 * ids through every helper.
 *
 * The reply's own steps are recorded once, summed, by the turn ([PURPOSE_TURN]); every other
 * purpose is recorded per request by [UsageMeter]. Before this, helper calls were never recorded,
 * so the app's usage screen showed only part of what the provider charged.
 */
class CallCost(
    val conversationId: String,
    turnId: String = "",
    val purpose: String = PURPOSE_TURN,
    /**
     * The user's reply this work was done for when it runs in another chat: an agent's run started by
     * `delegate_to_agent` (any depth) belongs to the outermost reply that delegated it. Empty otherwise.
     */
    val rootTurnId: String = "",
    /**
     * Optional late-resolved turn id (e.g. proactive looks decide only after the response arrives
     * whether a message is saved or `[SKIP]`ped without creating a message).
     */
    internal val deferredTurnId: CompletableDeferred<String?>? = null,
) : AbstractCoroutineContextElement(Key) {
    /** The reply row is created after the job starts; the turn fills it in then. */
    @Volatile var turnId: String = turnId

    fun forPurpose(purpose: String) = CallCost(conversationId, turnId, purpose, rootTurnId)

    /** The reply a run started from this one belongs to (see [rootTurnId]). */
    val outermostTurnId: String get() = rootTurnId.ifBlank { turnId }

    companion object Key : CoroutineContext.Key<CallCost> {
        const val PURPOSE_TURN = "turn"
        const val DECISION = "decision"
        const val TRUTH_CHECK = "truth_check"
        const val WEB_LOOKUP = "web_lookup"
        const val REFERENCE_BRIEF = "reference_brief"
        const val IMAGE_HELPER = "image_helper"
        /** PHOTO-QC-01: the vision model's check of a delivered character photo. */
        const val PHOTO_CHECK = "photo_check"
        const val EXTRACTION = "extraction"
        const val SUMMARY = "summary"
        const val VOICE_DECISION = "voice_decision"
        const val WEB_LEARNING = "web_learning"
        /** A shared chat reading what its members taught each other (ROOM-03). */
        const val ROOM_LEARNING = "room_learning"
        /** A character's notes toward its hidden aim and cover story (GOAL-04). */
        const val GOAL = "goal"
        /** A character studying one of her sources, part by part, on the user's «Вивчити» (GOAL-06). */
        const val STUDY = "study"
        /** A message the character wrote first (proactive messages); recorded for the message it became. */
        const val PROACTIVE = "proactive"
        /** The query embedding of a turn's project knowledge retrieval or file ingest. */
        const val EMBEDDING = "embedding"
        /** An agent's answer checked before its run ends (AGT-13). */
        const val AGENT_VERIFY = "agent_verify"
        /** Whether this turn is a moment for her adult words (SPEAK-03). */
        const val SPEECH_MOMENT = "speech_moment"
        /** Text-to-speech synthesis (voice message, audio clip, or preview). */
        const val TTS = "tts"
        /** «Запропонувати альтернативу» prompt suggestion helper call. */
        const val ALTERNATIVE = "alternative"
    }
}

/** Runs [block] with the current chat's [CallCost] re-labelled as [purpose]; unchanged outside a chat. */
suspend fun <T> metered(purpose: String, block: suspend () -> T): T {
    val cost = currentCoroutineContext()[CallCost] ?: return block()
    return withContext(cost.forPurpose(purpose)) { block() }
}

/** Sums the usage of one more request into [total] (tokens, reasoning, cache and cost). */
object UsageMath {
    private val counters = listOf(
        "prompt_tokens", "completion_tokens", "total_tokens",
        "input_tokens", "output_tokens",
        "cache_read_input_tokens", "cache_creation_input_tokens",
        "input_chars",
    )

    /** How many provider requests a stored usage row stands for (a turn's steps are summed into one row). */
    const val REQUESTS = "flak_requests"
    const val TURN = "flak_turn"
    /** The outermost reply of a delegated agent run's usage (see [CallCost.rootTurnId]). */
    const val ROOT_TURN = "flak_root_turn"
    /** Whether recorded `cost` was `"reported"` by the provider or `"estimated"` by FlaK. */
    const val COST_SOURCE = "flak_cost_source"
    const val SOURCE_REPORTED = "reported"
    const val SOURCE_ESTIMATED = "estimated"
    /** Provider response / generation id (`gen-...`, `msg_...`) when returned. */
    const val GENERATION_ID = "flak_generation_id"
    /** Non-success disposition for billed aborted/refused operations (`cancelled`, `failed`, `refused`). */
    const val STATUS = "flak_status"

    /** Stamps a usage row with the reply it belongs to and, for a delegated run, the reply that delegated it. */
    fun attribute(raw: JSONObject, turnId: String, cost: CallCost?): JSONObject {
        if (turnId.isNotBlank()) raw.put(TURN, turnId)
        cost?.rootTurnId?.takeIf { it.isNotBlank() }?.let { raw.put(ROOT_TURN, it) }
        return raw
    }

    /** `LIKE` markers of every row of one reply: its own and those of agent runs it delegated. */
    fun turnMarker(turnId: String) = "\"$TURN\":\"$turnId\""
    fun rootMarker(turnId: String) = "\"$ROOT_TURN\":\"$turnId\""

    /** Merges incremental/cumulative usage chunks belonging to ONE HTTP request (without incrementing request count). */
    fun mergeStep(target: JSONObject, step: JSONObject): JSONObject {
        val nested = setOf("prompt_tokens_details", "completion_tokens_details", "cost_details")
        step.keys().forEach { k ->
            val v = step.get(k)
            if (v == JSONObject.NULL) return@forEach
            if (k in nested && v is JSONObject) {
                val cur = target.optJSONObject(k) ?: JSONObject().also { target.put(k, it) }
                v.keys().forEach { nk ->
                    val nv = v.get(nk)
                    if (nv != JSONObject.NULL) cur.put(nk, nv)
                }
            } else {
                target.put(k, v)
            }
        }
        return target
    }

    private fun finiteNonNeg(o: JSONObject, key: String): Double? =
        if (o.has(key) && !o.isNull(key)) o.optDouble(key).takeIf { it.isFinite() && it >= 0.0 } else null

    fun add(total: JSONObject, step: JSONObject): JSONObject {
        counters.forEach { k ->
            if (step.has(k) && !step.isNull(k)) total.put(k, total.optLong(k, 0L) + step.optLong(k, 0L))
        }
        finiteNonNeg(step, "cost")?.let { c ->
            val prev = finiteNonNeg(total, "cost") ?: 0.0
            total.put("cost", prev + c)
        }
        finiteNonNeg(step, "total_cost")?.let { c ->
            val prev = finiteNonNeg(total, "total_cost") ?: 0.0
            total.put("total_cost", prev + c)
        }
        if (step.has("cost_in_usd_ticks") && !step.isNull("cost_in_usd_ticks")) {
            val ticks = step.optLong("cost_in_usd_ticks", -1L)
            if (ticks >= 0L) total.put("cost_in_usd_ticks", total.optLong("cost_in_usd_ticks", 0L).coerceAtLeast(0L) + ticks)
        }
        step.optJSONObject("cost_details")?.let { s ->
            finiteNonNeg(s, "upstream_inference_cost")?.let { c ->
                val t = total.optJSONObject("cost_details") ?: JSONObject().also { total.put("cost_details", it) }
                val prev = finiteNonNeg(t, "upstream_inference_cost") ?: 0.0
                t.put("upstream_inference_cost", prev + c)
            }
        }
        fun details(name: String, keys: List<String>) {
            val s = step.optJSONObject(name) ?: return
            val t = total.optJSONObject(name) ?: JSONObject().also { total.put(name, it) }
            keys.forEach { k -> if (s.has(k) && !s.isNull(k)) t.put(k, t.optLong(k, 0L) + s.optLong(k, 0L)) }
        }
        details("completion_tokens_details", listOf("reasoning_tokens"))
        details("prompt_tokens_details", listOf("cached_tokens", "cache_write_tokens"))
        // Fields that are not counters (provider ids, flags) keep the first non-null value.
        val skipFirst = setOf("cost", "total_cost", "cost_in_usd_ticks", "cost_details", "prompt_tokens_details", "completion_tokens_details")
        step.keys().forEach { k ->
            if (k !in skipFirst && !total.has(k) && !step.isNull(k)) total.put(k, step.get(k))
        }
        total.put(REQUESTS, total.optInt(REQUESTS, 0) + 1)
        return total
    }

    fun requests(raw: JSONObject) = raw.optInt(REQUESTS, 1).coerceAtLeast(1)

    fun cached(raw: JSONObject): Long =
        raw.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens")?.takeIf { it > 0 }
            ?: raw.optLong("cache_read_input_tokens", 0L).coerceAtLeast(0L)

    fun cacheWrite(raw: JSONObject): Long =
        raw.optJSONObject("prompt_tokens_details")?.optLong("cache_write_tokens")?.takeIf { it > 0 }
            ?: raw.optLong("cache_creation_input_tokens", 0L).coerceAtLeast(0L)
}

/** Records the usage of every helper request made on behalf of a chat (see [CallCost]). */
@Singleton
class UsageMeter @Inject constructor(private val dao: dagger.Lazy<LumaDao>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(cost: CallCost?, provider: ProviderEntity, model: String, usage: String, latencyMs: Long) {
        if (cost == null || cost.purpose == CallCost.PURPOSE_TURN) return
        val raw = runCatching { JSONObject(usage) }.getOrNull() ?: return
        if (raw.optInt(UsageMath.REQUESTS, 0) <= 0) raw.put(UsageMath.REQUESTS, 1)
        scope.launch {
            runCatching {
                val resolvedTurnId = if (cost.deferredTurnId != null) {
                    withTimeoutOrNull(10_000L) { cost.deferredTurnId.await() }.orEmpty()
                } else {
                    cost.turnId
                }
                UsageMath.attribute(raw, resolvedTurnId, cost)
                val db = dao.get()
                val conv = cost.conversationId.takeIf { it.isNotBlank() }?.let { db.conversation(it) }
                val projectId = conv?.projectId
                    ?: cost.conversationId.takeIf { it.isNotBlank() && db.project(it) != null }
                db.save(Usage(conversationId = cost.conversationId, provider = provider.name, model = model, raw = raw.toString(),
                    latencyMs = latencyMs.coerceAtLeast(0L), projectId = projectId, kind = cost.purpose))
            }
        }
    }
}
