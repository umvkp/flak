package dev.flak.ai.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * One chat's own settings. Every field is optional: null means "as in the global settings", so a
 * chat follows the global defaults until the user changes something in that chat, and a change in
 * one chat never touches another. [inheritsEverything] is the "Як у глобальних налаштуваннях" state.
 *
 * The text model is kept in [Conversation.modelOverride] (older field, same meaning).
 */
data class ChatConfig(
    /** Reasoning effort: "" = provider default, "none" = off, otherwise an effort level. */
    val reasoning: String? = null,
    val web: Boolean? = null,
    val temperature: Double? = null,
    /** Extra instructions for this chat only (added to the system context, never replacing owner instructions). */
    val system: String? = null,
    /** Prompt adaptation for image prompts: null/INHERIT_GLOBAL | OFF | SAFE | ENHANCED. */
    val adaptation: String? = null,
    /** Image generation fidelity: STRICT | BALANCED | CREATIVE. */
    val fidelity: String? = null,
    /** Image model for this chat ("providerId|modelId"). */
    val imageModel: String? = null,
    /** Video model for this chat ("providerId|modelId"). */
    val videoModel: String? = null,
    /** Research model for this chat ("providerId|modelId"). */
    val researchModel: String? = null,
    /** Null follows the global policy (or preserves a legacy explicit generator selection). */
    val imageRoutingMode: String? = null,
    /** Explicit image preset scope: INHERIT / SYSTEM / CUSTOM, encoded as structured JSON. */
    val imagePreset: String? = null,
    /** Sticky selection in this chat's Tools sheet. Null is an unmigrated/default selection. */
    val selectedImagePreset: String? = null,
    /** Tools (image generation, web, device actions…) offered to the model in this chat. */
    val tools: Boolean? = null,
    /** Use and update long-term memory (agents/characters) from this chat. */
    val memory: Boolean? = null,
    /** Character reference photos chosen for this chat's generations; null = the character's default set. */
    val references: List<String>? = null,
    /** «Аудіо»: speech (TTS) model for «Озвучити» in this chat ("providerId|modelId"); null = system TTS. */
    val speechModel: String? = null,
    /** Voice of [speechModel]. */
    val speechVoice: String? = null,
    /**
     * The user picks this chat's text model ([Conversation.modelOverride]); none is inherited from the
     * character, its project or the global default. Set on a character chat when it is created: a new
     * chat with Yulia opened on Ember-1 (her profile model) without the user choosing it.
     */
    val chooseModel: Boolean? = null,
) {
    /** «As in the global settings»: the chat's own choices; [chooseModel] is how the chat was made, not a setting. */
    val inheritsEverything get() = copy(chooseModel = null) == ChatConfig()

    fun toJson(): String =
        JSONObject()
            .apply {
                reasoning?.let { put("reasoning", it) }
                web?.let { put("web", it) }
                temperature?.let { put("temperature", it) }
                system?.let { put("system", it) }
                adaptation?.let { put("adaptation", it) }
                fidelity?.let { put("fidelity", it) }
                imageModel?.let { put("imageModel", it) }
                videoModel?.let { put("videoModel", it) }
                researchModel?.let { put("researchModel", it) }
                imageRoutingMode?.let { put("imageRoutingMode", it) }
                imagePreset?.let { put("imagePreset", it) }
                selectedImagePreset?.let { put("selectedImagePreset", it) }
                tools?.let { put("tools", it) }
                memory?.let { put("memory", it) }
                references?.let { put("references", JSONArray(it)) }
                speechModel?.let { put("speechModel", it) }
                speechVoice?.let { put("speechVoice", it) }
                chooseModel?.let { put("chooseModel", it) }
            }
            .toString()

    companion object {
        fun parse(json: String?): ChatConfig {
            val o = runCatching { JSONObject(json?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k) else null
            fun bool(k: String) = if (o.has(k) && !o.isNull(k)) o.optBoolean(k) else null
            return ChatConfig(
                reasoning = str("reasoning"),
                web = bool("web"),
                temperature = if (o.has("temperature") && !o.isNull("temperature")) o.optDouble("temperature").takeIf { !it.isNaN() } else null,
                system = str("system"),
                adaptation = str("adaptation"),
                fidelity = str("fidelity"),
                imageModel = str("imageModel")?.takeIf { it.isNotBlank() },
                videoModel = str("videoModel")?.takeIf { it.isNotBlank() },
                researchModel = str("researchModel")?.takeIf { it.isNotBlank() },
                imageRoutingMode = str("imageRoutingMode")?.takeIf { ImageRoutingMode.parse(it) != null },
                imagePreset = str("imagePreset"),
                selectedImagePreset = str("selectedImagePreset"),
                tools = bool("tools"),
                memory = bool("memory"),
                references = o.optJSONArray("references")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } },
                speechModel = str("speechModel")?.takeIf { it.isNotBlank() },
                speechVoice = str("speechVoice")?.takeIf { it.isNotBlank() },
                chooseModel = bool("chooseModel"),
            )
        }

        fun of(c: Conversation?) = parse(c?.chatConfig)
    }
}

val Conversation.config: ChatConfig get() = ChatConfig.parse(chatConfig)
