package dev.flak.ai.domain.visual

import dev.flak.ai.data.ConversationType
import org.json.JSONObject

/** What the user wants from this turn. Only the image intents leave the text model path. */
enum class ImageIntent {
    TEXT_RESPONSE,
    IMAGE_LOOKUP,
    GENERATE_IMAGE,
    EDIT_IMAGE,
    CONTINUE_IMAGE,
    CHARACTER_PHOTO,
    CHARACTER_IMAGE_EDIT;

    val isImage
        get() = this != TEXT_RESPONSE && this != IMAGE_LOOKUP

    val isCharacter
        get() = this == CHARACTER_PHOTO || this == CHARACTER_IMAGE_EDIT

    val isFollowUp
        get() = this == EDIT_IMAGE || this == CONTINUE_IMAGE || this == CHARACTER_IMAGE_EDIT

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: TEXT_RESPONSE
    }
}

/** Executable media operation. The route owns this decision; the text model cannot turn a
 * resolved generation into a read-only search of conversation media. */
enum class MediaAction {
    NEW_IMAGE, RETRY_IMAGE, CONTINUE_IMAGE, EDIT_EXISTING_IMAGE,
    USE_EXISTING_IMAGE_AS_REFERENCE, FIND_EXISTING_MEDIA, TEXT_ONLY, CHANGE_IMAGE_GENERATOR;

    val needsImageProvider get() = this in setOf(NEW_IMAGE, RETRY_IMAGE, CONTINUE_IMAGE, EDIT_EXISTING_IMAGE, USE_EXISTING_IMAGE_AS_REFERENCE)
}

/** Relationship to the last successful shot; independent of scene and Character identity. */
/** How a new character frame relates to the previous photo. [ANOTHER_ANGLE]: the same moment, pose,
 * outfit and place seen from another viewpoint (only the camera changes). */
enum class ShotRelation { UNSPECIFIED, ANOTHER_FRAME, SAME_SHOT, EDIT, ANOTHER_ANGLE }

/** Wardrobe continuity is independent of identity, place and shot composition. */
enum class WardrobeRelation { KEEP, CHANGE, FLEXIBLE }

/** Conversation facts the router weighs together with the message itself. */
data class RouterContext(
    val type: ConversationType,
    val characterName: String? = null,
    /** The chat has an image that "this / it / same" can refer to (generated or attached). */
    val hasActiveImage: Boolean = false,
    /**
     * The previous assistant turn delivered an image: only then can a short fragment ("у сукні", "ближче") correct it.
     * [hasActiveImage] stays true for the chat's whole life once a photo was delivered; on its own it sent every short
     * line of a long companion chat ("Сумую", "Добраніч, Галю") to a paid action decision.
     */
    val lastTurnWasImage: Boolean = false,
    /** The active image is a photo of the current character. */
    val activeImageIsCharacter: Boolean = false,
    /**
     * Her latest delivered photo is among the lines the action decision reads ([DECISION_LINES]).
     * [activeImageIsCharacter] stays true for the chat's whole life: «Нехай бачить вона доросла вже», about her sister, fifty lines
     * after her photo, was asked of the decision as a photo turn and became one (ROUTE-20, Pixel 10, 2026-10-27 18:59).
     */
    val photoInExchange: Boolean = false,
    /** Recent turns discuss something visual (a logo, a room, an outfit, a scene…). */
    val visualTopic: Boolean = false,
    /** The latest reply offers a picture in its last sentences ([MultimodalIntentRouter.offersPicture]): what a bare «Зроби» in an ordinary chat takes up (ROUTE-22). */
    val latestReplyOffersPicture: Boolean = false,
    /** Images attached to the current message. */
    val attachedImages: Int = 0,
    /** The user explicitly chose image mode for this message. */
    val forceImage: Boolean = false,
    /**
     * The user's PREVIOUS turn rejected the active character photo ("це не ти", "не схожа") and no
     * new one has been generated since. Gates ambiguous one-word follow-ups ("давай", "скидай", "ще
     * раз") to image regeneration — without this, the same words in ordinary conversation must stay
     * with the text model.
     */
    val pendingImageCorrection: Boolean = false,
    /** The preceding character photo action did not deliver an image; a scene update can finish it. */
    val pendingCharacterPhoto: Boolean = false,
    /** Documents (PDF, DOCX, TXT, etc.) attached to the current message. */
    val attachedDocuments: Int = 0,
    /** The latest turn's image attempt failed without delivering a picture. */
    val lastImageFailed: Boolean = false,
)

data class RoutedIntent(
    val intent: ImageIntent,
    val confidence: Double,
    val reason: String,
    val count: Int = 1,
    /** Photo/capture style named in the request (RAW_PHONE, CINEMATIC, EDITORIAL), if any. */
    val style: String? = null,
    /** The message fully describes the picture on its own (no "it / same / that" references). */
    val selfContained: Boolean = false,
    val shotRelation: ShotRelation = ShotRelation.UNSPECIFIED,
    /** Semantic decision for ambiguous continuations; null keeps existing scene routing. */
    val sceneContinuation: Boolean? = null,
    /** A local clarification is required; no Character prose or provider action is started. */
    val clarify: Boolean = false,
    /** Exact current-state phrase from the latest successful Character prose, only when the user
     * explicitly refers to how the Character is now. Never a durable world or memory mutation. */
    val liveCharacterQuote: String = "",
    /**
     * The semantic decision's verdict on whether the latest turn asks for something to be found,
     * checked or looked up outside the conversation; null when no semantic decision was made.
     */
    val webLookup: Boolean? = null,
    /** When absent, the legacy intent maps to one canonical media operation. */
    val resolvedAction: MediaAction? = null,
    /** A video request resolved by the same semantic decision; never sent to the image generator. */
    val videoRequest: String = "",
    /** What the decision answered (action, whom the picture shows, the user's words), kept with the turn for diagnosis. */
    val decision: String = "",
    /** ROUTE-25: the decision read the turn as taking up her held photo (her plan goes to the brief); null: no held photo was open. */
    val takesUpOffer: Boolean? = null,
    /** IMG-104: the user asked to rework a refused photo so the image service accepts it; only then FlaK revises it. */
    val rework: Boolean = false,
) {
    val action: MediaAction get() = resolvedAction ?: when (intent) {
        ImageIntent.TEXT_RESPONSE -> MediaAction.TEXT_ONLY
        ImageIntent.IMAGE_LOOKUP -> MediaAction.FIND_EXISTING_MEDIA
        ImageIntent.GENERATE_IMAGE, ImageIntent.CHARACTER_PHOTO -> MediaAction.NEW_IMAGE
        ImageIntent.CONTINUE_IMAGE -> MediaAction.CONTINUE_IMAGE
        ImageIntent.EDIT_IMAGE, ImageIntent.CHARACTER_IMAGE_EDIT -> MediaAction.EDIT_EXISTING_IMAGE
    }
    /** High-confidence image turns go straight to the image pipeline; the rest to the text model with tools. */
    val direct
        get() = intent.isImage && confidence >= DIRECT

    fun toJson(): JSONObject =
        JSONObject().put("intent", intent.name).put("confidence", confidence).put("reason", reason).put("count", count).put("style", style ?: "").put("selfContained", selfContained)
            .put("shotRelation", shotRelation.name).put("action", action.name).put("clarify", clarify).apply { sceneContinuation?.let { put("sceneContinuation", it) }; if (liveCharacterQuote.isNotBlank()) put("liveCharacterQuote", liveCharacterQuote); if (decision.isNotBlank()) put("decision", decision); if (videoRequest.isNotBlank()) put("videoRequest", videoRequest); takesUpOffer?.let { put("takesUpOffer", it) }; if (rework) put("rework", true) }

    companion object {
        const val DIRECT = 0.8
    }
}

/**
 * Hybrid multimodal router. Word cues are only one signal: the decision also depends on the
 * conversation type, whether an image is currently being worked on, whether the preceding turns
 * are about something visual, and on attachments. Anything below [RoutedIntent.DIRECT] confidence
 * stays with the text model, which can still call the generate_image tool itself.
 */
object MultimodalIntentRouter {
    /**
     * Case-insensitive, Unicode case folding. Deliberately NOT (?U): Android's ICU-based regex
     * rejects UNICODE_CHARACTER_CLASS and would crash at class init. Word boundaries are spelled
     * out with \p{L} lookarounds instead of \b, so they behave the same for Cyrillic on the JVM
     * (tests) and on Android (ICU).
     */
    private const val F = "(?iu)"

    /** Portable word boundary: a letter/digit/underscore on exactly one side. */
    private const val B = "(?:(?<=[\\p{L}\\p{N}_])(?![\\p{L}\\p{N}_])|(?<![\\p{L}\\p{N}_])(?=[\\p{L}\\p{N}_]))"

    private val create = Regex("$F${B}(зроби|зробіть|зробиш|роби|робіть|створи|створіть|намалюй|намалюйте|згенеруй|згенеруйте|генеруй|покажи|покажіть|скинь|скиньте|скидай|скидайте|надішли|надішліть|кинь|сфоткай|сфотографуй|сфоткайся|сфотографуйся|візуалізуй|зобрази|draw|generate|create|make|render|paint|design|show|send|visuali[sz]e|sketch|imagine|snap|take)${B}")
    /** Verbs that only ever mean "make a picture". */
    private val drawVerb = Regex("$F${B}(намалюй|намалюйте|згенеруй|згенеруйте|візуалізуй|зобрази|draw|paint|sketch|render|illustrate|visuali[sz]e)${B}")
    private val visualNoun =
        Regex(
            "$F(фот|світлин|знімок|знімк|картин|зображен|малюн|логотип|${B}лого${B}|ілюстрац|аватар|аватарк|постер|плакат|банер|іконк|селфі|селфі|портрет|шпалер|обкладинк|скетч|ескіз|рендер|візуалізац|мокап|стікер|" +
                "${B}image|${B}picture|${B}photo|${B}pic${B}|${B}pics${B}|${B}logo|illustration|avatar|poster|banner|${B}icon|selfie|portrait|wallpaper|sketch|drawing|${B}render|mockup|artwork|sticker)"
        )

    /**
     * "Не роби фото" / "без фото" / "фото не треба" / "don't take a photo" — an explicit negative
     * instruction naming the same photo/image words the positive paths above key on, in either word
     * order (Ukrainian naturally puts the negation before OR after: "не треба фото" / "фото не
     * треба"). Deterministic safety net (see [negatesPhoto]): a real photo/image keyword is
     * unambiguous, but the router's other regexes have no notion of negation at all, so "не" +
     * "фото" was routed exactly like "фото" alone. This must win over every positive rule below, and
     * is also re-checked at the actual tool-execution boundary (ChatEngine) so a model that ignores
     * the negation still cannot make a real provider call this turn. `\W+` (not `\s+`) between words
     * so punctuation right after the negation word ("ні, фото...") does not block the match.
     */
    private const val NEG_WORD = "(${B}не${B}|${B}ні${B}|${B}без${B}|${B}not${B}|don.t|${B}no${B})"
    // «фотошоп»/"photoshop" is retouching, not a photo («фото без фотошопу» asks for a photo).
    private const val PHOTO_WORD = "(фот(?!ошоп)\\p{L}*|селфі\\p{L}*|селфи\\p{L}*|знімо?к\\p{L}*|photo(?!shop)\\p{L}*|pics?${B}|selfie\\p{L}*)"
    // A trailing "без" often describes an edit ("знімок без віньєтки"), not cancellation.
    // Only a complete negative photo action may match after the photo noun.
    // Words between the negation and the noun. «(\\S+\\W+){0,3}?» overlapped twice: \\S also matches
    // punctuation, and with (?iu) — Unicode CASE only — \\W matches every Cyrillic letter. A long
    // message with commas backtracked exponentially: 15 s for one 150-character turn (3.0 audit).
    // SEP is «not a letter or digit» in every script.
    private const val SEP = "[^\\p{L}\\p{N}]"
    private const val GAP = "([\\p{L}\\p{N}'’]+$SEP+){0,4}?"
    private val negation = Regex("$F($NEG_WORD$SEP*$GAP$PHOTO_WORD|$PHOTO_WORD$SEP*(не$SEP*(треба|потрібно|роби|генеруй)|непотрібн\\p{L}*|no$SEP*(photo|picture)|not$SEP*(needed|wanted)))")
    private val abandon = Regex("$F(${B}(забудь|скасуй|відміни|облиш|не потрібно|не треба|forget|cancel|drop|never mind)${B}$SEP*$GAP$PHOTO_WORD|$PHOTO_WORD$SEP*$GAP${B}(скасуй|відміни|cancel|drop)${B})")

    /**
     * An explicit negative instruction about a photo/image ("не роби фото", "без фото", "no photo").
     * The negation must negate the photo ACTION (CANCEL-01, backup 2026-10-26: «NOT a professional
     * photoshoot» inside a 4 105-character request to make a photo refused all eight image calls):
     * between the negation and the noun only an action or need word, a pronoun or a particle
     * ([negatesAction]) — a word that describes a kind of photo makes it a description. A message that
     * still asks for a picture once its negated parts are taken out («Зроби фото, але не селфі») is a
     * request, not a cancel.
     */
    fun negatesPhoto(text: String): Boolean {
        val negated = negations(text) + postNegation.findAll(text).map { it.range }.toList() +
            abandon.findAll(text).map { it.range }.toList()
        if (negated.isEmpty()) return false
        val rest = StringBuilder(text).also { s -> negated.sortedByDescending { it.first }.forEach { r -> s.replace(r.first, r.last + 1, " ") } }.toString()
        return !(drawVerb.containsMatchIn(rest) || create.containsMatchIn(rest) && visualNoun.containsMatchIn(rest))
    }

    /** «фото не треба» wherever it stands, also after an answer «Ні, …» that [negations] passes over. */
    private val postNegation = Regex("$F$PHOTO_WORD$SEP*(не$SEP*(треба|потрібно|роби|генеруй)|непотрібн\\p{L}*|no$SEP*(photo|picture)|not$SEP*(needed|wanted))")
    private val ANSWER_NO = setOf("ні", "no", "нет", "nope")
    private val WHY = Regex("(?iu)(?:^|[^\\p{L}])(?:why|чому\\s+б|чого\\s+б|почему\\s+бы|чом\\s+би)\\s*$")

    /**
     * RTE-03 (audit 9.5.0): the negated photo actions of [text]. «Ні,» / «No,» set off by a comma is an answer to her last line, not a
     * negation of what follows: «Ні, скинь фото», «No, send me a photo» were a cancel, final, and the tool call was refused. «Why not
     * send me a selfie?» asks for one; «без твого фото» says something is missing. The search goes on past an answer word.
     */
    private fun negations(text: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var from = 0
        while (from < text.length) {
            val m = negation.find(text, from) ?: break
            val words = gapWord.findAll(m.value.lowercase()).map { it.value }.toList()
            val first = words.firstOrNull().orEmpty()
            val afterFirst = m.value.lowercase().substringAfter(first, "").trimStart()
            val answer = first in ANSWER_NO && afterFirst.firstOrNull()?.let { it in ",.!—–-:;" } == true
            val why = first in setOf("not", "не") && WHY.containsMatchIn(text.substring(0, m.range.first))
            val missing = first == "без" && words.drop(1).dropLast(1).any { it !in setOf("жодних", "ніяких", "більше", "никаких") }
            if (answer || why || missing) { from = m.range.first + maxOf(1, m.value.indexOf(first, ignoreCase = true) + first.length); continue }
            if (negatesAction(m)) out += m.range
            from = m.range.last + 1
        }
        return out
    }

    private val gapWord = Regex("[\\p{L}\\p{N}'’]+")
    /** Words that may stand between a negation and the photo noun of a negated action. */
    private val ACTION_GAP = setOf(
        "роби", "зроби", "робіть", "зробіть", "генеруй", "згенеруй", "створюй", "створи", "надсилай", "надішли", "скидай", "скинь", "кидай", "кинь", "шли",
        "показуй", "покажи", "треба", "потрібно", "потрібне", "потрібна", "хочу", "хочеться", "давай", "буде", "буду", "можна", "варто",
        "мені", "нам", "тобі", "ще", "більше", "жодних", "жодного", "жодне", "ніяких", "ніякого", "ніяке", "цього", "це", "цю", "те", "того", "твоє", "твого", "свого", "своє", "моє", "мого", "нового", "нове", "нових", "інших",
        "делай", "сделай", "надо", "нужно", "хочу", "мне", "больше", "никаких",
        "take", "make", "send", "generate", "create", "want", "need", "give", "do", "show", "draw", "share", "post",
        "me", "us", "any", "more", "another", "my", "your", "this", "that", "these", "those", "new", "other", "extra", "further", "please",
    )
    private val ARTICLES = setOf("a", "an", "the")

    private fun negatesAction(match: MatchResult): Boolean {
        val words = gapWord.findAll(match.value.lowercase()).map { it.value }.toList()
        // Only «negation … noun» has a gap; «фото не треба» starts with the noun.
        if (words.isEmpty() || Regex("$F^$PHOTO_WORD$").matches(words.first())) return true
        val gap = words.drop(if (words.first() == "don" ) 2 else 1).dropLast(1)
        var verb = false
        return gap.all { w -> when {
            w in ACTION_GAP -> { verb = true; true }
            w in ARTICLES -> verb
            else -> false
        } }
    }
    /** Cancellation of the current image action, including a short answer to a pending proposal.
     * The action context is required for bare corrections such as "передумав"; a different chat
     * without an image action must keep those words as ordinary conversation. */
    fun cancelsImageAction(text: String, hasPendingAction: Boolean = false): Boolean {
        if (negatesPhoto(text)) return true
        if (!hasPendingAction) return false
        val tokens = Regex("[\\p{L}]+").findAll(text.lowercase()).map { it.value }.toList()
        if (tokens.isEmpty() || tokens.size > 3) return false
        val cancelRoot = Regex("^(скас|відмін|передума|облиш|забуд|cancel|stop|forget|never|changed)")
        val filler = setOf("не", "треба", "потрібно", "my", "mind")
        return tokens.all { cancelRoot.containsMatchIn(it) || it in filler } &&
            (tokens.any { cancelRoot.containsMatchIn(it) } || "не" in tokens && ("треба" in tokens || "потрібно" in tokens))
    }
    private val look = Regex("$F(як (це |він |вона |воно |вони |ти |все )?(виглядатиме|виглядатимуть|буде виглядати|виглядає|виглядаєш|виглядала б|виглядав би)|how (it|this|that|you|they) (would|will|might)? ?looks?|what (it|this|you) looks? like)")
    private val question = Regex("$F^\\s*(як|що|чому|навіщо|нащо|де|коли|скільки|чи|який|яка|яке|які|розкажи|поясни|опиши|порадь|підкажи|how|what|why|where|when|which|who|explain|tell me|describe|is|are|can you explain|should)${B}")
    private val howTo = Regex("$F(як (зробити|створити|намалювати|згенерувати|сфотографувати|зробиш|правильно)|how (to|do i|do you|can i|should)|що таке|what is|what's a|tips for|поради)")
    /**
     * DEVICE FAIL: "покажи" is one of [create]'s own trigger words (real photo requests use it —
     * "покажи своє фото" — so it cannot simply be removed from there), but the SAME verb also
     * appears in ordinary informational requests that have nothing to do with a picture ("покажи,
     * як це працює", "покажи, де налаштування") — [route] itself already classifies these correctly
     * as TEXT_RESPONSE (no visual noun anywhere makes `imperative && noun` false, so it never goes
     * DIRECT), but a model that is OFFERED the image tool this turn can still independently decide
     * to call it anyway, purely because the literal word "покажи"/"show" is present. Anywhere
     * [route] itself concludes TEXT_RESPONSE is too broad a signal to gate a tool call on — an
     * ordinary chat turn with NO show/create verb at all must keep working exactly as before
     * (Character autonomous photo offers, "NATURAL" photo mode, do not depend on any such verb
     * being present, so they are never touched by this). This is narrower and deterministic: only
     * when the message ITSELF contains one of [create]'s own command words (so it is the model,
     * not the router, choosing to treat this AS a picture command) AND the rest of the sentence
     * asks about the topic in words, with no visual noun/self-reference/look-cue anywhere.
     */
    private val infoWord = Regex("$F(${B}як${B}|${B}що${B}|${B}чому${B}|${B}навіщо${B}|${B}нащо${B}|${B}де${B}|${B}коли${B}|${B}скільки${B}|${B}чи${B}|${B}який${B}|${B}яка${B}|${B}яке${B}|${B}які${B}|приклад\\w*|різниц\\w*|поясненн\\w*|how|what|why|where|when|which|example\\w*|difference\\w*|explanation\\w*)")
    fun looksLikeAnImageCommandButAsksAboutTheTopicInstead(text: String): Boolean {
        val t = text.trim()
        if (!create.containsMatchIn(t) || visualNoun.containsMatchIn(t) || self.containsMatchIn(t) || look.containsMatchIn(t)) return false
        return howTo.containsMatchIn(t) || infoWord.containsMatchIn(t) || textVerb.containsMatchIn(t)
    }
    fun asksWhetherToShareImage(text: String): Boolean {
        val t = text.trim()
        return t.endsWith('?') && visualNoun.containsMatchIn(t) && !create.containsMatchIn(t) && !drawVerb.containsMatchIn(t)
    }
    /**
     * "The same one as in the previous picture": цю саму / ту саму / того самого / цього ж / її ж /
     * його ж / те саме, але… The subject (a person above all) must be carried over by the previous
     * image itself, not by words — see [sameSubject].
     */
    private val sameSubjectRx =
        Regex(
            "$F(${B}(ц(ю|я|ей|е|і|ього|ієї|их)|т(у|а|ой|е|і|ого|ієї|их)|так(у|а|ий|е|ого|ої|і))\\s+(ж\\s+)?сам(у|а|ий|е|і|ого|ої|их|ісіньк\\p{L}*)${B}|${B}(її|його|їх|цю|цього|цієї|ту|того|той|ту|ті)\\s+(ж|же)${B}|${B}залиш(те)?\\s+(її|його|їх|цю|цього|цей|це|ту|того)${B}|${B}(the )?same (girl|guy|woman|man|person|one|character|face|model|lady|boy|kid|cat|dog)${B}|${B}keep (her|him|them)${B}|${B}(her|him|them) again${B})"
        )

    /** The request keeps the previous picture's subject ("цю саму дівчину, але…"). */
    fun sameSubject(text: String) = sameSubjectRx.containsMatchIn(text)

    /**
     * "Зніми шубу, жара ж" / "перевдягнись у щось інше" — a delta ON the active photo (remove/change
     * an item that's part of it right now), not a description of a new one. Without this, both
     * `continues()` (false: no other cue matches) AND `selfContained()` (true: "зніми шубу жара"
     * reads as its own complete new-picture description once the imperative/medium words are
     * stripped) misclassified it — the request lost the previous image reference AND the stored
     * scene both, generating an unrelated photo instead of the same one with the coat removed.
     */
    /** The reason of a turn whose short words are about coffee, an idea, advice, a text or a mockup ([CharacterIntentDecisionPolicy]). */
    const val NOT_A_PICTURE = "about something other than a picture"
    private val IMAGINE_PLAY = Regex("(?iu)(?<![\\p{L}])(?:imagine|уяви|уявімо|представь|представ|представим)\\s+(?:i'?m|i\\s+am|we|we'?re|us|me|that|if|я|ми|мы|що|что|ніби|будто|як|как|це|это|нас|себе)(?![\\p{L}])")
    private const val TAIL = "[!).?\\p{So}\\s]*"
    private val SHOW_SELF = Regex("(?iu)^\\s*(?:покажи|покажись|покажіть|show)\\s+(?:себе|себя|yourself)$TAIL$")
    private val MORE_OF_HER = Regex("(?iu)^\\s*(?:(?:ще|ещё|еще)\\s+(?:дай|давай|скинь|кинь|покажи|одну|одне|одно|фото|фотку|разок)|(?:хочу|want)\\s+(?:ще|ещё|еще|more)|(?:send|give me)\\s+(?:another|one more)(?:\\s+one)?|one more|more)$TAIL$")
    private val DIFFERENTLY = Regex("(?iu)^\\s*(?:зроби|зробиш|сделай|давай|do it|do that|make it|try it)\\s+(?:інакше|по-іншому|иначе|по-другому|differently)$TAIL$")
    private val NON_PHOTO_OBJECT = Regex("(?iu)(?<![\\p{L}])(?:кав\\p{L}*|кофе|coffee|ідею|ідеї|ідея|idea\\p{L}*|совет\\p{L}*|порад\\p{L}*|advice|текст\\p{L}*|макет\\p{L}*|mockup|layout|next time|наступного разу|в следующий раз)(?![\\p{L}])")
    private val modifyVerb = Regex("$F${B}(зніми|скинь з себе|перевдягн\\p{L}*|переодягн\\p{L}*|поміняй (одяг|вбрання))${B}")
    private val continuation =
        Regex(
            "$F(^\\s*(ще|ще раз|ще одн[уаеі]|ще одне|ще варіант|ще фото|ще таку|ще такий|ще таке|ще кілька|another( one)?|one more|again|more)${B}|(?:^|[\\s,])(?:ще раз|повтори(?:-но)?|зроби (?:ще раз|знову)|спробуй (?:ще раз|знову)|згенеруй (?:ще раз|знову)|try again|do (?:it|that) again|repeat(?: (?:it|that|this|the (?:photo|picture|image|shot)))?)${B}|інш(ий|у|е|і) (варіант|ракурс|кадр|версі|одяг|вбрання|образ|стиль)|(з|під) інш(ого|им) (ракурс|бок|кут)|з іншого боку|таке саме|така сама|таку саму|такий самий|такого самого|так само|(та|той|те|ті) сам[аийіеу]|ц(ієї|ього|ей|ю|я) ж${B}|the same|same (girl|guy|person|one|scene|photo|outfit)|from (another|a different|the other) (angle|side)|different (angle|outfit|clothes)|${B}тепер${B}|^\\s*а тепер|${B}now (make|show|do|with|without|in|at)${B})"
        )
    /** Continuation cues that are unambiguous even in a character chat ("тепер" alone is not). */
    private val strongContinuation =
        Regex(
            // "інший одяг/вбрання/образ давай" and "таку саму(, але…)" (accusative case) are the same
            // continuation cue as "інший ракурс"/"така сама" grammatically — Ukrainian's case endings
            // just spell the SAME request differently; these were missing, not a semantic difference,
            // so "інший одяг давай" fell through as if it were an unrelated new scene.
            "$F(^\\s*(ще|ще раз|ще одн[уаеі]|ще одне|ще варіант|ще фото|ще таку|ще такий|ще таке|ще кілька|another( one)?|one more|again)${B}|(?:^|[\\s,])(?:ще раз|повтори(?:-но)?|зроби (?:ще раз|знову)|спробуй (?:ще раз|знову)|згенеруй (?:ще раз|знову)|try again|do (?:it|that) again|repeat(?: (?:it|that|this|the (?:photo|picture|image|shot)))?)${B}|інш(ий|у|е|і) (варіант|ракурс|кадр|версі|одяг|вбрання|образ|стиль)|(з|під) інш(ого|им) (ракурс|бок|кут)|з іншого боку|таке саме|така сама|таку саму|такий самий|такого самого|так само|(та|той|те|ті) сам[аийіеу]|ц(ієї|ього|ей|ю|я) ж${B}|the same|same (girl|guy|person|one|scene|photo|outfit)|from (another|a different|the other) (angle|side)|different (angle|outfit|clothes))"
        )
    private val nonVisualObject =
        Regex("$F${B}(текст\\p{L}*|код\\p{L}*|відповід\\p{L}*|правил\\p{L}*|функці\\p{L}*|спис\\p{L}*|таблиц\\p{L}*|документ\\p{L}*|файл\\p{L}*|слов\\p{L}*|речен\\p{L}*|абзац\\p{L}*|answer|text|code|rule|function|list|table|document|file|word|sentence)${B}")
    /** What is changed in a text or a program, never in a picture (a caption's «текст» may be in one). */
    private val NOT_IN_A_PICTURE =
        Regex("$F${B}(код\\p{L}*|помилк\\p{L}*|баг\\p{L}*|функці\\p{L}*|спис(?:ок|ку|ком|ки|ків)|таблиц\\p{L}*|документ\\p{L}*|файл\\p{L}*|речен\\p{L}*|абзац\\p{L}*|відповід\\p{L}*|ошибк\\p{L}*|ответ\\p{L}*|code|bugs?|errors?|function|list|table|document|file|sentence|paragraph|answer)${B}")
    private val negatedReplay =
        Regex("$F(^|[^\\p{L}])(не|ні|нет|no|not|don'?t)\\s+(роби|повтор\\p{L}*|зроби|генеруй|малюй|спробуй|треба|потрібно|try|do|make|repeat|generate)${B}")
    private val replayCommand =
        Regex(
            "$F((^|[\\s,])(ще раз|повтори(?:-но)?|зроби (?:ще раз|знову)|спробуй (?:ще раз|знову)|згенеруй (?:ще раз|знову)|намалюй (?:ще раз|знову)|try again|do (?:it|that) again|repeat(?: (?:it|that|this|the (?:photo|picture|image|shot)))?|make (?:it|that) again|generate (?:it|that) again)${B}|^\\s*повтори\\s+(?:фото|знімок|кадр|картинк\\p{L}*|зображен\\p{L}*)${B})"
        )
    private val textVerb = Regex("$F${B}(розкажи|поясни|напиши|переклади|перекажи|порахуй|порівняй|опиши словами|tell|explain|write|translate|summari[sz]e|compare|calculate)${B}")
    private val edit =
        Regex(
            "$F(${B}(зміни|змініть|поміняй|поміняйте|заміни|замініть|прибери|приберіть|видали|видаліть|додай|додайте|перемісти|посунь|пересунь|перефарбуй|обріж|розшир|виправ|change|replace|remove|add|move|shift|reposition|recolou?r|crop|extend|fix|erase)${B}|без (тексту|напису|фону|чашки)|залиш (все|усе|решту)|більше нічого не змінюй|тільки (фон|колір|светр|одяг|волосся|освітлення)|зроби (фон|його|її|їх|це|цей|цю|картинку|фото|зображення|логотип)\\s+\\S*(світліш|темніш|більш|менш|яскравіш|квадратн|ширш|вужч|блідіш|контрастн|чорно-біл|менш|більш)|make (it|the background|the image) \\w+er|keep everything)"
        )
    private val doIt = Regex("$F^\\s*(так,?\\s*)?(зроби|зробиш|зробимо|давай|згенеруй|створи|намалюй|покажи|візуалізуй|do it|make it|go ahead|generate it|draw it|show me|let'?s do it|yes,? do it)(\\s+(його|її|це|їх|цей|цю|це все|таку|такий|it|this|that|one))?[.!\\s]*$")
    private val showExisting = Regex("$F^\\s*(покажи|знайди|відкрий|show|find|open)${B}")
    private val self = Regex("$F(${B}себе${B}|${B}тебе${B}|${B}твоє${B}|${B}твою${B}|${B}твоя${B}|${B}твої${B}|${B}своє${B}|${B}свою${B}|${B}(?:покажи|покажеш|покажіть|скинь|скинеш|надішли|надішлеш|сфоткай|сфотографуй)\\s+(?:свій|своя|свої|свого|твій|твого)${B}|${B}ти${B}|${B}yourself${B}|${B}you${B}|${B}your${B}|селфі|selfie)")
    /**
     * The character as the picture («покажи себе», «твоє селфі»), not as the one who acts. A bare «ти»/"you" is the subject of
     * the sentence: «Зай що ти зробиш?», "can you make me laugh" asked something of her, and with «зробиш»/"make" counted as a
     * command they started a paid character photo (Pixel 10, 4.2.0-rc.15). The bare pronoun counts only with an imperative
     * of its own ([selfCommand]).
     */
    // «свій/твій» after a show/send verb: «[приватна репліка вилучена]» did not name her as the picture (Pixel 10, 2026-10-19 21:32, ROUTE-15);
    // alone it is an idiom too («роби все на свій розсуд»).
    private val selfObject = Regex("$F(${B}себе${B}|${B}тебе${B}|${B}твоє${B}|${B}твою${B}|${B}твоя${B}|${B}твої${B}|${B}своє${B}|${B}свою${B}|${B}(?:покажи|покажеш|покажіть|скинь|скинеш|надішли|надішлеш|сфоткай|сфотографуй)\\s+(?:свій|своя|свої|свого|твій|твого)${B}|${B}yourself${B}|${B}your${B}|селфі|selfie)")
    /** The user as the one photographed: «сфоткай мене», «намалюй нас», "a photo of me" ("send me a photo" is the recipient). */
    private val photographsUser = Regex("$F(${B}(сфоткай|сфотографуй|зніми|намалюй|зобрази|сфоткаєш|сфотографуєш|сфотографируй|сфоткай-но)\\s+(мене|нас)${B}|" +
        "${B}(photo|picture|pic|portrait|shot|selfie|drawing)\\s+of\\s+(me|us)${B}|${B}photograph\\s+(me|us)${B})")
    /** A verb the user says to the character («скинь де ти»), not one asked about («що ти зробиш?», "will you show…"). */
    private fun commands(t: String) = create.findAll(t).any { m ->
        val v = m.value.lowercase()
        if (v.first() in 'a'..'z') m.range.first == 0 || t.substring(0, m.range.first).trim().lowercase().let { it == "please" || it.endsWith(",") }
        else v != "зробиш"
    }
    // A doing verb plus bare «ти» anywhere in a scene is not a request for a picture:
    // «ти прибираєш мою шафу. Зай роби все на свій розсуд». Named photos and the
    // character as an object («зроби себе…») still use their existing positive rules.
    private val doingVerbs = setOf("зроби", "зробіть", "роби", "робіть", "make")
    private fun selfCommand(t: String) = selfObject.containsMatchIn(t) ||
        self.containsMatchIn(t) && commands(t) && create.findAll(t).any { it.value.lowercase() !in doingVerbs }
    /**
     * A question after an address: «Зай що ти зробиш?». The address is one word that is no command, picture or edit of its
     * own. Only a turn with a picture verb needs it; «Привіт, як минув день?» stays the ordinary line it was.
     */
    private fun questionAfterAddress(t: String, characterName: String? = null): Boolean {
        // BACKLOG: a name of several words («Anna Maria, ти де?») is the address whole.
        val full = characterName?.trim().orEmpty()
        if (full.contains(' ') && t.length > full.length && t.startsWith(full, ignoreCase = true) && !t[full.length].isLetterOrDigit()) {
            val rest = t.substring(full.length).trimStart(',', '!', ' ')
            return rest.isNotEmpty() && question.containsMatchIn(rest) && !create.containsMatchIn(rest.substringBefore(' '))
        }
        val first = t.substringBefore(' ').trimEnd(',', '!')
        if (first.isEmpty() || first.length == t.length || !MediaAuthorization.isAddress(first, characterName)) return false
        val rest = t.substringAfter(' ').trimStart()
        return question.containsMatchIn(rest) && !create.containsMatchIn(rest.substringBefore(' '))
    }
    private val characterPhotoNoun = Regex("$F(фот|світлин|знімок|знімк|селфі|портрет|${B}photo|${B}pic${B}|selfie|portrait|${B}snap)")
    /**
     * "На свій розсуд" / "as you see fit" — the user explicitly hands scene/pose/outfit choice to
     * the character, without necessarily repeating "фото" (e.g. a one-word follow-up to an earlier
     * photo request). Must route unambiguously to a character photo, never left for the model to
     * maybe notice, and never treated as a generic/ambiguous request.
     */
    private val discretion =
        Regex(
            "$F(на (свій|власний|твій) розсуд|як сам[аи]?\\s*(вважа|вирішиш|захоч)|на (свій|твій) смак|" +
                "what(ever)? you (want|like|think|prefer|feel)|your (choice|call|discretion)|as you (wish|like|see fit|prefer|choose)|you decide|surprise me)"
        )
    private val genericSubject =
        Regex("$F(логотип|${B}лого${B}|постер|плакат|банер|іконк|ілюстрац|діаграм|схем|інфографік|${B}мем${B}|обкладинк|листівк|візитк|емблем|${B}logo|poster|banner|${B}icon|diagram|infographic|${B}meme|cover art|flyer|business card|для (мого|моєї|мене|нашого|нашої) (магазин|сайт|бренд|компані|кав|блог|канал))")
    /**
     * "Селфі яка ти саме зараз" / "покажи, як ти зараз виглядаєш" — asking about the PRESENT state
     * is referential (to right now), not a description of new content, exactly like "той"/"це" refer
     * back to a known thing. Without these, `selfContained()` — once the command/medium words were
     * stripped — read "яка саме зараз" as enough leftover "content" to count as a complete, on-its-own
     * description of a NEW picture, so the bare "current state" request never got recentScene grounding.
     */
    private val reference = Regex("$F(${B}(його|її|їх|це|цей|цю|ця|цього|цієї|той|та|те|то|зараз|саме|який|яка|яке|які|it|this|that|these|those|them|now)${B}|сам[аийіеу]${B}|same)")
    private val count = Regex("$F${B}(дв[аіе]|три|чотири|п.ять|шість|\\d{1,2}|two|three|four|five|six)\\s+(варіант|фото|картин|зображен|версі|логотип|ескіз|option|variant|version|image|picture|logo|photo)")
    /** "зроби так", "як на фото", "like this" — only meaningful with an attached photo. */
    private val likeThis = Regex("$F(${B}(зроби|зробиш|покажи|скинь|давай)\\s+(так|отак|таке|такий|таку)${B}|так само|як (тут|на фото|на цьому фото|на цій фотці|на знімку|на картинці)|${B}ось так${B}|${B}повтори(ти)?${B}|${B}сделай как|${B}как на (фото|этом фото)|like (this|that)|this way|${B}recreate${B}|${B}same as (this|in this)|${B}repeat (this|it)${B})")

    /**
     * An attached photo the user wants the character to be in («зроби як на цьому фото», «повтори
     * з Галею»): it sets the composition, pose, clothes and place of a NEW character photo, while
     * the face comes from the character's own references. Not an edit of the attachment: editing
     * it kept the stranger's face and body. An edit verb aimed at the photo still edits it.
     */
    fun composesFromAttachment(text: String): Boolean = likeThis.containsMatchIn(text) && !edit.containsMatchIn(text)
    private val raw = Regex("$F(${B}raw${B}|${B}сир(е|ий|а)${B}|без обробки|звичайн\\w* (фото|знімок|телефон)|фото з телефону|на телефон|телефонн\\w* (фото|камер)|phone photo|ordinary phone|unprocessed|unedited|snapshot)")
    private val cinematic = Regex("$F(кінематограф|кіношн|cinematic|film still)")
    private val editorial = Regex("$F(editorial|журнальн|фешн|fashion shoot|студійн|studio shot)")
    /**
     * A short outfit/appearance fragment ("в купальнику", "відкритий живіт", "ззаду") — describes a
     * change to an existing photo's look, never a request on its own. Only checked where the caller
     * has already gated it on an active character photo ([RouterContext.activeImageIsCharacter]) plus
     * a short message, so the same words in an ordinary text reply are never affected.
     */
    private val outfitModifier =
        Regex(
            "$F(${B}купальник\\p{L}*${B}|${B}бікіні${B}|${B}білизн\\p{L}*${B}|${B}топлес\\p{L}*${B}|" +
                "відкрит(ий|а|е|і)\\s+\\p{L}+|оголен\\p{L}*|${B}гол(ий|а|і)${B}|" +
                "${B}ззаду${B}|${B}спереду${B}|${B}збоку${B}|" +
                "${B}(bikini|swimsuit|topless|shirtless|lingerie|nude)${B})"
        )

    /**
     * The user states the last character photo was wrong ("це не ти", "не схожа", "це не те") —
     * not itself a request (the character may want to apologise/respond first), but it marks the
     * photo as rejected so a short follow-up ("давай", "скидай", "ще раз") is understood as asking
     * for another one instead of falling through to the text model. See [RouterContext.pendingImageCorrection].
     */
    private val rejectionStatement =
        Regex("$F(${B}це не ти${B}|не схож[аиіий]+${B}|це не те${B}|${B}не те${B}|${B}не (та|той)${B}|not you${B}|doesn.t look like you|that.s not you|isn.t you${B})")

    /** An explicit ask to redo the character's last photo ("перероби", "зроби нормально") — this one is
     *  an imperative on its own and routes directly whenever a character photo is active. */
    private val redoCommand =
        Regex("$F(перероби(ш|ть)?${B}|переробити${B}|зроби (нормально|по.людськи|правильно|краще|заново)${B}|redo (it|that)${B}|do (it|that) (properly|again|right)${B})")

    /**
     * Ambiguous one-word continuations ("давай", "скидай", "ще раз", "спробуй ще") — too generic to
     * mean "generate an image" on their own; only consulted when [RouterContext.pendingImageCorrection]
     * is already true, i.e. the previous turn just rejected the active character photo.
     */
    private val correctionRetry = Regex("$F${B}(давай|спробуй|скидай|скинь|ще( ж| раз)?|іще( раз)?)${B}")

    /** Elliptical scene delta immediately after a delivered photo or pending photo action. */
    private fun sceneOnlyFollowUp(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size !in 1..6 || !TurnConstraints.from(text).hasSceneChange || outfitModifier.containsMatchIn(text)) return false
        // A full statement about the character's present location updates conversation state;
        // an elliptical location fragment after a delivered photo requests another frame.
        if (Regex("$F${B}(ти|вона|він|you|she|he)${B}").containsMatchIn(text)) return false
        return Regex("$F^\\s*(а\\s+)?(тепер|ще|з|із|у|в|на|from|in|at)${B}").containsMatchIn(text)
    }

    /** The message states that the previous character photo was wrong. */
    fun rejectsLastPhoto(text: String) = rejectionStatement.containsMatchIn(text)

    fun style(text: String): String? =
        when {
            raw.containsMatchIn(text) -> "RAW_PHONE"
            cinematic.containsMatchIn(text) -> "CINEMATIC"
            editorial.containsMatchIn(text) -> "EDITORIAL"
            else -> null
        }

    fun count(text: String): Int {
        val word = count.find(text)?.groupValues?.get(1)?.lowercase() ?: return 1
        return (word.toIntOrNull() ?: when {
            word.startsWith("дв") || word == "two" -> 2
            word == "три" || word == "three" -> 3
            word == "чотири" || word == "four" -> 4
            word.startsWith("п") || word == "five" -> 5
            else -> 6
        }).coerceIn(1, 4)
    }

    /** True when the words alone describe the picture (subject present, no pointer back to context). */
    fun selfContained(text: String): Boolean {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size < 3) return false
        if (reference.containsMatchIn(text) || continuation.containsMatchIn(text) || sameSubjectRx.containsMatchIn(text) || modifyVerb.containsMatchIn(text)) return false
        // Strip the command and the medium; what remains must still say what to depict.
        val content = words.filterNot { create.matches(it) || visualNoun.containsMatchIn(it) || it.length <= 2 }
        return content.size >= 2
    }

    /** "ще одне", "з іншого ракурсу", "та сама"… — the request continues the previous shot. */
    fun continues(text: String) = strongContinuation.containsMatchIn(text) || modifyVerb.containsMatchIn(text)

    /** Reuse the existing subject grammar when deciding whether a bare Character photo request
     * has an explicit Character subject. No new language-specific trigger list is introduced. */
    fun explicitlyNamesCharacterAsSubject(text: String) = self.containsMatchIn(text)

    /** The character herself as the picture («покажи себе», «твоє фото», «селфі»); a bare «ти»/"you" is the one who acts, not the picture. */
    fun namesCharacterAsPicture(text: String) = selfObject.containsMatchIn(text)

    /**
     * What keeps a command from being plain: a negation anywhere («Не роби фото», «Скинь фото. Хоча ні»), a question, a condition
     * or a time other than now, quoted or reported words. Such a turn is read by the decision (the user, 2026-10-27: «Навіть пряма
     * команда може бути запереченням, цитатою або частиною іншого прохання»).
     */
    private val notPlain = Regex("(?iu)(\\?|[«»\"“”:]|(?<![\\p{L}])(не|ні|ни|нє|нет|no|not|don't|dont|never|ніколи|якщо|коли|як тільки|потім|пізніше|згодом|завтра|ввечері|увечері|вечером|если|когда|потом|if|when|later|tomorrow|tonight)(?![\\p{L}]))")
    private val herself = Regex("(?iu)(?<![\\p{L}])(себе|yourself)(?![\\p{L}])")
    private val wordRx = Regex("[\\p{L}\\p{N}'’ʼ]+")

    /** The turn opens with [verb]: only an address or a connective comes before it («Анюш, скинь…», «А тепер зроби…»). */
    private fun opensWith(verb: Regex, text: String, characterName: String?): Boolean {
        val first = verb.find(text) ?: return false
        return wordRx.findAll(text.substring(0, first.range.first).lowercase()).all { it.value in LEAD_WORDS || MediaAuthorization.isAddress(it.value, characterName) }
    }

    /**
     * A plain command for her picture, the fast path that needs no decision: the turn opens with a verb said to her that makes, shows
     * or sends a picture, and names the picture or herself, with nothing that could turn it into something else — «Зроби селфі»,
     * «Покажи себе», «[приватна репліка вилучена]», «Скинь фото з роздягальні». Every other turn about a picture is read by the decision
     * from the conversation, and its answer stands: «Фото класне киць )» (ROUTE-20, Pixel 10, 8.1.12, 2026-10-27 18:40) named the
     * picture, the decision read praise, and the word rules made two photos over it.
     */
    fun plainPictureCommand(text: String, characterName: String?): Boolean {
        val t = text.trim()
        if (notPlain.containsMatchIn(t) || !commands(t) || !opensWith(create, t, characterName)) return false
        // A verb that makes a picture of anything («Згенеруй фото міста», «Намалюй кота») is plainly hers only when it names her as
        // the picture; whose picture it is otherwise is the decision's to read. A verb said to her that sends, shows or takes a
        // photo asks for hers.
        if (opensWith(makesAnyPicture, t, characterName)) return namesCharacterAsPicture(t)
        return (CharacterIntentDecisionPolicy.namesPhoto(t) && photoIsTheWholeObject(t, characterName)) || herself.containsMatchIn(t)
    }

    private val photoWord = Regex("$F(?<![\\p{L}])(${CharacterIntentDecisionPolicy.PHOTO_NOUN_STEMS})(?![\\p{L}])")
    private val tokenRx = Regex("[\\p{L}\\p{N}'’]+")
    /** Words that may stand around «фото» in a plain command for her photo: who gets it, which one, how polite. */
    private val aroundPhoto = setOf("мені", "мне", "me", "a", "an", "the", "свою", "своє", "свої", "свое", "твоє", "твою", "твої", "твое", "your", "yours",
        "нове", "нову", "новое", "new", "ще", "еще", "ещё", "одне", "одну", "one", "more", "another", "please", "pls", "будь", "ласка", "пожалуйста", "зараз",
        "сейчас", "now", "пліз", "плиз", "хоч", "хоть", "якесь", "какое-нибудь", "some", "якусь", "кохана", "люба", "зай", "зайка", "киця", "сонце")
    /** What may follow «фото» and still describe her photo: a place, clothes, a moment («в сукні», «з кухні», "in the kitchen"). */
    private val describes = setOf("в", "у", "на", "біля", "з", "із", "зі", "у", "во", "в", "с", "со", "возле", "около", "in", "on", "at", "with", "from", "near", "без", "without")

    /**
     * RTE-06 (audit 9.5.0): a plain command for her photo has nothing else for «фото» to be — «Покажи фото мамі», «Роби що хочеш з тими
     * фото», "delete those photos", «Скинь фото кота» named someone or something else and went to her paid photo with no decision.
     */
    private fun photoIsTheWholeObject(text: String, characterName: String?): Boolean {
        val words = tokenRx.findAll(text.lowercase()).map { it.value }.toList()
        val at = words.indexOfFirst { photoWord.matches(it) }.takeIf { it >= 0 } ?: return false
        val name = characterName.orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
        // Her name in any case: «Марино», «Оксано» before the verb are her name, not words about the photo.
        fun herName(w: String) = w in name || name.any { n -> n.length >= 4 && w.length >= 4 && w.take(4) == n.take(4) }
        val before = words.take(at).filterNot(::herName).drop(1)
        if (before.any { it !in aroundPhoto }) return false
        val after = words.drop(at + 1).filterNot { herName(it) || it in aroundPhoto }
        return after.isEmpty() || after.first() in describes || herBody.matches(after.first())
    }

    /** «фото попи», «фото ніжок», "a photo of your legs": her own body after «фото» is still her photo (ROUTE-20 beside RTE-06). */
    private val herBody = Regex("(?iu)(?:поп(?:а|и|у|і|ки|ку|очки|очку)|сідниц\\p{L}*|груд\\p{L}*|цицьк\\p{L}*|сиськ\\p{L}*|ніг|ніжок|ніжк\\p{L}*|ног\\p{L}*|стег\\p{L}*|" +
        "живот\\p{L}*|спин\\p{L}*|плеч\\p{L}*|облич\\p{L}*|личк\\p{L}*|губ\\p{L}*|тіл\\p{L}*|тела|тело|фігур\\p{L}*|волосс\\p{L}*|себе|тебе|ступн\\p{L}*|" +
        "butt|ass|boobs|tits|breasts?|legs?|feet|body|face|back)")

    private val makesAnyPicture = Regex("$F${B}(згенеруй|згенеруйте|генеруй|створи|створіть|намалюй|намалюйте|візуалізуй|зобрази|draw|generate|create|render|paint|design|visuali[sz]e|sketch|imagine)${B}")

    private val editOpening = Regex("$F${B}(візьми|використай|зміни|змініть|поміняй|заміни|прибери|видали|додай|редагуй|перероби|поверни|зроби|use|take|edit|change|replace|remove|add|make)${B}")

    /**
     * A plain command to change a photo the user points at («Візьми те фото і зміни сукню»). «Ти як на тому фото гарна» points at a
     * photo and commands nothing: it was an edit of her photo started with no decision (ROUTE-20).
     */
    fun plainEditCommand(text: String, characterName: String?): Boolean {
        val t = text.trim()
        return !notPlain.containsMatchIn(t) && edit.containsMatchIn(t) && ImageReferentResolver.hasTargetedReference(t) && opensWith(editOpening, t, characterName)
    }

    private val LEAD_WORDS = setOf("а", "і", "й", "и", "ну", "тепер", "теперь", "ось", "от", "вот", "ще", "ещё", "еще", "так", "ок", "окей", "ok", "okay", "now", "and", "so", "then", "also", "та", "також", "тоже")

    /** Words that make a sentence ask for something (uk/ru/en), besides an imperative verb. */
    /** A photo already taken, asked about: the verb in the past («фоткав», «сфотографувала», «знімав») or «хто/хтось … фот». */
    private val aboutTakenPhoto = Regex("(?iu)(?<![\\p{L}])(?:с?фотк(?:ав|ала|али|ало)|с?фотографув(?:ав|ала|али|ало)|зніма(?:в|ла|ли)|зня(?:в|ла|ли)|фотографировал\\p{L}*|снимал\\p{L}*)(?![\\p{L}])|(?<![\\p{L}])(?:хто|хтось|кто|who)(?![\\p{L}])[^.!?]*фот")
    private val pastPhotoVerb = Regex(
        "$F${B}(?:роби(?:ла|в|ли|ло)|зроби(?:ла|в|ли|ло)|скида(?:ла|в|ли|ло)|скину(?:ла|в|ли|ло)|" +
            "надсила(?:ла|в|ли|ло)|надісла(?:ла|в|ли|ло)|присыла(?:ла|л|ли|ло)|присла(?:ла|л|ли|ло)|" +
            "дела(?:ла|л|ли|ло)|сдела(?:ла|л|ли|ло)|" +
            "с?фотка(?:ла|в|ли|ло)(?:с[яь])?|с?фотографува(?:ла|в|ли|ло)(?:с[яь])?|зніма(?:ла|в|ли|ло)(?:с[яь])?|зня(?:ла|в|ли|ло)(?:с[яь])?|" +
            "фотографировал\\p{L}*|снимал\\p{L}*|took|taken|sent|made|snapped|shot)${B}"
    )
    private val clauseNegationRx = Regex(
        "$F${B}(?:не|ні|нет|ніколи|никогда|немає|never|not|didn'?t|did\\s+not|haven'?t|have\\s+not)${B}"
    )

    /**
     * True when the turn remarks on, asks about, or reminds the character of a photo already taken in the past
     * («ти ж вдома он фото робила», «Тебе хтось фоткав») without requesting a new photo or complaining of a missing one.
     */
    fun refersToAlreadyTakenPhoto(text: String): Boolean {
        val t = text.trim()
        if (t.isBlank()) return false
        if (create.containsMatchIn(t) || drawVerb.containsMatchIn(t) || edit.containsMatchIn(t) ||
            redoCommand.containsMatchIn(t) || strongContinuation.containsMatchIn(t) ||
            (discretion.containsMatchIn(t) && visualNoun.containsMatchIn(t)) ||
            requestMarker.containsMatchIn(t)
        ) return false
        val notNegatedPastPhoto = aboutTakenPhoto.findAll(t).any { m ->
            val clauseStart = t.lastIndexOfAny(charArrayOf('.', '!', '?', ',', ';', '\n'), startIndex = m.range.first).let { if (it < 0) 0 else it + 1 }
            val beforeVerb = t.substring(clauseStart, m.range.first)
            !clauseNegationRx.containsMatchIn(beforeVerb)
        }
        if (notNegatedPastPhoto) return true
        if (!characterPhotoNoun.containsMatchIn(t)) return false
        return pastPhotoVerb.findAll(t).any { m ->
            val clauseStart = t.lastIndexOfAny(charArrayOf('.', '!', '?', ',', ';', '\n'), startIndex = m.range.first).let { if (it < 0) 0 else it + 1 }
            val beforeVerb = t.substring(clauseStart, m.range.first)
            !clauseNegationRx.containsMatchIn(beforeVerb)
        }
    }

    private val requestMarker = Regex("(?iu)(?<![\\p{L}])(хочу|хочеш|хотів би|хотіла б|хотілося б|можна|можеш|можете|зможеш|давай|будь ласка|прошу|хочется|можно|можешь|пожалуйста|please|i want|i'd like|can you|could you|would you|let me see)(?![\\p{L}])")

    fun route(text: String, ctx: RouterContext): RoutedIntent {
        val t = text.trim()
        // Deterministic safety net, checked before any positive rule: an explicit negative photo/
        // image instruction must never route direct into image generation, and must never be left to
        // an ambiguous confidence score the text model could override either way (see negatesPhoto).
        if (cancelsImageAction(t, ctx.pendingCharacterPhoto || ctx.pendingImageCorrection || ctx.lastImageFailed)) return RoutedIntent(ImageIntent.TEXT_RESPONSE, 1.0, "cancels current image action")
        val style = style(t)
        val n = count(t)
        val character = ctx.type == ConversationType.CHARACTER
        val hasImage = ctx.hasActiveImage || ctx.attachedImages > 0
        // In an ordinary chat a change is the image's when the words name a picture, or right after it unless they name something
        // else: «Виправ помилку в коді» long after an image was a paid edit of it (RTE-02).
        val aboutImage = character || ctx.forceImage || ctx.attachedImages > 0 || visualNoun.containsMatchIn(t) || ctx.lastTurnWasImage && !NOT_IN_A_PICTURE.containsMatchIn(t)
        val isEdit = hasImage && edit.containsMatchIn(t) && aboutImage
        val afterImage = ctx.lastTurnWasImage || ctx.photoInExchange
        val same = sameSubjectRx.containsMatchIn(t)
        val isReplay = ctx.attachedImages == 0 && !negatedReplay.containsMatchIn(t) && !nonVisualObject.containsMatchIn(t) && !textVerb.containsMatchIn(t) &&
            (replayCommand.containsMatchIn(t) || redoCommand.containsMatchIn(t))
        val isCorrectionRetry = ctx.attachedImages == 0 && !negatedReplay.containsMatchIn(t) && !textVerb.containsMatchIn(t) &&
            correctionRetry.containsMatchIn(t) && t.split(Regex("\\s+")).filter { it.isNotBlank() }.size <= 3
        val isContinue = (ctx.hasActiveImage || ctx.lastTurnWasImage) && (same || continuation.containsMatchIn(t))
        val previousImage = aboutImage && (ctx.hasActiveImage || ctx.lastTurnWasImage) && Regex("(?iu)(попередн[\\p{L}]*|минул[\\p{L}]*|previous|prior)\\s*(фото|зображенн[\\p{L}]*|кадр|варіант)?").containsMatchIn(t) && Regex("(?iu)(поверни|візьми|використай|зроби|редагуй|редагувати|return|use|edit|back)").containsMatchIn(t)
        // «ти так само гарна, як учора» is a remark: «так само» without a command about the photo
        // (ShotCommands.commands) continues it only as a bare follow-up of a few words.
        val remark = ShotCommands.Kind.SAME in ShotCommands.of(t) && !ShotCommands.commands(t) && t.split(Regex("\\s+")).count { it.isNotBlank() } > 3
        val isStrongContinue = (ctx.hasActiveImage || ctx.lastTurnWasImage) && !remark && !nonVisualObject.containsMatchIn(t) &&
            (same || strongContinuation.containsMatchIn(t) || previousImage)
        val generic = genericSubject.containsMatchIn(t)
        val imperative = create.containsMatchIn(t)
        val noun = visualNoun.containsMatchIn(t)
        // A discretion phrase chooses the details of a named picture, not permission to buy one.
        // Without a picture noun even a recent photo is only context for the semantic decision.
        val discretionary = discretion.containsMatchIn(t) && noun
        val wantsCharacter = character && !generic && (self.containsMatchIn(t) || characterPhotoNoun.containsMatchIn(t) || discretionary)
        val contained = selfContained(t)
        fun r(i: ImageIntent, c: Double, why: String) = RoutedIntent(i, c, why, n, style, contained && !i.isFollowUp)

        // A read-only request for a specific successful artifact is resolved by FlaK's scoped
        // history, with no paid image call. Edit/generation language below remains separate.
        if (ImageReferentResolver.pointsAtPicture(t, afterImage) && !ImageReferentResolver.isFreshDescription(t) && showExisting.containsMatchIn(t) &&
            !edit.containsMatchIn(t) && !drawVerb.containsMatchIn(t))
            return r(ImageIntent.IMAGE_LOOKUP, 1.0, "shows an existing successful image")

        // The user, 2026-12-03: short asks for her photo in UK, EN and RU, each the whole message — so «хочу ще кави», «дай ще одну
        // ідею» or «зроби інакше цей макет» never match; «зроби інакше» is a new frame (angle, pose, setting), never the same shot.
        if (character && SHOW_SELF.matches(t)) return r(ImageIntent.CHARACTER_PHOTO, 0.95, "photo of the current character")
        val herPhotoNear = ctx.activeImageIsCharacter && (ctx.lastTurnWasImage || ctx.photoInExchange || ctx.hasActiveImage)
        if (character && herPhotoNear && (MORE_OF_HER.matches(t) || DIFFERENTLY.matches(t)))
            return r(ImageIntent.CHARACTER_PHOTO, 0.95, "photo of the current character").copy(shotRelation = ShotRelation.ANOTHER_FRAME)
        // «imagine I'm there…», «уяви що я поруч», «представь это»: role-play in a character chat, not /imagine (2026-12-03:
        // the turn went to the image path and she never answered).
        if (character && !noun && IMAGINE_PLAY.containsMatchIn(t)) return r(ImageIntent.TEXT_RESPONSE, 0.9, NOT_A_PICTURE)
        // Coffee, an idea, advice, a text or a mockup is what these short words are about, not a picture.
        if (!noun && !isEdit && !self.containsMatchIn(t) && NON_PHOTO_OBJECT.containsMatchIn(t)) return r(ImageIntent.TEXT_RESPONSE, 0.9, NOT_A_PICTURE)

        // A selected/attached image is the edit base. It outranks the generic Character-photo
        // noun and the latest delivered image; a deictic edit cannot become NEW_IMAGE or search.
        if (ctx.attachedImages > 0 && isEdit && ImageReferentResolver.pointsToAttachedImage(t))
            return r(if (character && self.containsMatchIn(t)) ImageIntent.CHARACTER_IMAGE_EDIT else ImageIntent.EDIT_IMAGE,
                1.0, "edits the attached image")

        if (ctx.forceImage)
            return when {
                character && !generic && isEdit && ctx.activeImageIsCharacter -> r(ImageIntent.CHARACTER_IMAGE_EDIT, 1.0, "image mode; edit of the character photo")
                character && !generic -> r(ImageIntent.CHARACTER_PHOTO, 1.0, "image mode in a character chat")
                isEdit -> r(ImageIntent.EDIT_IMAGE, 1.0, "image mode; change to the current image")
                isContinue -> r(ImageIntent.CONTINUE_IMAGE, 1.0, "image mode; continues the current image")
                else -> r(ImageIntent.GENERATE_IMAGE, 1.0, "image mode")
            }

        // Attached documents without an explicit image noun/draw verb belong to text + file tools (e.g. create_file),
        // never hijacked by an active image's edit/continue heuristics ("зроби такий же або зміни").
        if (ctx.attachedDocuments > 0 && ctx.attachedImages == 0 &&
            !noun && !drawVerb.containsMatchIn(t) && !photographsUser.containsMatchIn(t) && !characterPhotoNoun.containsMatchIn(t))
            return r(ImageIntent.TEXT_RESPONSE, 0.9, "attached document without explicit image request")

        val asksHow = howTo.containsMatchIn(t)
        val startsAsQuestion = question.containsMatchIn(t) && !create.containsMatchIn(t.substringBefore(' ')) ||
            imperative && questionAfterAddress(t, ctx.characterName)
        // "How do I make a logo?", "What is a selfie?" — talking about images, not asking for one.
        if (asksHow) return r(ImageIntent.TEXT_RESPONSE, 0.8, "how-to / definition question")
        // A request phrased as a question asks the assistant whether/how to share a picture;
        // the user has not yet issued an image action. An explicit image imperative still acts.
        if (asksWhetherToShareImage(t))
            return r(ImageIntent.TEXT_RESPONSE, 0.9, "question about sharing an image")
        if (startsAsQuestion && !(imperative && noun) && !look.containsMatchIn(t)) return r(ImageIntent.TEXT_RESPONSE, 0.8, "question about the topic")
        if (textVerb.containsMatchIn(t) && !noun) return r(ImageIntent.TEXT_RESPONSE, 0.8, "asks for text")

        // A targeted successful image is an edit base. The shared history resolver will verify the
        // target and fail explicitly if it cannot resolve it; routing never substitutes the latest.
        if (ctx.hasActiveImage && ImageReferentResolver.pointsAtPicture(t, afterImage) && !ImageReferentResolver.isFreshDescription(t) &&
            !(ctx.attachedImages > 0 && composesFromAttachment(t)) &&
            Regex("(?iu)(візьми|використай|зміни|редагуй|перероби|поверни|зроби|як на|use|take|edit|change|make|back)").containsMatchIn(t))
            return r(if (character && !generic) ImageIntent.CHARACTER_IMAGE_EDIT else ImageIntent.EDIT_IMAGE, 0.95, "explicit successful-image reference")

        // A referent without an executable action is a discussion of the existing image.
        // Fresh scene descriptions and explicit edit/return instructions above stay executable.
        if (ImageReferentResolver.hasTargetedReference(t) && !ImageReferentResolver.isFreshDescription(t) &&
            !imperative && !edit.containsMatchIn(t) && !drawVerb.containsMatchIn(t) && !previousImage &&
            !(ctx.attachedImages > 0 && composesFromAttachment(t)))
            return r(ImageIntent.TEXT_RESPONSE, 0.9, "discusses an existing image without requesting an action")

        // "Оце твоє фото. Люблю його" + an attached photo: a statement that the photo IS the
        // character (it becomes a canonical reference), not a request to generate a new one.
        if (character && ctx.attachedImages > 0 && !imperative && !likeThis.containsMatchIn(t) && ReferenceModes.explicitIdentity(t))
            return r(ImageIntent.TEXT_RESPONSE, 0.9, "identity statement about the attached photo")
        // Sharing a photo ("ось фото мого кота") without asking for one is a message, not an order.
        if (character && ctx.attachedImages > 0 && !imperative && !likeThis.containsMatchIn(t) && !isEdit && !isStrongContinue)
            return r(ImageIntent.TEXT_RESPONSE, 0.8, "the user shares a photo; no request for a new one")
        // An attached photo + "зроби так / як на фото": a picture from that reference.
        val fromAttachment = ctx.attachedImages > 0 && !generic && (likeThis.containsMatchIn(t) || (imperative && (noun || selfCommand(t))))
        if (character) {
            // «Сфоткай мене», "a photo of me": the user is the one photographed. «Сфоткай» shares «фот» with the photo noun,
            // so every «сфоткай X» was a direct photo of the character (ROUTE-07, Character System 5.0 research); who it would
            // show is the decision's (`depicts` USER → words, CHARACTER → her photo), never the words'.
            if (photographsUser.containsMatchIn(t) && !selfObject.containsMatchIn(t))
                return r(ImageIntent.GENERATE_IMAGE, 0.6, "a picture of the user; the decision reads who it would show")
            // A reminder or question about a photo already taken («ти ж вдома он фото робила», «Тебе хтось фоткав»)
            // stays conversational text even when a pending photo slot is active.
            if (refersToAlreadyTakenPhoto(t))
                return r(ImageIntent.TEXT_RESPONSE, 0.9, "a question about a photo already taken")
            // A short location/outfit correction after a *recorded* undelivered photo action is
            // still an image action. The pending operation comes from persisted route metadata;
            // the current turn contributes typed attributes rather than a phrase-specific retry.
            if (!generic && ctx.pendingCharacterPhoto && (imperative || !TurnConstraints.from(t).isEmpty) && !textVerb.containsMatchIn(t))
                return r(ImageIntent.CHARACTER_PHOTO, 0.9, "updates an undelivered character photo request")
            if (!generic && ctx.lastTurnWasImage && sceneOnlyFollowUp(t))
                return r(ImageIntent.CHARACTER_PHOTO, 0.9, "new character frame with a scene delta")
            // Rejection/regeneration continuation: the previous turn already said the last photo was
            // wrong (or this message says so and asks to redo it directly) — route straight back to a
            // fresh character photo instead of letting an ambiguous "давай"/"скидай" fall to the text
            // model, which has no reason to think a picture was asked for. The identity rule holds
            // for free here: CHARACTER_PHOTO always builds from the canonical face reference, never
            // from the rejected photo (see character() in Visual.kt).
            if (!generic && (ctx.activeImageIsCharacter || ctx.lastImageFailed) && redoCommand.containsMatchIn(t)) return r(ImageIntent.CHARACTER_PHOTO, 0.95, "asks to redo the character's last photo")
            if (!generic && ctx.lastImageFailed && (isReplay || isCorrectionRetry)) return r(ImageIntent.CHARACTER_PHOTO, 0.9, "retries the failed character photo")
            if (!generic && ctx.activeImageIsCharacter && ctx.pendingImageCorrection && isCorrectionRetry)
                return r(ImageIntent.CHARACTER_PHOTO, 0.9, "regenerates the character photo after the previous one was rejected")
            if (fromAttachment && !isEdit) return r(ImageIntent.CHARACTER_PHOTO, 0.9, "photo of the character from the attached reference")
            if (wantsCharacter && isEdit && ctx.activeImageIsCharacter) return r(ImageIntent.CHARACTER_IMAGE_EDIT, 0.9, "change to the character's last photo")
            // A picture noun alone asks for a photo only as a short fragment («Character 2 фото», «фото?») or
            // with a request («хочу фото», «можна фото», «please, a photo»); in a longer sentence
            // without one it is talk about a photo («я бачив твоє фото, класне», «я вчора
            // фотографувався на паспорт»), which started a paid character photo on Pixel 10 tests.
            val words = t.split(Regex("[\\s,!:;.]+")).filter { it.isNotBlank() }
            val name = ctx.characterName.orEmpty().lowercase()
            // «фото в парку», «Character 2, селфі з кавою»: the request opens with the picture noun.
            // Leading connectives and the address do not count: «а тепер фото на кухні», «Галь, ну фото з моря».
            // BACKLOG (names of several words or with digits): «Character 2 фото», «Anna Maria, селфі» — every word of her name is the
            // address, the digit too; the first three letters of the whole name stopped at its second word.
            val nameWords = name.split(Regex("[\\s·\\-_(),]+")).filter { it.isNotBlank() }
            val lead = words.dropWhile { w -> w.lowercase().let { lw -> lw in LEAD_WORDS ||
                nameWords.any { n -> lw == n || n.length >= 3 && lw.startsWith(n.take(3)) } } }
            val opensWithNoun = lead.firstOrNull()?.let { visualNoun.containsMatchIn(it) } == true
            // A question about a photo already taken — who took it, did someone take it — is talk about that photo: «Тебе хтось
            // фоткав» (three words, «фоткав» read as the picture noun) started a new paid photo (Pixel 10, 6.0.0-rc.2, 10:55).
            if (!imperative && !discretionary && aboutTakenPhoto.containsMatchIn(t))
                return r(ImageIntent.TEXT_RESPONSE, 0.9, "a question about a photo already taken")
            val praiseComment = Regex("$F${B}(красив\\p{L}*|гарн\\p{L}*|класн\\p{L}*|чудов\\p{L}*|супер\\p{L}*|крут\\p{L}*|мил\\p{L}*|ніжн\\p{L}*|гаряч\\p{L}*|сексуальн\\p{L}*|красивое|хорошее|классное|отличное|супер|крутое|nice|good|great|beautiful|lovely|cute|hot|amazing|pretty)\\s+(фот\\p{L}*|світлин\\p{L}*|знім\\p{L}*|селфі|кадр\\p{L}*|картинк\\p{L}*|photo\\p{L}*|pic\\p{L}*|picture\\p{L}*|selfie\\p{L}*|shot)${B}")
            val praiseMatch = praiseComment.find(t)
            val praisedTail = praiseMatch?.let { t.substring(it.range.last + 1).trim() }.orEmpty()
            val opensWithPraise = praiseMatch != null && lead.firstOrNull()?.let { w -> praiseMatch.value.startsWith(w, ignoreCase = true) } == true
            val sceneAfterPraise = opensWithPraise && praisedTail.isNotBlank() && (
                !TurnConstraints.aboutCharacter(t).isEmpty ||
                    Regex("(?iu)(?<![\\p{L}])(в|у|на|біля|під|поряд|коло|з|зі|і[з]?|до|без|in|on|at|by|near|with|without|from|wearing)(?![\\p{L}])\\s+\\p{L}{2,}").containsMatchIn(praisedTail)
                )
            if (!imperative && !discretionary && !isStrongContinue && !requestMarker.containsMatchIn(t) && style == null && praiseMatch != null && !sceneAfterPraise)
                return r(ImageIntent.TEXT_RESPONSE, 0.9, "praise or comment about a photo")
            val nounAsks = noun && (words.size <= 3 || opensWithNoun || requestMarker.containsMatchIn(t) || style != null || isStrongContinue || sceneAfterPraise)
            if (wantsCharacter && (imperative && (noun || selfCommand(t)) || nounAsks || discretionary)) return r(ImageIntent.CHARACTER_PHOTO, if (imperative || style != null || isStrongContinue || discretionary) 0.95 else 0.85, if (discretionary) "the user leaves scene/pose/outfit to the character's own discretion" else "photo of the current character")
            if (!generic && isStrongContinue && ctx.activeImageIsCharacter) return r(ImageIntent.CHARACTER_PHOTO, 0.9, "another photo continuing the character's scene")
            if (!generic && isEdit && ctx.activeImageIsCharacter) return r(ImageIntent.CHARACTER_IMAGE_EDIT, 0.85, "change to the character's last photo")
            // "в купальнику", "відкритий живіт", "ззаду" after an active character photo: an outfit/
            // pose modifier to that same photo, not a new topic — but the same fragment with no active
            // photo (activeImageIsCharacter false) falls straight through to the ordinary text path.
            if (!generic && ctx.activeImageIsCharacter && outfitModifier.containsMatchIn(t) && t.split(Regex("\\s+")).filter { it.isNotBlank() }.size <= 6)
                return r(ImageIntent.CHARACTER_IMAGE_EDIT, 0.9, "outfit/appearance change to the character's active photo")
        }
        if (ctx.lastImageFailed && (isReplay || isCorrectionRetry)) return r(ImageIntent.GENERATE_IMAGE, 0.9, "retries the failed image request")
        if (isEdit) return r(ImageIntent.EDIT_IMAGE, 0.85, "change to the current image")
        if (!character && ctx.lastTurnWasImage && sceneOnlyFollowUp(t)) return r(ImageIntent.GENERATE_IMAGE, 0.85, "new frame with a scene delta")
        if (previousImage) return r(ImageIntent.CONTINUE_IMAGE, 0.9, "returns to an earlier successful image")
        if (fromAttachment && likeThis.containsMatchIn(t)) return r(ImageIntent.GENERATE_IMAGE, 0.85, "picture from the attached reference")
        // In a character chat "тепер ти вдома" is a scene statement, not a new picture.
        // In an ordinary chat a cue alone («ще», «так само») continues the picture only while it is the latest reply: an image
        // delivered earlier made «ще» after a code answer its next frame (ROUTE-21, the user, 2026-10-30). The picture named
        // in the words, or its subject pointed at («її ж»), still continues it.
        if ((ctx.hasActiveImage || ctx.lastTurnWasImage) && isReplay) return r(ImageIntent.CONTINUE_IMAGE, 0.85, "repeats the current visual task")
        val continues = if (character) isStrongContinue else isContinue && (same || noun || ctx.lastTurnWasImage)
        if (continues && (noun || imperative || t.split(' ').size <= 6)) return r(ImageIntent.CONTINUE_IMAGE, 0.85, "continues the current visual task")
        if (imperative && noun) return r(ImageIntent.GENERATE_IMAGE, 0.9, "explicit request for a picture")
        if (drawVerb.containsMatchIn(t)) return r(ImageIntent.GENERATE_IMAGE, 0.9, "drawing / generation verb")
        if (imperative && look.containsMatchIn(t)) return r(ImageIntent.GENERATE_IMAGE, 0.85, "asks to see how something would look")
        // In a character chat a bare «Зроби» answers the latest line (an offer, a question, a scene), not the last picture
        // somewhere in the recent turns: a candidate for the decision, never an action of its own (semantic audit).
        // In an ordinary chat the visual talk is the user's own lines; the latest reply's offer of a picture counts too (ROUTE-22).
        if (doIt.matches(t) && (ctx.lastTurnWasImage || ctx.visualTopic || !character && ctx.latestReplyOffersPicture)) return r(if (ctx.hasActiveImage && ctx.lastTurnWasImage) ImageIntent.CONTINUE_IMAGE else ImageIntent.GENERATE_IMAGE,
            if (character) 0.6 else 0.8, if (character) "short command; the decision reads what it answers" else "short command after a visual discussion")
        if (noun && !imperative && t.split(Regex("\\s+")).size <= 6 && (ctx.visualTopic || ctx.hasActiveImage)) return r(ImageIntent.GENERATE_IMAGE, 0.6, "mentions a picture; left to the model")
        if (imperative && noun.not() && ctx.visualTopic) return r(ImageIntent.GENERATE_IMAGE, 0.5, "possible image request; left to the model")
        return r(ImageIntent.TEXT_RESPONSE, 0.7, "no image request")
    }

    /**
     * A picture named in an offer. «картина» is left out: «загальна картина» is no picture (ROUTE-22); «картинка» is one.
     */
    private val offeredPicture = Regex("$F(фот|світлин|зображен|малюн|картинк|логотип|${B}лого${B}|ілюстрац|аватар|постер|плакат|банер|іконк|селфі|портрет|шпалер|обкладинк|скетч|ескіз|рендер|візуалізу|візуалізац|мокап|стікер|намалю|зобраз|" +
        "${B}image|${B}picture|${B}photo|illustrat|${B}logo|avatar|poster|banner|${B}icon|sketch|drawing|${B}draw|${B}render|mockup|artwork|sticker|visuali[sz])")
    private val offerWords = Regex("$F${B}(можу|могу|хочете|хочеш|хотите|хочешь|якщо (хочете|хочеш|треба|потрібно)|если (хотите|хочешь|нужно)|давайте|зроблю|згенерую|намалюю|створю|сделаю|нарисую|shall i|should i|want me to|i can|i could|would you like|do you want|let me know if)${B}")

    /**
     * The latest reply offers a picture: one of its last three sentences both offers («можу», «хочете», "shall I") and names a picture
     * or drawing. An offer ends a reply; a word earlier in it («картина» in its third line) is no offer (ROUTE-22).
     */
    fun offersPicture(reply: String): Boolean = reply.split(Regex("(?<=[.!?…])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        .takeLast(3).any { offerWords.containsMatchIn(it) && offeredPicture.containsMatchIn(it) }

    /** Whether recent user/assistant text is about something visual (used for "зроби" follow-ups). */
    fun visualTopic(recent: List<String>): Boolean = recent.takeLast(6).any { visualNoun.containsMatchIn(it) || look.containsMatchIn(it) || Regex("$F(колір|кольор|фон|стиль|дизайн|маскот|шрифт|інтер.єр|кухн|сукн|color|colour|background|style|design|mascot|font|interior|outfit)").containsMatchIn(it) }
}

/**
 * NEW SCENE vs CONTINUE SCENE for a character photo. A photo continues the previous scene only
 * when the user asks for it ("в тій самій сцені", "ще одне таке", "продовж", "з іншого ракурсу",
 * "де ти зараз" — the current scene by name, an edit of the last photo…); any other request starts a new scene — identity is kept, the old
 * scene (outfit, place, activity, an earlier roleplay or refused request) is not.
 */
object SceneMode {
    private const val F = "(?iu)"
    private val cont =
        Regex(
            F + "((в|у|на)\\s+т(ій|ому|ої|ій же|ому ж)\\s+(ж\\s+|же\\s+)?(сам(ій|ому|ої)\\s+)?(сцен|місц|кімнат|обстановц|локац)|т(у|ій|ієї) (ж|же|саму|самій|самої) сцен|" +
                "продовж|ще одн(е|у|а|ого)\\s+так|ще так(е|у|ий)|там же|там само|тут же|ще (одне |одну |раз )?(фото|селфі|знімок|кадр)|ще раз|повтори(?:-но)?|зроби (?:ще раз|знову)|" +
                "де ти зараз|що (ти )?(зараз )?робиш|як ти зараз виглядаєш|" +
                "same (scene|place|room|setting|spot)|continue|keep (the )?(scene|setting)|one more|another (one|photo|shot|pic)|try again|do (?:it|that) again|where are you( now)?|what are you doing)"
        )

    fun continues(text: String, intent: ImageIntent): Boolean =
        intent == ImageIntent.CHARACTER_IMAGE_EDIT || MultimodalIntentRouter.continues(text) || cont.containsMatchIn(text)
}
