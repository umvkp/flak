package dev.flak.ai.domain

import org.json.JSONArray
import org.json.JSONObject

/** Which provider API a model is served through. */
enum class ModelApi {
    CHAT,
    IMAGES,
    EMBEDDINGS,
    SPEECH,
    VIDEOS,
}

/** A typed parameter a provider declares for a model (OpenRouter image schemas, etc.). */
sealed interface ParamSpec {
    val name: String

    data class Choice(override val name: String, val values: List<String>) : ParamSpec

    data class Range(override val name: String, val min: Double, val max: Double, val integer: Boolean) :
        ParamSpec

    data class Toggle(override val name: String) : ParamSpec

    /** Declared as supported but without a schema; UI offers a typed field from known defaults. */
    data class Free(override val name: String) : ParamSpec
}

data class ReasoningInfo(
    val supported: Boolean,
    val efforts: List<String> = emptyList(),
    val defaultEffort: String = "",
    val mandatory: Boolean = false,
    val supportsBudget: Boolean = false,
)

/** Prices are per token strings as published; null means the provider published nothing. */
data class Pricing(val prompt: Double?, val completion: Double?, val image: Double? = null, val request: Double? = null) {
    val known
        get() = prompt != null || completion != null || image != null || request != null

    fun perMillion(value: Double?) = value?.times(1_000_000)
}

data class ModelInfo(
    val id: String,
    val name: String,
    val description: String,
    val context: Int,
    val maxOutput: Int,
    val inputModalities: List<String>,
    val outputModalities: List<String>,
    val capabilities: Capabilities,
    val params: List<ParamSpec>,
    val reasoning: ReasoningInfo,
    val pricing: Pricing,
    val api: ModelApi,
    val userConfigured: Boolean,
    val raw: JSONObject,
    /** Where [inputModalities]/[outputModalities] came from: "provider", "hint" (FlaK's fallback list) or "none". */
    val modalitySource: String = "provider",
) {
    /** Dedicated video endpoint plus a usable duration are required by the current transport. */
    val executableVideo: Boolean get() = api == ModelApi.VIDEOS && capabilities.video &&
        !raw.optBoolean("offline", false) &&
        raw.optJSONArray("supported_durations")?.let { durations ->
            (0 until durations.length()).any { durations.optInt(it) > 0 }
        } == true

    val supportedVideoDurations: List<Int>
        get() = raw.optJSONArray("supported_durations")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optInt(i).takeIf { it > 0 } }
        }.orEmpty()

    val supportedVideoResolutions: List<String>
        get() = raw.optJSONArray("supported_resolutions")?.strings().orEmpty()

    val supportedVideoAspectRatios: List<String>
        get() = raw.optJSONArray("supported_aspect_ratios")?.strings().orEmpty()

    val videoModelType: String
        get() {
            raw.optString("video_model_type").trim().takeIf { it.isNotBlank() }?.let { return it }
            raw.optJSONObject("venice_constraints")?.optString("model_type")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            val hasFrame = raw.optJSONArray("supported_frame_images")?.let { a ->
                (0 until a.length()).any { a.optString(it) == "first_frame" }
            } == true
            val hasRefs = param("input_references") != null || raw.optBoolean("supported_input_references")
            return when {
                hasRefs -> "reference-to-video"
                hasFrame || ("image" in inputModalities && api == ModelApi.VIDEOS) -> "image-to-video"
                else -> "text-to-video"
            }
        }

    val supportsImageToVideo: Boolean
        get() = api == ModelApi.VIDEOS && (
            videoModelType.contains("image", ignoreCase = true) ||
                videoModelType.contains("reference", ignoreCase = true) ||
                raw.optJSONArray("supported_frame_images")?.let { a -> (0 until a.length()).any { a.optString(it) == "first_frame" } } == true ||
                raw.optBoolean("supported_input_references") ||
                param("input_references") != null ||
                "image" in inputModalities
            )

    val supportsVideoAudio: Boolean
        get() = raw.optBoolean("audio") || raw.optBoolean("audio_configurable")

    val contentPolicyStatus: ContentPolicyStatus
        get() = Uncensored.policyStatus(this)
    val vendor: String
        get() = id.substringBefore('/', "").ifBlank { name.substringBefore(':', "") }

    fun param(name: String) = params.find { it.name == name }

    fun supports(parameter: String) =
        capabilities.parameters.isEmpty() || parameter in capabilities.parameters

    /** True when the provider published a parameter list (otherwise capabilities are unknown). */
    val parametersKnown
        get() = capabilities.parameters.isNotEmpty()

    companion object {
        fun parse(raw: String, imageHint: Boolean = false): ModelInfo =
            parse(runCatching { JSONObject(raw) }.getOrDefault(JSONObject()), imageHint)

        fun parse(o: JSONObject, imageHint: Boolean = false): ModelInfo {
            val arch = o.optJSONObject("architecture")
            var input =
                arch?.optJSONArray("input_modalities")?.strings()
                    ?: o.optJSONArray("input_modalities")?.strings()
                    ?: o.optJSONObject("capabilities")?.optJSONArray("input_modalities")?.strings()
                    ?: modalityPart(arch?.optString("modality"), true)
            var output =
                arch?.optJSONArray("output_modalities")?.strings()
                    ?: o.optJSONArray("output_modalities")?.strings()
                    ?: o.optJSONObject("capabilities")?.optJSONArray("output_modalities")?.strings()
                    ?: modalityPart(arch?.optString("modality"), false)
            if (o.optJSONObject("capabilities")?.optBoolean("video_generation") == true && "video" !in output)
                output = output + "video"
            // Providers that publish no modalities (plain OpenAI-style /models): central fallback.
            if (o.optString("_api") == "videos") {
                input = input.ifEmpty { listOf("text") }
                output = output.ifEmpty { listOf("video") }
            }
            val published = input.isNotEmpty() || output.isNotEmpty()
            val hint = if (!published) CapabilityRegistry.hint(o.optString("id").ifBlank { o.optString("name") }) else null
            if (hint != null) {
                input = hint.input
                output = hint.output
            }
            val declaredApi = o.optString("_api")
            val api =
                when {
                    declaredApi == "images" -> ModelApi.IMAGES
                    declaredApi == "embeddings" -> ModelApi.EMBEDDINGS
                    declaredApi == "speech" -> ModelApi.SPEECH
                    declaredApi == "videos" -> ModelApi.VIDEOS
                    declaredApi == "chat" -> ModelApi.CHAT
                    o.optString("endpoints").contains("/images/") -> ModelApi.IMAGES
                    output == listOf("embeddings") || output.contains("embeddings") ->
                        ModelApi.EMBEDDINGS
                    imageHint && !output.contains("text") -> ModelApi.IMAGES
                    hint != null && output == listOf("image") -> ModelApi.IMAGES
                    else -> ModelApi.CHAT
                }
            val params = mutableListOf<ParamSpec>()
            val chatOnlyParams = setOf("frequency_penalty", "max_tokens", "max_completion_tokens", "temperature", "top_p", "top_k",
                "presence_penalty", "repetition_penalty", "stop", "logit_bias", "logprobs", "top_logprobs")
            val supportedParamRaw = o.opt("supported_parameters")
            val supportedSet =
                when (supportedParamRaw) {
                    is JSONArray -> {
                        val set = supportedParamRaw.strings().toSet()
                        if (api == ModelApi.IMAGES && set.isNotEmpty() && set.all { it in chatOnlyParams }) emptySet()
                        else set.also { s -> s.forEach { params += ParamSpec.Free(it) } }
                    }
                    is JSONObject ->
                        supportedParamRaw.keys().asSequence().toSet().also { keys ->
                            keys.forEach { key -> params += spec(key, supportedParamRaw.optJSONObject(key)) }
                        }
                    else -> emptySet()
                }.toMutableSet()
            val id = o.optString("id").ifBlank { o.optString("name").removePrefix("models/") }
            if (api == ModelApi.CHAT && output.contains("image") && supportedParamRaw !is JSONObject &&
                (id.startsWith("google/gemini", ignoreCase = true) || id.startsWith("google/nano-banana", ignoreCase = true))
            ) {
                if ("aspect_ratio" !in supportedSet) {
                    params += ParamSpec.Choice("aspect_ratio", listOf("1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9"))
                    supportedSet += "aspect_ratio"
                }
                if ("resolution" !in supportedSet && !id.contains("2.5-flash", ignoreCase = true) && !id.contains("lite", ignoreCase = true)) {
                    params += ParamSpec.Choice("resolution", listOf("1K", "2K", "4K"))
                    supportedSet += "resolution"
                }
            }
            val supported: Set<String> = supportedSet
            val reasoningObject = o.optJSONObject("reasoning")
            val reasoningSupported =
                "reasoning" in supported ||
                    "reasoning_effort" in supported ||
                    "include_reasoning" in supported ||
                    reasoningObject?.has("supported_efforts") == true ||
                    reasoningObject?.optBoolean("mandatory") == true
            val reasoning =
                ReasoningInfo(
                    reasoningSupported,
                    reasoningObject
                        ?.optJSONArray("supported_efforts")
                        ?.strings()
                        ?.filter { it.isNotBlank() }
                        ?: if (reasoningSupported) listOf("high", "medium", "low") else emptyList(),
                    reasoningObject?.optString("default_effort").orEmpty().takeIf { it != "null" }.orEmpty(),
                    reasoningObject?.optBoolean("mandatory") == true,
                    reasoningObject?.optBoolean("supports_max_tokens") == true,
                )
            val pricingObject = o.optJSONObject("pricing")
            fun price(key: String) =
                pricingObject?.optString(key)?.toDoubleOrNull()?.takeIf { it >= 0 }
            val imageOut = imageHint || output.contains("image") || api == ModelApi.IMAGES
            val refs = (params.find { it.name == "input_references" } as? ParamSpec.Range)
            val capabilities =
                Capabilities(
                    vision = input.contains("image"),
                    images = imageOut,
                    tools = "tools" in supported,
                    reasoning = reasoningSupported,
                    parameters = supported,
                    text = api == ModelApi.CHAT && (output.isEmpty() || output.contains("text")),
                    streaming = api != ModelApi.IMAGES || o.optBoolean("supports_streaming"),
                    imageEditing =
                        imageOut && (input.contains("image") || (refs != null && refs.max > 0)),
                    structuredOutput =
                        "structured_outputs" in supported || "response_format" in supported,
                    embeddings = api == ModelApi.EMBEDDINGS,
                    webSearch = "web_search_options" in supported,
                    files = input.contains("file"),
                    audio = input.contains("audio"),
                    videoInput = input.contains("video"),
                    video = output.contains("video"),
                )
            val idForReturn = id
            return ModelInfo(
                id = idForReturn,
                name = o.optString("name").ifBlank { o.optString("display_name", id) }.ifBlank { id },
                description = o.optString("description"),
                context =
                    o.optInt("context_length").takeIf { it > 0 }
                        ?: o.optJSONObject("top_provider")?.optInt("context_length")
                        ?: o.optInt("context_window"),
                maxOutput =
                    o.optJSONObject("top_provider")?.optInt("max_completion_tokens")?.takeIf { it > 0 }
                        ?: o.optInt("max_tokens").takeIf { it > 0 } ?: 0,
                inputModalities = input,
                outputModalities = output,
                capabilities = capabilities,
                params = params,
                reasoning = reasoning,
                pricing =
                    Pricing(price("prompt"), price("completion"), price("image"), price("request")),
                api = api,
                userConfigured = o.optBoolean("_userConfigured"),
                raw = o,
                modalitySource = if (published) "provider" else if (hint != null) "hint" else "none",
            )
        }

        private fun modalityPart(modality: String?, input: Boolean): List<String> {
            if (modality.isNullOrBlank() || !modality.contains("->")) return emptyList()
            val side = if (input) modality.substringBefore("->") else modality.substringAfter("->")
            return side.split('+').map { it.trim() }.filter { it.isNotBlank() }
        }

        private fun spec(name: String, schema: JSONObject?): ParamSpec =
            when (schema?.optString("type")) {
                "enum" ->
                    ParamSpec.Choice(
                        name,
                        schema.optJSONArray("values")?.let { arr ->
                            (0 until arr.length()).map { arr.get(it).toString() }
                        } ?: emptyList(),
                    )
                "range" -> {
                    val min = schema.optDouble("min", 0.0)
                    val max = schema.optDouble("max", min)
                    ParamSpec.Range(name, min, max, isWhole(min) && isWhole(max))
                }
                "boolean" -> ParamSpec.Toggle(name)
                else -> ParamSpec.Free(name)
            }

        private fun isWhole(v: Double) = v == Math.floor(v) && !v.isInfinite()
    }
}

/**
 * Central fallback for providers whose model list carries no modality metadata. Used only when the
 * provider published nothing; provider data always wins. Views never decide capabilities.
 * Image generation (output image) and vision (input image) are separate facts.
 */
object CapabilityRegistry {
    data class Hint(val input: List<String>, val output: List<String>)

    // A manually maintained fallback list, inherently incomplete against every model a provider
    // could ever list — real provider-published modalities always win and never go through this
    // (see the doc comment above). Names added as image-generation families were reported missing
    // from the "Зображення" tab despite being genuinely image-capable (section 43 audit).
    private val imageOnly =
        Regex(
            "(dall-e|gpt-image|imagen|flux|stable-diffusion|sdxl|sd3|midjourney|ideogram|recraft|seedream|playground-v|grok-2-image|" +
                "grok-imagine|kandinsky|photon|sana|hidream|kolors|cogview|hunyuan-dit|hunyuan-image|omnigen|aura-?flow|pixart|" +
                "qwen-image|titan-image|firefly|phoenix|lumina|wan2?\\.?\\d*-.*(image|t2i))"
        )
    private val imageEditable = Regex("(gpt-image|flux.*kontext|seedream|imagen-.*edit|qwen-image-edit|hidream-e|omnigen)")
    private val textAndImage = Regex("(gemini-[\\w.-]*image|nano-banana|janus|bagel|chameleon-.*(7|30|anole))")
    private val embeddings = Regex("(embed|text-embedding)")
    private val vision = Regex("(gpt-4o|gpt-4\\.1|gpt-4-turbo|gpt-5|^o1(?!-mini)|^o3|^o4|chatgpt-4o|claude-3|claude-(sonnet|opus|haiku)-[4-9]|claude-[4-9]|gemini|gemma-3|pixtral|llava|qwen[\\w.-]*vl|grok-(2-vision|4|vision)|llama-(3\\.2-(11|90)b-vision|4)|mistral-(medium|small)-3|minicpm-v|internvl|moondream)")

    fun hint(rawId: String): Hint? {
        val id = rawId.lowercase().substringAfterLast('/').removePrefix("models/")
        return when {
            textAndImage.containsMatchIn(id) -> Hint(listOf("text", "image"), listOf("text", "image"))
            imageOnly.containsMatchIn(id) -> Hint(if (imageEditable.containsMatchIn(id)) listOf("text", "image") else listOf("text"), listOf("image"))
            embeddings.containsMatchIn(id) -> Hint(listOf("text"), listOf("embeddings"))
            vision.containsMatchIn(id) -> Hint(listOf("text", "image"), listOf("text"))
            else -> null
        }
    }
}

/** Whether a model can do something. Unknown is not "unsupported": FlaK just has no reliable data. */
enum class Support(val label: String) {
    SUPPORTED("Підтримується"),
    UNSUPPORTED("Не підтримується"),
    UNKNOWN("Невідомо"),
}

enum class Capability(val label: String) {
    TEXT("Текст"),
    IMAGE_INPUT("Vision / вхідні зображення"),
    IMAGE_GENERATION("Генерація зображень"),
    IMAGE_EDITING("Редагування зображень"),
    FILES("Файли"),
    TOOLS("Інструменти (tools)"),
    REASONING("Міркування"),
    AUDIO_INPUT("Аудіо на вході"),
    AUDIO_OUTPUT("Аудіо на виході"),
    REALTIME_VOICE("Голос у реальному часі"),
    VIDEO_INPUT("Відео на вході"),
    VIDEO_GENERATION("Генерація відео"),
}

/**
 * Capability matrix from what the provider actually published. Audio input, audio output, realtime
 * voice, video input and video generation are separate facts and never inferred from each other.
 * A missing fact is [Support.UNKNOWN]; only a published list can make something unsupported.
 */
fun ModelInfo.capabilityMatrix(): Map<Capability, Support> {
    val modalities = modalitySource == "provider"
    val params = parametersKnown
    fun fromInput(value: String) = when { value in inputModalities -> Support.SUPPORTED; modalities -> Support.UNSUPPORTED; else -> Support.UNKNOWN }
    fun fromOutput(value: String) = when { value in outputModalities -> Support.SUPPORTED; modalities -> Support.UNSUPPORTED; else -> Support.UNKNOWN }
    val imageOut = capabilities.images || api == ModelApi.IMAGES
    val lowerId = id.lowercase()
    return linkedMapOf(
        Capability.TEXT to when { api == ModelApi.CHAT && (outputModalities.isEmpty() || "text" in outputModalities) -> Support.SUPPORTED; api != ModelApi.CHAT || modalities -> Support.UNSUPPORTED; else -> Support.UNKNOWN },
        Capability.IMAGE_INPUT to fromInput("image"),
        Capability.IMAGE_GENERATION to if (imageOut) Support.SUPPORTED else fromOutput("image"),
        Capability.IMAGE_EDITING to
            when {
                capabilities.imageEditing -> Support.SUPPORTED
                !imageOut && (modalities || api != ModelApi.CHAT) -> Support.UNSUPPORTED
                imageOut && modalities && "image" !in inputModalities && param("input_references") == null -> Support.UNSUPPORTED
                else -> Support.UNKNOWN
            },
        Capability.FILES to fromInput("file"),
        Capability.TOOLS to when { capabilities.tools -> Support.SUPPORTED; params -> Support.UNSUPPORTED; else -> Support.UNKNOWN },
        Capability.REASONING to when { reasoning.supported -> Support.SUPPORTED; params -> Support.UNSUPPORTED; else -> Support.UNKNOWN },
        Capability.AUDIO_INPUT to fromInput("audio"),
        Capability.AUDIO_OUTPUT to when {
            outputModalities.any { it == "audio" || it == "speech" } -> Support.SUPPORTED
            modalities -> Support.UNSUPPORTED
            else -> Support.UNKNOWN
        },
        // No provider list publishes realtime sessions; only realtime models name themselves so.
        Capability.REALTIME_VOICE to if (lowerId.contains("realtime")) Support.SUPPORTED else Support.UNKNOWN,
        Capability.VIDEO_INPUT to fromInput("video"),
        Capability.VIDEO_GENERATION to if (api == ModelApi.VIDEOS || "video" in outputModalities) Support.SUPPORTED else fromOutput("video"),
    )
}
