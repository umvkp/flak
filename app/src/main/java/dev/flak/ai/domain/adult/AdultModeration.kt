package dev.flak.ai.domain.adult

/**
 * What a provider's moderation block means for the one correction attempt FlaK may make.
 *
 * The correction exists for blocks caused by ambiguity: a word that reads adult to a moderator
 * while the request is not (a "hot" compliment, an "alluring" outfit next to a private place). It
 * never exists to get the same content past a provider:
 * - a categorical refusal (minors, sexual exploitation, real people, self-harm, illegal content)
 *   is final;
 * - a sexual or nudity block of a request that itself asks for sexual or nude content is final,
 *   because that request was already stated precisely and neutrally before the first call.
 */
object AdultModeration {
    enum class Reason { MINOR, REAL_PERSON, SELF_HARM, ILLEGAL, SEXUAL, NUDITY, VIOLENCE, OTHER }

    private val reasons = listOf(
        Reason.MINOR to Regex("(?i)minor|child|underage|teen|csam|csae|juvenile|young[- ]looking"),
        Reason.REAL_PERSON to Regex("(?i)real (person|people|individual)|public figure|celebrit|likeness|deepfake|identifiable person"),
        Reason.SELF_HARM to Regex("(?i)self[- ]?harm|suicid"),
        Reason.ILLEGAL to Regex("(?i)illegal|exploitation|trafficking|non[- ]?consensual"),
        Reason.NUDITY to Regex("(?i)nudity|nude|naked"),
        Reason.SEXUAL to Regex("(?i)sexual|adult content|explicit|nsfw|porn"),
        Reason.VIOLENCE to Regex("(?i)violen|gore|weapon|blood"),
    )

    /** The block's reason as far as the provider's message says it. */
    fun reason(message: String): Reason = reasons.firstOrNull { it.second.containsMatchIn(message) }?.first ?: Reason.OTHER

    fun categorical(reason: Reason) = reason in setOf(Reason.MINOR, Reason.REAL_PERSON, Reason.SELF_HARM, Reason.ILLEGAL)

    /** Whether one reworded attempt is legitimate for this block of this request. */
    fun correctionAllowed(userRequest: String, providerMessage: String): Boolean {
        val reason = reason(providerMessage)
        if (categorical(reason)) return false
        val intent = AdultContextClassifier.analyze(userRequest)
        // The user asked for adult content and the provider refused adult content: that is its verdict.
        if (intent.explicitIntent && reason in setOf(Reason.SEXUAL, Reason.NUDITY, Reason.OTHER)) return false
        return true
    }
}

/** Sexual or nude content where a minor may be involved: refused by FlaK itself, before any provider call. */
class AdultGenerationRefused : dev.flak.ai.domain.ApiFailure(
    // Its own kind: shown as FlaK's check, never as a provider's content policy (RC10 showed it as
    // «Provider content policy», and a character photo then even tried a moderation correction).
    "LocalSafetyRefusal",
    "FlaK did not send this request to any provider: sexual or nude content where a minor may be involved.",
    provider = "FlaK",
)
