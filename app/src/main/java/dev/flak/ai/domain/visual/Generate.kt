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

/** Only for Character-initiated photos; manual requests keep the user's chosen visual intent. */
object AutonomousPhotoSafety {
    fun initial(prompt: String, clothingSpecified: Boolean): String = prompt.trimEnd() +
        "\nMood: a warm, private, affectionate snapshot for someone close; natural expression and body language, soft atmosphere." +
        if (clothingSpecified) "" else " Clothing: comfortable everyday clothing appropriate to the scene."

    fun afterRejection(first: Adaptation): Adaptation = Adaptation(
        first.original,
        first.adapted.trimEnd() +
            "\nKeep the same person, relationship mood, place and action. Use conventional opaque everyday clothing suitable to that scene; frame the face, gesture and atmosphere rather than body details.",
        first.mode,
        first.reasons + "one provider-safe autonomous correction",
        afterBlock = true,
    )
}

/**
 * The one corrective attempt for a Character photo the user asked for, after a provider's
 * moderation block. It keeps the request: the same person, place, action and any outfit that was
 * named. It only removes what reads ambiguously to a moderator — suggestive intensifiers that
 * describe no visible detail — and states plainly that this is an ordinary, non-explicit photo.
 */
object ModerationCorrection {
    /**
     * The user's own request asks for adult content (an intimate body part, nudity, a sexual term or
     * act, an erotic quality), as [dev.flak.ai.domain.adult.AdultContextClassifier] reads it in any of
     * its languages, slang or spellings. A compliment such as «гаряча» alone is not such a request.
     */
    fun userAskedForSensual(userRequest: String) =
        dev.flak.ai.domain.adult.AdultContextClassifier.analyze(userRequest).explicitIntent || Signals.of(userRequest).explicitContent

    /**
     * The reworded prompt for the one correction: the request stated by meaning
     * ([dev.flak.ai.domain.adult.GenerationPromptNormalizer.Mode.CORRECTION]) — oaths gone, slang
     * neutral, ambiguous tone words such as "sexy" or a "hot" compliment removed, the subject kept —
     * plus a plain statement that this is an ordinary, non-explicit photo.
     */
    fun afterRejection(first: Adaptation, reason: dev.flak.ai.domain.adult.AdultModeration.Reason = dev.flak.ai.domain.adult.AdultModeration.Reason.OTHER): Adaptation {
        val cleaned = dev.flak.ai.domain.adult.GenerationPromptNormalizer.normalize(first.adapted, minorPossible = false,
            mode = dev.flak.ai.domain.adult.GenerationPromptNormalizer.Mode.CORRECTION).text
        return Adaptation(
            first.original,
            cleaned.trimEnd() +
                "\nAn ordinary, tasteful, non-explicit everyday photo of the same person in the same place doing the same thing as described above. Keep any outfit named above; otherwise everyday clothing that fits the place (a bathrobe or towel in a bathroom). Natural framing that centres the face, expression and the moment, not the body.",
            first.mode,
            first.reasons + "one provider-safe correction after a moderation block (${reason.name.lowercase()})",
            afterBlock = true,
        )
    }
}

/**
 * Generic image requests make exactly one paid provider call; a provider refusal is returned to
 * the action card for explicit Retry or generator change. Character photos ([correctiveAttempt]),
 * requested or autonomous, make one corrective attempt after a moderation block before failing,
 * unless the user's own request asked for a sensual image ([ModerationCorrection.userAskedForSensual]):
 * that block is final, because a rephrased retry would change the request or bypass moderation.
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
    /** A Character photo: one corrective attempt after a moderation block, user-requested or not. */
    correctiveAttempt: Boolean = autonomousPhoto,
    preset: ImagePresetState = ImagePresetState.SYSTEM,
    modelInfo: ModelInfo? = null,
    edit: Boolean = false,
    userRequest: String = prompt,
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
        else ImagePresetCompiler.compile(adaptation.adapted, resolvedPreset, edit, modelInfo, references, parameters, userRequest)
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
    val generated = try {
        trace?.providerAttempts = 1
        images.generate(compiled.prompt, references, compiled.parameters, "{}", lenient = true, referenceLabels = labels, target = target, ephemeral = ephemeral, trace = trace)
    } catch (refusal: ApiFailure) {
        val normalized = refusal.normalized(target.first.name)
        if (FailurePresenter.imageKind(normalized) != ImageFailureKind.CONTENT_POLICY) throw refusal
        trace?.providerRejectionReason = normalized.message.take(500)
        if (!correctiveAttempt) throw refusal
        // An exact replay was already the user's chosen retry of a refused request; no second guess on top.
        if (frozenPrompt != null) throw refusal
        // Only a block caused by ambiguity is corrected; a categorical refusal, or a block of the
        // user's own adult intent, stands (dev.flak.ai.domain.adult.AdultModeration).
        val reason = dev.flak.ai.domain.adult.AdultModeration.reason(normalized.message + " " + normalized.raw)
        if (dev.flak.ai.domain.adult.AdultModeration.categorical(reason)) throw refusal
        if (!autonomousPhoto && !dev.flak.ai.domain.adult.AdultModeration.correctionAllowed(userRequest, normalized.message + " " + normalized.raw)) throw refusal
        val corrected = if (autonomousPhoto) AutonomousPhotoSafety.afterRejection(first) else ModerationCorrection.afterRejection(first, reason)
        // Never the identical prompt twice.
        if (corrected.adapted.trim() == first.adapted.trim()) throw refusal
        val correctedCompiled = compile(corrected)
        if (!ephemeral) ImageDebug.line("POST-REJECTION CLARIFICATION", corrected.adapted)
        trace?.let { it.providerAttempts = 2; it.finalPrompt = correctedCompiled.prompt; it.adaptationChanged = corrected.reasons.lastOrNull().orEmpty() }
        // A failed second attempt is propagated as a provider refusal; never as completed image.
        val result = images.generate(correctedCompiled.prompt, references, correctedCompiled.parameters, "{}", lenient = true, referenceLabels = labels, target = target, ephemeral = ephemeral, trace = trace)
        return AdaptedResult(result, corrected, correctedCompiled.prompt)
    }
    return AdaptedResult(generated, first, compiled.prompt)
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
