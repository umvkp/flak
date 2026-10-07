package dev.flak.ai.domain.visual

import org.json.JSONArray
import org.json.JSONObject

/**
 * Word boundary that behaves the same on the JVM and on Android (ICU) for Cyrillic and Latin text
 * (`\\b` differs between the two engines for non-ASCII letters).
 */
internal const val PORTABLE_BOUNDARY = "(?:(?<=[\\p{L}\\p{N}_])(?![\\p{L}\\p{N}_])|(?<![\\p{L}\\p{N}_])(?=[\\p{L}\\p{N}_]))"

/** Result of adapting one image prompt: what was sent, what changed and why (shown in details). */
data class Adaptation(
    val original: String,
    val adapted: String,
    val mode: AdaptationMode,
    val reasons: List<String> = emptyList(),
    /** True only for the single provider-specific clarification after an actual rejection. */
    val afterBlock: Boolean = false,
) {
    val changed get() = original != adapted

    fun toJson(): JSONObject =
        JSONObject()
            .put("mode", mode.name)
            .put("original", original)
            .put("adapted", adapted)
            .put("changed", changed)
            .put("reasons", JSONArray(reasons))
            .put("afterBlock", afterBlock)
}

/** Diagnostic signals only. The user's requested adult style is never silently downgraded. */
data class Signals(val adultStated: Boolean, val minorPossible: Boolean, val explicitContent: Boolean) {
    val sensualAdaptationAllowed get() = adultStated && !minorPossible && !explicitContent

    companion object {
        private const val F = "(?iu)"
        private const val B = PORTABLE_BOUNDARY
        private val minor =
            Regex(
                F + "$B" +
                    "(дитин|дитяч|дитя|дівчинк|хлопчик|малюк|підліт|підлітк|школяр|школярк|неповнолітн|ребён|ребен|девочк|мальчик|подрост|школьни|несовершеннолетн|" +
                    "${B}child|${B}children|${B}kid$B|${B}kids$B|${B}teen|${B}minor$B|underage|schoolgirl|schoolboy|${B}loli|${B}baby$B|toddler|preteen|juvenile)"
            )
        private val age = Regex("$F(\\d{1,3})\\s*(-?\\s*(річн|рок|років|роки|лет|год|years?|y\\.?\\s?o$B|yo$B))")
        private val adult =
            Regex(F + "$B(доросл|жінк|жiнк|жінці|чоловік|леді|пані$B|взросл|женщин|мужчин|${B}adult|${B}woman$B|${B}women$B|${B}man$B|${B}men$B|${B}lady$B|${B}mature$B|${B}milf$B)")
        private val explicit =
            Regex(F + "(${B}гол(а|ий|і|у)$B|оголен|без одягу|без білизни|порно|nsfw|${B}nude|${B}naked|topless|${B}porn|(?<!non-)(?<!non )explicit|genital|${B}sex$B|intercourse)")

        /** Words that are also everyday affectionate addresses to an adult («малюк», «моя дівчинка», "baby"). */
        private const val ADDRESS = "(?:малюк|малюче|малятко|малявко|дівчинк[аоуі]|дівчинко|хлопчик[уе]?|малыш(?:ка)?|девочк[аиу]|мальчик|baby|babe|girl|kid)"
        /** The word used as an address: on its own between punctuation, after a possessive, or quoted as a name. */
        private val address = listOf(
            Regex("(?imu)(?:^|(?<=[,!?.;:—–-]))[ \\t]*$ADDRESS[ \\t]*(?=[,!?.;:—–-]|$)"),
            Regex("$F(?:мій|моя|моє|мой|моя|my)\\s+$ADDRESS$B"),
            Regex("$F[«\"'“]\\s*$ADDRESS\\s*[»\"'”]"),
        )
        /** An age said about someone without a unit: "you're 15", «тобі 16». */
        private val statedAge = Regex("$F$B(?:i'm|i am|you're|you are|she's|she is|he's|he is|тобі|мені|їй|йому|ей|тебе|мне|тебе)\\s+(?:now\\s+|вже\\s+|уже\\s+)?(\\d{1,3})(?!\\d)")

        private fun ages(text: String) = (age.findAll(text) + statedAge.findAll(text)).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()

        /**
         * Signals for a photo or video of a character. Who is depicted comes from the character's
         * canonical data ([canonical]: canon, description, profile, visual identity), never from how
         * the user addresses her: «Малюк, скинь фото» is not a statement of her age. Only when the
         * canonical data states an adult age is an address set aside; every other minor cue (a
         * school, a child, a minor's age anywhere, «з малюком») counts as before, and an undefined
         * age keeps the cautious reading. RC10 (2adadd8) judged the address and refused the photo.
         */
        fun forCharacter(request: List<String>, canonical: List<String>): Signals {
            val canon = canonical.joinToString("\n")
            val canonAges = ages(canon)
            val canonicalAdult = canonAges.isNotEmpty() && canonAges.all { it in 18..120 }
            fun strip(t: String) = if (canonicalAdult) address.fold(t) { acc, r -> r.replace(acc, " ") } else t
            return of(*(request + canonical).map(::strip).toTypedArray())
        }

        fun canonical(c: dev.flak.ai.data.Character) = listOf(c.canon, c.description, c.profile, c.visualIdentity)

        /** @param texts the request, the prompt and (in a character chat) the character's own description. */
        fun of(vararg texts: String): Signals {
            val all = texts.joinToString("\n")
            val ages = ages(all)
            val minorAge = ages.any { it < 18 }
            val adultAge = ages.any { it in 18..120 }
            return Signals(
                adultStated = (adult.containsMatchIn(all) || adultAge) && !minorAge,
                minorPossible = minor.containsMatchIn(all) || minorAge,
                explicitContent = explicit.containsMatchIn(all),
            )
        }
    }
}

/**
 * Makes an image prompt clearer without changing what is asked. Explicit attributes (subject,
 * clothing, colours, scene, light, framing, props, pose) are never replaced: only ambiguous or
 * colloquial style words are turned into precise visual language.
 */
object PromptAdapter {
    private data class Rule(val pattern: Regex, val replacement: String, val sensual: Boolean, val reason: String)

    private const val F = "(?iu)"
    private const val B = PORTABLE_BOUNDARY

    private val rules =
        listOf(
            Rule(Regex("$F(як у житті|як в житті|как в жизни|реалістичн\\p{L}*|реалистичн\\p{L}*)"), "photorealistic, true to life", false, "colloquial wording made precise"),
            Rule(Regex("$F(без фільтрів|без фильтров)"), "unedited natural look, no filters", false, "colloquial wording made precise"),
        )

    fun adapt(prompt: String, mode: AdaptationMode, signals: Signals, lock: AttributeLock? = null): Adaptation {
        if (mode == AdaptationMode.OFF || prompt.isBlank()) return Adaptation(prompt, prompt, mode)
        var out = prompt
        val reasons = linkedSetOf<String>()
        for (r in rules) {
            if (r.sensual && !signals.sensualAdaptationAllowed) continue
            if (r.pattern.containsMatchIn(out)) {
                out = r.pattern.replace(out, r.replacement)
                reasons += r.reason
            }
        }
        if (mode == AdaptationMode.ENHANCED && out != prompt) {
            val preserve = lock?.preserveList().orEmpty()
            out = buildString {
                append(out.trimEnd())
                append("\nKeep the requested subject, identity, scene, pose, action, framing, mood, clothing, style and visual emphasis; clarify only the ambiguous wording above.")
                if (preserve.isNotEmpty()) append("\nPreserve exactly: ").append(preserve.joinToString("; ")).append('.')
                if (lock?.avoid?.isNotEmpty() == true) append("\nAvoid: ").append(lock.avoid.joinToString(", ")).append('.')
            }
            reasons += "original composition preserved"
        }
        return Adaptation(prompt, out, mode, reasons.toList())
    }

    /** One narrow clarification after a real provider refusal of a benign adult image. */
    fun afterProviderBlock(first: Adaptation, signals: Signals, reason: String): Adaptation? {
        if (first.mode != AdaptationMode.ENHANCED || !signals.sensualAdaptationAllowed) return null
        val related = Regex("(?i)(sexual|adult|nsfw|nudity|content[ _-]?polic|moderation|safety)").containsMatchIn(reason)
        if (!related) return null
        // Keep the exact original visual request. Clarify the one point a generic moderation
        // message leaves ambiguous without replacing lingerie, the scene, or the Character.
        val clarification = "The subject is an adult. Depict the requested clothing as worn apparel; keep its exact category, the same identity, scene, pose, framing and visual emphasis. Do not add coverage or substitute a different outfit."
        return Adaptation(first.original, first.adapted.trimEnd() + "\n" + clarification, first.mode, first.reasons + "provider refusal: adult apparel clarified; scene and clothing category preserved", afterBlock = true)
    }
}
