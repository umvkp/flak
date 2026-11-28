package dev.flak.ai.domain.character

import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.GenerationOptions
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.network.ChatProvider
import dev.flak.ai.network.dialect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.json.JSONArray

/**
 * A Character's service calls (extraction, summary, the action decision, the photo claim check, the web lookup, the
 * reference brief, the voice decision, web learning) are structured work for FlaK, not a reply: they ask for the least
 * reasoning the model allows. Without it a reasoning model reasoned at length over each: Character 2 on GLM Flash Latest
 * (Pixel 10, 4.2.0-rc.12) spent 2 961 and 11 730 reasoning tokens on two extractions (27 s and 73 s), $0.0087 — more
 * than her eight replies together ($0.0048). The character's own replies keep the reasoning the user chose.
 */
object HelperReasoning {
    private val lowest = listOf("none", "minimal", "low")

    /**
     * The effort a service call sends, or null to send nothing. OpenRouter: «none» when the model may answer without
     * reasoning, else its lowest effort. Other OpenAI-compatible servers: the lowest effort the model lists, only when
     * it takes `reasoning_effort`. Anthropic thinks only when asked, so nothing is sent.
     */
    fun effort(dialect: Dialect, info: ModelInfo?): String? {
        val r = info?.reasoning ?: return null
        if (!r.supported) return null
        return when (dialect) {
            Dialect.ANTHROPIC -> null
            Dialect.OPENROUTER -> if (!r.mandatory) "none" else lowest.drop(1).firstOrNull { it in r.efforts }
            else -> lowest.drop(1).firstOrNull { it in r.efforts }?.takeIf { !info.parametersKnown || info.supports("reasoning_effort") }
        }
    }

    /** A provider that refused the request for its reasoning setting: the same call goes again without it. */
    fun refusedTheSetting(e: ApiFailure): Boolean = e.status == 400 || e.kind in setOf("InvalidRequest", "UnsupportedFeature")
}

/**
 * [ChatProvider.chat] for a Character's service call: [HelperReasoning.effort] with the model's own description, and once
 * more without it when the provider rejects the setting before answering anything.
 */
fun ChatProvider.helperChat(provider: ProviderEntity, model: ModelEntity, messages: JSONArray, stream: Boolean = false): Flow<StreamEvent> = flow {
    val info = runCatching { ModelInfo.parse(model.raw, model.image) }.getOrNull()
    val effort = HelperReasoning.effort(dialect(provider), info)
    val plain = ChatRequest(model.id, messages, stream = stream)
    if (effort == null) {
        emitAll(chat(provider, plain))
        return@flow
    }
    var answered = false
    try {
        chat(provider, plain.copy(options = GenerationOptions(reasoningEffort = effort), info = info)).collect {
            // Network stages and the like come before any answer: only words, reasoning or a tool call are one.
            if (it is StreamEvent.Text || it is StreamEvent.Reasoning || it is StreamEvent.Tool) answered = true
            emit(it)
        }
    } catch (e: ApiFailure) {
        if (answered || !HelperReasoning.refusedTheSetting(e)) throw e
        dev.flak.ai.domain.background.JobLog.warn("HELPER_REASONING_REJECTED", "model=${model.id} effort=$effort status=${e.status}")
        emitAll(chat(provider, plain))
    }
}
