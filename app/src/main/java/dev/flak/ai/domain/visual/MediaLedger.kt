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
 * (Seedream 4.5, Pixel 10, 2026-10-14: «Анюш» → the same refused request, stopped by IMG-05).
 */
sealed interface MediaItem {
    /** SHOW: she offers to show something without naming a photo or a video; the decision reads what she means (IMG-53). */
    enum class Kind { PHOTO, VIDEO, SHOW }

    /**
     * The character's latest completed line offers, gives or promises a photo or a video; only the next turn can take it.
     * [held]: her own photo call FlaK kept on that line ([scene] is its plan) — her intent as the call says it, not read from
     * words. Otherwise her words speak of a photo or a video, and what they mean is the decision's to read (ROUTE-25).
     */
    data class Offered(val kind: Kind, val line: Message, val scene: String, val held: Boolean = false) : MediaItem

    /** The latest media event is an attempt that did not deliver. [latest]: nothing was said after it. */
    data class Undelivered(val outcome: Outcome, val message: Message, val failure: JSONObject, val latest: Boolean,
        /**
         * ROUTE-28: her latest line, after it, speaks of a photo («Тримай — тільки моя краща», backup 2026-11-10 17:36): the user's next
         * turn answers her as well as the photo, and a bare «Так кидай» is the decision's to read, as it is right after the attempt.
         */
        val spokenOf: Boolean = false) : MediaItem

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

    /** A content-policy refusal is stale after this pause so a later fresh ask isn't replayed as RETRY_FAILED. */
    const val REFUSED_TTL_MS = 30 * 60_000L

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
        // Her held call, her offer to show and her words that offer media now are the open item; her words that only speak of a
        // photo are one only when no undelivered photo is open — «телефон не хоче відправляти такі фотки» after a refusal speaks of
        // the refused photo, which stays the item the decision is told (ROUTE-17).
        val offered = offer(rows)
        if (offered != null && (offered.held || offered.kind == MediaItem.Kind.SHOW || CharacterIntentDecisionPolicy.offersMedia(HiddenBlocks.visible(offered.line.text))))
            return offered
        return undelivered(rows, current, characterChat)?.let { it.copy(spokenOf = offered != null) } ?: offered
    }

    private fun undelivered(rows: List<Message>, current: Message?, characterChat: Boolean): MediaItem.Undelivered? {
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
        if (outcome == MediaItem.Outcome.REFUSED && current != null && event.created > 0L && current.created - event.created > REFUSED_TTL_MS) {
            return null
        }
        return MediaItem.Undelivered(outcome, event, f, latest = after.isEmpty())
    }

    /**
     * Only the immediately preceding completed line can offer media: never one before a delivered photo, a failed or
     * stopped reply or a newer user turn. The scene her video tool named describes the video she offers in words.
     *
     * ROUTE-25 (the user, 2026-11-10): her own photo call FlaK held is her offer, whatever her words around it: until 5.0.0-rc.1 it was
     * kept as the stored `PHOTO_OFFER`; rc.1 (`fb45d371`) read offers from her words alone, and a call held on «Лише на прохання»
     * was never kept at all (`9f951e48`). Her words alone are an item when they speak of a photo or a video at all, or send her
     * something with nothing named: «згадала про своє вранішнє фото... тримай» and «Скину щось між клієнтками, обіцяю» knew no verb of
     * the old list («хочеш», «скину» beside a photo word), and «Давай» after them was talk (Pixel 10, 8.4.7, 2026-11-10 07:14). Whether
     * such words offer, give or promise one or only mention it is the decision's to read; this only says it is asked. The item lives
     * until the user's next turn: only her latest line is read.
     */
    private fun offer(rows: List<Message>): MediaItem.Offered? {
        val line = rows.lastOrNull() ?: return null
        if (line.role != "assistant" || line.status != GenerationState.Completed.name || images(line) > 0 || failure(line) != null) return null
        if (dev.flak.ai.domain.outOfRole(line)) return null
        val text = HiddenBlocks.visible(line.text)
        // Her held call is an offer only in words the user read: a call her reply says nothing of is no photo the user was offered.
        meta(line).optString(dev.flak.ai.domain.character.CharacterMediaGuard.PHOTO_OFFER_META).takeIf { it.isNotBlank() && CharacterIntentDecisionPolicy.tellsOfHerPhoto(text) }
            ?.let { return MediaItem.Offered(MediaItem.Kind.PHOTO, line, it, held = true) }
        if (!CharacterIntentDecisionPolicy.speaksOfMedia(text))
            return if (CharacterIntentDecisionPolicy.offersToShow(text)) MediaItem.Offered(MediaItem.Kind.SHOW, line, "") else null
        val videoScene = meta(line).optString("videoOffer")
        val video = CharacterIntentDecisionPolicy.namesVideo(text) && (!CharacterIntentDecisionPolicy.namesPhoto(text) || videoScene.isNotBlank())
        return MediaItem.Offered(if (video) MediaItem.Kind.VIDEO else MediaItem.Kind.PHOTO, line, if (video) videoScene else "")
    }
}

/**
 * Whether the user's own words give the media action (docs/CHARACTER_ENGINE.md § 4.3). The semantic decision names the
 * span of the latest user turn that asks for or agrees to it ([quote]); FlaK checks that the span is there and is more than
 * an address. One check for every media action of a character chat, instead of a word rule per misread: «Анюш» after two
 * refused photos was read as a retry by the helper model and went to the image route (Pixel 10, 2026-10-14).
 */
object MediaAuthorization {
    private val word = Regex("[\\p{L}\\p{N}]+")

    private fun words(text: String) = word.findAll(text.lowercase().replace('’', '\'').replace('ʼ', '\'')).map { it.value }.toList()

    /** A form of the character's own name («Анюш», «Анюнь», «Character 1» for Character 1) or a term of endearment. */
    fun isAddress(word: String, characterName: String?): Boolean {
        if (word in CharacterIntentDecisionPolicy.endearments) return true
        // BACKLOG: a short or numbered part of her name («Bot 2», «Li») is the address when the word is that part whole.
        return words(characterName.orEmpty()).any { name ->
            val stem = name.take(minOf(3, name.length - 1).coerceAtLeast(2))
            name.length >= 3 && word.startsWith(stem)
        } || characterName.orEmpty().lowercase().split(Regex("[\\s·\\-_(),]+")).any { it.isNotBlank() && it == word.lowercase() }
    }

    /**
     * The user's words unmistakably ask for a photo of her: the word rules route a direct photo of the character AND the turn
     * names the picture — a photo word or the character herself as its object («Скинь фото», «Покажи себе», «селфі»).
     * Such a request stands even when a weak decision model reads it as talk («Покажи себе» → TEXT on DeepSeek V4.1 Flash,
     * `SemanticRoutingRegressionTest`). Everything else — «роби все на свій розсуд», «що ти зробиш?», «Анюш» — is the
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
