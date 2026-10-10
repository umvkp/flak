package dev.flak.ai.domain

import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ModelRepository
import dev.flak.ai.data.ModelSlot
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.dialect
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A separate model for the chat's helper requests (memory extraction, summary and simple
 * classifications), chosen in Settings → Моделі → «Допоміжні завдання» (docs/COST_OPTIMIZATION.md).
 *
 * Nothing changes until the user picks one: every helper request uses the chat's own model. A newly
 * picked model starts in TRIAL: the chat's model still answers and its result is used; the same
 * request also goes to the candidate in the background and the two results are compared (agreement
 * only — no prompt or reply text is stored). After [TRIAL_SIZE] comparisons the trial stops paying for
 * shadow requests. Only the user switches the candidate ON; if it then fails, the chat's model answers.
 *
 * Photo scene briefs, reference descriptions and anything with images never move: they are not simple
 * classifications.
 */
@Singleton
class HelperModels @Inject constructor(
    private val prefs: Preferences,
    private val models: ModelRepository,
    private val client: ProviderClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    data class Comparison(val purpose: String, val agree: Boolean?, val at: Long)

    data class State(val ref: String, val on: Boolean, val results: List<Comparison>) {
        val done get() = results.size >= TRIAL_SIZE
    }

    suspend fun state(values: Map<String, String>? = null): State? {
        val v = values ?: prefs.values.first()
        val ref = v[ModelSlot.HELPER.key].orEmpty().takeIf { it.contains('|') } ?: return null
        return State(ref, v[MODE_ON] == ref, results(v[TRIAL].orEmpty(), ref))
    }

    /** The text of one helper request, from the model this purpose uses now. */
    suspend fun complete(purpose: String, chat: Pair<ProviderEntity, ModelEntity>, turns: List<Turn>, stream: Boolean = false): String {
        val state = if (purpose in PURPOSES) state() else null
        val candidate = state?.let { models.resolve(it.ref) }?.takeIf { it.first.id != chat.first.id || it.second.id != chat.second.id }
        if (state == null || candidate == null) return run(purpose, chat, turns, stream)
        if (state.on) return try {
            run(purpose, candidate, turns, stream).ifBlank { run(purpose, chat, turns, stream) }
        } catch (e: CancellationException) { throw e } catch (_: Throwable) {
            // The cheaper model failed: the chat's model keeps the feature working.
            run(purpose, chat, turns, stream)
        }
        val primary = run(purpose, chat, turns, stream)
        if (!state.done) {
            val cost = currentCoroutineContext()[CallCost]?.forPurpose(CallCost.HELPER_TRIAL)
            scope.launch {
                val shadow = try { withContext(cost ?: CallCost("", purpose = CallCost.HELPER_TRIAL)) { run(CallCost.HELPER_TRIAL, candidate, turns, stream) } }
                    catch (e: CancellationException) { throw e } catch (_: Throwable) { "" }
                record(state.ref, Comparison(purpose, agree(purpose, primary, shadow), System.currentTimeMillis()))
            }
        }
        return primary
    }

    private suspend fun run(purpose: String, target: Pair<ProviderEntity, ModelEntity>, turns: List<Turn>, stream: Boolean): String = metered(purpose) {
        val out = StringBuilder()
        client.chat(target.first, ChatRequest(target.second.id, turnsJson(turns, dialect(target.first) == Dialect.ANTHROPIC), stream = stream))
            .collect { if (it is StreamEvent.Text) out.append(it.value) }
        out.toString()
    }

    private suspend fun record(ref: String, c: Comparison) = lock.withLock {
        val v = prefs.values.first()
        if (v[ModelSlot.HELPER.key] != ref) return@withLock
        val kept = JSONArray(results(v[TRIAL].orEmpty(), ref).takeLast(TRIAL_SIZE - 1).map { it.toJson() } + c.toJson())
        prefs.set(TRIAL, JSONObject().put("ref", ref).put("results", kept).toString())
    }

    suspend fun setOn(on: Boolean) { prefs.set(MODE_ON, if (on) state()?.ref.orEmpty() else "") }

    suspend fun resetTrial() = lock.withLock { prefs.set(TRIAL, "") }

    suspend fun clear() = lock.withLock {
        prefs.set(ModelSlot.HELPER.key, "")
        prefs.set(MODE_ON, "")
        prefs.set(TRIAL, "")
    }

    companion object {
        const val MODE_ON = "helperModelOn"
        const val TRIAL = "helperModelTrial"
        const val TRIAL_SIZE = 30

        /** Memory extraction, summary and simple classifications. */
        val PURPOSES = setOf(CallCost.EXTRACTION, CallCost.SUMMARY, CallCost.DECISION, CallCost.TRUTH_CHECK, CallCost.WEB_LOOKUP,
            CallCost.VOICE_DECISION, CallCost.WEB_LEARNING)

        private fun Comparison.toJson() = JSONObject().put("p", purpose).put("a", agree ?: JSONObject.NULL).put("t", at)

        fun results(raw: String, ref: String): List<Comparison> {
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
            if (o.optString("ref") != ref) return emptyList()
            val a = o.optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Comparison(it.optString("p"), if (it.isNull("a")) null else it.optBoolean("a"), it.optLong("t")) }
        }

        private fun json(raw: String): JSONObject? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            return if (start >= 0 && end > start) runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() else null
        }

        private fun JSONObject.listSize(key: String) = optJSONArray(key)?.length() ?: 0

        /**
         * Whether the candidate decided the same as the chat's model. Null when it cannot be judged
         * automatically (the chat's model gave nothing usable, or a summary, which has no single right text).
         */
        fun agree(purpose: String, primary: String, candidate: String): Boolean? {
            if (purpose == CallCost.SUMMARY) return null
            val a = json(primary) ?: return null
            val b = json(candidate) ?: return false
            return when (purpose) {
                CallCost.DECISION -> a.optString("action") == b.optString("action") && a.optBoolean("web_lookup") == b.optBoolean("web_lookup")
                CallCost.WEB_LOOKUP -> a.optBoolean("web_lookup") == b.optBoolean("web_lookup")
                CallCost.TRUTH_CHECK -> (a.listSize("unsupported_spans") == 0) == (b.listSize("unsupported_spans") == 0)
                CallCost.VOICE_DECISION -> a.optString("modality") == b.optString("modality")
                CallCost.EXTRACTION -> a.optBoolean("out_of_character") == b.optBoolean("out_of_character") &&
                    (a.listSize("memories") == 0) == (b.listSize("memories") == 0) && (a.listSize("stances") == 0) == (b.listSize("stances") == 0)
                CallCost.WEB_LEARNING -> (a.listSize("facts") == 0) == (b.listSize("facts") == 0)
                else -> null
            }
        }
    }
}
