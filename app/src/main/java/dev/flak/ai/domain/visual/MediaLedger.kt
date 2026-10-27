package dev.flak.ai.domain.visual

import dev.flak.ai.data.Message
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.HiddenBlocks
import org.json.JSONArray
import org.json.JSONObject

/**
 * The one open media item of a character chat, read from the conversation's own rows (docs/CHARACTER_ENGINE.md § 4.1).
 *
 * Nothing here is stored: an offer, a refused or failed photo is what the rows say. A separate copy of it
 * (`VisualState.pendingProposal`, three kinds of JSON) went out of step with the rows on clear, delete, retry and branch,
 * and a stored «blocked proposal» invited the decision to replay a request the provider had just refused
 * (Seedream 4.5, Pixel 10, 2026-10-14: «Ксюш» → the same refused request, stopped by IMG-05).
 */
sealed interface MediaItem {
    /** SHOW: she offers to show something without naming a photo or a video; the decision reads what she means (IMG-53). */
    enum class Kind { PHOTO, VIDEO, SHOW }

    /** The character's latest completed line offers a photo or a video; only the next turn can take it. */
    data class Offered(val kind: Kind, val line: Message, val scene: String) : MediaItem

    /** The latest media event is an attempt that did not deliver. [latest]: nothing was said after it. */
    data class Undelivered(val outcome: Outcome, val message: Message, val failure: JSONObject, val latest: Boolean) : MediaItem

    /**
     * What the next attempt may be. REFUSED: the provider declined the content — the same request never goes to that
     * generator again; it is revised or goes to another generator. FAILED: a technical failure — it may be sent again.
     * UNKNOWN: the request went out and its fate is unknown — a new request with its own id.
     */
    enum class Outcome { REFUSED, FAILED, UNKNOWN }
}

object MediaLedger {
    /** A failed photo can be taken up again by the user's next turns, at most this many of them. */
    const val OPEN_USER_TURNS = 3

    private val TERMINAL = setOf(GenerationState.Completed.name, GenerationState.Failed.name, GenerationState.Cancelled.name)

    private fun meta(m: Message) = runCatching { JSONObject(m.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
    private fun images(m: Message) = runCatching { JSONArray(m.images).length() }.getOrDefault(0)
    private fun failure(m: Message) = meta(m).optJSONObject("imageFailure")

    /**
     * [history]: the conversation's recent rows, oldest first. [current]: the user turn being answered (it and every row
     * still being written are not part of what came before it). [characterChat]: only a character photo is this chat's item.
     */
    fun read(history: List<Message>, current: Message?, characterChat: Boolean): MediaItem? {
        val rows = history.filter { m ->
            m.id != current?.id && (current == null || m.created <= current.created) &&
                (m.role == "user" || m.role == "assistant" && m.status in TERMINAL)
        }
        offer(rows)?.let { return it }
        val event = rows.lastOrNull { it.role == "assistant" && (failure(it) != null || images(it) > 0) } ?: return null
        val after = rows.dropWhile { it.id != event.id }.drop(1)
        // The turn being answered counts: it may be at most the OPEN_USER_TURNS-th user turn since the failure. A turn that asks for
        // a photo or for that one again is about it and uses none of them (ROUTE-17, Pixel 10, 7.0.4, 17:38–17:40: after a refusal,
        // «Заай((», «Я хочу фоточку…», «Давай» closed it, and «Ще разок зай» — the decision's RETRY_FAILED — found nothing to retry).
        fun counts(m: Message) = !CharacterIntentDecisionPolicy.namesPhoto(m.text) && !asksAgain(m.text)
        if (after.count { it.role == "user" && counts(it) } + (if (current != null && counts(current)) 1 else 0) > OPEN_USER_TURNS) return null
        if (event.status != GenerationState.Failed.name) return null
        val f = failure(event) ?: return null
        if (characterChat && !ImageIntent.of(f.optString("intent")).isCharacter) return null
        val outcome = when {
            f.optString("imageKind") == "CONTENT_POLICY" -> MediaItem.Outcome.REFUSED
            f.optString("remoteRequestState") == "UNKNOWN" || f.optString("kind") == "RecoveryRequired" -> MediaItem.Outcome.UNKNOWN
            else -> MediaItem.Outcome.FAILED
        }
        return MediaItem.Undelivered(outcome, event, f, latest = after.isEmpty())
    }

    /**
     * Only the immediately preceding completed line can offer media: never one before a delivered photo, a failed or
     * stopped reply or a newer user turn. The offer is what the character said: a photo her tool wanted to send and FlaK held
     * can come with «Фото щойно надсилала — давай згодом?», which offers nothing (ROUTE-02). The scene her video tool named
     * describes the video she offers in words.
     */
    private fun offer(rows: List<Message>): MediaItem.Offered? {
        val line = rows.lastOrNull() ?: return null
        if (line.role != "assistant" || line.status != GenerationState.Completed.name || images(line) > 0 || failure(line) != null) return null
        if (dev.flak.ai.domain.outOfRole(line)) return null
        val text = HiddenBlocks.visible(line.text)
        if (!CharacterIntentDecisionPolicy.offersMedia(text))
            return if (CharacterIntentDecisionPolicy.offersToShow(text)) MediaItem.Offered(MediaItem.Kind.SHOW, line, "") else null
        val videoScene = meta(line).optString("videoOffer")
        val video = CharacterIntentDecisionPolicy.namesVideo(text) && (!CharacterIntentDecisionPolicy.namesPhoto(text) || videoScene.isNotBlank())
        return MediaItem.Offered(if (video) MediaItem.Kind.VIDEO else MediaItem.Kind.PHOTO, line, if (video) videoScene else "")
    }
}

/**
 * Whether the user's own words give the media action (docs/CHARACTER_ENGINE.md § 4.3). The semantic decision names the
 * span of the latest user turn that asks for or agrees to it ([quote]); FlaK checks that the span is there and is more than
 * an address. One check for every media action of a character chat, instead of a word rule per misread: «Ксюш» after two
 * refused photos was read as a retry by the helper model and went to the image route (Pixel 10, 2026-10-14).
 */
object MediaAuthorization {
    private val word = Regex("[\\p{L}\\p{N}]+")

    private fun words(text: String) = word.findAll(text.lowercase().replace('’', '\'').replace('ʼ', '\'')).map { it.value }.toList()

    /** A form of the character's own name («Ксюш», «Ксюнь», «Ксюха» for Ксюша) or a term of endearment. */
    fun isAddress(word: String, characterName: String?): Boolean {
        if (word in CharacterIntentDecisionPolicy.endearments) return true
        return words(characterName.orEmpty()).any { name ->
            val stem = name.take(minOf(3, name.length - 1).coerceAtLeast(2))
            name.length >= 3 && word.startsWith(stem)
        }
    }

    /**
     * The user's words unmistakably ask for a photo of her: the word rules route a direct photo of the character AND the turn
     * names the picture — a photo word or the character herself as its object («Скинь фото», «Покажи себе», «селфі»).
     * Such a request stands even when a weak decision model reads it as talk («Покажи себе» → TEXT on DeepSeek V4.1 Flash,
     * `SemanticRoutingRegressionTest`). Everything else — «роби все на свій розсуд», «що ти зробиш?», «Ксюш» — is the
     * decision's to read. The word rules must have read a request for her photo ([ASKS_FOR_HER_PHOTO]), not a cue that a scene
     * goes on: «Ще на службі(. Хочу відчути твої дотики(» (Pixel 10 rc.12, 12:21) was «another photo continuing the scene»
     * («ще») with «твої» as «her as the picture», and a photo started (IMG-26).
     * The words must be a plain command for the picture, not only name it: «Фото класне киць )» (praise of the photo she had just
     * sent) was «photo of the current character» to the word rules, the decision read it as talk, and two photos were made over it
     * (ROUTE-20, Pixel 10, 8.1.12, 2026-10-27 18:40 and 18:42). What a named picture means is read from the conversation; a plain
     * command needs no decision, and a decision once asked is never overruled by words.
     */
    fun explicitPhotoRequest(userText: String, base: RoutedIntent, characterName: String? = null): Boolean =
        base.direct && base.intent == ImageIntent.CHARACTER_PHOTO && base.reason in ASKS_FOR_HER_PHOTO &&
            MultimodalIntentRouter.plainPictureCommand(userText, characterName)

    /** The word rules' readings of a request for her photo in the user's own words (`MultimodalIntentRouter`). */
    val ASKS_FOR_HER_PHOTO = setOf("photo of the current character", "the user leaves scene/pose/outfit to the character's own discretion")

    fun grounded(quote: String, userText: String, characterName: String?): Boolean {
        val q = words(quote)
        if (q.isEmpty()) return false
        val turn = words(userText)
        val inTurn = (0..turn.size - q.size).any { i -> turn.subList(i, i + q.size) == q }
        return inTurn && q.any { !isAddress(it, characterName) }
    }
}
