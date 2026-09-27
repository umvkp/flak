package dev.flak.ai.domain.visual

import dev.flak.ai.data.GeneratedImage
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ImageService
import org.json.JSONObject

data class AdaptedResult(val images: List<GeneratedImage>, val adaptation: Adaptation, val finalPrompt: String)

/**
 * Sends ONE image request with the chosen first-pass prompt adaptation (clearer wording only).
 *
 * A provider's content-policy / moderation refusal is terminal for this compiled request: it is
 * never re-sent with a rephrased, "softened" or euphemized prompt and never hopped to another
 * provider — the refusal is what the user sees, attributed to the provider that made it. (An
 * earlier version tried one automatic rephrasing after a block; that was a moderation-bypass
 * pattern and has been removed.)
 */
suspend fun generateAdapted(
    images: ImageService,
    prompt: String,
    references: List<String>,
    parameters: JSONObject,
    labels: List<String>,
    target: Pair<ProviderEntity, ModelEntity>,
    mode: AdaptationMode,
    signals: Signals,
    lock: AttributeLock?,
    /** Made in a temporary chat: kept out of the gallery and deleted with the chat. */
    ephemeral: Boolean = false,
    trace: ImageTrace? = null,
): AdaptedResult {
    val first = PromptAdapter.adapt(prompt, mode, signals, lock)
    if (!ephemeral) ImageDebug.log(first, references.size)
    trace?.let {
        it.finalPrompt = first.adapted
        it.referenceLabels = labels
    }
    return AdaptedResult(images.generate(first.adapted, references, parameters, "{}", lenient = true, referenceLabels = labels, target = target, ephemeral = ephemeral, trace = trace), first, first.adapted)
}

/**
 * Debug-only trail of how an image request was built ("FlaK/Image"): raw request, references,
 * reference mode, character instruction summary, adaptation and the final provider prompt. Text
 * summaries only — never image bytes, base64 or keys.
 */
object ImageDebug {
    const val TAG = "FlaK/Image"

    fun line(name: String, value: String) {
        if (!dev.flak.ai.BuildConfig.DEBUG) return
        runCatching { android.util.Log.d(TAG, "$name: ${value.replace('\n', ' ').take(1200)}") }
    }

    fun log(a: Adaptation, references: Int) {
        line("REFERENCE IMAGES COUNT", references.toString())
        line("ADAPTATION MODE", a.mode.name)
        line("ORIGINAL PROMPT", a.original)
        if (a.changed) line("ADAPTED PROMPT", a.adapted)
        line("ADAPTATION REASON", a.reasons.joinToString("; ").ifBlank { "none" })
        line("FINAL IMAGE GENERATION PROMPT", a.adapted)
    }
}
