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
    /**
     * The scene now (CTX-05, the user, 2026-10-16: one state of «now», read by the chat and the photo): what the character wears,
     * what she is doing, who else is there — from the last line, the user's or hers, that set them. Replaced, never accumulated:
     * a new place clears what belonged to the old one.
     */
    val characterClothing: String = "",
    val characterActivity: String = "",
    val present: String = "",
    /** Whose line set the scene last: USER or CHARACTER; and which message. */
    val sceneSource: String = "",
    val sceneMessageId: String = "",
    /** Only on a reading ([afterPause]), never stored: the hours of the pause this world is from before. */
    val pausedHours: Int = 0,
) {
    val isEmpty: Boolean get() = userLocation.isBlank() && characterLocation.isBlank() && sharedLocation.isBlank() &&
        characterClothing.isBlank() && characterActivity.isBlank() && present.isBlank()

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
            if (characterClothing.isNotBlank()) put("characterClothing", characterClothing)
            if (characterActivity.isNotBlank()) put("characterActivity", characterActivity)
            if (present.isNotBlank()) put("present", present)
            if (sceneSource.isNotBlank()) put("sceneSource", sceneSource)
            if (sceneMessageId.isNotBlank()) put("sceneMessageId", sceneMessageId)
        }
        .toString()

    /** The facts in plain words for a model, with whose place each one is when the user said it. */
    /**
     * The world as it stands next to her photo delivered at [photoAt]: a scene the conversation set before that photo is older
     * than it, so its place, clothing, activity and company are not current (IMG-39). What the user said about places and whose
     * they are stays. One owner for every reader of «now» next to a photo — the scene brief and the turn decision (rc.43
     * backup: the decision was told the 11:03 «лежить, поки Макс маже крем» as the world after her 13:49 shower photo).
     */
    fun since(photoAt: Long): CharacterWorld =
        if (updated in 1 until photoAt) copy(characterLocation = "", characterClothing = "", characterActivity = "", present = "", sceneSource = "", sceneMessageId = "") else this

    /**
     * The world after a pause in this chat (CTX-10, the memory model of the character audit, 2026-10-17): when [HISTORY_GAP_MS] or
     * more passed since [lastMessageAt] and the scene was set before it, what she wore and did and who was there are not now —
     * the places stay, said as before the pause. One rule for every reader of «now»: the chat, the turn decision and the photo
     * brief. Before, a scene focus («догляд за попою і плани на посуд») travelled for 24 hours whatever the pause.
     */
    fun afterPause(lastMessageAt: Long, now: Long): CharacterWorld =
        if (lastMessageAt <= 0 || now - lastMessageAt < dev.flak.ai.domain.character.HISTORY_GAP_MS || updated !in 1..lastMessageAt) this
        else copy(characterClothing = "", characterActivity = "", present = "", pausedHours = ((now - lastMessageAt) / 3_600_000L).toInt())

    /**
     * The world after the user cleared the chat's context at [clearedAt] (CTX-14): a scene set before it is the old conversation's,
     * and the chat starts like a new one — as the scene focus did before `CharacterWorld` replaced it. Ksyusha, Pixel 10, 7.0.4:
     * cleared at 17:59 while the afternoon's scene had Max at work; at 18:08 she said «ти на роботі залипаєш» and then called the
     * scene they had just played «свої фантазії».
     */
    fun sinceClear(clearedAt: Long): CharacterWorld = if (updated in 1 until clearedAt) CharacterWorld() else this

    /** «Now» after the last clear, next to her photo delivered at [photoAt] and after a pause since [lastMessageAt]. */
    fun now(photoAt: Long, lastMessageAt: Long, now: Long, clearedAt: Long = 0): CharacterWorld = sinceClear(clearedAt).since(photoAt).afterPause(lastMessageAt, now)

    fun describe(characterName: String): String {
        fun place(location: String, owner: String) =
            if (location.isBlank()) "unknown" else location + ownerWords(owner, characterName).let { if (it.isBlank()) "" else " — $it" }
        return "user location=${place(userLocation, userPlaceOwner)}; character location=${place(characterLocation, characterPlaceOwner)}; " +
            "shared location=${place(sharedLocation, sharedPlaceOwner)}" +
            (if (characterClothing.isNotBlank()) "; ${characterName.ifBlank { "the Character" }} wears=$characterClothing" else "") +
            (if (characterActivity.isNotBlank()) "; ${characterName.ifBlank { "the Character" }} is doing=$characterActivity" else "") +
            (if (present.isNotBlank()) "; also there=$present" else "") +
            (if (sceneSource.isNotBlank()) "; last set by ${if (sceneSource == "USER") "the user" else characterName.ifBlank { "the Character" }}" else "") +
            (if (pausedHours > 0) "; set before a pause of about $pausedHours hours: where they were then, not what is happening now" else "")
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
            "CHARACTER" -> movedTo(location).copy(characterLocation = location, characterPlaceOwner = owner, sharedLocation = "", sharedPlaceOwner = "", sourceMessageId = messageId, sourceQuote = quote,
                sceneSource = "USER", sceneMessageId = messageId, updated = now)
            else -> movedTo(location).copy(userLocation = location, characterLocation = location, sharedLocation = location,
                userPlaceOwner = owner, characterPlaceOwner = owner, sharedPlaceOwner = owner, sourceMessageId = messageId, sourceQuote = quote,
                sceneSource = "USER", sceneMessageId = messageId, updated = now)
        }
    }

    /** Another place for the character: what she wore and did, and who was there, belonged to the old one. */
    private fun movedTo(location: String) =
        if (location.equals(characterLocation, ignoreCase = true)) this else copy(characterClothing = "", characterActivity = "", present = "")

    /**
     * The scene the exchange left them in (CTX-05), from the extraction's reading of the latest lines of either speaker. A new place
     * replaces the character's place and clears the clothing, action and company of the old one unless the same lines set them; an
     * unchanged place keeps what is not said again. Its owner stays only while the place is the same (whose place it is comes
     * from the user's words alone, applyUserDelta).
     */
    fun applyScene(scene: JSONObject?, sourceMessageId: String, speaker: String, at: Long): CharacterWorld {
        scene ?: return this
        fun v(k: String) = scene.optString(k).trim().take(160)
        val location = v("location"); val clothing = v("clothing"); val activity = v("activity"); val company = v("present")
        if (location.isBlank() && clothing.isBlank() && activity.isBlank() && company.isBlank()) return this
        if (at < updated) return this
        val moved = location.isNotBlank() && !location.equals(characterLocation, ignoreCase = true)
        return copy(
            characterLocation = location.ifBlank { characterLocation },
            characterPlaceOwner = if (moved) "" else characterPlaceOwner,
            sharedLocation = if (moved) "" else sharedLocation,
            sharedPlaceOwner = if (moved) "" else sharedPlaceOwner,
            characterClothing = clothing.ifBlank { if (moved) "" else characterClothing },
            characterActivity = activity.ifBlank { if (moved) "" else characterActivity },
            present = company.ifBlank { if (moved) "" else present },
            sceneSource = speaker, sceneMessageId = sourceMessageId, updated = at,
        )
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
                o.optString("sourceQuote"), o.optLong("updated"), o.optString("userPlaceOwner"), o.optString("characterPlaceOwner"), o.optString("sharedPlaceOwner"),
                o.optString("characterClothing"), o.optString("characterActivity"), o.optString("present"), o.optString("sceneSource"), o.optString("sceneMessageId"))
        }
    }
}
