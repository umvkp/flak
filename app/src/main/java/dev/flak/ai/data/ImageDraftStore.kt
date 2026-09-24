package dev.flak.ai.data

import javax.inject.Inject
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

data class ImageDraft(
    val prompt: String = "",
    val parameters: String = "{}",
    val references: List<Pair<String, String>> = emptyList(),
) {
    fun encode(): String =
        JSONObject()
            .put("prompt", prompt)
            .put("parameters", parameters)
            .put(
                "references",
                JSONArray(
                    references.map { JSONObject().put("name", it.first).put("value", it.second) }
                ),
            )
            .toString()

    companion object {
        fun decode(raw: String?): ImageDraft {
            if (raw.isNullOrBlank()) return ImageDraft()
            val json = JSONObject(raw)
            val refs = json.optJSONArray("references") ?: JSONArray()
            return ImageDraft(
                json.optString("prompt"),
                json.optString("parameters", "{}"),
                (0 until refs.length()).map {
                    refs.getJSONObject(it).let { r -> r.getString("name") to r.getString("value") }
                },
            )
        }
    }
}

class ImageDraftStore @Inject constructor(private val preferences: Preferences) {
    val state = preferences.values.map { ImageDraft.decode(it["imageDraft"]) }

    suspend fun update(change: (ImageDraft) -> ImageDraft) {
        preferences.update("imageDraft") { change(ImageDraft.decode(it)).encode() }
    }
}
