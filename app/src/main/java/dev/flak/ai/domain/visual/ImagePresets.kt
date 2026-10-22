package dev.flak.ai.domain.visual

import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ParamSpec
import org.json.JSONArray
import org.json.JSONObject

/** A visual preference, independent of a provider's prompt syntax. */
enum class ImagePreset(val label: String) {
    REAL_PHOTO("Реальне фото"),
    RAW_PHONE("Звичайне фото з телефона"),
    PRESERVE_FRAME("Зберегти кадр"),
    CANDID("Невимушений момент"),
    MINIMAL_PROCESSING("Мінімальна обробка"),
}

enum class PresetMode { INHERIT, AUTO, SYSTEM, CUSTOM }

/** Explicit scope state. SYSTEM means zero user visual presets, even if a parent has CUSTOM. */
data class ImagePresetState(val mode: PresetMode, val presets: Set<ImagePreset> = emptySet()) {
    init { require(mode != PresetMode.CUSTOM || presets.isNotEmpty()) }

    fun encode(): String = JSONObject().put("mode", mode.name)
        .put("presets", JSONArray(ImagePreset.entries.filter { it in presets }.map { it.name })).toString()

    companion object {
        val INHERIT = ImagePresetState(PresetMode.INHERIT)
        val AUTO = ImagePresetState(PresetMode.AUTO)
        val SYSTEM = ImagePresetState(PresetMode.SYSTEM)
        const val KEY = "imagePreset"
        const val SELECTED_KEY = "selectedImagePreset"

        fun parse(raw: String?, default: ImagePresetState = INHERIT): ImagePresetState {
            if (raw.isNullOrBlank()) return default
            val parsed = runCatching {
                val json = JSONObject(raw)
                val mode = PresetMode.valueOf(json.getString("mode"))
                val array = json.optJSONArray("presets") ?: JSONArray()
                val presets = (0 until array.length()).mapNotNull { index ->
                    runCatching { ImagePreset.valueOf(array.getString(index)) }.getOrNull()
                }.toSet()
                if (mode == PresetMode.CUSTOM && presets.isEmpty()) SYSTEM
                else ImagePresetState(mode, if (mode == PresetMode.CUSTOM) presets else emptySet())
            }.getOrNull()
            return parsed ?: default
        }

        fun resolve(global: ImagePresetState, conversation: ImagePresetState, request: ImagePresetState): ImagePresetState =
            listOf(request, conversation, global).firstOrNull { it.mode != PresetMode.INHERIT } ?: SYSTEM

        /** Preserve older explicit chat/global choices; fresh chats start in AUTO. */
        fun selected(raw: String?, legacyChat: String?, legacyGlobal: String?): ImagePresetState =
            parse(raw, if (!legacyChat.isNullOrBlank() || !legacyGlobal.isNullOrBlank()) INHERIT else AUTO)
    }
}

enum class CaptureStyle { UNSET, REAL_CAMERA, PHONE_CAMERA }
enum class ProcessingLevel { UNSET, MINIMAL }
enum class CompositionBehavior { USER_DIRECTED, NATURAL_ACTION }
enum class PreservationPolicy { NONE, EDIT_SOURCE_FRAME }

/** Canonical meaning of a merged preset set; never persisted as a prompt suffix. */
data class PresetIntent(
    val captureStyle: CaptureStyle = CaptureStyle.UNSET,
    val processingLevel: ProcessingLevel = ProcessingLevel.UNSET,
    val realismPriority: Boolean = false,
    val compositionBehavior: CompositionBehavior = CompositionBehavior.USER_DIRECTED,
    val preservationPolicy: PreservationPolicy = PreservationPolicy.NONE,
    val cameraBehavior: String = "",
    val prohibitedDefaults: Set<String> = emptySet(),
)

data class PresetCompilation(
    val prompt: String,
    val parameters: JSONObject,
    val intent: PresetIntent,
    val adapter: String,
    val capabilitiesUsed: Set<String>,
    val applied: Set<ImagePreset>,
)

/** Preset semantics stay here. Adapters only select supported representation and parameters. */
object ImagePresetCompiler {
    /** AUTO is resolved from this request only; the saved selected mode is never replaced. */
    fun resolveAutomatic(
        selected: ImagePresetState,
        userRequest: String,
        scene: String = "",
        referenceRoles: List<String> = emptyList(),
        edit: Boolean = false,
        hasReferences: Boolean = false,
    ): ImagePresetState {
        if (selected.mode != PresetMode.AUTO) return selected
        val current = userRequest.lowercase(java.util.Locale.ROOT)
        val context = scene.lowercase(java.util.Locale.ROOT)
        fun mentions(text: String, vararg terms: String) = terms.any { it in text }
        // The request's explicit style always wins over a cosmetic automatic preference.
        if (mentions(current, "студійн", "студийн", "studio", "editorial", "кінематограф", "кинематограф", "cinematic", "illustration", "ілюстрац", "рисунок", "малюнок")) return ImagePresetState.SYSTEM
        val preserve = mentions(current, "збережи все", "залиш усе", "не змінюй нічого", "тільки зміни", "тільки заміни", "keep everything", "preserve everything", "change only")
        if (edit && hasReferences && preserve) return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.PRESERVE_FRAME))
        if (mentions(current, "з телефона", "на телефон", "телефонне фото", "phone photo", "phone snapshot", "smartphone", "звичайне фото"))
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.RAW_PHONE))
        if (mentions(current, "випадков", "невимушен", "непостанов", "candid", "accidental snapshot", "caught off guard"))
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.CANDID))
        if (mentions(current, "без ретуш", "мінімальн", "без обробк", "unprocessed", "minimal processing", "no retouch"))
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.MINIMAL_PROCESSING))
        if (mentions(current, "реальне фото", "фотореаліст", "photoreal", "real photo"))
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.REAL_PHOTO))
        // Only an explicit continuation lets the established scene influence this fresh decision.
        val continuation = mentions(current, "так само", "як раніше", "той самий кадр", "same scene", "as before")
        if (continuation && edit && hasReferences && referenceRoles.any { it.contains("EDIT_SOURCE", true) })
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.PRESERVE_FRAME))
        if (continuation && mentions(context, "телефон", "phone camera", "phone photo"))
            return ImagePresetState(PresetMode.CUSTOM, setOf(ImagePreset.RAW_PHONE))
        return ImagePresetState.SYSTEM
    }

    fun intent(presets: Set<ImagePreset>, edit: Boolean): PresetIntent {
        val camera = when {
            ImagePreset.RAW_PHONE in presets -> CaptureStyle.PHONE_CAMERA
            ImagePreset.REAL_PHOTO in presets -> CaptureStyle.REAL_CAMERA
            else -> CaptureStyle.UNSET
        }
        return PresetIntent(
            captureStyle = camera,
            processingLevel = if (ImagePreset.MINIMAL_PROCESSING in presets || ImagePreset.RAW_PHONE in presets) ProcessingLevel.MINIMAL else ProcessingLevel.UNSET,
            realismPriority = ImagePreset.REAL_PHOTO in presets || ImagePreset.RAW_PHONE in presets,
            compositionBehavior = if (ImagePreset.CANDID in presets && !edit) CompositionBehavior.NATURAL_ACTION else CompositionBehavior.USER_DIRECTED,
            preservationPolicy = if (edit && ImagePreset.PRESERVE_FRAME in presets) PreservationPolicy.EDIT_SOURCE_FRAME else PreservationPolicy.NONE,
            cameraBehavior = if (camera == CaptureStyle.PHONE_CAMERA) "ordinary phone capture" else if (camera == CaptureStyle.REAL_CAMERA) "plausible camera capture" else "",
            prohibitedDefaults = buildSet {
                if (camera == CaptureStyle.PHONE_CAMERA) addAll(listOf("beauty retouch", "synthetic bokeh", "artificial HDR"))
                if (ImagePreset.MINIMAL_PROCESSING in presets) addAll(listOf("beauty retouch", "aggressive sharpening", "artificial HDR"))
                if (ImagePreset.CANDID in presets) add("posed gestures")
            },
        )
    }

    /**
     * IMG-56 (frozen pipeline, with the user's permission, docs/PHOTO_FREEZE.md): in a character chat the selected presets are the
     * photo's style line in place of hers. Each said in its own words, so the presets differ: before, her «RAW-like phone snapshot»
     * line stood in every prompt, REAL_PHOTO added one sentence that said the same and CANDID yielded to the brief's Composition
     * (Pixel 10, 7.0.6, 21:25–21:55: eleven photos, three presets, the same photo). null when no preset sets a style.
     *
     * [selfie]: her own photo (a front-camera or a mirror selfie, IMG-57). «Not a phone snapshot» and «gaze … not arranged for the
     * camera» describe someone else's camera, so REAL_PHOTO and CANDID say themselves as her phone records her. CANDID alone left no
     * word of a real photo in the prompt (the user, 2026-10-22: «персонажі мають бути максимально подібними до реальних людей»).
     */
    fun styleLine(presets: Set<ImagePreset>, selfie: Boolean = false): String? = ImagePreset.entries.filter { it in presets }.mapNotNull { preset ->
        when (preset) {
            ImagePreset.REAL_PHOTO -> if (selfie) "a true-to-life photograph as her phone's front camera records it: true-to-life colour, physically plausible light, crisp detail and real skin texture; no illustration or CGI look"
                else "a real camera photograph, not a phone snapshot: a proper camera and lens, true-to-life colour, physically plausible light, natural depth of field and crisp detail; no illustration or CGI look"
            ImagePreset.RAW_PHONE -> "an ordinary unprocessed phone photo: natural exposure and white balance, phone perspective and sensor noise; no beauty retouch, synthetic bokeh or artificial HDR"
            ImagePreset.CANDID -> if (selfie) "a real, unposed, spontaneous selfie snapped in the middle of what she is doing: a natural expression and posture, not a model pose or a staged gesture, looking into the lens or at the screen; real skin and hair texture; identity, clothing and setting as specified"
                else "a real photograph of a candid, unposed moment caught as it happens: posture and gaze follow what she is doing, not arranged for the camera; real skin and hair texture, no staged gestures; identity, clothing and setting as specified"
            ImagePreset.MINIMAL_PROCESSING -> "minimal processing: no beauty retouch, artificial HDR or aggressive sharpening; skin, hair and fabric texture as the camera records them"
            ImagePreset.PRESERVE_FRAME -> null
        }
    }.takeIf { it.isNotEmpty() }?.joinToString("; ")

    /** A selfie, by the prompt's Capture line (a character photo) or the user's own words (IMG-57). */
    private fun selfie(prompt: String, userRequest: String): Boolean =
        prompt.contains("\nCapture: SELFIE") || prompt.contains("\nCapture: MIRROR SELFIE") ||
            dev.flak.ai.domain.character.PhotoCapture.namesSelfie(userRequest)

    /**
     * An explicit instruction in the user's words wins over a cosmetic preset default. [styleInPrompt]: the presets already are the
     * prompt's style line ([styleLine], a character photo): their capture, composition and processing cues are not said again.
     */
    fun compile(
        prompt: String,
        selection: ImagePresetState,
        edit: Boolean,
        info: ModelInfo,
        references: List<String>,
        parameters: JSONObject,
        userRequest: String = prompt,
        styleInPrompt: Boolean = false,
    ): PresetCompilation {
        val effective = resolveAutomatic(selection, userRequest, prompt, edit = edit, hasReferences = references.isNotEmpty())
        val presets = if (effective.mode == PresetMode.CUSTOM) effective.presets else emptySet()
        val meaning = intent(presets, edit)
        val output = JSONObject(parameters.toString())
        val adapter = if (info.api == ModelApi.IMAGES) "images-api" else "multimodal-chat"
        if (presets.isEmpty()) return PresetCompilation(prompt, output, meaning, adapter, emptySet(), emptySet())

        // A frame-preserving edit needs an actual image input. Text cannot emulate that capability.
        if (ImagePreset.PRESERVE_FRAME in presets && !edit)
            throw ReferenceNotSupported(info.id, message = "«Зберегти кадр» доступно лише для редагування наявного зображення.")
        if (meaning.preservationPolicy == PreservationPolicy.EDIT_SOURCE_FRAME && references.isEmpty())
            throw ReferenceNotSupported(info.id, message = "Для «Зберегти кадр» додайте вихідне зображення або виберіть попереднє фото.")
        if (meaning.preservationPolicy == PreservationPolicy.EDIT_SOURCE_FRAME && info.referenceInput() == dev.flak.ai.domain.Support.UNSUPPORTED)
            throw ReferenceNotSupported(info.id, message = "Ця модель не приймає вихідне зображення для редагування зі збереженням кадру.")

        val explicit = userRequest.lowercase()
        fun asks(vararg words: String) = words.any { it in explicit }
        val wantsStudio = asks("studio", "студійн", "студийн", "editorial", "редакційн")
        val wantsCinematic = asks("cinematic", "кінематограф", "кинематограф", "film still", "dramatic lighting")
        val wantsBeauty = asks("beauty", "ретуш", "ретушь", "smooth skin", "згладь шкіру")
        // A pose or a composition the description already sets is the user's (the scene brief's «Composition»/«pose:»): the
        // «unposed moment» preset never argues with it (photo guidance audit, 2026-10-15: «Нагнися», «озирнись через плече»).
        val wantsPose = asks("pose", "позу", "поза", "look at camera", "дивиться в камеру", "погляд у камеру") ||
            prompt.contains("\nComposition:") || prompt.contains("pose:")
        val wantsReframing = asks("crop", "кадр", "framing", "ракурс", "angle", "composition", "композиці")
        // The two transport families receive different, short request forms. Each cue is emitted
        // once after semantic merge; published model parameters carry constraints when available.
        val cues = linkedMapOf<String, Pair<String, String>>()
        if (meaning.preservationPolicy == PreservationPolicy.EDIT_SOURCE_FRAME)
            cues["preserve"] = "Edit only the requested changes in the source image; preserve identity, pose, framing, perspective and scene layout." to
                "For this edit, change only what the user requested. Keep the source identity, pose, framing, perspective and layout."
        else if (edit && !wantsReframing)
            cues["edit"] = "Keep the source framing, pose and scene layout while applying the requested edit." to
                "For this edit, retain the source framing, pose and scene unless the user asked to change them."
        if (styleInPrompt) Unit
        else if (meaning.captureStyle == CaptureStyle.PHONE_CAMERA && !wantsStudio && !wantsCinematic)
            cues["capture"] = if (edit)
                "Adjust photographic qualities toward an ordinary unprocessed phone capture; retain the source composition." to
                    "Make the edited image feel like an ordinary unprocessed phone photo; keep its composition."
            else "Render as an ordinary unprocessed phone camera capture with natural exposure and white balance." to
                "Make the new image look like an ordinary phone photo with natural exposure and white balance."
        else if (meaning.captureStyle == CaptureStyle.REAL_CAMERA && !wantsStudio && !wantsCinematic)
            cues["capture"] = "Keep camera capture and physical lighting plausible for the requested scene." to
                "Make the image physically plausible as a real camera photo of this scene."
        if (meaning.compositionBehavior == CompositionBehavior.NATURAL_ACTION && !wantsPose && !wantsStudio && !edit && !styleInPrompt)
            // «hand contact» asked the generator for hands the scene did not have (presets audit, 2026-10-19, three hands).
            // A selfie's gaze is the lens or the screen, not the action (IMG-57).
            cues["composition"] = if (selfie(prompt, userRequest))
                "Capture an unposed selfie within the requested scene: a natural expression and posture, looking into the lens or at the screen; keep identity, clothing and setting as specified. Avoid staged gestures or artificial defects." to
                    "Within the requested scene, show an unposed selfie: a natural expression and posture, looking into the lens or at the screen; preserve specified identity, clothing and setting. Do not invent defects."
            else "Capture an unposed moment within the requested scene. Let posture and gaze follow the action, with plausible contact; keep identity, clothing and setting as specified. Avoid staged gestures or artificial defects." to
                "Within the requested scene, show an unposed moment. Let posture and gaze follow the action, with plausible contact; preserve specified identity, clothing and setting. Do not invent defects."
        if (meaning.processingLevel == ProcessingLevel.MINIMAL && !wantsBeauty && !wantsCinematic && !styleInPrompt)
            cues["processing"] = "Avoid visible beauty retouch, artificial HDR and aggressive sharpening; do not add defects." to
                "Keep processing unobtrusive: no beauty retouch, fake HDR or hard sharpening. Do not add defects."

        val capabilities = mutableSetOf<String>()
        if (references.isNotEmpty() && info.referenceInput() != dev.flak.ai.domain.Support.UNSUPPORTED) capabilities += "references"
        if (references.size > 1 && info.maxReferences()?.let { references.size <= it } == true) capabilities += "multiple_references"
        if (output.has("aspect_ratio") && info.param("aspect_ratio") != null) capabilities += "aspect_ratio"
        if (output.has("resolution") && info.param("resolution") != null) capabilities += "resolution"
        // Only published structured parameters are used; no imaginary provider controls.
        val negative = meaning.prohibitedDefaults.filterNot { item ->
            (item == "beauty retouch" && wantsBeauty) || (item == "artificial HDR" && wantsCinematic) ||
                (item == "posed gestures" && wantsPose)
        }
        if (negative.isNotEmpty() && info.param("negative_prompt") != null && !output.has("negative_prompt")) {
            val spec = info.param("negative_prompt")
            if (spec is ParamSpec.Free) {
                output.put("negative_prompt", negative.joinToString(", "))
                capabilities += "negative_prompt"
            }
        }
        val packet = cues.values.joinToString(if (adapter == "images-api") " " else "\n") {
            if (adapter == "images-api") it.first else it.second
        }
        return PresetCompilation(
            if (packet.isBlank()) prompt else prompt.trimEnd() + "\n" + packet,
            output, meaning, adapter, capabilities, presets,
        )
    }
}
