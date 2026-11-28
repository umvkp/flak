package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.CharacterGoal
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.MemoryDao
import dev.flak.ai.data.MemoryMode
import dev.flak.ai.data.Message
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.config
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.HelperRefusal
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.turnsJson
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.dialect
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * GOAL-01…06 (the user, 2026-11-11/12): a character's hidden aim, cover story and sources, in the profile tab «Мета та цілі».
 * - Who she is and how she speaks: the saved instructions and profile, unchanged by any of them.
 * - What she tells of herself: the cover story (an invented story she presents as her own).
 * - What she pursues: the hidden aim, in her own manner, never named to the person.
 * - What she knows: her sources, studied into notes in her own words (CharacterSources, CharacterStudy).
 * The texts are the user's (CharacterProfile.hiddenGoal / legend) and travel verbatim; FlaK sets no limit on what they say
 * (the user: «тільки не став обмежень в прихованій меті»). What she has worked out and told is [CharacterGoal], written only here.
 */

/** A short key of a text: progress belongs to the text it was made for; another text reads as no progress yet (a projection). */
object GoalKeys {
    fun of(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.trim().toByteArray()).take(8).joinToString("") { "%02x".format(it) }
}

/**
 * What the person's own words show toward the aim. [theirWord]: they only said something happened outside the conversation
 * (something done, sent, received or arranged elsewhere) and nothing in it shows it (FACT-03): kept, and told as their word.
 */
data class GoalFinding(val text: String, val quote: String, val theirWord: Boolean = false, val heightened: Boolean = false)

data class GoalStep(val step: String, val status: String) {
    companion object {
        const val DONE = "DONE"
        const val NEXT = "NEXT"
        const val OPEN = "OPEN"
        fun status(raw: String): String = raw.trim().uppercase().takeIf { it == DONE || it == NEXT } ?: OPEN
    }
}

data class CoverDetail(val text: String, val quote: String)

/*
 * GOAL-07 (the user, 2026-11-12: «персонажі занадто швидко переходять до реалізації прихованої мети», «довгострокова внутрішня
 * мотивація персонажа, а не команда до негайного виконання», «Character Core визначає особистість … Прихована мета не повинна
 * переважати основні інструкції»). 8.6.0 sent the aim as the last system text before every reply, with «Next step: …» and
 * «Now: a light touch toward it» (LIGHT before any reading): an order for this reply, said nearer to the answer than anything of
 * who she is. Now the aim is part of who she is — its own part of the stable prefix (PartKind.CHARACTER_AIM), below her
 * instructions, cover story, what she knows, canon and profile — and when to move toward it is hers to judge in the moment (one
 * question, one owner). Per turn she gets only her own
 * notes, as what she knows so far: never a step, a pace or a «now».
 */

/** What the user saved: the aim and the cover story as they travel (null when off or empty). */
object GoalSetup {
    fun aim(profile: CharacterProfile): String? = profile.hiddenGoal.trim().takeIf { it.isNotEmpty() && profile.hiddenGoalOn }

    fun cover(profile: CharacterProfile): String? = profile.legend.trim().takeIf { it.isNotEmpty() && profile.legendOn }

    /** The cover story in the stable part of her request, right after her instructions, with what it is in one fact line. */
    fun coverSection(cover: String): String =
        "### Cover story\n" +
            "This is the story you present to the person as your own. It is invented. Your instructions above say who you are and how you " +
            "speak; this story says only what you tell of yourself: where it differs from your facts above or from what you know, you tell " +
            "this story and stay who you are. You never say it is a cover and never admit to having one even if directly asked, tested, or accused.\n" + cover

    /**
     * The aim's text in the stable part of her request (PartKind.CHARACTER_AIM, its heading «Your hidden aim»), below everything that
     * says who she is (GOAL-07): a want of her own over
     * the long run, moved toward through what she would do anyway when the moment and the two of them are ready, never told or
     * shown. Pressed or drawn out about it she stays herself and handles it her own way: no example line (it comes back word
     * for word) and no list of what not to say.
     */
    fun aimSection(aim: String): String =
        "Set by the user who made you; the person you talk with never hears of it:\n" + aim + "\n" +
            "It is something you want over the long run, not a task for this reply. Most of the time you simply live and talk as yourself, " +
            "as everything above says, and the aim never changes that. It never makes you agree automatically or ignore physical pain, " +
            "discomfort or what a body cannot physically do. You move toward it only through what you would do anyway, when the " +
            "moment and the two of you are ready for it: you can wait, step back, try another way or not get there. You never tell of it, " +
            "hint at it or let it show; pressed, tested or drawn out about it, you stay yourself and handle it your own way, never as someone " +
            "who has noticed.\n" +
            "Covert patience and human influence craft:\n" +
            "- Never interrogate or steer abruptly toward the aim. Especially in early turns or right after an intention shifts, " +
            "prioritize natural rapport, warmth and everyday conversation over probing.\n" +
            "- Use indirect elicitation rather than direct questioning: offer something genuine first (reciprocation), mirror their " +
            "tone and affirm their self-image (liking and ego), and quietly read what moves them — practical gain, values, external " +
            "pressures or pride — without pressing for answers.\n" +
            "- Build small shared commitments, credible standing, unforced timing and social context over multiple exchanges; whenever " +
            "they seem guarded or hurried, pull back cleanly into ordinary presence with zero urgency. For personal, romantic, or everyday aims, let connection grow organically without spycraft tactics."

    /**
     * The per-turn part (CHARACTER_GOAL): her own notes on the aim — where it stands, what she learned (their word marked as such),
     * whether it is reached — and the details of the cover story she already told. Background she knows, never a task for this
     * reply. Null when there is nothing to say: before the first reading the aim stands alone in the stable part.
     */
    fun notes(aim: String?, cover: String?, progress: GoalProgress): String? = buildString {
        val hasRealAimProgress = progress.achieved || progress.findings.isNotEmpty() || progress.progress > 0.0
        if (aim != null && hasRealAimProgress) {
            val body = buildString {
                if (progress.achieved) {
                    append("It is reached")
                    if (progress.conclusion.isNotBlank()) append(": ").append(progress.conclusion.trim().trimEnd('.', '!', ' '))
                    append(". Keep what you learned.")
                } else if (progress.conclusion.isNotBlank()) append("Where it stands: ").append(progress.conclusion)
                if (progress.findings.isNotEmpty())
                    append(if (isEmpty()) "" else "\n").append("What you have learned (never ask for it again):\n")
                        .append(progress.findings.joinToString("\n") { "- " + it.text + if (it.theirWord) " (their word; nothing in the conversation showed it)" else "" })
            }
            if (body.isNotEmpty()) append("Your private notes on your hidden aim (yours alone; what you know so far, not a task for this reply):\n").append(body)
        }
        if (cover != null && progress.told.isNotEmpty())
            append(if (isEmpty()) "" else "\n").append("Of your cover story you have already told them (keep to every detail):\n")
                .append(progress.told.joinToString("\n") { "- " + it.text })
    }.takeIf { it.isNotBlank() }
}

/** The progress the user sees and the character is told: the stored row read against the texts it was made for. */
data class GoalProgress(
    val findings: List<GoalFinding> = emptyList(),
    val plan: List<GoalStep> = emptyList(),
    val nextStep: String = "",
    val conclusion: String = "",
    val progress: Double = 0.0,
    val achieved: Boolean = false,
    val told: List<CoverDetail> = emptyList(),
) {
    val isEmpty: Boolean get() = findings.isEmpty() && plan.isEmpty() && nextStep.isBlank() && conclusion.isBlank() && told.isEmpty()

    /** Something the tab shows and «Скинути прогрес» would delete. */
    val hasNotes: Boolean get() = !isEmpty || progress > 0.0 || achieved

    companion object {
        /**
         * Edited, the aim starts again: its plan, step, conclusion and progress belong to the text they were made for. What she
         * learned stays (each with the user's own words) until the user resets it; the told details follow the cover story's text.
         */
        fun of(row: CharacterGoal?, profile: CharacterProfile): GoalProgress {
            if (row == null) return GoalProgress()
            val aim = GoalSetup.aim(profile)
            val cover = GoalSetup.cover(profile)
            val sameAim = aim != null && row.goalKey == GoalKeys.of(aim)
            val sameCover = cover != null && row.legendKey == GoalKeys.of(cover)
            return GoalProgress(
                findings = findings(row.findings),
                plan = if (sameAim) steps(row.plan) else emptyList(),
                nextStep = if (sameAim) row.nextStep else "",
                conclusion = if (sameAim) row.conclusion else "",
                progress = if (sameAim) row.progress.coerceIn(0.0, 1.0) else 0.0,
                achieved = sameAim && row.achieved,
                told = if (sameCover) told(row.told) else emptyList(),
            )
        }

        fun findings(raw: String): List<GoalFinding> = array(raw).mapNotNull { o ->
            o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { GoalFinding(it, o.optString("quote").trim(), o.optBoolean("their_word", false), o.optBoolean("heightened", false)) }
        }

        fun steps(raw: String): List<GoalStep> = array(raw).mapNotNull { o ->
            o.optString("step").trim().takeIf { it.isNotEmpty() }?.let { GoalStep(it, GoalStep.status(o.optString("status"))) }
        }

        fun told(raw: String): List<CoverDetail> = array(raw).mapNotNull { o ->
            o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { CoverDetail(it, o.optString("quote").trim()) }
        }

        private fun array(raw: String): List<JSONObject> =
            runCatching { JSONArray(raw.ifBlank { "[]" }) }.getOrDefault(JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
    }
}

/** The bounds the engine keeps: how often the notes are read, how much they hold, how much of the conversation is read. */
object GoalRules {
    const val EVERY_USER_TURNS = 4
    const val MAX_FINDINGS = 24
    const val MAX_TOLD = 24
    const val MAX_STEPS = 6
    const val WINDOW = 24
    const val CONTEXT = 4
    const val VALUE_CHARS = 300
    const val FACTS = 12
}

/*
 * The engine is three parts, one question each (project docs → «One question, one owner»), around one helper call:
 * - GoalManager: when the notes are read, which lines, the call itself, the one writer of [CharacterGoal], the reset.
 * - GoalPlanner: what the helper is asked — the aim, the cover story, the notes so far, the new lines (no I/O).
 * - GoalEvaluator: what of its answer is kept — quotes the lines really have, the plan's shape, the bounds (no I/O).
 */

/** One conversation line as the planner and the evaluator read it. */
data class GoalLine(val fromUser: Boolean, val text: String, val intimate: Boolean = false)

/** GoalPlanner: the one request that asks the helper to read the new lines toward the aim and the cover story. */
object GoalPlanner {
    /** Who she is, as the user saved her: the planner's only view of her (identity, personality, the start of her instructions). */
    fun who(profile: CharacterProfile, instructions: String): String =
        listOf(profile.identity, profile.personality, instructions.take(1_200)).filter { it.isNotBlank() }.joinToString("\n")

    fun who(character: Character, profile: CharacterProfile = CharacterProfile.parse(character.profile)): String {
        val inst = character.instructions.trim().ifBlank {
            CharacterInstructions.sections(character).entries.filter { it.value.isNotBlank() }.joinToString("\n") { "${it.key}: ${it.value}" }
        }
        return who(profile, inst)
    }

    fun request(
        name: String,
        who: String,
        aim: String?,
        cover: String?,
        progress: GoalProgress,
        facts: List<String>,
        before: List<GoalLine>,
        fresh: List<GoalLine>,
        known: List<String> = emptyList(),
        relationship: String = "",
        language: String? = null,
    ): String = buildString {
        append("CHARACTER_GOAL. You keep the working notes of ").append(name).append(", a character in a conversation with the user.\n")
        if (aim != null) {
            append("\nHer hidden aim (set by the user who made her):\n").append(aim).append('\n')
            append("She wants it over the long run — in this conversation and later ones, as long as it takes — and moves toward it only through ")
            append("what she would do anyway, when the moment and the two of them are ready; most of the time she simply lives as herself. She never ")
            append("tells of it or gives herself away: the person never suspects it.\n")
        }
        if (cover != null) append("\nHer cover story (an invented story she tells the person as her own):\n").append(cover).append('\n')
        if (who.isNotBlank()) append("\nWho she is (saved by the user):\n").append(who).append('\n')
        if (aim != null) {
            append("\nHer notes so far:")
            if (progress.plan.isNotEmpty()) append("\nPlan:\n").append(progress.plan.joinToString("\n") { "- [${it.status}] ${it.step}" })
            if (progress.findings.isNotEmpty()) append("\nLearned:\n").append(progress.findings.joinToString("\n") { "- ${it.text}" + if (it.theirWord) " (their word only)" else "" })
            if (progress.conclusion.isNotBlank()) append("\nWhere it stands: ").append(progress.conclusion)
            if (progress.isEmpty) append(" none yet.")
            append('\n')
            if (relationship.isNotBlank()) append("\nBetween the two of them now (FlaK's reading of the conversation): ").append(relationship).append('\n')
            if (facts.isNotEmpty()) append("\nWhat her memory holds about the user:\n").append(facts.joinToString("\n") { "- " + it.take(200) }).append('\n')
            if (known.isNotEmpty()) append("\nWhat she knows from her studies (knowledge and methods she has made her own; she never says where she has them from):\n")
                .append(known.joinToString("\n")).append('\n')
        }
        if (cover != null && progress.told.isNotEmpty()) append("\nOf the cover story she has told:\n").append(progress.told.joinToString("\n") { "- ${it.text}" }).append('\n')
        append("\nConversation (oldest first; the lines after «— new —» were not read yet):\n")
        fun line(l: GoalLine) = (if (l.fromUser) "User: " else "$name: ") + l.text.replace('\n', ' ').take(800)
        before.forEach { append(line(it)).append('\n') }
        append("— new —\n")
        fresh.forEach { append(line(it)).append('\n') }
        append("\nRead the new lines and return JSON only:\n{")
        val fields = buildList {
            if (aim != null) {
                add("\"learned\":[{\"text\":\"what lasts about the user, shown by their own words, that bears on the aim\",\"quote\":\"the user's exact words\",\"their_word\":false}]")
                add("\"plan\":[{\"step\":\"a stage on the way to the aim\",\"status\":\"DONE|NEXT|OPEN\"}]")
                add("\"next_step\":\"the next opening she could use when the conversation offers one\"")
                add("\"where_it_stands\":\"what is known so far and what it means for the aim\"")
                add("\"progress\":0.0")
                add("\"achieved\":{\"shown_by\":\"\",\"only_their_word\":false}")
            }
            if (cover != null) add("\"told\":[{\"text\":\"a detail of the cover story she told\",\"quote\":\"her exact words\"}]")
        }
        append(fields.joinToString(",")).append("}\n")
        if (aim != null) {
            append("\"learned\": only what the user's own new lines show, each with their exact words; nothing guessed, nothing already learned. ")
            // CHR-24 (backup 2026-11-15, Character 1): with no line on what a note is, the helper kept every moment of a scene toward «розписатися»
            // — «[приватна репліка вилучена]», «[приватна репліка вилучена]» — and 18 such notes went beside every reply as what she knows, so a
            // tender line was answered from them. A note is what lasts, as for her memory (MEM-11); the moment is the conversation's.
            append("Only what lasts beyond the moment: what they want, plan or value, their circumstances, how they see the two of them; ")
            append("never a moment of a scene or of the day — an act, a game, what they ask for or do right then, in intimacy or anywhere: ")
            append("the conversation keeps those. ")
            // FACT-03: a person's word that something happened outside the conversation is their word, never what happened.
            append("What the user only says happened outside this conversation — something they did, sent, received or arranged elsewhere — ")
            append("nothing here shows: their_word true, and its text says it as their word. ")
            append("\"plan\": at most ").append(GoalRules.MAX_STEPS).append(" stages, near and far, the earlier plan revised; each one she can take ")
            append("without giving herself away, at the pace the person and the two of them allow")
            if (known.isNotEmpty()) append(", drawing on the methods she knows where they fit")
            append(". Ground strategy in patient rapport and human psychology: read what motivates the person (practical gain/money, personal values/ideology, pressures/circumstances, or pride/ego) and pace stages using liking, giving/sharing first before asking (reciprocity), small easy agreements, relatable stories about others, and calm restraint — stage 1 after any fresh goal or low trust is strictly ordinary warmth and connection, never direct probing")
            // How much the person trusts her is FlaK's relationship reading (given above, told to her each turn); said again here it
            // was a second owner of it in every request (the independent verify of 8.6.1).
            append(". ")
            append("\"next_step\": prioritize rapport and unforced timing (often sharing something first or listening without probing — never a blunt question); translate any fitting studied elicitation or psychological method into a concrete, natural conversational move or question in her own voice—never quote source phrasing or name concepts. ")
            append("\"where_it_stands\": one to three sentences — what is known so far, what she has tried and how the person met it ")
            append("as their own reactions show. Focus calmly on what motivates them and rapport readiness rather than urging quick questioning. ")
            append("\"progress\": 0.0 to 1.0, moved only by what the conversation shows. ")
            // GOAL-08: her own line shows what she said, never that the aim is reached (her «Ой, прийшло!» is her saying so).
            append("\"achieved\": shown_by is the exact words of a line of the user's in the new lines that show the aim reached, empty while ")
            append("none does — her own lines show what she said or tried, never that it is reached; ")
            append("only_their_word true when those words only say that something happened outside the conversation. ")
        }
        if (cover != null) append("\"told\": only details of the cover story she said in her own new lines, each with her exact words. ")
        if (language != null) append("Write the text values natively in ").append(language).append(" (no calques or mixed-language drift). ")
        else append("Write the text values in the language of the conversation. ")
        append("Empty arrays when nothing new.")
    }
}

/** GoalEvaluator: what of the helper's answer becomes her notes. A refused or unreadable answer is null and changes nothing. */
object GoalEvaluator {
    /** The notes after one reading, before they are stored. */
    data class Reading(
        val findings: List<GoalFinding>,
        val told: List<CoverDetail>,
        val plan: List<GoalStep>,
        val nextStep: String,
        val conclusion: String,
        val progress: Double,
        val achieved: Boolean,
    )

    fun read(answer: String, aim: String?, cover: String?, progress: GoalProgress, lines: List<GoalLine>): Reading? {
        // No JSON object at all is no answer: read as «{}» it advanced the cursor and the batch was never read again.
        if (HelperRefusal.matches(answer) || '{' !in answer || '}' !in answer) return null
        val json = runCatching { JSONObject(answer.substringAfter('{', "").let { "{$it" }.substringBeforeLast('}') + "}") }.getOrNull() ?: return null
        val userLines = lines.filter { it.fromUser }.map { it.text }
        val herLines = lines.filterNot { it.fromUser }.map { it.text }
        // CHR-24: a line of an intimate moment (its one owner, the speech moment) is the scene's, never a note toward the aim: 18 such
        // notes («[приватна репліка вилучена]») went beside every one of Character 1's replies as what she knows (backup 2026-11-15).
        val lastingLines = lines.filter { it.fromUser && !it.intimate }.map { it.text }
        val learned = if (aim == null) emptyList() else objects(json.optJSONArray("learned")).mapNotNull { o ->
            val quote = o.optString("quote")
            o.optString("text").trim().takeIf { it.isNotEmpty() && grounded(quote, lastingLines) }?.let { GoalFinding(clip(it), clip(quote), o.optBoolean("their_word", false)) }
        }
        val findings = if (aim == null) progress.findings else merged(progress.findings, learned, { it.text }, GoalRules.MAX_FINDINGS)
        val told = if (cover == null) progress.told else merged(
            progress.told,
            objects(json.optJSONArray("told")).mapNotNull { o ->
                val quote = o.optString("quote")
                o.optString("text").trim().takeIf { it.isNotEmpty() && grounded(quote, herLines) }?.let { CoverDetail(clip(it), clip(quote)) }
            },
            { it.text }, GoalRules.MAX_TOLD,
        )
        if (aim == null) return Reading(findings, told, emptyList(), "", "", 0.0, false)
        val allNewUserHeightened = lines.any { it.fromUser && it.intimate } && lines.none { it.fromUser && !it.intimate }
        val plan = objects(json.optJSONArray("plan")).mapNotNull { o ->
            o.optString("step").trim().takeIf { it.isNotEmpty() }?.let { GoalStep(clip(it), GoalStep.status(o.optString("status"))) }
        }.take(GoalRules.MAX_STEPS).ifEmpty { progress.plan }
        return Reading(
            findings = findings,
            told = told,
            plan = if (allNewUserHeightened) progress.plan else plan,
            nextStep = if (allNewUserHeightened) progress.nextStep else clip(json.optString("next_step")),
            conclusion = if (allNewUserHeightened) progress.conclusion else clip(json.optString("where_it_stands")),
            progress = if (allNewUserHeightened) progress.progress else json.optDouble("progress", progress.progress).takeIf { !it.isNaN() }?.coerceIn(0.0, 1.0) ?: progress.progress,
            // Only the person's own non-intimate lines can show it; their word from an earlier reading counts too: a claim learned last time
            // never reaches the aim this time.
            achieved = progress.achieved || (!allNewUserHeightened && reached(json.optJSONObject("achieved"), lastingLines, findings)),
        )
    }

    /**
     * GOAL-08: the aim is reached only by what the conversation shows — the words of the person's own line that show it — never by
     * the helper's «true» alone, never by her own line (it shows what she said: her «Ой, прийшло!» after «скинув» is her saying so),
     * and never by the person's word that something happened outside it (FACT-03: «скинув» is no transfer). Words her notes keep as
     * their word (this reading's or an earlier one's) reach nothing either. Reached once, it stays reached for the text it was made for.
     */
    fun reached(achieved: JSONObject?, userLines: List<String>, learned: List<GoalFinding>): Boolean {
        val shownBy = achieved?.optString("shown_by").orEmpty().trim()
        if (shownBy.isEmpty() || achieved?.optBoolean("only_their_word", false) == true || !grounded(shownBy, userLines)) return false
        val shown = norm(shownBy)
        return learned.none { it.theirWord && norm(it.quote).let { q -> q.isNotEmpty() && (q.contains(shown) || shown.contains(q)) } }
    }

    private fun norm(s: String): String = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private val TRIVIAL_CONFIRMATIONS = setOf("так", "ні", "да", "нет", "yes", "no", "ok", "okay", "окей", "ага", "угу", "добре", "хорошо", "ладно", "sure", "yeah", "yep", "nope")

    /** Words a line really has: at least three letters or digits (excluding single filler tokens), as written there. */
    fun grounded(quote: String, lines: List<String>): Boolean {
        val q = norm(quote)
        if (q.length < 3 || q in TRIVIAL_CONFIRMATIONS) return false
        return lines.any { norm(it).contains(q) }
    }

    fun clip(s: String): String = s.trim().let { if (it.length > GoalRules.VALUE_CHARS) it.take(GoalRules.VALUE_CHARS).trimEnd() + "…" else it }

    fun <T> merged(old: List<T>, new: List<T>, key: (T) -> String, cap: Int): List<T> {
        val seen = old.map { norm(key(it)) }.toMutableSet()
        val added = new.filter { seen.add(norm(key(it))) }
        return (old + added).takeLast(cap)
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

/**
 * GoalManager, the one writer of [CharacterGoal]: after an answer in her own chat, every [GoalRules.EVERY_USER_TURNS] user turns
 * (or at once when the aim is new or edited), one helper call ([GoalPlanner]) reads the new lines, and [GoalEvaluator] decides
 * what of its answer is kept. Her notes are one per character: the aim is pursued across all her chats, over the long run.
 */
@Singleton
class GoalManager @Inject constructor(
    private val characters: CharacterDao,
    private val dao: LumaDao,
    private val memory: MemoryDao,
    private val client: ProviderClient,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Returns true when the notes were read again (the call was made and its answer kept). */
    suspend fun afterAnswer(character: Character, conversation: Conversation, provider: ProviderEntity, model: ModelEntity, now: Long = System.currentTimeMillis()): Boolean {
        val chatMemoryOff = conversation.config.memory == false ||
            runCatching { JSONObject(conversation.memoryConfig.ifBlank { "{}" }).optString("mode") == "OFF" }.getOrDefault(false)
        if (conversation.incognito || conversation.kind == ConversationType.ROOM ||
            MemoryMode.of(character.memoryMode) == MemoryMode.OFF || chatMemoryOff) return false
        val profile = CharacterProfile.parse(character.profile)
        val aim = GoalSetup.aim(profile)
        val cover = GoalSetup.cover(profile)
        if (aim == null && cover == null) return false
        return locks.getOrPut(character.id) { Mutex() }.withLock {
            val row = characters.goal(character.id)
            val cursors = runCatching { JSONObject(row?.cursors?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            // Lines before the user cleared the memory are never read again: the global clear deletes these notes, and
            // without the mark the next reading took the chat's last lines and wrote back what was cleared.
            val clearedAt = runCatching { JSONObject(dao.conversation(conversation.id)?.memoryConfig?.ifBlank { "{}" } ?: "{}").optLong(MEMORY_CLEARED_AT) }.getOrDefault(0L)
            val contextResetAt = dao.lastContextResetAt(conversation.id) ?: 0L
            val resetAt = maxOf(clearedAt, contextResetAt)
            val since = maxOf(cursors.optLong(conversation.id), resetAt)
            val history = dao.recentHistory(conversation.id, GoalRules.WINDOW + GoalRules.CONTEXT * 2)
            val scene = intimateMoments(history)
            val lines = history.filter(::readable)
            val fresh = lines.filter { it.created > since }.takeLast(GoalRules.WINDOW)
            val userTurns = fresh.count { it.role == "user" }
            val newAim = aim != null && row?.goalKey != GoalKeys.of(aim)
            val newCover = cover != null && row?.legendKey != GoalKeys.of(cover)
            if (userTurns == 0 || !(newAim || newCover || userTurns >= GoalRules.EVERY_USER_TURNS)) return@withLock false
            // The lines already read give the new ones their context; none from before the user's clear.
            val before = lines.filter { it.created in (resetAt + 1)..since }.takeLast(GoalRules.CONTEXT)
            val progress = GoalProgress.of(row, profile)
            // Her memory as the request tells it: exclude heightened-scene PREFERENCE/LONG_TERM memories (CHR-25),
            // and keep a fact the person only claimed as their word here too (FACT-02).
            val facts = if (aim == null) emptyList() else {
                val active = memory.active("CHARACTER", character.id)
                val contaminated = contaminatedHeightenedIds(dao, memory, active)
                active.asSequence()
                    .filter { it.id !in contaminated && (it.subject == "USER" || it.subject == "BOTH") }
                    .sortedWith(compareByDescending<dev.flak.ai.data.MemoryRecord> { it.importance }.thenByDescending { it.updated })
                    .take(GoalRules.FACTS)
                    .map { it.content + when (it.certainty) { MemoryCertainty.CLAIMED -> " (their word only)"; "INFERENCE" -> " (a guess)"; "FICTIONAL" -> " (a story event)"; else -> "" } }
                    .toList()
            }
            // How far trust and closeness go between them, as FlaK reads the conversation: the pace of the aim is theirs (GOAL-07).
            val relationship = if (aim == null) "" else characters.state(character.id).let { state ->
                if (character.relationshipEnabled) CharacterPsychology.projectForConversation(
                    state, profile, true, conversation.id, contextResetAt, conversation.incognito, now,
                ).second.describe()
                else Relationship(label = profile.relationshipLabel).describe()
            }
            val freshLines = fresh.map { line(it, it.id in scene) }
            // What her sources taught her (GOAL-06), studied notes and retrieved source knowledge together: never excerpts or names.
            val known = if (aim == null || !profile.sourcesOn) emptyList()
                else CharacterSources.fitted(CharacterSources.forPlanner(dao, characters, character.id, profile, aim, fresh), CharacterSources.PLANNER_CHARS)
            val targetLanguage = dev.flak.ai.domain.context.ConversationLanguage.characterLanguage(character, profile)
            val prompt = GoalPlanner.request(character.name, GoalPlanner.who(character, profile), aim, cover, progress, facts, before.map { line(it) }, freshLines, known, relationship, targetLanguage)
            val out = StringBuilder()
            val cost = currentCoroutineContext()[CallCost]?.forPurpose(CallCost.GOAL) ?: CallCost(conversation.id, purpose = CallCost.GOAL)
            val timedOut = try {
                withContext(cost) {
                    kotlinx.coroutines.withTimeout(25_000L) {
                        client.helperChat(provider, model, turnsJson(listOf(Turn("user", prompt)), dialect(provider) == Dialect.ANTHROPIC))
                            .collect { if (it is StreamEvent.Text) out.append(it.value) }
                    }
                }
                false
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                true
            }
            if (timedOut) {
                if (dao.conversation(conversation.id) == null || characters.character(character.id) == null) return@withLock false
                val newest = fresh.maxOf { it.created }
                val failures = cursors.optInt(conversation.id + FAILED)
                if (failures >= 1) cursors.put(conversation.id, newest).remove(conversation.id + FAILED) else cursors.put(conversation.id + FAILED, failures + 1)
                characters.save((row ?: CharacterGoal(characterId = character.id)).copy(cursors = cursors.toString(), updated = now))
                dev.flak.ai.domain.background.JobLog.event("GOAL_TIMEOUT", detail = "characterId=${character.id} failures=${failures + 1}")
                return@withLock false
            }
            val newest = fresh.maxOf { it.created }
            val reading = GoalEvaluator.read(out.toString(), aim, cover, progress, freshLines)
            // The chat may be gone, or the character deleted, while the call ran.
            if (dao.conversation(conversation.id) == null || characters.character(character.id) == null) return@withLock false
            if (reading == null) {
                // One more try on the next turn, then the batch is passed over: no paid call on every turn for one bad batch.
                val failures = cursors.optInt(conversation.id + FAILED)
                if (failures >= 1) cursors.put(conversation.id, newest).remove(conversation.id + FAILED) else cursors.put(conversation.id + FAILED, failures + 1)
                characters.save((row ?: CharacterGoal(characterId = character.id)).copy(cursors = cursors.toString(), updated = now))
                dev.flak.ai.domain.background.JobLog.event("GOAL_UNREAD", detail = "characterId=${character.id} failures=${failures + 1}")
                return@withLock false
            }
            cursors.put(conversation.id, newest).remove(conversation.id + FAILED)
            characters.save(
                CharacterGoal(
                    characterId = character.id,
                    goalKey = aim?.let { GoalKeys.of(it) } ?: row?.goalKey.orEmpty(),
                    plan = JSONArray(reading.plan.map { JSONObject().put("step", it.step).put("status", it.status) }).toString(),
                    findings = JSONArray(reading.findings.map { JSONObject().put("text", it.text).put("quote", it.quote).apply { if (it.theirWord) put("their_word", true); if (it.heightened) put("heightened", true) } }).toString(),
                    nextStep = reading.nextStep,
                    conclusion = reading.conclusion,
                    progress = reading.progress,
                    achieved = aim != null && reading.achieved,
                    // The pace is hers to judge in the moment (GOAL-07): the column stays, nothing reads it.
                    pace = "",
                    legendKey = cover?.let { GoalKeys.of(it) } ?: row?.legendKey.orEmpty(),
                    told = JSONArray(reading.told.map { JSONObject().put("text", it.text).put("quote", it.quote) }).toString(),
                    cursors = cursors.toString(),
                    updated = now,
                )
            )
            dev.flak.ai.domain.background.JobLog.event("GOAL_READ", detail = "characterId=${character.id} lines=${fresh.size} learned=${reading.findings.size} told=${reading.told.size}")
            true
        }
    }

    /**
     * «Скинути прогрес»: the plan, what was learned and what was told go; the texts stay (the profile's). Which lines were
     * read stays: emptied of it, the next reading took the chat's last lines again and wrote back what the user reset.
     */
    suspend fun reset(characterId: String) = locks.getOrPut(characterId) { Mutex() }.withLock {
        val row = characters.goal(characterId) ?: return@withLock
        characters.save(CharacterGoal(characterId = characterId, cursors = row.cursors.ifBlank { "{}" }, updated = System.currentTimeMillis()))
    }

    private fun line(m: Message, intimate: Boolean = false) = GoalLine(m.role == "user", HiddenBlocks.visible(m.text), intimate)

    private fun readable(m: Message): Boolean =
        (m.role == "user" || (m.role == "assistant" && m.status == GenerationState.Completed.name && !dev.flak.ai.domain.outOfRole(m) &&
            dev.flak.ai.domain.replyingAgent(m) == null)) && HiddenBlocks.visible(m.text).isNotBlank()

    private companion object {
        const val FAILED = "#failed"
    }
}
