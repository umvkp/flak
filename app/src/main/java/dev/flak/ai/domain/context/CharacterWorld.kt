package dev.flak.ai.domain.context

import org.json.JSONObject

/** Explicitly user-established physical world facts for one Character conversation. */
data class CharacterWorld(
    val userLocation: String = "",
    val characterLocation: String = "",
    val sharedLocation: String = "",
    val sourceMessageId: String = "",
    val sourceQuote: String = "",
    val updated: Long = 0,
) {
    val isEmpty: Boolean get() = userLocation.isBlank() && characterLocation.isBlank() && sharedLocation.isBlank()

    fun toJson(): String = JSONObject()
        .put("userLocation", userLocation)
        .put("characterLocation", characterLocation)
        .put("sharedLocation", sharedLocation)
        .put("sourceMessageId", sourceMessageId)
        .put("sourceQuote", sourceQuote)
        .put("updated", updated)
        .toString()

    /** An interpretation is accepted only when its evidence is literally present in THIS user turn. */
    fun applyUserDelta(delta: JSONObject?, userText: String, messageId: String, now: Long = System.currentTimeMillis()): CharacterWorld {
        delta ?: return this
        val quote = delta.optString("source_quote").trim()
        val location = delta.optString("location").trim().take(160)
        val subject = delta.optString("subject")
        if (quote.isBlank() || location.isBlank() || !userText.contains(quote, ignoreCase = true) || subject !in setOf("USER", "CHARACTER", "BOTH")) return this
        return when (subject) {
            "USER" -> copy(userLocation = location, sharedLocation = "", sourceMessageId = messageId, sourceQuote = quote, updated = now)
            "CHARACTER" -> copy(characterLocation = location, sharedLocation = "", sourceMessageId = messageId, sourceQuote = quote, updated = now)
            else -> copy(userLocation = location, characterLocation = location, sharedLocation = location, sourceMessageId = messageId, sourceQuote = quote, updated = now)
        }
    }

    companion object {
        fun parse(raw: String?): CharacterWorld {
            val o = runCatching { JSONObject(raw?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            return CharacterWorld(o.optString("userLocation"), o.optString("characterLocation"), o.optString("sharedLocation"), o.optString("sourceMessageId"), o.optString("sourceQuote"), o.optLong("updated"))
        }
    }
}
