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
        private const val ADULT_PET = "(?:малюк|малюче|малятко|малявко|малыш(?:ка)?|baby|babe)"
        private const val VOCATIVE_START =
            "(?:show|send|take|make|give|let|open|spread|turn|bend|sit|lie|stand|lift|pull|drop|remove|undress|pose|smile|look|come|please|" +
                "can\\s+you|will\\s+you|could\\s+you|" +
                "ти|тобі|тебе|свій|свою|своє|свої|" +
                "покажи|покажись|покажися|скинь|зроби|давай|розсунь|розстав|позстав|відкрий|поверни|повернись|повернися|нахились|" +
                "сядь|ляж|стань|зніми|знімай|роздягнись|роздягнися|сфоткай|сфоткайся|сфотографуйся|надішли|пришли|" +
                "сделай|разденься|раздвинь|повернись|ляг|встань|сфотографируйся)"
        private const val TRAILING_VOCATIVE_OBJECT =
            "(?:фото|фотку|фотки|фоточку|селфі|селфи|нюдси|нюдсы|себе|себя|мені|мне|" +
                "ноги|ніжки|ножки|стегна|бедра|груди|грудь|цицьки|сиськи|попу|попку|сідниці|ягодицы|" +
                "пізду|пизду|вагіну|вагину|вульву|тіло|тело|лице|обличчя|личко|лицо|" +
                "одяг|одежду|білизну|белье|труси|трусики|трусы|ліфчик|лифчик|все|всё|" +
                "photo|pic|picture|selfie|nudes|yourself|me|it|everything|" +
                "legs|thighs|hips|breasts|boobs|tits|chest|ass|butt|buttocks|pussy|vulva|vagina|body|face|clothes|lingerie|panties|bra)"
        private val leadingAdultPet = Regex("(?iu)\\A([ \\t]*)$ADULT_PET(?=[ \\t]+$VOCATIVE_START(?![\\p{L}]))")
        private val startsAsSecondPersonRequest = Regex("(?iu)\\A[ \\t]*$VOCATIVE_START(?![\\p{L}])")
        private val trailingAdultPet = Regex("(?iu)(?<=[ \\t])$ADULT_PET(?=[!?.…)\"»' \\t]*\\z)")
        private val trailingSafeObjectBeforePet = Regex("(?iu)(?<![\\p{L}])$TRAILING_VOCATIVE_OBJECT[ \\t]+$")
        private val trailingCompanionContext = Regex("(?iu)(?<![\\p{L}])(?:with|and|of|another|other|з|із|зі|зо|поруч|поряд|рядом)[ \\t]+(?:[\\p{L}]+[ \\t]+){0,2}$")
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

        private fun withoutAddresses(text: String): String {
            var out = address.fold(text) { acc, r -> r.replace(acc, " ") }
            out = leadingAdultPet.replace(out) { m -> m.groupValues[1] }
            val beforeTrailing = out
            out = trailingAdultPet.replace(beforeTrailing) { m ->
                val prefix = beforeTrailing.substring(0, m.range.first)
                if (startsAsSecondPersonRequest.containsMatchIn(prefix) &&
                    trailingSafeObjectBeforePet.containsMatchIn(prefix) &&
                    !trailingCompanionContext.containsMatchIn(prefix)) ""
                else m.value
            }
            return out
        }

        /**
         * «Ти — Персонаж 2, 21-річна дівчина», «Ти 21-річна», "You are Kate, a 21-year-old": the instructions' own statement of
         * who she is, under any name (backup 2026-11-09: Персонаж 1's instructions name her «Персонаж 2», so the named form never saw
         * her 21 and FlaK did not know her age). A name of one or two words before a comma («Character 8 Петрівна», «Персонаж 2»); «ти разом з ним 3 роки» is no age.
         */
        private val selfAge = Regex("$F$B(?:ти|ты|you are|you're)\\s*[—–-]?\\s*(?:[\\p{L}'’]+(?:\\s+[\\p{L}\\d'’]+)?\\s*,\\s*)?(?:a\\s+|an\\s+)?(\\d{1,3})\\s*-?\\s*(?:річн|рок|років|роки|летн|лет|год|years?)")

        /** Her own age as the user saved it: «Тобі 19 років», «Мені 19», «Вік: 19», «Character 2, 19 років», «Ти — Персонаж 2, 21-річна». */
        private fun ownAges(saved: String, name: String): List<Int> {
            val named = name.trim().takeIf { it.length >= 2 }?.let { n ->
                Regex("$F$B${Regex.escape(n)}$B[^\\n.!?\\d]{0,24}?(\\d{1,3})\\s*-?\\s*(?:річн|рок|років|роки|лет|год|years?)").findAll(saved).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            }.orEmpty()
            return (statedAge.findAll(saved) + ageLabel.findAll(saved) + selfAge.findAll(saved)).mapNotNull { it.groupValues[1].toIntOrNull() }.toList() + named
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

        /**
         * Her adult age as the user saved it, for her photo's Subject line (IMG-90): one owner with the minor guard. Null when
         * nothing is saved, when the saved texts disagree, or when an age under 18 is among them (the guard decides then).
         */
        fun savedAge(c: dev.flak.ai.data.Character): Int? {
            val allOwn = ownAges((canonical(c) + statedAge(c)).joinToString("\n"), c.name)
            if (allOwn.any { it < 18 }) return null
            val profileAgeRaw = dev.flak.ai.domain.character.CharacterProfile.parse(c.profile).age.trim()
            if (profileAgeRaw.isNotEmpty()) {
                val explicit = profileAgeRaw.toIntOrNull()?.let { listOf(it) }
                    ?: ownAges("Age: $profileAgeRaw", c.name).ifEmpty { ages(profileAgeRaw) }
                if (explicit.any { it < 18 }) return null
                explicit.distinct().singleOrNull()?.takeIf { it in 18..120 }?.let { return it }
            }
            return allOwn.distinct().singleOrNull()?.takeIf { it in 18..120 }
        }

        /** The same, read from the saved character. */
        fun forCharacter(request: List<String>, c: dev.flak.ai.data.Character): Signals = forCharacter(request, canonical(c), statedAge(c), c.name)

        fun canonical(c: dev.flak.ai.data.Character): List<String> {
            val p = dev.flak.ai.domain.character.CharacterProfile.parse(c.profile)
            val publicProfile = p.copy(
                hiddenGoal = "",
                legend = if (p.legendOn) p.legend else "",
                age = "",
            ).toJson().toString()
            val explicitAge = p.age.trim().takeIf { it.isNotEmpty() }?.let { "Age: $it" }.orEmpty()
            return listOf(c.canon, c.description, explicitAge, publicProfile, c.visualIdentity)
        }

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
        // The photo pipeline of 8.3.3 restored (the user, 2026-11-11: «поверни повністю якість фото як в версії де були зроблені 1 і 2»):
        // her saved look is never taken out of a prompt by this adapter (IMG-89 withdrawn).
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
