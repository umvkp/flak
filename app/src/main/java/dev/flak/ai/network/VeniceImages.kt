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

    fun isEdit(raw: JSONObject): Boolean = raw.optString(TYPE_KEY) == "inpaint"

    /** One catalog entry of `?type=image` or `?type=inpaint` as FlaK reads models (`ModelInfo.parse`). */
    fun catalogEntry(o: JSONObject): JSONObject {
        val type = o.optString("type")
        val spec = o.optJSONObject("model_spec") ?: JSONObject()
        val constraints = spec.optJSONObject("constraints") ?: JSONObject()
        val edit = type == "inpaint"
        val params = JSONObject()
        constraints.optJSONArray("aspectRatios")?.takeIf { it.length() > 0 }?.let { params.put("aspect_ratio", JSONObject().put("type", "enum").put("values", it)) }
        constraints.optJSONArray("resolutions")?.takeIf { it.length() > 0 }?.let { params.put("resolution", JSONObject().put("type", "enum").put("values", it)) }
        if (edit) {
            val max = constraints.optInt("maxInputImages", if (constraints.optBoolean("combineImages", true)) 3 else 1)
            params.put("input_references", JSONObject().put("type", "range").put("min", 1).put("max", max))
        }
        params.put("safe_mode", JSONObject().put("type", "boolean"))
        return JSONObject()
            .put("id", o.optString("id"))
            .put("name", spec.optString("name").ifBlank { o.optString("id") })
            .put("description", spec.optString("description"))
            .put("_api", "images")
            .put(TYPE_KEY, type)
            .put("input_modalities", if (edit) JSONArray().put("text").put("image") else JSONArray().put("text"))
            .put("output_modalities", JSONArray().put("image"))
            .put("supported_parameters", params)
            .apply { constraints.optInt("promptCharacterLimit").takeIf { it > 0 }?.let { put("max_prompt_length", it) } }
    }

    /** `POST image/generate`: text → one picture, base64 in `images`. */
    fun generateBody(model: String, prompt: String, params: JSONObject): JSONObject {
        val body = JSONObject().put("model", model).put("prompt", prompt).put("format", "png").put("safe_mode", false)
        params.keys().forEach { key -> if (key in GENERATE_KEYS) body.put(key, params.get(key)) }
        return body
    }

    /** `POST image/multi-edit`: the references (data URLs) and the prompt → the picture itself, as bytes. */
    fun editBody(model: String, prompt: String, references: List<String>, params: JSONObject): JSONObject {
        val body = JSONObject().put("modelId", model).put("prompt", prompt).put("images", JSONArray(references))
            .put("output_format", "png").put("safe_mode", false)
        params.keys().forEach { key -> if (key in EDIT_KEYS) body.put(key, params.get(key)) }
        return body
    }

    /** The pictures of an `image/generate` answer as (mime, data URL). */
    fun generated(result: JSONObject, format: String): List<Pair<String, String>> {
        val mime = "image/" + format.ifBlank { "png" }.replace("jpg", "jpeg")
        val images = result.optJSONArray("images") ?: return emptyList()
        return (0 until images.length()).map { images.optString(it) }.filter { it.isNotBlank() }
            .map { b64 -> if (b64.startsWith("data:")) b64.substringAfter("data:").substringBefore(';') to b64 else mime to "data:$mime;base64,$b64" }
    }

    // Only fields the endpoints accept: both reject unknown ones.
    private val GENERATE_KEYS = setOf("width", "height", "aspect_ratio", "resolution", "safe_mode", "format", "hide_watermark",
        "negative_prompt", "cfg_scale", "seed", "style_preset", "variants", "quality", "steps", "enhance_prompt", "lora_strength")
    private val EDIT_KEYS = setOf("aspect_ratio", "resolution", "quality", "output_format", "safe_mode", "enhance_prompt")
}
