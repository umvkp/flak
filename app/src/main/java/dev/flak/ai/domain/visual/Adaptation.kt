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
        // Never the end of a year: «з 2007 року» read as «7 років» and made a character a minor.
        private val age = Regex("$F(?<!\\d)(\\d{1,3})\\s*(-?\\s*(річн|рок|років|роки|лет|год|years?|y\\.?\\s?o$B|yo$B))")
        private val adult =
            Regex(F + "$B(доросл|жінк|жiнк|жінці|чоловік|леді|пані$B|взросл|женщин|мужчин|${B}adult|${B}woman$B|${B}women$B|${B}man$B|${B}men$B|${B}lady$B|${B}mature$B|${B}milf$B)")
        private val explicit =
            Regex(F + "(${B}гол(а|ий|і|у)$B|оголен|без одягу|без білизни|порно|nsfw|${B}nude|${B}naked|topless|${B}porn|(?<!non-)(?<!non )explicit|genital|${B}sex$B|intercourse)")

        /** Words that are also everyday affectionate addresses to an adult («малюк», «моя дівчинка», "baby"). */
        private const val ADDRESS = "(?:малюк|малюче|малятко|малявко|дівчинк[аоуі]|дівчинко|дівчинкою|хлопчик[уе]?|малыш(?:ка)?|девочк[аиу]|девочкой|мальчик|baby|babe|girl|kid)"
        /** What may stand between «ти/моя/be» and the address in a pet name: particles and loving words, never «маленька»/"little". */
        private const val FILLER = "(?:ж|же|ти|моя|мій|моє|моєю|така|такою|хороша|хорошою|найкраща|найкращою|слухняна|слухняною|солодка|солодкою|люба|любою|мила|милою|ніжна|ніжною|кохана|коханою|good|a|my|sweet|best|such|so|very)"
        /**
         * The word used as a pet name (the user, 2026-10-12: «моя дівчинко», «малюк» — lovers' addresses): on its own
         * between punctuation, a vocative anywhere («скинь фото дівчинко»), after a possessive with loving words between
         * («моя хороша дівчинко»), said of her («будь хорошою дівчинкою», "be a good girl"), or quoted as a name. Never after
         * «з/with/and» (another person: «з малюком», «with my baby»), and never «маленька дівчинка»/"little girl".
         */
        private val address = listOf(
            Regex("(?imu)(?:^|(?<=[,!?.;:—–-]))[ \\t]*$ADDRESS[ \\t]*(?=[,!?.;:—–-]|$)"),
            Regex("$F$B(?:дівчинко|малюче)$B"),
            Regex("$F(?<![\\p{L}])(?<!(?:з|із|зі|зо|with|and|та|й|і)\\s)(?:мій|моя|моє|мой|my)\\s+(?:$FILLER\\s+){0,2}$ADDRESS$B"),
            Regex("$F(?<![\\p{L}])(?:ти|ты|будь|будеш|you're|you are|be)\\s+(?:$FILLER\\s+){0,3}$ADDRESS$B"),
            Regex("$F[«\"'“]\\s*$ADDRESS\\s*[»\"'”]"),
        )
        /** An age said about someone without a unit: "you're 15", «тобі 16». */
        private val statedAge = Regex("$F$B(?:i'm|i am|you're|you are|she's|she is|he's|he is|тобі|мені|їй|йому|ей|тебе|мне|тебе)\\s+(?:now\\s+|вже\\s+|уже\\s+)?(\\d{1,3})(?!\\d)")
        /** «Вік: 19», "age 19". */
        private val ageLabel = Regex("$F$B(?:вік|возраст|age)\\s*[:—–-]?\\s*(\\d{1,3})(?!\\d)")

        private fun ages(text: String) = (age.findAll(text) + statedAge.findAll(text)).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()

        private fun withoutAddresses(text: String) = address.fold(text) { acc, r -> r.replace(acc, " ") }

        /** Her own age as the user saved it: «Тобі 19 років», «Мені 19», «Вік: 19», «Юля, 19 років». */
        private fun ownAges(saved: String, name: String): List<Int> {
            val named = name.trim().takeIf { it.length >= 2 }?.let { n ->
                Regex("$F$B${Regex.escape(n)}$B[^\\n.!?\\d]{0,24}?(\\d{1,3})\\s*-?\\s*(?:річн|рок|років|роки|лет|год|years?)").findAll(saved).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            }.orEmpty()
            return (statedAge.findAll(saved) + ageLabel.findAll(saved)).mapNotNull { it.groupValues[1].toIntOrNull() }.toList() + named
        }

        /**
         * Signals for a photo or video of a character. A pet name says nothing about age: «Малюк, скинь фото», «моя
         * дівчинко», "be a good girl" are lovers' addresses (the user, 2026-10-12), never a minor cue, whatever the profile
         * says. RC10 (2adadd8) judged the address and refused the photo.
         *
         * Her age is the one the user saved (canon, description, profile, visual identity, instructions). Stated adult there
         * («Тобі 19 років»: «якщо в профайлі написано 19 — вона доросла», the user, 2026-10-12), what else those texts mention
         * (a backstory age, a child in her life) does not make the photo's subject a minor; only the request can still bring
         * one in: an age under 18, a school, a child, a teen, «з малюком». Stated under 18, she is a minor. Without her own
         * age, every age and minor word in the saved texts counts, as before.
         */
        fun forCharacter(request: List<String>, canonical: List<String>, statedAge: List<String> = emptyList(), name: String = ""): Signals {
            val asked = request.map(::withoutAddresses)
            val own = ownAges((canonical + statedAge).joinToString("\n"), name)
            if (own.isNotEmpty() && own.all { it in 18..120 }) {
                val requested = of(*asked.toTypedArray())
                return requested.copy(adultStated = !requested.minorPossible)
            }
            val saved = of(*(asked + canonical.map(::withoutAddresses)).toTypedArray())
            // The instructions are read for her own age only: a backstory («коли я була дитиною», «разом 3 роки») is no cue.
            return if (own.any { it < 18 }) saved.copy(minorPossible = true, adultStated = false) else saved
        }

        /** The same, read from the saved character. */
        fun forCharacter(request: List<String>, c: dev.flak.ai.data.Character): Signals = forCharacter(request, canonical(c), statedAge(c), c.name)

        fun canonical(c: dev.flak.ai.data.Character) = listOf(c.canon, c.description, c.profile, c.visualIdentity)

        /** Where the user states the character's age besides [canonical]: the saved instructions. */
        fun statedAge(c: dev.flak.ai.data.Character) = listOf(c.instructions, c.instructionSections)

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
}
