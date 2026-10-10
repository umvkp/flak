package dev.flak.ai.domain

import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.Usage
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
class CallCost(val conversationId: String, turnId: String = "", val purpose: String = PURPOSE_TURN) : AbstractCoroutineContextElement(Key) {
    /** The reply row is created after the job starts; the turn fills it in then. */
    @Volatile var turnId: String = turnId

    fun forPurpose(purpose: String) = CallCost(conversationId, turnId, purpose)

    companion object Key : CoroutineContext.Key<CallCost> {
        const val PURPOSE_TURN = "turn"
        const val DECISION = "decision"
        const val TRUTH_CHECK = "truth_check"
        const val WEB_LOOKUP = "web_lookup"
        const val REFERENCE_BRIEF = "reference_brief"
        const val IMAGE_HELPER = "image_helper"
        const val EXTRACTION = "extraction"
        const val SUMMARY = "summary"
        const val VOICE_DECISION = "voice_decision"
        const val WEB_LEARNING = "web_learning"
        /** A shadow request to a helper model on trial ([HelperModels]); its result is only compared. */
        const val HELPER_TRIAL = "helper_trial"

        /**
         * OpenRouter's sticky-routing key for one conversation. Without it OpenRouter derives the
         * conversation from a hash of the first system message, which in a character chat changes
         * every turn (local time, state, memories), so requests did not stay with a warm prompt
         * cache (Pixel 10, 2026-10-09: Ember-1 billed every input token at the full price). A hash
         * of the chat id: stable, and carries no content.
         */
        fun sessionKey(conversationId: String): String =
            "flak-" + java.security.MessageDigest.getInstance("SHA-256").digest(conversationId.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(32)
    }
}

/** Runs [block] with the current chat's [CallCost] re-labelled as [purpose]; unchanged outside a chat. */
suspend fun <T> metered(purpose: String, block: suspend () -> T): T {
    val cost = currentCoroutineContext()[CallCost] ?: return block()
    return withContext(cost.forPurpose(purpose)) { block() }
}

/** Sums the usage of one more request into [total] (tokens, reasoning, cache and cost). */
object UsageMath {
    private val counters = listOf("prompt_tokens", "completion_tokens", "total_tokens", "input_tokens", "output_tokens")

    /** How many provider requests a stored usage row stands for (a turn's steps are summed into one row). */
    const val REQUESTS = "flak_requests"
    const val TURN = "flak_turn"

    fun add(total: JSONObject, step: JSONObject): JSONObject {
        counters.forEach { k -> if (step.has(k)) total.put(k, total.optLong(k) + step.optLong(k)) }
        if (step.has("cost")) total.put("cost", total.optDouble("cost", 0.0).let { if (it.isNaN()) 0.0 else it } + step.optDouble("cost", 0.0))
        fun details(name: String, keys: List<String>) {
            val s = step.optJSONObject(name) ?: return
            val t = total.optJSONObject(name) ?: JSONObject().also { total.put(name, it) }
            keys.forEach { k -> if (s.has(k)) t.put(k, t.optLong(k) + s.optLong(k)) }
        }
        details("completion_tokens_details", listOf("reasoning_tokens"))
        details("prompt_tokens_details", listOf("cached_tokens", "cache_write_tokens"))
        // Fields that are not counters (provider ids, flags) keep the first value.
        step.keys().forEach { k -> if (!total.has(k)) total.put(k, step.get(k)) }
        total.put(REQUESTS, total.optInt(REQUESTS, 0) + 1)
        return total
    }

    fun requests(raw: JSONObject) = raw.optInt(REQUESTS, 1).coerceAtLeast(1)
    fun cached(raw: JSONObject) = raw.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens") ?: 0L
}

/** Records the usage of every helper request made on behalf of a chat (see [CallCost]). */
@Singleton
class UsageMeter @Inject constructor(private val dao: dagger.Lazy<LumaDao>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(cost: CallCost?, provider: ProviderEntity, model: String, usage: String, latencyMs: Long) {
        if (cost == null || cost.purpose == CallCost.PURPOSE_TURN) return
        val raw = runCatching { JSONObject(usage) }.getOrNull() ?: return
        raw.put(UsageMath.TURN, cost.turnId).put(UsageMath.REQUESTS, 1)
        scope.launch {
            runCatching {
                dao.get().save(Usage(conversationId = cost.conversationId, provider = provider.name, model = model, raw = raw.toString(),
                    latencyMs = latencyMs, projectId = dao.get().conversation(cost.conversationId)?.projectId, kind = cost.purpose))
            }
        }
    }
}
