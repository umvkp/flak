package dev.flak.ai.network

import org.json.JSONArray
import org.json.JSONObject

/**
 * Dedicated adapter for Venice AI's video API (`docs.venice.ai`):
 * 1. `POST video/quote` — price estimate before queueing
 * 2. `POST video/queue` — create async job (`queue_id`)
 * 3. `POST video/retrieve` — poll job status or download completed `video/mp4` payload
 * 4. `POST video/complete` — acknowledge cleanup only AFTER local MP4 verification & storage
 */
object VeniceVideos {
    const val QUOTE = "video/quote"
    const val QUEUE = "video/queue"
    const val RETRIEVE = "video/retrieve"
    const val COMPLETE = "video/complete"
    const val CONSTRAINTS = "venice_constraints"
    const val DURATIONS_RAW = "venice_durations"
    const val TYPE_KEY = "venice_type"

    private val IMAGE_TO_VIDEO_TYPES = setOf("image-to-video", "image_to_video", "i2v", "first-last-frame", "first_frame")
    private val REF_TO_VIDEO_TYPES = setOf("reference-to-video", "reference_to_video", "r2v", "multi-reference", "subject-reference")

    /** Parse a Venice `type == "video"` model object from `GET /models?type=all` or `?type=video` into FlaK's catalog shape. */
    fun catalogEntry(o: JSONObject, spec: JSONObject = o.optJSONObject("model_spec") ?: JSONObject()): JSONObject {
        val id = o.optString("id")
        val constraints = spec.optJSONObject("constraints") ?: JSONObject()
        val rawModelType = constraints.optString("model_type").trim().lowercase()
        val inferredType = when {
            rawModelType.isNotBlank() -> rawModelType
            constraints.optBoolean("reference_images") || id.contains("reference-to-video", ignoreCase = true) -> "reference-to-video"
            constraints.optBoolean("image_input") || constraints.optBoolean("first_frame") ||
                id.contains("image-to-video", ignoreCase = true) -> "image-to-video"
            else -> "text-to-video"
        }
        val isRefToVideo = inferredType in REF_TO_VIDEO_TYPES || inferredType.contains("reference")
        val isImageToVideo = !isRefToVideo && (inferredType in IMAGE_TO_VIDEO_TYPES || inferredType.contains("image"))

        val rawDurations = constraints.optJSONArray("durations") ?: JSONArray()
        val intDurations = JSONArray()
        val rawDurStrings = JSONArray()
        for (i in 0 until rawDurations.length()) {
            val raw = rawDurations.opt(i)?.toString()?.trim().orEmpty()
            val sec = raw.removeSuffix("s").removeSuffix("S").trim().toIntOrNull()
            if (sec != null && sec > 0) {
                intDurations.put(sec)
                rawDurStrings.put(raw)
            }
        }
        val resolutions = constraints.optJSONArray("resolutions") ?: JSONArray()
        val ratios = constraints.optJSONArray("aspect_ratios")?.takeIf { it.length() > 0 }
            ?: constraints.optJSONArray("aspectRatios") ?: JSONArray()

        val inputModalities = JSONArray().put("text").apply {
            if (isImageToVideo || isRefToVideo || constraints.optBoolean("image_input")) put("image")
            if (constraints.optBoolean("audio_input")) put("audio")
            if (constraints.optBoolean("video_input")) put("video")
        }
        val outputModalities = JSONArray().put("video")

        val params = JSONObject()
        if (intDurations.length() > 0) params.put("duration", JSONObject().put("type", "enum").put("values", rawDurStrings))
        if (resolutions.length() > 0) params.put("resolution", JSONObject().put("type", "enum").put("values", resolutions))
        if (ratios.length() > 0) params.put("aspect_ratio", JSONObject().put("type", "enum").put("values", ratios))
        if (constraints.optBoolean("audio_configurable")) params.put("audio", JSONObject().put("type", "boolean"))

        val maxRefs = constraints.optInt("max_images", constraints.optInt("maxInputImages", 0)).takeIf { it > 0 }
            ?: if (isRefToVideo) 4 else if (isImageToVideo) 1 else 0

        return JSONObject()
            .put("id", id)
            .put("name", spec.optString("name").ifBlank { id })
            .put("description", spec.optString("description"))
            .put("_api", "videos")
            .put(TYPE_KEY, "video")
            .put("video_model_type", inferredType)
            .put(CONSTRAINTS, constraints)
            .put(DURATIONS_RAW, rawDurStrings)
            .put("supported_durations", intDurations)
            .put("supported_resolutions", resolutions)
            .put("supported_aspect_ratios", ratios)
            .put("audio", constraints.optBoolean("audio"))
            .put("audio_configurable", constraints.optBoolean("audio_configurable"))
            .put("video_input", constraints.optBoolean("video_input"))
            .put("offline", spec.optBoolean("offline"))
            .put("architecture", JSONObject().put("input_modalities", inputModalities).put("output_modalities", outputModalities))
            .put("input_modalities", inputModalities)
            .put("output_modalities", outputModalities)
            .put("supported_parameters", params)
            .apply {
                if (isImageToVideo) {
                    put("supported_frame_images", JSONArray().put("first_frame"))
                }
                if (isRefToVideo) {
                    put("supported_input_references", true)
                }
                if (maxRefs > 0) {
                    put("max_references", maxRefs)
                }
            }
    }

    /** Venice expects durations formatted matching its constraints (`"5s"` when listed as `"5s"`, else integer seconds). */
    fun formatDuration(seconds: Int, modelRaw: JSONObject?): Any {
        val rawArr = modelRaw?.optJSONArray(DURATIONS_RAW)
            ?: modelRaw?.optJSONObject(CONSTRAINTS)?.optJSONArray("durations")
            ?: modelRaw?.optJSONObject(VeniceCatalog.BLOCK)?.optJSONArray("durations")
        val targetWithS = "${seconds}s"
        if (rawArr != null) {
            for (i in 0 until rawArr.length()) {
                val item = rawArr.opt(i)?.toString()?.trim().orEmpty()
                if (item.equals(targetWithS, ignoreCase = true)) return item
                if (item == seconds.toString()) return seconds
            }
            if ((0 until rawArr.length()).any { rawArr.opt(it)?.toString()?.trim()?.endsWith("s", true) == true }) {
                return targetWithS
            }
        }
        return targetWithS
    }

    /** Extract normalized first-frame or reference data URLs from FlaK's prepared body. */
    private fun extractImageUrls(prepared: JSONObject): List<String> {
        val urls = mutableListOf<String>()
        prepared.optString("image_url").trim().takeIf { it.isNotBlank() }?.let { urls += it }
        prepared.optJSONArray("frame_images")?.let { frames ->
            for (i in 0 until frames.length()) {
                val item = frames.optJSONObject(i) ?: continue
                val url = item.optJSONObject("image_url")?.optString("url") ?: item.optString("url")
                if (url.isNotBlank()) urls += url
            }
        }
        prepared.optJSONArray("input_references")?.let { refs ->
            for (i in 0 until refs.length()) {
                val item = refs.optJSONObject(i) ?: continue
                val url = item.optJSONObject("image_url")?.optString("url") ?: item.optString("url")
                if (url.isNotBlank()) urls += url
            }
        }
        prepared.optJSONArray("reference_images")?.let { refs ->
            for (i in 0 until refs.length()) {
                val raw = refs.opt(i)
                when (raw) {
                    is String -> if (raw.isNotBlank()) urls += raw
                    is JSONObject -> (raw.optJSONObject("image_url")?.optString("url") ?: raw.optString("url"))
                        .takeIf { it.isNotBlank() }?.let { urls += it }
                }
            }
        }
        return urls.distinct()
    }

    /** `POST video/quote`: asks Venice for the exact price of this request before queueing. */
    fun quoteBody(model: String, prepared: JSONObject, modelRaw: JSONObject? = null): JSONObject {
        val body = JSONObject().put("model", model)
        val dur = prepared.optInt("duration", 0)
        if (dur > 0) body.put("duration", formatDuration(dur, modelRaw))
        else prepared.optString("duration").trim().takeIf { it.isNotBlank() }?.let { body.put("duration", it) }
        prepared.optString("aspect_ratio").trim().takeIf { it.isNotBlank() }?.let { body.put("aspect_ratio", it) }
        prepared.optString("resolution").trim().takeIf { it.isNotBlank() }?.let { body.put("resolution", it) }
        if (prepared.has("audio")) body.put("audio", prepared.optBoolean("audio"))
        return body
    }

    /**
     * `POST video/queue`: sends Venice's exact queue contract. Never includes image-only `safe_mode`
     * or OpenRouter-specific wrappers.
     */
    fun queueBody(model: String, prepared: JSONObject, modelRaw: JSONObject? = null): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("prompt", prepared.optString("prompt"))
        val dur = prepared.optInt("duration", 0)
        if (dur > 0) body.put("duration", formatDuration(dur, modelRaw))
        else prepared.optString("duration").trim().takeIf { it.isNotBlank() }?.let { body.put("duration", it) }
        prepared.optString("aspect_ratio").trim().takeIf { it.isNotBlank() }?.let { body.put("aspect_ratio", it) }
        prepared.optString("resolution").trim().takeIf { it.isNotBlank() }?.let { body.put("resolution", it) }
        if (prepared.has("audio")) body.put("audio", prepared.optBoolean("audio"))
        prepared.optString("negative_prompt").trim().takeIf { it.isNotBlank() }?.let { body.put("negative_prompt", it) }

        val urls = extractImageUrls(prepared)
        if (urls.isNotEmpty()) {
            val isRefToVideo = modelRaw?.optBoolean("supported_input_references") == true ||
                modelRaw?.optString("video_model_type") in REF_TO_VIDEO_TYPES
            if (isRefToVideo) {
                body.put("reference_images", JSONArray(urls))
            } else {
                body.put("image_url", urls.first())
            }
        }
        return body
    }

    /** `POST video/retrieve`: poll status or receive raw MP4 bytes while retaining remote artifact until `/video/complete`. */
    fun retrieveBody(model: String, queueId: String, deleteOnCompletion: Boolean = false): JSONObject =
        JSONObject()
            .put("model", model)
            .put("queue_id", queueId)
            .put("delete_media_on_completion", deleteOnCompletion)

    /** `POST video/complete`: marks job as retrieved so Venice may clean up its temporary storage. */
    fun completeBody(model: String, queueId: String): JSONObject =
        JSONObject()
            .put("model", model)
            .put("queue_id", queueId)

    /** True if bytes begin with an ISO Base Media (`ftyp`) header typical of MP4 files. */
    fun isMp4Bytes(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
}
