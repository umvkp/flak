package dev.flak.ai.network

import org.json.JSONArray
import org.json.JSONObject

/**
 * Venice's own image API (docs.venice.ai), next to its OpenAI-compatible chat. The user asked for it on 2026-10-19: Seedream's
 * moderation refused much of what they asked their characters for, and their Venice key was already in FlaK.
 *
 * - Its `/models` lists text models only; image models are `?type=image` (text → image, `POST image/generate`) and edit models
 *   `?type=inpaint` (images + text → image, `POST image/multi-edit`, 1…`maxInputImages` pictures). A character photo with a face
 *   reference needs an edit model; a generation model takes no reference and FlaK says so before any request.
 * - `safe_mode` defaults to true and blurs adult pictures; FlaK sends false unless the user's own parameters set it (no local
 *   censorship, docs/CONTENT_POLICY.md). FlaK's child-safety guard runs before any image request, as for every provider.
 * - The OpenAI-compatible `/images/generations` takes 1 500 characters of prompt; the native endpoint takes the model's own limit,
 *   published as `promptCharacterLimit`, which FlaK's prompt budget reads as `max_prompt_length`.
 */
object VeniceImages {
    const val TYPE_KEY = "venice_type"
    const val GENERATE = "image/generate"
    const val MULTI_EDIT = "image/multi-edit"

    fun isVenice(baseUrl: String): Boolean =
        runCatching { java.net.URI(baseUrl.trim()).host.orEmpty() }.getOrDefault("").let { it == "api.venice.ai" || it.endsWith(".venice.ai") }

    fun isEdit(raw: JSONObject): Boolean =
        raw.optString(TYPE_KEY) == "inpaint" || raw.optJSONObject(VeniceCatalog.BLOCK)?.optString("type") == "inpaint"

    /** VEN-08: the model has a prompt-optimization thinking step Venice lets a request skip. */
    fun optimizesPrompt(raw: JSONObject): Boolean = raw.optJSONObject(VeniceCatalog.BLOCK)?.optBoolean("optimizerThinking") == true

    /** Where the model's own `constraints` are kept on its entry: the request is built from them alone. */
    const val CONSTRAINTS = "venice_constraints"

    /**
     * One catalog entry of an image (`image/generate`) or edit (`image/multi-edit`) model as FlaK reads models (`ModelInfo.parse`). The
     * parameters it declares are the ones its `constraints` publish (VEN-03): an aspect-ratio model takes `aspect_ratio` (and a
     * `resolution` tier when it lists them), never `width`/`height` — the Qwen family answers 400 to them; a pixel model takes
     * `width`/`height` in its divisor, never an aspect ratio. Quality, steps, a transparent background and style references only
     * when the model lists them; `safe_mode` is the user's own choice for every model.
     */
    fun catalogEntry(o: JSONObject): JSONObject {
        val type = o.optString("type")
        val spec = o.optJSONObject("model_spec") ?: JSONObject()
        val constraints = spec.optJSONObject("constraints") ?: JSONObject()
        val edit = type == "inpaint"
        val params = JSONObject()
        fun enum(name: String, values: JSONArray?) = values?.takeIf { it.length() > 0 }?.let { params.put(name, JSONObject().put("type", "enum").put("values", it)) }
        fun range(name: String, min: Number, max: Number) = params.put(name, JSONObject().put("type", "range").put("min", min).put("max", max))
        fun toggle(name: String) = params.put(name, JSONObject().put("type", "boolean"))
        val ratios = constraints.optJSONArray("aspectRatios")?.takeIf { it.length() > 0 }
        enum("aspect_ratio", ratios)
        enum("resolution", constraints.optJSONArray("resolutions"))
        enum("quality", constraints.optJSONArray("qualities"))
        if (constraints.optBoolean("supportsTransparentBackground")) toggle("transparent_background")
        toggle("safe_mode")
        val optimizes = spec.optBoolean("supportsOptimizePromptThinking") || constraints.optBoolean("supportsOptimizePromptThinking")
        if (edit) {
            val max = constraints.optInt("maxInputImages", if (constraints.optBoolean("combineImages", true)) 3 else 1)
            range("input_references", 1, max)
            enum("output_format", JSONArray().put("png").put("webp").put("jpeg"))
            toggle("enhance_prompt")
            if (optimizes) toggle("disable_prompt_optimization_thinking")
        } else {
            if (ratios == null) { range("width", 256, MAX_SIDE); range("height", 256, MAX_SIDE) }
            constraints.optJSONObject("steps")?.optInt("max")?.takeIf { it > 1 }?.let { range("steps", 1, it); range("cfg_scale", 1, 20) }
            enum("format", JSONArray().put("png").put("webp").put("jpeg"))
            range("variants", 1, 4)
            range("seed", -999_999_999, 999_999_999)
            params.put("negative_prompt", JSONObject().put("type", "string"))
            params.put("style_preset", JSONObject().put("type", "string"))
            toggle("enhance_prompt")
            toggle("hide_watermark")
            if (optimizes) toggle("disable_prompt_optimization_thinking")
            val styles = constraints.optInt("maxStyleReferences")
            if (styles > 0 || spec.optBoolean("supportsStyleReferences")) range("style_references", 1, styles.coerceAtLeast(1))
        }
        return JSONObject()
            .put("id", o.optString("id"))
            .put("name", spec.optString("name").ifBlank { o.optString("id") })
            .put("description", spec.optString("description"))
            .put("_api", "images")
            .put(TYPE_KEY, type)
            .put(CONSTRAINTS, constraints)
            .put("input_modalities", if (edit) JSONArray().put("text").put("image") else JSONArray().put("text"))
            .put("output_modalities", JSONArray().put("image"))
            .put("supported_parameters", params)
            .apply { constraints.optInt("promptCharacterLimit").takeIf { it > 0 }?.let { put("max_prompt_length", it) } }
    }

    /**
     * `POST image/generate` for [raw] (the model's catalog entry): text → pictures, base64 in `images`. Only what the model declares
     * is sent (VEN-03): an asked aspect ratio or size the model does not take is turned into its own form — the nearest ratio it
     * lists, or a width and height in its divisor — never sent as it came; steps stay within its maximum; a transparent background only
     * when it supports one, in PNG or WebP. `safe_mode` is false unless the user's own parameters set it (no local censorship).
     */
    fun generateBody(raw: JSONObject, model: String, prompt: String, params: JSONObject): JSONObject {
        val declared = raw.optJSONObject("supported_parameters")?.keys()?.asSequence()?.toSet().orEmpty()
        val constraints = raw.optJSONObject(CONSTRAINTS) ?: JSONObject()
        val body = JSONObject().put("model", model).put("prompt", prompt).put("format", "png").put("safe_mode", false)
        params.keys().forEach { key -> if (key in GENERATE_KEYS && key in declared) body.put(key, params.get(key)) }
        val asked = params.optString("aspect_ratio").ifBlank { null } ?: params.optString("size").ifBlank { null }?.let(::ratioOfSize)
        // The model's own ratio list; an entry saved before 8.6.15 or added by hand has no constraints but declares its ratios.
        val listed = constraints.optJSONArray("aspectRatios")
            ?: raw.optJSONObject("supported_parameters")?.optJSONObject("aspect_ratio")?.optJSONArray("values")
        val ratios = listed?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        if (ratios.isNotEmpty()) {
            body.remove("width"); body.remove("height")
            if (asked != null) nearest(asked, ratios)?.let { body.put("aspect_ratio", it) } else body.remove("aspect_ratio")
        } else if (asked != null && !(body.has("width") && body.has("height"))) {
            val (w, h) = sides(asked, constraints.optInt("widthHeightDivisor", 8).coerceAtLeast(1))
            body.put("width", w).put("height", h)
        }
        constraints.optJSONObject("steps")?.optInt("max")?.takeIf { it > 0 }?.let { max -> if (body.has("steps")) body.put("steps", body.optInt("steps").coerceIn(1, max)) }
        if (body.optBoolean("transparent_background")) {
            if (!constraints.optBoolean("supportsTransparentBackground")) body.remove("transparent_background")
            else if (body.optString("format") == "jpeg") body.put("format", "png")
        }
        // Several pictures come only in JSON (`return_binary` false, Venice's default).
        if (body.has("variants")) body.put("variants", body.optInt("variants", 1).coerceIn(1, 4))
        return body
    }

    /** «1024x1536» → «2:3»; null when it is no size. */
    internal fun ratioOfSize(size: String): String? {
        val (w, h) = size.lowercase().split('x', '×').mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size == 2 } ?: return null
        if (w <= 0 || h <= 0) return null
        tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        val g = gcd(w, h)
        return "${w / g}:${h / g}"
    }

    private fun value(ratio: String): Double? = ratio.split(':').mapNotNull { it.trim().toDoubleOrNull() }.takeIf { it.size == 2 && it[1] > 0 }?.let { it[0] / it[1] }

    /** The ratio the model lists closest to [asked] (by the logarithm of width / height); «auto» counts only when asked. */
    internal fun nearest(asked: String, listed: List<String>): String? {
        if (asked in listed) return asked
        val want = value(asked) ?: return null
        return listed.filter { value(it) != null }.minByOrNull { kotlin.math.abs(kotlin.math.ln(value(it)!! / want)) }
    }

    /** Width and height for a pixel model: largest [ratio] dimensions divisible by [divisor] within [MAX_SIDE]. */
    internal fun sides(ratio: String, divisor: Int): Pair<Int, Int> {
        val r = (value(ratio) ?: 1.0).coerceAtLeast(0.1)
        val rawW = if (r >= 1.0) MAX_SIDE.toDouble() else MAX_SIDE * r
        val rawH = if (r >= 1.0) MAX_SIDE / r else MAX_SIDE.toDouble()
        fun fit(v: Double) = ((v / divisor).toInt() * divisor).coerceIn(divisor, MAX_SIDE)
        return fit(rawW) to fit(rawH)
    }

    const val MAX_SIDE = 1280

    /**
     * `POST image/multi-edit`: the references (data URLs) and the prompt → the picture itself, as bytes. VEN-08: a model whose
     * catalog says it optimizes the prompt with a thinking step ([optimizesPrompt]) is asked to skip it — FlaK's prompt is the
     * photo as written (the frozen pipeline), and Venice's rewrite is never shown to the user. `enhance_prompt` stays the user's.
     */
    fun editBody(model: String, prompt: String, references: List<String>, params: JSONObject, optimizer: Boolean = false, raw: JSONObject? = null): JSONObject {
        val declared = raw?.optJSONObject("supported_parameters")?.keys()?.asSequence()?.toSet().orEmpty()
        val body = JSONObject().put("modelId", model).put("prompt", prompt).put("images", JSONArray(references))
            .put("output_format", "png").put("safe_mode", false)
        if (optimizer) body.put("disable_prompt_optimization_thinking", true)
        params.keys().forEach { key ->
            if (key in EDIT_KEYS && (declared.isEmpty() || key in declared)) body.put(key, params.get(key))
        }
        return body
    }

    /**
     * The pictures of an `image/generate` or async status answer as (mime, data URL or https URL), each typed by its own bytes (VEN-03):
     * a picture whose bytes are no image FlaK knows, or larger than [MAX_PICTURE_BYTES], is left out. Fewer pictures than asked (Venice drops
     * variants its policy refuses: `content_policy_violation_count`) is a partial answer; what came is kept. Always prefers full/original
     * image fields over preview/thumbnail fields.
     */
    fun generated(result: JSONObject, format: String): List<Pair<String, String>> {
        val asked = "image/" + format.ifBlank { "png" }.replace("jpg", "jpeg")
        fun extractUrlOrBase64(obj: JSONObject): String {
            for (k in listOf("b64_json", "base64", "image_base64")) {
                obj.optString(k).trim().takeIf { it.isNotBlank() }?.let { return it }
            }
            for (k in listOf("original_url", "full_url", "high_res_url", "raw_url")) {
                obj.optString(k).trim().takeIf { it.isNotBlank() }?.let { return it }
            }
            obj.optJSONObject("original")?.optString("url")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            obj.optJSONObject("image_url")?.optString("url")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            obj.optString("image_url").trim().takeIf { it.startsWith("https://") || it.startsWith("data:") }?.let { return it }
            return obj.optString("url").trim()
        }
        val items = mutableListOf<String>()
        val array = result.optJSONArray("images")
            ?: result.optJSONArray("output")
            ?: result.optJSONObject("result")?.optJSONArray("images")
            ?: result.optJSONObject("result")?.optJSONArray("output")
        if (array != null) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i)
                val rawItem = if (obj != null) extractUrlOrBase64(obj) else array.optString(i)
                rawItem.trim().takeIf { it.isNotBlank() }?.let { items.add(it) }
            }
        } else {
            val single = extractUrlOrBase64(result)
                .ifBlank { result.optString("image").trim() }
                .ifBlank { result.optJSONObject("result")?.let(::extractUrlOrBase64).orEmpty() }
            if (single.isNotBlank()) items.add(single)
        }
        return items.mapNotNull { item ->
            if (item.startsWith("https://")) return@mapNotNull asked to item
            val rawB64 = (if (item.startsWith("data:")) item.substringAfter(',') else item).replace("\r", "").replace("\n", "")
            val b64 = if ('-' in rawB64 || '_' in rawB64) rawB64.replace('-', '+').replace('_', '/') else rawB64
            val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(b64) }.getOrNull() ?: return@mapNotNull null
            picture(bytes, asked)?.let { mime -> mime to "data:$mime;base64,$b64" }
        }
    }

    /** The picture's real type by its first bytes, null when it is none or too large. */
    fun picture(bytes: ByteArray, asked: String = "image/png"): String? {
        if (bytes.isEmpty() || bytes.size > MAX_PICTURE_BYTES) return null
        fun at(i: Int, vararg b: Int) = bytes.size >= i + b.size && b.indices.all { bytes[i + it] == b[it].toByte() }
        return when {
            at(0, 0x89, 'P'.code, 'N'.code, 'G'.code) -> "image/png"
            at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
            at(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) && at(8, 'W'.code, 'E'.code, 'B'.code, 'P'.code) -> "image/webp"
            else -> null
        }
    }

    /** Venice's own limit for an upload is 8 MB; a 4K PNG answer stays well under this. */
    const val MAX_PICTURE_BYTES = 40 * 1024 * 1024

    // Only fields the endpoints accept: both reject unknown ones.
    private val GENERATE_KEYS = setOf("width", "height", "aspect_ratio", "resolution", "safe_mode", "format", "hide_watermark",
        "negative_prompt", "cfg_scale", "seed", "style_preset", "variants", "quality", "steps", "enhance_prompt", "lora_strength",
        "transparent_background", "style_references", "disable_prompt_optimization_thinking")
    private val EDIT_KEYS = setOf("aspect_ratio", "resolution", "quality", "output_format", "safe_mode", "enhance_prompt", "disable_prompt_optimization_thinking")
}
