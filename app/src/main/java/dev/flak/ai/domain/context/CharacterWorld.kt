package dev.flak.ai.domain.context

import org.json.JSONObject

/**
 * Explicitly user-established physical world facts for one Character conversation: where each of them is and whose place it
 * is. The owner was never kept: «Ти вдома. Ти моя дівчина. Ми живемо вже разом.» became `characterLocation = "дома"`, and the
 * photo brief made it «own apartment» — hers — while the scene was at his (Pixel 10, 2026-10-14, IMG-09). The owner comes
 * only from the user's words; unsaid, it stays unknown.
 */
data class CharacterWorld(
    val userLocation: String = "",
    val characterLocation: String = "",
    val sharedLocation: String = "",
    val sourceMessageId: String = "",
    val sourceQuote: String = "",
    val updated: Long = 0,
    /** Whose place each location is: USER, CHARACTER, SHARED (both live there), OTHER, or "" when the user did not say. */
    val userPlaceOwner: String = "",
    val characterPlaceOwner: String = "",
    val sharedPlaceOwner: String = "",
) {
    val isEmpty: Boolean get() = userLocation.isBlank() && characterLocation.isBlank() && sharedLocation.isBlank()

    fun toJson(): String = JSONObject()
        .put("userLocation", userLocation)
        .put("characterLocation", characterLocation)
        .put("sharedLocation", sharedLocation)
        .put("sourceMessageId", sourceMessageId)
        .put("sourceQuote", sourceQuote)
        .put("updated", updated)
        .apply {
            if (userPlaceOwner.isNotBlank()) put("userPlaceOwner", userPlaceOwner)
            if (characterPlaceOwner.isNotBlank()) put("characterPlaceOwner", characterPlaceOwner)
            if (sharedPlaceOwner.isNotBlank()) put("sharedPlaceOwner", sharedPlaceOwner)
        }
        .toString()

    /** The facts in plain words for a model, with whose place each one is when the user said it. */
    fun describe(characterName: String): String {
        fun place(location: String, owner: String) =
            if (location.isBlank()) "unknown" else location + ownerWords(owner, characterName).let { if (it.isBlank()) "" else " — $it" }
        return "user location=${place(userLocation, userPlaceOwner)}; character location=${place(characterLocation, characterPlaceOwner)}; " +
            "shared location=${place(sharedLocation, sharedPlaceOwner)}"
    }

    /** An interpretation is accepted only when its evidence is literally present in THIS user turn. */
    fun applyUserDelta(delta: JSONObject?, userText: String, messageId: String, now: Long = System.currentTimeMillis()): CharacterWorld {
        delta ?: return this
        val quote = delta.optString("source_quote").trim()
        val location = delta.optString("location").trim().take(160)
        val subject = delta.optString("subject")
        if (quote.isBlank() || location.isBlank() || !userText.contains(quote, ignoreCase = true) || subject !in setOf("USER", "CHARACTER", "BOTH")) return this
        val owner = delta.optString("owner").uppercase().takeIf { it in OWNERS }.orEmpty()
        return when (subject) {
            "USER" -> copy(userLocation = location, userPlaceOwner = owner, sharedLocation = "", sharedPlaceOwner = "", sourceMessageId = messageId, sourceQuote = quote, updated = now)
            "CHARACTER" -> copy(characterLocation = location, characterPlaceOwner = owner, sharedLocation = "", sharedPlaceOwner = "", sourceMessageId = messageId, sourceQuote = quote, updated = now)
            else -> copy(userLocation = location, characterLocation = location, sharedLocation = location,
                userPlaceOwner = owner, characterPlaceOwner = owner, sharedPlaceOwner = owner, sourceMessageId = messageId, sourceQuote = quote, updated = now)
        }
    }

    companion object {
        val OWNERS = setOf("USER", "CHARACTER", "SHARED", "OTHER")

        fun ownerWords(owner: String, characterName: String): String = when (owner) {
            "USER" -> "the user's place"
            "CHARACTER" -> "${characterName.ifBlank { "the Character" }}'s own place"
            "SHARED" -> "a home the user and ${characterName.ifBlank { "the Character" }} share"
            "OTHER" -> "someone else's place"
            else -> ""
        }

        fun parse(raw: String?): CharacterWorld {
            val o = runCatching { JSONObject(raw?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            return CharacterWorld(o.optString("userLocation"), o.optString("characterLocation"), o.optString("sharedLocation"), o.optString("sourceMessageId"),
                o.optString("sourceQuote"), o.optLong("updated"), o.optString("userPlaceOwner"), o.optString("characterPlaceOwner"), o.optString("sharedPlaceOwner"))
        }
    }
}
