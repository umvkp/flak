package dev.flak.ai.domain.visual

import dev.flak.ai.data.GeneratedImage
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.ImageFailureKind
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.normalized
import org.json.JSONObject

data class AdaptedResult(val images: List<GeneratedImage>, val adaptation: Adaptation, val finalPrompt: String)

/** Only for Character-initiated photos: the mood of a snapshot for someone close. Adds no content limit. */
object AutonomousPhotoSafety {
    fun initial(prompt: String, @Suppress("UNUSED_PARAMETER") clothingSpecified: Boolean): String = prompt.trimEnd() +
        "\nMood: a warm, private, affectionate snapshot for someone close; natural expression and body language, soft atmosphere."
}

/**
 * Every image request makes exactly one paid provider call with the prompt as built. A provider
 * refusal is the provider's decision: it goes to the action card for an explicit Retry or a
 * generator change, and FlaK never rewords it into a softer request (docs/CONTENT_POLICY.md).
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
    autonomousPhoto: Boolean = false,
    preset: ImagePresetState = ImagePresetState.SYSTEM,
    modelInfo: ModelInfo? = null,
    edit: Boolean = false,
    userRequest: String = prompt,
    /** The presets are the prompt's style line already (a character photo, IMG-56). */
    presetInPrompt: Boolean = false,
): AdaptedResult {
    val frozenPrompt = trace?.replayPayload?.optString("prompt")?.takeIf { it.isNotBlank() }
    val first = if (frozenPrompt != null) Adaptation(prompt, frozenPrompt, mode, listOf("exact request replay"))
        else PromptAdapter.adapt(prompt, mode, signals, lock)
    if (!ephemeral) ImageDebug.log(first, references.size)
    val resolvedPreset = ImagePresetCompiler.resolveAutomatic(
        preset, userRequest, first.adapted, labels, edit, references.isNotEmpty(),
    )
    fun compile(adaptation: Adaptation): PresetCompilation =
        if (modelInfo == null) PresetCompilation(adaptation.adapted, JSONObject(parameters.toString()), PresetIntent(), "none", emptySet(), emptySet())
        else ImagePresetCompiler.compile(adaptation.adapted, resolvedPreset, edit, modelInfo, references, parameters, userRequest, presetInPrompt)
    val compiled = compile(first)
    trace?.let {
        it.presetMode = preset.mode.name
        it.presetIds = compiled.applied.map { id -> id.name }
        it.presetAdapter = compiled.adapter
        it.presetCapabilities = compiled.capabilitiesUsed.toList()
    }
    dev.flak.ai.domain.background.JobLog.event("PRESET_INTENTS_RESOLVED", trace?.requestId.orEmpty(),
        "selected=${preset.mode} resolved=${resolvedPreset.mode} ids=${compiled.applied.joinToString("+") { it.name }.ifBlank { "SYSTEM" }} edit=$edit")
    dev.flak.ai.domain.background.JobLog.event("PRESET_COMPILED", trace?.requestId.orEmpty(),
        "cues=${compiled.prompt.length - first.adapted.length} mode=${resolvedPreset.mode}")
    dev.flak.ai.domain.background.JobLog.event("PRESET_PROVIDER_ADAPTED", trace?.requestId.orEmpty(),
        "provider=${target.first.name} model=${target.second.id} adapter=${compiled.adapter} capabilities=${compiled.capabilitiesUsed.joinToString("+")}")
    trace?.let {
        it.adaptationMode = mode.name
        it.initialPrompt = first.adapted
        it.finalPrompt = compiled.prompt
        it.referenceLabels = labels
    }
    // Developer «prompt only»: everything up to the provider call is real, the call is not made (PhotoPromptPreview).
    if (PhotoPromptPreview.enabled) throw PhotoPromptPreviewOnly()
    val generated = try {
        trace?.providerAttempts = 1
        images.generate(compiled.prompt, references, compiled.parameters, "{}", lenient = true, referenceLabels = labels, target = target, ephemeral = ephemeral, trace = trace)
    } catch (refusal: ApiFailure) {
        val normalized = refusal.normalized(target.first.name)
        if (FailurePresenter.imageKind(normalized) == ImageFailureKind.CONTENT_POLICY) trace?.providerRejectionReason = normalized.message.take(500)
        throw refusal
    }
    // The prompt the provider really received (after the model's length budget), not the draft
    // before it: the «Промпт» panel showed text the provider never saw whenever a trim happened.
    return AdaptedResult(generated, first, trace?.finalPrompt?.takeIf { it.isNotBlank() } ?: compiled.prompt)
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
