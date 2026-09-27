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
    /** Kept for stored metadata; always false — nothing is rewritten after a provider block. */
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

/**
 * What the request says about who is depicted — used only to decide whether FlaK itself may
 * rephrase "sensual" style wording. FlaK never adds an age or "adult" that nobody stated, and never
 * rephrases or retries anything that may involve a minor. Nothing here blocks a request: without
 * a clear adult subject the words are simply passed as written (Off behaviour).
 */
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
            Regex(F + "(${B}гол(а|ий|і|у)$B|оголен|без одягу|без білизни|порно|nsfw|${B}nude|${B}naked|topless|${B}porn|(?<!non-)(?<!non )explicit|genital|${B}sex$B|intercourse|erotic|еротичн|интим|інтимн)")

        /** @param texts the request, the prompt and (in a character chat) the character's own description. */
        fun of(vararg texts: String): Signals {
            val all = texts.joinToString("\n")
            val ages = age.findAll(all).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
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
            Rule(Regex("$F(гаряч\\p{L}*|горяч\\p{L}*)\\s+(фото\\p{L}*|знімок\\p{L}*|снимок)|${B}hot\\s+(photo|pic|picture|shot)s?$B"), "striking, confident portrait with bold styling", true, "ambiguous style term normalized"),
            Rule(Regex("$F(спокусл\\p{L}*|соблазнит\\p{L}*)\\s+(поз\\p{L}*)|${B}seductive\\s+pose$B"), "confident, alluring but natural pose", true, "ambiguous style term normalized"),
            Rule(Regex("$F(відверт\\p{L}*|откровенн\\p{L}*)\\s+(образ\\p{L}*|вбранн\\p{L}*|наряд\\p{L}*)|${B}revealing\\s+outfit$B"), "bold, fashion-forward styling", true, "ambiguous style term normalized"),
            Rule(Regex("$F(сексуальн\\p{L}*|сексі|секси|${B}sexy$B)"), "confident, subtly sensual, tasteful non-explicit styling", true, "ambiguous style term normalized"),
            Rule(Regex("$F(як у житті|як в житті|как в жизни|реалістичн\\p{L}*|реалистичн\\p{L}*)"), "photorealistic, true to life", false, "colloquial wording made precise"),
            Rule(Regex("$F(без фільтрів|без фильтров)"), "unedited natural look, no filters", false, "colloquial wording made precise"),
            Rule(Regex("$F(${B}красив\\p{L}*|${B}гарн\\p{L}*)"), "attractive, well composed", false, "colloquial wording made precise"),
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
}
