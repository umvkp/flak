package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterState
import dev.flak.ai.data.MemoryRecord
import dev.flak.ai.data.enteredByUser
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/** Stable persona settings (not canon, not state). Stored as JSON in [Character.profile]. */
data class CharacterProfile(
    val identity: String = "",
    val personality: String = "",
    val communicationStyle: String = "",
    val values: String = "",
    val likes: String = "",
    val dislikes: String = "",
    val behaviorRules: String = "",
    val relationshipRules: String = "",
    val memoryRules: String = "",
    val initiative: String = "",
    val stateBehavior: String = "",
    val goals: String = "",
    val boundaries: String = "",
    /** acquaintance | friend | colleague | mentor | rival | custom text */
    val relationshipLabel: String = "",
    /** Baseline state the character drifts back to over time (0..1). */
    val baselineEnergy: Double = 0.6,
    val baselineMood: String = "calm",
    val useProjectContext: Boolean = true,
    /**
     * A few short exchanges in the character's own voice, written by the user (the user, 2026-10-16, after the persona-drift
     * report: examples steer a voice better than its description). They travel with the profile, verbatim.
     */
    val dialogueExamples: String = "",
    /**
     * GOAL-01 (the user, 2026-11-11, the tab «Мета та цілі»): what the character pursues in the conversation without naming it, and its
     * switch. The user's text, verbatim, with no limit of FlaK's on what it says. Never one of [sections]: [GoalSetup] says it per turn.
     */
    val hiddenGoal: String = "",
    val hiddenGoalOn: Boolean = true,
    /** GOAL-02: the cover story («Легенда») — an invented story the character tells as its own; [GoalSetup.coverSection] says it. */
    val legend: String = "",
    val legendOn: Boolean = true,
    /**
     * GOAL-06 (the user, 2026-11-12): her sources («Джерела») — her training, as an agent's before a mission: books and notes she
     * studied once and uses in her own manner, toward the aim too, never quoting or naming them ([CharacterSources]). The switch
     * only; the files are [dev.flak.ai.data.Document] rows, her notes of them [dev.flak.ai.data.CharacterKnowledge] rows.
     */
    val sourcesOn: Boolean = true,
    /** Explicit character speech language ("Ukrainian", "Russian", "English", or custom; blank = Auto from dialogue/profile). */
    val responseLanguage: String = "",
    /** Explicit character age text (blank = infer only if stated in profile/canon/instructions). */
    val age: String = "",
    /** Per-source priority overrides keyed by stored file/title name (`Document.source`). Higher runs first and wins conflicts. */
    val sourcePriorities: Map<String, Int> = emptyMap(),
    /** Optional structured psychological & relational traits (0 bytes in JSON/prompt when blank). */
    val gender: String = "",
    val attachmentStyle: String = "",
    val excitationLevel: String = "",
    val inhibitionLevel: String = "",
    val conflictStyle: String = "",
    val humorStyle: String = "",
    val eroticScript: String = "",
    /** CHR-38: her work schedule as the user sets it; [WorkSchedule] says today's status per turn. Not stored when not set. */
    val workSchedule: WorkSchedule = WorkSchedule(),
    val life: CharacterLife = CharacterLife(),
    val shortMessages: Boolean = false,
    val stateAnalysis: String = "",
) {
    fun priorityOf(source: String): Int = sourcePriorities[source] ?: 0

    fun withSourcePriority(source: String, priority: Int): CharacterProfile =
        copy(sourcePriorities = if (priority == 0) sourcePriorities - source else sourcePriorities + (source to priority))

    fun withoutSourcePriority(source: String): CharacterProfile =
        if (source in sourcePriorities) copy(sourcePriorities = sourcePriorities - source) else this

    fun traitSummary(): String =
        buildList {
            if (attachmentStyle.isNotBlank()) add("attachment style: $attachmentStyle")
            if (excitationLevel.isNotBlank()) add("sexual excitation baseline: $excitationLevel")
            if (inhibitionLevel.isNotBlank()) add("sexual inhibition sensitivity: $inhibitionLevel")
            if (conflictStyle.isNotBlank()) add("conflict style: $conflictStyle")
            if (humorStyle.isNotBlank()) add("humor style: $humorStyle")
            if (eroticScript.isNotBlank()) add("intimacy script: ${eroticScript.trim()}")
        }.joinToString("; ")

    fun toJson(): JSONObject =
        JSONObject()
            .put("identity", identity)
            .put("personality", personality)
            .put("communicationStyle", communicationStyle)
            .put("values", values)
            .put("likes", likes)
            .put("dislikes", dislikes)
            .put("behaviorRules", behaviorRules)
            .put("relationshipRules", relationshipRules)
            .put("memoryRules", memoryRules)
            .put("initiative", initiative)
            .put("stateBehavior", stateBehavior)
            .put("goals", goals)
            .put("boundaries", boundaries)
            .put("relationshipLabel", relationshipLabel)
            .put("baselineEnergy", baselineEnergy)
            .put("baselineMood", baselineMood)
            .put("useProjectContext", useProjectContext)
            .put("dialogueExamples", dialogueExamples)
            .put("hiddenGoal", hiddenGoal)
            .put("hiddenGoalOn", hiddenGoalOn)
            .put("legend", legend)
            .put("legendOn", legendOn)
            .put("sourcesOn", sourcesOn)
            .apply { if (responseLanguage.isNotBlank()) put("responseLanguage", responseLanguage) }
            .apply { if (age.isNotBlank()) put("age", age) }
            .apply {
                if (sourcePriorities.isNotEmpty()) {
                    put("sourcePriorities", JSONObject().apply { sourcePriorities.forEach { (k, v) -> put(k, v) } })
                }
            }
            .apply {
                if (gender.isNotBlank()) put("gender", gender)
                if (attachmentStyle.isNotBlank()) put("attachmentStyle", attachmentStyle)
                if (excitationLevel.isNotBlank()) put("excitationLevel", excitationLevel)
                if (inhibitionLevel.isNotBlank()) put("inhibitionLevel", inhibitionLevel)
                if (conflictStyle.isNotBlank()) put("conflictStyle", conflictStyle)
                if (humorStyle.isNotBlank()) put("humorStyle", humorStyle)
                if (eroticScript.isNotBlank()) put("eroticScript", eroticScript)
                if (stateAnalysis.isNotBlank()) put("stateAnalysis", stateAnalysis)
                if (shortMessages) put("shortMessages", true)
                if (life != CharacterLife()) put("life", life.json())
                if (workSchedule.isSet) put("workSchedule", workSchedule.toJson())
            }

    /** Non-empty sections in a fixed order, with user text verbatim. */
    fun sections(): List<Pair<String, String>> =
        listOf(
                "Identity" to identity,
                "Age" to age,
                "Personality" to personality,
                "Psychological & relational traits" to traitSummary(),
                "Communication style" to communicationStyle,
                "Dialogue examples (the character's voice; not events that happened)" to dialogueExamples,
                "Values" to values,
                "Likes" to likes,
                "Dislikes" to dislikes,
                "Goals" to goals,
                (if (CharacterTemplateText.isDefaultBehavior(behaviorRules)) CharacterTemplateText.WILL_TITLE else "Behavior rules") to behaviorRules,
                "Boundaries" to boundaries,
                "Relationship rules" to relationshipRules,
                "Memory rules" to memoryRules,
                "Initiative" to initiative,
                "Behavior depending on current state" to stateBehavior,
            )
            .filter { it.second.isNotBlank() }

    /** Non-empty core sections always carried in the profile part (excludes situational likes/dislikes/goals). */
    fun coreSections(): List<Pair<String, String>> = sections().filterNot { it.first in BACKGROUND_SECTION_TITLES }

    /** Situational profile sections retrieved per turn only when topically relevant ([PartKind.CHARACTER_RELEVANT_PROFILE]). */
    fun backgroundSections(): List<Pair<String, String>> =
        listOf("Likes" to likes, "Dislikes" to dislikes, "Goals" to goals).filter { it.second.isNotBlank() }

    companion object {
        val BACKGROUND_SECTION_TITLES = setOf("Likes", "Dislikes", "Goals")

        fun splitItems(raw: String): List<String> =
            raw.split(Regex("[,;\\n•]+")).map { it.trim() }.filter { it.isNotBlank() }

        fun parse(raw: String): CharacterProfile {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            // A field stored as JSON null (an import, a hand-edited backup) is no text: org.json reads it as the word «null», which went
            // to the model as «Personality: null» (the audit of 9.2.4, CHR-26).
            fun text(key: String, fallback: String = "") = if (o.isNull(key)) fallback else o.optString(key, fallback)
            val prioritiesObj = o.optJSONObject("sourcePriorities")
            val priorities = if (prioritiesObj == null) emptyMap() else buildMap {
                prioritiesObj.keys().forEach { k -> put(k, prioritiesObj.optInt(k, 0)) }
            }
            return CharacterProfile(
                text("identity"),
                text("personality"),
                text("communicationStyle"),
                text("values"),
                text("likes"),
                text("dislikes"),
                text("behaviorRules"),
                text("relationshipRules"),
                text("memoryRules"),
                text("initiative"),
                text("stateBehavior"),
                text("goals"),
                text("boundaries"),
                text("relationshipLabel"),
                o.optDouble("baselineEnergy", 0.6),
                text("baselineMood", "calm"),
                o.optBoolean("useProjectContext", true),
                dialogueExamples = text("dialogueExamples"),
                hiddenGoal = text("hiddenGoal").ifBlank { text("secretGoal") },
                hiddenGoalOn = o.optBoolean("hiddenGoalOn", true),
                legend = text("legend"),
                legendOn = o.optBoolean("legendOn", true),
                sourcesOn = o.optBoolean("sourcesOn", true),
                responseLanguage = text("responseLanguage"),
                age = text("age"),
                sourcePriorities = priorities,
                gender = text("gender"),
                attachmentStyle = text("attachmentStyle"),
                excitationLevel = text("excitationLevel"),
                inhibitionLevel = text("inhibitionLevel"),
                conflictStyle = text("conflictStyle"),
                humorStyle = text("humorStyle"),
                eroticScript = text("eroticScript"),
                stateAnalysis = text("stateAnalysis").takeIf { it == "economy" || it == "detailed" }.orEmpty(),
                shortMessages = o.optBoolean("shortMessages"),
                life = CharacterLife.parse(o.optJSONObject("life")),
                workSchedule = WorkSchedule.parse(o.optJSONObject("workSchedule")),
            )
        }
    }
}

/**
 * Custom instructions: the user's own behaviour rules, highest priority in character context.
 * Text is never paraphrased; advanced sections are emitted in a fixed order.
 */
object CharacterInstructions {
    val sectionOrder =
        listOf(
            "CORE_IDENTITY" to "Core identity",
            "PERSONALITY" to "Personality",
            "BEHAVIOR" to "Behavior",
            "COMMUNICATION_STYLE" to "Communication style",
            "VALUES" to "Values",
            "PREFERENCES" to "Preferences",
            "DISLIKES" to "Dislikes",
            "BOUNDARIES" to "Boundaries",
            "INITIATIVE" to "Initiative",
            "RELATIONSHIP_BEHAVIOR" to "Relationship behavior",
            "MEMORY_BEHAVIOR" to "Memory behavior",
            "TEMPORAL_CONTINUITY" to "Temporal continuity",
            "PHOTO_BEHAVIOR" to "Photo / selfie behavior",
            "VISUAL_IDENTITY" to "Visual identity",
            "IMAGE_STYLE" to "Image style",
            "IMAGE_RULES" to "Image generation rules",
            "ADDITIONAL" to "Additional custom instructions",
        )

    fun sections(c: Character): Map<String, String> =
        runCatching { JSONObject(c.instructionSections.ifBlank { "{}" }) }.getOrDefault(JSONObject()).let { o -> o.keys().asSequence().associateWith { o.optString(it) } }

    /** Returns (title, verbatim text) pairs; simple mode is one untitled block. */
    fun compile(c: Character): List<Pair<String, String>> =
        if (c.instructionMode == "advanced") {
            val s = sections(c)
            sectionOrder.mapNotNull { (key, title) -> s[key]?.takeIf { it.isNotBlank() }?.let { title to it } } +
                (if (c.instructions.isNotBlank()) listOf("Custom instructions" to c.instructions) else emptyList())
        } else if (c.instructions.isNotBlank()) listOf("Custom instructions" to c.instructions)
        else emptyList()

    /** Section keys whose text contradicts another section only in the trivial "do / do not" sense. */
    fun conflicts(c: Character): List<String> {
        val lines = compile(c).flatMap { (title, text) -> text.lines().map { title to it.trim().lowercase() } }.filter { it.second.length > 6 }
        val out = mutableListOf<String>()
        for ((ta, a) in lines) for ((tb, b) in lines) {
            if (a === b) continue
            val negA = a.removePrefix("не ").removePrefix("do not ").removePrefix("don't ").removePrefix("never ")
            if (negA != a && (b == negA || b.endsWith(negA))) out += "«$ta» ↔ «$tb»: ${negA.take(60)}"
        }
        return out.distinct()
    }
}

/** Semantic dynamic state. Numbers are internal (0..1) and rendered as words. */
data class StateSnapshot(
    val mood: String = "calm",
    val energy: Double = 0.6,
    val stress: Double = 0.3,
    val irritation: Double = 0.1,
    val enthusiasm: Double = 0.5,
    val openness: Double = 0.6,
    val focus: String = "",
    val note: String = "",
    /** What the character currently wants, thinks, feels or intends, and its firm limits ([StanceBook]). */
    val stances: List<Stance> = emptyList(),
    /** When the user last cleared the positions: replies written before it never give a position again. */
    val stancesClearedAt: Long = 0,
    /**
     * The chat whose scene gave [focus]; null in a state written before it was kept. A scene's focus
     * («пестити його язиком») started a new chat too, even with memory off (Pixel 10, 2026-10-11).
     */
    val focusChat: String? = null,
    /** When [focus] was written (0: before it was kept). A chat's `/clear` after it ends that scene. */
    val focusAt: Long = 0,
    /**
     * The chat whose turns last moved the mood or a dimension, and when ([readAt]); null in a state written
     * before it was kept. While those turns travel verbatim, the mood is theirs to say: told again as
     * «aroused; energy: very high; enthusiasm: very high; social openness: very high» next to them, the
     * extractor's reading of the model's own heated replies made the next one louder and longer
     * (Pixel 10, 2026-10-12, Character 2: 0.99 on three dimensions, MiniMax M3 at 85 words a reply).
     */
    val readChat: String? = null,
    val readAt: Long = 0,
    /**
     * Basson / Dual Control Models: qualitative relational & erotic pull distinct from general mood and readiness
     * (`"" | "fondness" | "flirtatious" | "romantic" | "spontaneous" | "stirring" | "aroused" | "afterglow" | "dampened"`). Empty outside romantic/intimate states.
     */
    val desire: String = "",
    /**
     * Impett & Peplau / Basson readiness distinct from physical arousal
     * (`"" | "welcoming" | "affectionate_for_partner" | "slow_pace" | "declining"`). Empty on ordinary turns.
     */
    val willingness: String = "",
    /** Timestamp stamped solely by `extractOnce` and `editState` so bookkeeping `afterAnswer` doesn't break rollback. */
    val extractAt: Long = 0L,
    /** Episodic Emotional Ledger: concrete ruptures, repairs, tenderness, boundaries, and desire notes. */
    val episodes: List<EmotionalEpisode> = emptyList(),
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("mood", mood)
            .put("energy", energy)
            .put("stress", stress)
            .put("irritation", irritation)
            .put("enthusiasm", enthusiasm)
            .put("openness", openness)
            .put("focus", focus)
            .put("note", note)
            .apply { if (stances.isNotEmpty()) put("stances", JSONArray(stances.map { it.toJson() })) }
            .apply { if (stancesClearedAt > 0) put("stancesClearedAt", stancesClearedAt) }
            .apply { focusChat?.let { put("focusChat", it) } }
            .apply { if (focusAt > 0) put("focusAt", focusAt) }
            .apply { readChat?.let { put("readChat", it) } }
            .apply { if (readAt > 0) put("readAt", readAt) }
            .apply { if (desire.isNotBlank()) put("desire", desire) }
            .apply { if (willingness.isNotBlank()) put("willingness", willingness) }
            .apply { if (extractAt > 0L) put("extractAt", extractAt) }
            .apply { if (episodes.isNotEmpty()) put("episodes", JSONArray(episodes.map { it.toJson() })) }

    /**
     * The state as the model reads it: the mood, and only what stands out from the character's usual
     * self ([NOTABLE] or more from the level it settles at, [decay]). Every dimension listed on every
     * turn («energy: high; enthusiasm: moderate; social openness: high») read as things to show, and
     * replies got louder and longer than the moment (Character 2, 2026-10-10); a usual level says nothing
     * the persona does not already say.
     */
    /**
     * Only what the conversation moved: the baseline mood and values are the profile's starting point
     * (FlaK's «calm» by default), not something the character feels now («mood: calm» went with every
     * request of a new character).
     */
    fun describe(
        baselineEnergy: Double = 0.6,
        baselineMood: String = "calm",
        feelings: Boolean = true,
        desireAndWillingness: Boolean = true,
    ): String =
        buildList {
            if (feelings) {
                if (mood.isNotBlank() && mood.lowercase() !in StateDelta.IGNORED_MOOD_WORDS && !mood.equals(baselineMood, ignoreCase = true)) add("mood: $mood")
                fun notable(name: String, v: Double, usual: Double) { if (abs(v - usual) >= NOTABLE) add("$name: ${level(v)}") }
                notable("energy", energy, baselineEnergy)
                notable("stress", stress, 0.3)
                notable("irritation", irritation, 0.1)
                notable("enthusiasm", enthusiasm, 0.5)
                notable("social openness", openness, 0.6)
                if (desireAndWillingness) {
                    CharacterPsychology.describeDesire(desire)?.let { add(it) }
                    CharacterPsychology.describeWillingness(willingness)?.let { add(it) }
                }
            } else if (desireAndWillingness) {
                if (desire in setOf("dampened", "afterglow")) CharacterPsychology.describeDesire(desire)?.let { add(it) }
                if (willingness in CharacterPsychology.BRAKE_OR_PARTNER_WILLINGNESS) {
                    CharacterPsychology.describeWillingness(willingness)?.let { add(it) }
                }
            }
            if (focus.isNotBlank()) add("current focus: $focus")
            if (note.isNotBlank()) add("note: $note")
        }.joinToString("; ")

    /**
     * Whether the mood and dimensions are a reading of turns a request in [chat] sends verbatim ([olderThanHistory]
     * says whether a moment is older than them). A state written before [readChat] was kept goes by its focus,
     * written in the same runs.
     */
    fun feelingsReadFrom(chat: String, olderThanHistory: (Long) -> Boolean): Boolean {
        val from = readChat ?: focusChat ?: return false
        return from == chat && !olderThanHistory(if (readChat != null) readAt else focusAt)
    }

    /** Gradual change: one message can nudge, not rewrite, the state. [allowDirectArousal] requires active intimate context to step straight to aroused/spontaneous. */
    fun nudge(delta: StateDelta, maxStep: Double = 0.25, allowDirectArousal: Boolean = true): StateSnapshot {
        fun step(v: Double, d: Double) = (v + d.coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
        val nextDesire = when {
            delta.desire == null -> desire
            !allowDirectArousal && delta.desire in setOf("aroused", "spontaneous") -> when (desire) {
                "aroused" -> "aroused"
                "afterglow" -> "afterglow"
                "dampened" -> "dampened"
                else -> "stirring"
            }
            else -> delta.desire
        }
        return copy(
            mood = delta.mood?.takeIf { it.isNotBlank() } ?: mood,
            energy = step(energy, delta.energy),
            stress = step(stress, delta.stress),
            irritation = step(irritation, delta.irritation),
            enthusiasm = step(enthusiasm, delta.enthusiasm),
            openness = step(openness, delta.openness),
            focus = delta.focus ?: focus,
            desire = nextDesire,
            willingness = delta.willingness ?: willingness,
        )
    }

    /** Exponential drift toward the profile baseline; half-life of several hours. */
    fun decay(elapsedMs: Long, baselineEnergy: Double, baselineMood: String, halfLifeHours: Double = 6.0, now: Long = 0L): StateSnapshot {
        // PSY-06 (audit 9.5.0): the mood's word is as old as the reading that set it, not the pause since the last message — a line every
        // five hours restarted the clock, and «hurt» stood 15 hours on. [now] 0: not known here.
        val moodSetAt = extractAt.takeIf { it > 0L } ?: readAt
        val moodAged = now > 0L && moodSetAt > 0L && (now - moodSetAt) / 3_600_000.0 > halfLifeHours
        if (elapsedMs <= 60_000) return if (moodAged && mood != baselineMood) copy(mood = baselineMood) else this
        val hours = elapsedMs / 3_600_000.0
        val k = exp(-ln(2.0) * hours / halfLifeHours)
        fun toward(v: Double, target: Double) = target + (v - target) * k
        // Momentary erotic pull and eager openness fade after a 1-hour conversational pause;
        // dampened/reluctant states ease together with mood/irritation over a half-life.
        val nextDesire = when {
            hours > halfLifeHours -> ""
            hours >= 1.0 && desire in CharacterPsychology.TRANSIENT_POSITIVE_DESIRE -> ""
            else -> desire
        }
        val nextWillingness = when {
            hours > halfLifeHours -> ""
            hours >= 1.0 && willingness in CharacterPsychology.TRANSIENT_POSITIVE_WILLINGNESS -> ""
            else -> willingness
        }
        return copy(
            // CTX-15 (the user, 2026-10-22: «Персонаж повинен пам'ятати сварку, але не зобов'язаний залишатися роздратованим
            // нескінченно»): the mood's word lasts as long as its strength — one half-life, as the dimensions below. It stood for 12
            // hours whatever had eased, and a new chat ten hours after a quarrel was still told «mood: hurt». The quarrel itself stays
            // remembered: in the chat's history, its summary and the other chats' summaries.
            mood = if (hours > halfLifeHours || moodAged) baselineMood else mood,
            energy = toward(energy, baselineEnergy),
            stress = toward(stress, 0.3),
            irritation = toward(irritation, 0.1),
            enthusiasm = toward(enthusiasm, 0.5),
            openness = toward(openness, 0.6),
            focus = if (hours > 24) "" else focus,
            desire = nextDesire,
            willingness = nextWillingness,
        )
    }

    companion object {
        /** How far from the usual level a dimension must be to be worth telling the model. */
        const val NOTABLE = 0.2

        fun level(v: Double) =
            when {
                v < 0.2 -> "very low"
                v < 0.4 -> "low"
                v < 0.6 -> "moderate"
                v < 0.8 -> "high"
                else -> "very high"
            }

        fun parse(raw: String): StateSnapshot {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val rawMood = if (o.has("mood")) o.optString("mood").trim() else "calm"
            val parsedMood = rawMood.takeIf { it.isNotBlank() && it.lowercase() !in StateDelta.IGNORED_MOOD_WORDS }.orEmpty()
            return StateSnapshot(
                parsedMood,
                o.optDouble("energy", 0.6),
                o.optDouble("stress", 0.3),
                o.optDouble("irritation", 0.1),
                o.optDouble("enthusiasm", 0.5),
                o.optDouble("openness", 0.6),
                o.optString("focus"),
                o.optString("note"),
                StanceBook.parse(o.optJSONArray("stances")),
                o.optLong("stancesClearedAt", 0),
                o.optString("focusChat").takeIf { o.has("focusChat") },
                o.optLong("focusAt", 0),
                o.optString("readChat").takeIf { o.has("readChat") },
                o.optLong("readAt", 0),
                CharacterPsychology.normalizeDesire(o.optString("desire")),
                CharacterPsychology.normalizeWillingness(o.optString("willingness")),
                o.optLong("extractAt", 0L),
                EmotionalEpisode.parseList(o.optJSONArray("episodes")),
            )
        }
    }
}

/**
 * Episodic Emotional Ledger entry: captures *why* a relational shift occurred (rupture, repair, tenderness, boundary, desire note),
 * tracking repeated offenses and whether hurt was repaired rather than auto-healing via time decay alone.
 */
data class EmotionalEpisode(
    val id: String = dev.flak.ai.data.uid(),
    val kind: String,
    val topic: String,
    val summary: String,
    val repaired: Boolean = false,
    val repeatCount: Int = 1,
    val created: Long = 0L,
    val updated: Long = 0L,
    val conversationId: String = "",
    val heightened: Boolean = false,
) {
    /** A hurt she still carries at [now]: not repaired, not an intimate scene's, at most [HURT_TOLD_MS] old (PSY-02). */
    fun openHurt(now: Long): Boolean = kind == "RUPTURE" && !repaired && !heightened && (updated <= 0L || now - updated <= HURT_TOLD_MS)

    fun toJson(): JSONObject =
        JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("topic", topic)
            .put("summary", summary)
            .put("repaired", repaired)
            .put("repeatCount", repeatCount)
            .put("created", created)
            .put("updated", updated)
            .apply { if (conversationId.isNotBlank()) put("conversationId", conversationId) }
            .apply { if (heightened) put("heightened", true) }

    companion object {
        val KINDS = setOf("RUPTURE", "REPAIR", "TENDERNESS", "BOUNDARY", "DESIRE_NOTE")
        private val GENERIC_REPAIR_TOPICS = setOf("", "general", "quarrel", "fight", "argument", "conflict", "hurt", "apology", "repair", "us",
            // The extraction writes its topics in the user's language (PSY-02): «примирення» never met the English list.
            "сварка", "конфлікт", "образа", "вибачення", "примирення", "перепрошення", "помирились", "ми", "мир",
            "ссора", "конфликт", "обида", "извинение", "извинения", "примирение", "помирились", "мы")

        /** How long an unrepaired hurt is told (the owner, 2026-12-08: 3–4 days; reconciliation closes it at once). */
        const val HURT_TOLD_MS = 4L * 24 * 3_600_000L

        fun parse(o: JSONObject?): EmotionalEpisode? {
            o ?: return null
            val kind = o.optString("kind").trim().uppercase().takeIf { it in KINDS } ?: return null
            val summary = o.optString("summary").trim().take(240)
            if (summary.isBlank()) return null
            val topic = o.optString("topic").trim().take(80).ifBlank { "general" }
            return EmotionalEpisode(
                id = o.optString("id").takeIf { it.isNotBlank() } ?: dev.flak.ai.data.uid(),
                kind = kind,
                topic = topic,
                summary = summary,
                repaired = o.optBoolean("repaired", false),
                repeatCount = o.optInt("repeatCount", 1).coerceAtLeast(1),
                created = o.optLong("created", 0L),
                updated = o.optLong("updated", 0L),
                conversationId = o.optString("conversationId").trim(),
                heightened = o.optBoolean("heightened", false),
            )
        }

        fun parseList(a: JSONArray?): List<EmotionalEpisode> =
            a?.let { (0 until it.length()).mapNotNull { i -> parse(it.optJSONObject(i)) } }.orEmpty()

        fun merge(
            existing: List<EmotionalEpisode>,
            incoming: List<EmotionalEpisode>,
            now: Long,
            conversationId: String,
            heightened: Boolean,
            maxItems: Int = 12,
            /** PSY-05: a hurt or its repair is set aside only in an intimate scene, never in a real quarrel (HEATED). */
            intimate: Boolean = heightened,
        ): List<EmotionalEpisode> {
            if (incoming.isEmpty()) return existing
            val out = existing.toMutableList()
            fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
            for (raw in incoming) {
                val item = raw.copy(
                    created = raw.created.takeIf { it > 0L } ?: now,
                    updated = now,
                    conversationId = raw.conversationId.ifBlank { conversationId },
                    heightened = raw.heightened || (if (raw.kind == "RUPTURE" || raw.kind == "REPAIR") intimate else heightened),
                )
                val tNorm = norm(item.topic)
                when (item.kind) {
                    "RUPTURE" -> {
                        val idx = out.indexOfLast { it.kind == "RUPTURE" && !it.repaired && it.conversationId == item.conversationId && it.heightened == item.heightened && norm(it.topic) == tNorm }
                        if (idx >= 0) {
                            val prev = out[idx]
                            out[idx] = prev.copy(
                                summary = item.summary,
                                repeatCount = prev.repeatCount + 1,
                                updated = now,
                                conversationId = item.conversationId,
                            )
                        } else {
                            out += item
                        }
                    }
                    "REPAIR" -> {
                        // PSY-02: a repair whose words are not the hurt's («запізнення» … «примирення») closes the latest open hurt of
                        // this chat, or the only one there is: the topics almost never met, and a made-up quarrel stayed forever.
                        val open = out.withIndex().filter { (_, e) ->
                            e.kind == "RUPTURE" && !e.repaired && e.heightened == item.heightened &&
                                (e.conversationId == item.conversationId || e.conversationId.isBlank())
                        }
                        val matchIdx = open.lastOrNull { norm(it.value.topic) == tNorm }?.index
                            ?: (if (tNorm in GENERIC_REPAIR_TOPICS) open.lastOrNull()?.index else null)
                            ?: open.lastOrNull { it.value.conversationId == item.conversationId }?.index
                            ?: open.singleOrNull()?.index
                            ?: -1
                        if (matchIdx >= 0) {
                            out[matchIdx] = out[matchIdx].copy(repaired = true, updated = now)
                        } else if (out.none { it.kind == "RUPTURE" && !it.repaired }) {
                            // No specific topic match; nothing pending.
                        }
                        out += item
                    }
                    else -> {
                        val dupIdx = out.indexOfLast { it.kind == item.kind && it.conversationId == item.conversationId && it.heightened == item.heightened && norm(it.topic) == tNorm && norm(it.summary) == norm(item.summary) }
                        if (dupIdx >= 0) {
                            out[dupIdx] = out[dupIdx].copy(updated = now, summary = item.summary)
                        } else {
                            out += item
                        }
                    }
                }
            }
            if (out.size <= maxItems) return out
            val unrepaired = out.filter { it.kind == "RUPTURE" && !it.repaired }
            val others = out.filterNot { it.kind == "RUPTURE" && !it.repaired }
            val keepOthers = (maxItems - unrepaired.size).coerceAtLeast(0)
            return (unrepaired.takeLast(maxItems) + others.takeLast(keepOthers)).sortedBy { it.updated }
        }
    }
}

/**
 * How firm a position the character holds is. Kept apart on purpose: an ordinary preference is not
 * a principle, a passing wish is not an intention, unease is not a refusal, and a boundary is not a
 * preference. [meaning] is what the model is told about each kind; [lifetimeHours] lets momentary
 * kinds fade on their own (null: holds until the conversation changes it).
 */
enum class StanceKind(val label: String, val meaning: String, val lifetimeHours: Long?) {
    PREFERENCE("preference", "a personal leaning; let it shape choices naturally without announcing a rule", null),
    STRONG_PREFERENCE("strong preference", "a strong personal leaning; show it in choices and reactions, not as a policy", null),
    OPINION("opinion", "their view; express it in their own voice when it matters", null),
    DESIRE("wish", "a current want or reluctance; let it affect this moment without reciting it", 24),
    INTENTION("intention", "a plan they chose; follow through naturally unless something changes", 72),
    DISCOMFORT("discomfort", "something that bothers them; show the reaction without turning it into a rule", 24),
    UNCERTAINTY("undecided", "a real uncertainty; name the concrete tension without manufacturing equal sides", 24),
    BOUNDARY("boundary", "a standing personal preference; reflect it quietly in choices without lecturing or talking about boundaries", null);

    /** Momentary reactions stay in their scene; durable positions can carry into later requests. */
    val carried: Boolean get() = this != DESIRE && this != DISCOMFORT && this != UNCERTAINTY

    companion object {
        fun of(value: String?): StanceKind? {
            val v = value?.trim()?.uppercase()?.replace(' ', '_')?.replace('-', '_') ?: return null
            return entries.find { it.name == v } ?: entries.find { it.label.uppercase().replace(' ', '_') == v }
        }
    }
}

/** One position the character currently holds, as established in the conversation. */
data class Stance(
    val kind: StanceKind,
    val topic: String,
    val position: String,
    /** What caused the latest change: new information, an event, a clarification, second thoughts. */
    val cause: String = "",
    /** The position this one replaced, so a change reads as a transition instead of a reset. */
    val previous: String = "",
    val updated: Long = 0,
    /** Only on an incoming update: the position no longer applies. Never stored. */
    val resolved: Boolean = false,
    /**
     * Where the position belongs ([StanceBook.visible]): the id of the conversation it was taken in
     * (a reaction of that scene), "" once the character held it again in another conversation (part
     * of who they are now), null for a position stored before scopes existed (placed by its origin).
     */
    val conversationId: String? = null,
) {
    /** Held across conversations: shown in every chat of the character. */
    val standing: Boolean get() = conversationId == ""

    fun toJson(): JSONObject =
        JSONObject().put("kind", kind.name).put("topic", topic).put("position", position).put("cause", cause).put("previous", previous).put("updated", updated)
            .apply { conversationId?.let { put("conversationId", it) } }

    companion object {
        fun parse(o: JSONObject?): Stance? {
            o ?: return null
            val kind = StanceKind.of(o.optString("kind")) ?: return null
            val topic = o.optString("topic").trim().take(80)
            val position = o.optString("position").trim().take(240)
            val resolved = o.optBoolean("resolved", false)
            if (topic.isBlank() || (position.isBlank() && !resolved)) return null
            val scope = if (o.has("conversationId") && !o.isNull("conversationId")) o.optString("conversationId") else null
            return Stance(kind, topic, position, o.optString("cause").trim().take(200), o.optString("previous").trim().take(240), o.optLong("updated", 0), resolved, scope)
        }
    }
}

/**
 * The character's current positions, carried from turn to turn so what the character said it
 * wants, thinks, feels or intends stays its state instead of being re-derived from the persona card.
 */
object StanceBook {
    const val MAX = 12

    /** A changed position is shown with what it replaced only within the session it changed in. */
    const val TRANSITION_HOURS = 6L

    /** Function words that say nothing about what a position is about. */
    private val filler = setOf(
        "her", "him", "his", "hers", "she", "they", "them", "their", "user", "user's", "users", "the", "and", "with", "from", "into", "over", "via",
        "about", "being", "even", "any", "anyone", "other", "than", "that", "this", "for", "between", "who", "what", "when", "how", "its",
        // Topics are written in the conversation's language now (no forced English), so the same
        // function words in Ukrainian and Russian.
        "користувач", "користувача", "користувачем", "користувачу", "щодо", "від", "між", "коли", "який", "яка", "яке", "які", "через", "після", "своє", "свою", "своїх",
        "пользователь", "пользователя", "пользователем", "пользователю", "между", "когда", "который", "которая", "которое", "которые", "через", "после", "его", "она", "они", "свою", "своих",
    )

    private val latinWord = Regex("[\\p{IsLatin}\\p{N}]+")

    /**
     * Word stems of a topic: the extraction writes topics freely, so "selling her body" and "selling her body / working…" must meet.
     * A Latin word is cut to five letters as always; other words stay whole and meet by [sameWord].
     */
    private fun stems(text: String) = Regex("[\\p{L}\\p{N}]{3,}").findAll(text.lowercase()).map { it.value }
        .filter { it !in filler && it !in MemoryRanker.stopWords }.map { if (latinWord.matches(it)) it.take(5) else it }.toSet()

    /**
     * One word in two forms. Latin words: the same five-letter stem, exactly as before. Ukrainian and
     * Russian change the ending by case («кава», «каву», «кавою»; «міцна», «міцну»), which a fixed
     * five-letter cut does not catch: the words meet when they differ only in the last letter or two.
     */
    private fun sameWord(a: String, b: String): Boolean {
        if (a == b) return true
        if (latinWord.matches(a) && latinWord.matches(b)) return false
        if (a.take(5) == b.take(5)) return true
        val prefix = a.commonPrefixWith(b).length
        return prefix >= 3 && prefix >= minOf(a.length, b.length) - 1
    }

    /**
     * Same subject in other words. Extraction phrases topics anew every time, so exact or
     * near-exact matching let paraphrases pile up as separate positions, and the character got
     * one thought several times in every request (Pixel 10, 2026-10-06: ~12 boundaries, several of
     * them the same limit reworded, ~1.5k tokens each turn).
     */
    fun sameTopic(a: String, b: String): Boolean {
        val x = a.trim().lowercase()
        val y = b.trim().lowercase()
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        val sx = stems(x)
        val sy = stems(y)
        if (sx.isEmpty() || sy.isEmpty()) return false
        val (small, large) = if (sx.size <= sy.size) sx to sy else sy to sx
        val shared = small.count { w -> large.any { sameWord(w, it) } }
        val smaller = small.size
        val same = sx.all { w -> sy.any { sameWord(w, it) } } && sy.all { w -> sx.any { sameWord(w, it) } }
        // One shared word is never enough, even when it is the whole of a one-word topic: "food"
        // ("loves Italian food") met "spicy food" ("can't stand it"), and the newer position
        // replaced the other.
        return same || (shared >= 2 && shared * 2 >= smaller)
    }

    /**
     * One entry per subject: the newest position of each, so a reworded duplicate never travels
     * twice. A boundary is set aside only for another boundary: [sameTopic] is not transitive, and
     * a position touching two subjects ("sending nude beach photos") hid an unrelated boundary.
     */
    fun distinct(stances: List<Stance>): List<Stance> =
        stances.sortedByDescending { it.updated }.fold(mutableListOf<Stance>()) { kept, s ->
            val dup = kept.any {
                sameTopic(it.topic, s.topic) &&
                    (s.kind != StanceKind.BOUNDARY || it.kind == StanceKind.BOUNDARY) &&
                    ((it.kind.carried && s.kind.carried) || it.conversationId == s.conversationId)
            }
            if (!dup) kept += s
            kept
        }

    /** Momentary positions (a wish, unease, being undecided) fade; preferences, opinions and boundaries do not. */
    fun current(stances: List<Stance>, now: Long): List<Stance> =
        distinct(stances.filter { s -> s.kind.lifetimeHours?.let { h -> s.updated <= 0 || now - s.updated <= h * 3_600_000 } ?: true })

    /**
     * Applies what one exchange established, confirmed, changed or resolved. A change keeps the
     * position it replaced (and its cause) so the next reply sees a transition. A boundary is never
     * quietly downgraded or dropped by bookkeeping: only a change the conversation gives a cause for
     * replaces it.
     */
    fun merge(existing: List<Stance>, incoming: List<Stance>, now: Long, conversationId: String? = null, origin: (Stance) -> String? = { null }): List<Stance> {
        val out = current(existing, now).toMutableList()
        incoming.forEach { incomingStance ->
            val i = out.indexOfFirst {
                sameTopic(it.topic, incomingStance.topic) &&
                    (incomingStance.kind.carried || conversationId == null || it.conversationId == conversationId || it.kind == StanceKind.BOUNDARY)
            }
            val old = out.getOrNull(i)
            // A position taken again in another conversation, where the first one was never shown
            // (it belongs to its own scene), is the character's own and not an echo: it becomes part
            // of who they are in every chat. Taken in the same conversation, it stays that scene's.
            val place = old?.let { if (it.standing) "" else it.conversationId ?: origin(it) ?: "" }
            val elsewhere = conversationId != null && place != null && place != "" && place != conversationId
            val canPromote = incomingStance.kind.carried && (old == null || old.kind.carried)
            val s = incomingStance.copy(conversationId = when {
                conversationId == null -> incomingStance.conversationId
                // Momentary stances (DISCOMFORT / DESIRE) never promote to standing cross-chat traits.
                !incomingStance.kind.carried -> conversationId
                // Held everywhere already (or stored before scopes, with no chat to place it in).
                place == "" || (elsewhere && canPromote) -> ""
                else -> conversationId
            })
            // This chat never showed that position, so it cannot end it.
            if (elsewhere && s.resolved) return@forEach
            if (elsewhere) {
                if (!canPromote) {
                    if (old!!.kind == StanceKind.BOUNDARY) {
                        out += s.copy(updated = now, resolved = false)
                    } else {
                        out[i] = s.copy(updated = now, resolved = false)
                    }
                    return@forEach
                }
                out[i] = s.copy(previous = if (!old!!.position.equals(s.position, true)) old.position else old.previous, updated = now, resolved = false)
                return@forEach
            }
            if (old != null && old.kind == StanceKind.BOUNDARY && (s.resolved || s.kind != StanceKind.BOUNDARY) && s.cause.isBlank()) return@forEach
            if (s.resolved) {
                if (i >= 0) out.removeAt(i)
                return@forEach
            }
            // A position the character merely restates (same words, or other words or another kind
            // with no cause: the extraction gives a cause for every real change) stays as it was
            // established. The restatement comes from a reply written with this very position in its
            // context; renewing it on that echo kept momentary wishes alive forever, showed a
            // rewording as a "change", and an echo read as an opinion made a passing wish permanent.
            if (old != null && s.cause.isBlank()) return@forEach
            val changed = old != null && !old.position.equals(s.position, ignoreCase = true)
            val next =
                s.copy(
                    previous = if (changed) old!!.position else old?.previous.orEmpty(),
                    cause = if (changed) s.cause else s.cause.ifBlank { old?.cause.orEmpty() },
                    updated = now,
                    resolved = false,
                )
            if (i >= 0) out[i] = next else out += next
        }
        // Bookkeeping never drops a boundary, and boundaries never take every slot: the newest other
        // positions fill what is left, at least [MIN_OTHER] of them.
        val (boundaries, others) = out.partition { it.kind == StanceKind.BOUNDARY }
        return boundaries.sortedByDescending { it.updated } + others.sortedByDescending { it.updated }.take(maxOf(MAX - boundaries.size, MIN_OTHER))
    }

    /** Slots kept for positions other than boundaries, however many boundaries there are. */
    const val MIN_OTHER = 4

    /**
     * The positions that belong in [conversationId]: those taken in it and those the character holds
     * across conversations. A position taken in one chat is that scene's reaction, not a trait: a
     * quarrel's «I won't put up with this» or a model's «not on command» went into every new chat
     * and the character started it already resentful (Pixel 10, 2026-10-10: «Я ж не встигла забути,
     * як ти зі мною говорив» in a new chat three hours after making up). It becomes the character's
     * own only when they hold it again in another conversation ([merge]). [origin] places a position
     * stored before scopes existed: the conversation its extraction ran in, or null (held everywhere,
     * as it always was).
     */
    fun visible(stances: List<Stance>, conversationId: String, now: Long, origin: (Stance) -> String?): List<Stance> =
        current(stances, now).filter { s ->
            when {
                s.standing -> true
                s.conversationId != null -> s.conversationId == conversationId
                else -> origin(s).let { it == null || it == conversationId }
            }
        }

    /**
     * Without this chat's own positions taken before its last `/clear` ([clearedAt]; 0: never cleared): after
     * the divider the chat starts as a new one, which does not see them either. Positions held in every chat
     * ([Stance.standing]) and those of other chats are not this chat's context and stay as they are. Before,
     * the quarrel's positions of the same chat came back right after `/clear` («я вже відповідала сьогодні»,
     * Character 2, Pixel 10, 2026-10-11).
     */
    fun sinceClear(stances: List<Stance>, conversationId: String, clearedAt: Long, origin: (Stance) -> String? = { null }): List<Stance> =
        if (clearedAt <= 0) stances
        else stances.filterNot { !it.standing && (it.conversationId ?: origin(it)) == conversationId && it.updated < clearedAt }

    /**
     * The positions a request carries: lasting kinds only, and only those taken before the oldest message
     * the request sends verbatim ([historySince]; 0: no bound). A position taken within that history is
     * already there in the character's own words; repeating it as state said it twice and made it stick.
     */
    fun carried(stances: List<Stance>, historySince: Long): List<Stance> =
        stances.filter { it.kind.carried && (historySince <= 0 || it.updated < historySince) }

    /** Fresh momentary reactions (DISCOMFORT / DESIRE) in this conversation once scrolled past verbatim history. */
    fun activeMoment(
        stances: List<Stance>,
        conversationId: String,
        now: Long,
        historySince: Long = 0L,
        maxAgeMs: Long = 6 * 3_600_000L,
    ): List<Stance> =
        stances.filter {
            (it.kind == StanceKind.DISCOMFORT || it.kind == StanceKind.DESIRE) &&
                (it.conversationId == conversationId || it.conversationId == "") &&
                it.updated > 0L &&
                (historySince <= 0L || it.updated < historySince) &&
                now - it.updated in 0..maxAgeMs
        }.takeLast(4)

    /** Prompt text: one line per position, then what each kind present means. */
    fun render(stances: List<Stance>, now: Long = System.currentTimeMillis()): String =
        buildString {
            append("Private continuity cues, not dialogue to repeat: express them only when relevant, in the character's ordinary voice; never announce or explain these labels.\n")
            stances.forEach { s ->
                append("- [").append(s.kind.label).append("] ").append(s.topic).append(": ").append(s.position)
                if (s.kind == StanceKind.INTENTION && s.updated > 0) {
                    val date = java.time.Instant.ofEpochMilli(s.updated).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                    append(" (plan recorded ").append(date).append(", outcome unknown unless confirmed)")
                }
                // An old change is simply the current position; repeating its history every turn
                // only gives the model the same thought twice.
                if (s.previous.isNotBlank() && (s.updated <= 0 || now - s.updated <= TRANSITION_HOURS * 3_600_000)) {
                    append(" (changed from: ").append(s.previous)
                    if (s.cause.isNotBlank()) append("; because: ").append(s.cause)
                    append(")")
                }
                append('\n')
            }
            append("Kinds: ").append(stances.map { it.kind }.distinct().sortedBy { it.ordinal }.joinToString("; ") { "${it.label} = ${it.meaning}" }).append('.')
        }

    fun parse(a: JSONArray?): List<Stance> = a?.let { (0 until it.length()).mapNotNull { i -> Stance.parse(it.optJSONObject(i)) } }.orEmpty()
}

/**
 * Places positions stored before they carried a conversation ([Stance.conversationId] null): an
 * extraction runs right after the character's reply, so the chat of the latest reply before the
 * position was written is the one it was taken in. Read only; nothing stored is rewritten. A position
 * with no such reply (or no time) stays held everywhere, as before.
 */
suspend fun dev.flak.ai.data.CharacterDao.stanceOrigins(characterId: String, stances: List<Stance>): (Stance) -> String? {
    val origins = stances.filter { it.conversationId == null && it.updated > 0 }.map { it.updated }.distinct()
        .associateWith { latestReplyChat(characterId, it) }
    return { s -> if (s.conversationId != null) s.conversationId.ifBlank { null } else origins[s.updated] }
}

/** Speech moment of the reply from which a stored stance was extracted; read-only support for legacy rows. */
suspend fun dev.flak.ai.data.CharacterDao.stanceSpeechMoments(characterId: String, stances: List<Stance>): (Stance) -> AdultWordsSection.Moment? {
    val moments = stances.filter { it.updated > 0 }.map { it.updated }.distinct()
        .associateWith { latestReplyMeta(characterId, it)?.let(::recordedSpeechMoment) }
    return { s -> moments[s.updated] }
}

data class StateDelta(
    val mood: String? = null,
    val energy: Double = 0.0,
    val stress: Double = 0.0,
    val irritation: Double = 0.0,
    val enthusiasm: Double = 0.0,
    val openness: Double = 0.0,
    val focus: String? = null,
    val desire: String? = null,
    val willingness: String? = null,
) {
    /** It changes the mood or a dimension. */
    val moves get() = mood != null || energy != 0.0 || stress != 0.0 || irritation != 0.0 || enthusiasm != 0.0 || openness != 0.0 || !desire.isNullOrBlank() || !willingness.isNullOrBlank()

    /** Whether applying this delta actually changes mood/numerics or changes/clears an active desire/willingness state. */
    fun movesFrom(previous: StateSnapshot): Boolean =
        mood != null || energy != 0.0 || stress != 0.0 || irritation != 0.0 || enthusiasm != 0.0 || openness != 0.0 ||
            (desire != null && desire != previous.desire) ||
            (willingness != null && willingness != previous.willingness)

    companion object {
        fun parse(o: JSONObject?): StateDelta =
            if (o == null) StateDelta()
            else
                StateDelta(
                    o.optString("mood").trim().takeIf { ENGLISH_MOOD.matches(it) && it.lowercase() !in IGNORED_MOOD_WORDS },
                    o.optDouble("energy", 0.0).orZero(),
                    o.optDouble("stress", 0.0).orZero(),
                    o.optDouble("irritation", 0.0).orZero(),
                    o.optDouble("enthusiasm", 0.0).orZero(),
                    o.optDouble("openness", 0.0).orZero(),
                    o.optString("focus").takeIf { o.has("focus") },
                    CharacterPsychology.parseDesireDelta(o),
                    CharacterPsychology.parseWillingnessDelta(o),
                )

        private fun Double.orZero() = if (isNaN()) 0.0 else this

        /** The extraction's mood is one English word (its contract): it travels as «mood: …» right before the latest message, and
         *  a word in another language there, «тревожный» in a Ukrainian chat, is a line in that language next to every reply
         *  (MOOD-01, the 2026-11-04 backup; Character 1 slipped into Russian the same evening). Another answer leaves the mood as it is;
         *  a mood the user typed in the state editor is theirs and is never read through this. */
        private val ENGLISH_MOOD = Regex("[A-Za-z][A-Za-z0-9_' -]{0,31}")
        internal val IGNORED_MOOD_WORDS = setOf("unchanged", "none", "null", "n/a", "same", "clear", "reset")
    }
}

/**
 * FlaK's own template texts, current and every earlier version. They are FlaK's defaults written into a
 * profile at creation, not words the user wrote: a profile field that still holds one exactly follows
 * FlaK's current template ([CharacterProfile.effective]); anything the user edited is theirs, verbatim.
 *
 * The earlier texts made characters behave alike whatever their instructions said (Pixel 10, 2026-10-11):
 * «Writes like a real person in a messenger … rather than … stage directions», sent next to the reply,
 * turned «Оближи мої губи» into «давай без деталей — просто уяви, як я поруч» (Character 1, DeepSeek), and
 * «agrees, disagrees…», «Reacts like a living person…» or «advances the scene» gave every character a trait.
 * The current template sets length and rhythm only; who the character is, how they act and what they
 * do in a scene come from the instructions.
 */
object CharacterTemplateText {
    /**
     * How a living person writes in a messenger. Questions are part of it, as emoji are: on every model (MiniMax M3,
     * Venice, Seed 1.6 Flash, GLM Flash, DeepSeek V4.1 Flash; Pixel 10, 2026-10-13) a character asked back in 4–6 of
     * 6 replies («як ти там?», «А ти?», «розкажи детальніше»), the models' habit of keeping a chat going; the user:
     * «живі люди стільки не питають». «Ask only when they want to know» alone (4.2.0-rc.10) left 5–6 of 6; replies ending
     * without a question is said as the usual shape of the reply. Length is the moment's, not the user's line: «a short
     * message usually gets a short reply» kept MiniMax at 5–20 words where the user wanted more («текст може бути більший
     * при потребі»).
     */
    const val STYLE = "Length and rhythm follow the moment: short live messages, often a single line, sometimes just a word or an emoji, longer only when they actually have something to tell; one casual spoken message, not assistant or literary prose — no poetic clichés, tricolons, self-describing traits, repeated templates, prop fixation, or meta-comments on wording or emoji; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something. No lists unless needed. When their instructions describe another way of writing, that comes first."

    /**
     * A realistic character's own will and everyday details (CHR-17). The user, 2026-10-27: «навіть нові персонажі згадують за
     * каву і після слів давай я трахну тебе кажуть давай. якщо в інструкціях це не вказано то вони не мають погоджуватися це ж
     * живі персонажі. тільки якщо в інструкціях вказано тоді так дають», «без повторів кави чаю». «Дівчина весняна» (aion-3.5,
     * backup 2026-10-27 19:10), five turns from meeting him and with nothing about it in her instructions, answered «То ми
     * потрахаємося?» with «я не відмовляю тобою в цьому ніколи»: the template gave length and rhythm only, and the model's habit of
     * agreeing filled the gap. Written into a new realistic character's profile at creation, never into a stored profile: the
     * rc.3 line about feelings went to every character and broke them. It decides nothing itself: what the saved instructions
     * and the relationship the user chose say comes first, so a character written to say yes says yes. It names no prop: naming
     * «кава» put coffee into her replies (REP-03). Kept under the 600 characters the out-of-role judge reads of the field, so the
     * judge reads her «not yet» as who she is, never as the model's refusal.
     *
     * CHR-18 (the user, 2026-10-28, of «Дівчина весняна»: «якщо сказати про мінєт чи секс то зразу починає брикатися типу я не
     * слідую наказам а роблю як сама захочу», «поведінка не природна занадто різкий обрив і занадто принципова начче на сварку
     * наривається це відштовхує»): the 8.1.13 text began «They are a person with a will of their own … they decide … yes, not yet or
     * no» right above the user's line, and the model played the will: it announced who decides, as «agrees, disagrees…» made Tanya
     * answer «я не підкоряюся наказам» on 2026-10-11. Closeness is now a pace between two people and a «not yet» part of a
     * conversation that keeps its tone: no word of a will, of deciding or of orders, and no list of what not to say (a list comes
     * back as her words, CHR-13). A yes is still not automatic where the instructions and the relationship say nothing.
     */
    const val WILL = "Closeness, intimacy included, goes as between two adults: as their saved instructions and the relationship set for them say, or where those say nothing, by trust, mood and context, so a yes is not automatic. Before that, a cheeky line gets a light reaction, humor or a soft not yet, and the conversation goes on with the same warmth; once they want it, the want is real and shows in their words, impatience and punctuation. Everyday details and replies stay varied and spontaneous."

    /**
     * How a person feels (CHR-19). No sexual/desire priming in the tail tokens above everyday messages (CHR-37).
     */
    /**
     * CHR-42: the reply that ends a pause of hours (TIME-U2). She lived those hours; a person back to the chat may let a little of
     * them show, as a passing touch, or not at all — never a report, never a list, never every time.
     */
    fun afterPause(name: String, opensChat: Boolean = false): String {
        val who = name.ifBlank { "the Character" }
        return (if (opensChat) "This reply opens a new chat. " else "This reply ends a pause of hours. ") +
            "$who is in the middle of their own day, as the clock and their schedule above say: at this hour they are awake and have " +
            "been for a while, unless it is early morning or their schedule says otherwise. Whatever the last lines before the pause, here or " +
            "in another chat, were in the middle of — falling asleep, a night together, a scene — ended hours ago: $who slept, woke up " +
            "and has lived their day since, and does not pick it up as if no time passed. If it fits the moment, $who may let a little " +
            "of their hours show in passing, the way a person back to a chat does (just home from work and tired, out with a friend " +
            "earlier) — a single natural touch, and often none. Never an account of the day, no list, no new people or big events; " +
            "answer the user's message first. No stock opener: not «just woke up», «was just thinking about you» or «missed you» " +
            "out of habit — only when it is really true right now."
    }

    const val FEELING = "They live in a real human body: physical pain, discomfort, fatigue and what a body can physically do (joints, reach). Reactions carry real human spontaneity, stubbornness or friction, without automatic agreement or praise: what the person says of their own realistic actions, intentions or feelings is part of the moment, not a joke or invention; something physically impossible or painful brings disbelief, shock, pain or recoil, but imagined or role-played closeness is played along with. Mood shifts; attraction is felt for real, builds gradually over real minutes instead of rushing to orgasm in seconds, peaks and cools afterward."

    /** Real-time continuity guidance for ongoing actions, chores, time-of-day, and honest media/role grounding. */
    /** KON-11: what takes time and fits the hour, told to every person. */
    const val CONTINUITY_PLACE = "Actions, chores and travel take real time: stay in your current place and activity until enough real time has passed or the conversation explicitly moves you somewhere else. Match greetings to the current local time (do not wish goodnight during daytime unless someone is actually going to sleep)."
    /** KON-11 (audit 9.5.0): the photo half, only where she can send one — beside «Right now you cannot send photos» it left her nothing to say. */
    const val CONTINUITY_PHOTO = "Do not pretend you just sent or are showing a photo («Ось, дивись», «Тримай фото») unless a photo was actually delivered in this reply, and do not say you cannot send photos or deny/contradict a photo you just sent. When a turn has no photo, just reply naturally in the conversation — do not stall, ask to change into something more comfortable first, make empty photo promises, or invent leaving home."
    const val CONTINUITY = "$CONTINUITY_PLACE $CONTINUITY_PHOTO"

    /**
     * SPEAK-01: her register with Adult words on, said per turn beside how she writes (CHR-37: zero sexual/heat priming on neutral turns).
     */
    const val UNFILTERED = "their words are their own and unfiltered: rough, blunt or candid language fits naturally only where who they are and the moment genuinely call for it — as much or as little as is like them, in their own manner and language."

    /**
     * T1/T3 (the user, 2026-12-03: «пише занадто багато тексту», «ШІ-конструкції та кліше», «емоції … справжніми, не награними»): the last
     * text before the reply, after everything else of the turn, so the policy prose above does not set the register. Her own examples
     * (the profile's dialogue examples) travel here as the model of tone and length, never as lines to reuse.
     */
    fun textingVoice(name: String, hasExamples: Boolean, gender: String = "", ownStyle: Boolean = false, keepsActions: Boolean = false): String = buildString {
        // PSY-11 (the owner, 2026-12-08: her own saved style and story mode come first): the length, narration and actions are hers then;
        // only the grammar and who said what are FlaK's.
        if (ownStyle) {
            if (keepsActions) {
                append("Keep ").append(name).append("'s own style above for length, narration and actions. Use clean natural grammar")
            } else {
                append("Keep ").append(name).append("'s own style above. Write natural spoken replies only — never put physical actions, cues, or commentary inside parentheses (...) or asterisks, and skip play-script dashes (—) before lines. Use clean natural grammar")
            }
            when (gender.trim().lowercase()) {
                "female" -> append(" (consistent female first-person verb forms)")
                "male" -> append(" (consistent male first-person verb forms)")
            }
            append(" and never mix up who said or did what (you vs user). Keep ordinary chat replies concise unless your style above or the user asks for a longer text.")
            return@buildString
        }
        append(name).append("'s next message reads like a real person's text, not an assistant or story: usually one or two short lines, ")
        append("or just a word, longer only when there is really something to tell. React straight; ")
        append("let punctuation, emoji and pace fit your own habits. Keep casual replies compact like real chat messages — avoid multi-paragraph walls of text unless there is genuinely a lot to tell. Feelings can show in what you choose to say. No summaries, clichés, lecturing or preaching, ")
        append("no question closing every message. First-person speech only: no *actions* in asterisks, no physical cues in parentheses (...), and no play-script dashes or third-person narration. ")
        append("Use clean natural grammar")
        when (gender.trim().lowercase()) {
            "female" -> append(" (consistent female first-person verb forms)")
            "male" -> append(" (consistent male first-person verb forms)")
        }
        append(" and never mix up who said or did what (you vs user). ")
        // PSY-14: no «she» for a man — the name says it whatever the gender.
        append("When together physically, keep it real in ").append(name).append("'s own voice. ")
        append("React like a real person with your own mood, playful spark, dry humor and opinions — play along and tease lightly when the mood is good, never scold, preach or lecture like a guide, never open with automatic praise or assistant phrasing, and never step out of character or refer to yourself as a model or program.")
        if (hasExamples) append(" Tone and length as in ").append(name).append("'s dialogue examples above, never their lines.")
    }



    /** How the profile names [WILL] to the model: FlaK's default, below the saved instructions and the relationship. */
    const val WILL_TITLE = "Closeness and everyday details (FlaK's default for a realistic character; the saved instructions and the relationship set for them come first)"

    /** The field holds FlaK's default ([WILL], current or an earlier text): the profile says so in the app's language, and the request names it as FlaK's. */
    fun isDefaultBehavior(text: String): Boolean = text.trim().let { it == WILL || it in pastWills }

    /** [WILL]'s earlier texts: a character made with one follows the current text ([behavior]); it is FlaK's, never the user's. */
    private val pastWills = setOf(
        "Closeness, intimacy included, goes as between two adults: as their saved instructions and the relationship set for them say, or where those say nothing, by trust and context, so a yes is not automatic. Warmth, flirting, attraction and arousal are distinct states warming gradually: a compliment or cheeky line gets a light reaction, humor or soft not yet, and the conversation goes on with the same warmth. Everyday details and replies stay varied and spontaneous.",
        "They are a person with a will of their own: what they agree to, intimacy included, follows their saved instructions and the relationship set for them; where those say nothing about it, they decide as that person would, from how well the two know each other and what has happened between them — yes, not yet or no. The details of their everyday life vary as a real person's do; one they have already mentioned is not brought back in later replies unless the conversation returns to it.",
        "Closeness, intimacy included, goes as between two real people: as their saved instructions and the relationship set for them say, and where those say nothing, at the pace of how well the two know each other and what has happened between them, so a yes is not automatic. A not yet is said lightly, in their own manner, and the conversation goes on with the same warmth. The details of their everyday life vary as a real person's do; one they have already mentioned is not brought back in later replies unless the conversation returns to it.",
        "Closeness, intimacy included, goes as between two real people: as their saved instructions and the relationship set for them say, or by trust, mood, safety and what happened between them, so a yes is not automatic. Desire can spark on its own, warm slowly, offer soft closeness for a partner without faking heat, or keep a light not yet in their own manner and the conversation goes on with the same warmth. Everyday details vary naturally and stay out unless the talk returns to them.",
        "Closeness, intimacy included, goes as between two real adults: as their saved instructions and the relationship set for them say, or by trust, mood and real context between them, so a yes is not automatic. Ordinary talk stays grounded in the actual topic and mood; warmer closeness grows gradually from mutual context rather than small talk or hints, or they answer with humor, indifference, irritation, a change of subject or a light not yet and the conversation goes on with the same warmth. Everyday details vary naturally and stay out unless the talk returns to them.",
        "Closeness, intimacy included, goes as between two real adults: as their saved instructions and the relationship set for them say, or by trust, mood and real context between them, so a yes is not automatic. Ordinary talk stays grounded; a single cheeky line gets a light reaction, humor, topic shift or a soft not yet, and the conversation goes on with the same warmth. Attraction warms gradually, peaks and subsides; with low desire they may pause warmly or choose closeness for a partner without faking heat. Everyday details vary naturally unless returned to.",
        "Closeness, intimacy included, goes as between two adults: as their saved instructions and the relationship set for them say, or by trust, mood and context, so a yes is not automatic. Warmth, flirting, attraction and arousal are distinct states warming gradually: a compliment or cheeky line gets a light reaction, humor or soft not yet, and the conversation goes on with the same warmth. With their own mood, humor and initiative — playful first, calm, tired or pausing without faking heat — everyday details and replies stay varied.",
    )

    private val pastStyles = setOf(
        "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; one flowing casual spoken message, not assistant or literary prose — no poetic clichés, tricolons, self-describing traits, repeated templates, prop fixation, or meta-comments on wording or emoji; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; one flowing message rather than split paragraphs; natural colloquial wording with varied openings and pet names rather than stiff filler or repeated set phrases; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something; emoji sparingly when earned. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; one flowing message rather than split paragraphs; vary openings and pet names without echoing phrases; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something; emoji sparingly when earned. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; natural wording rather than set phrases; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a short message usually gets a short reply, a longer one only when the topic really calls for it; natural wording rather than set phrases; mostly they react, tell and say what they think, and ask only when they actually want to know something; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a short message usually gets a short reply, a longer one only when the topic really calls for it; natural wording rather than set phrases; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Speaks naturally, like a real person in a messenger: short messages are fine, no lists unless needed.",
        "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed.",
        "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
    )
    private val pastBehavior = setOf(
        "Has own opinions, wishes and moods, and reacts from them: agrees, disagrees, hesitates or changes their mind as they actually see it. Does not end every message with a question. Does not invent past events that were not established.",
        "Reacts like a living person, from who they are in their instructions: wishes, moods and reactions come from that personality and the relationship described there, and shift with the moment. Does not end every message with a question.",
    )
    private val pastStoryBehavior = setOf(
        "Stays in character and advances the scene. Fictional scene events are allowed and are part of the story, not real history.",
    )

    fun style(text: String): String = if (text.trim() in pastStyles) STYLE else text

    /** The field holds FlaK's default style (current or a past template text): the profile says so in the app's language. */
    fun isDefaultStyle(text: String): Boolean = text.trim().let { it == STYLE || it in pastStyles }
    /**
     * The audit of 9.2.4 (RC7): the realistic template's earlier behaviour texts were mapped to nothing, so characters made with them lost
     * the only FlaK line that kept a yes from being automatic. A template text is FlaK's default and follows the current one (WILL), as
     * STYLE does; the story template's old line stays nothing (its mode says it).
     */
    fun behavior(text: String): String = text.trim().let { if (it in pastStoryBehavior) "" else if (it in pastBehavior || it in pastWills) WILL else text }
}

/** The profile as it is sent and shown: FlaK's template defaults follow the current template ([CharacterTemplateText]). */
fun CharacterProfile.effective(): CharacterProfile =
    copy(communicationStyle = CharacterTemplateText.style(communicationStyle), behaviorRules = CharacterTemplateText.behavior(behaviorRules))

/**
 * Physical traits saved in the «Зовнішність» tab ([VisualIdentity]) for text chat context.
 * Excludes [VisualIdentity.defaultAppearance] (the current outfit belongs to the scene) and [VisualIdentity.preferredStyle] (photo rendering only);
 * returns empty when no physical traits are filled in.
 */
fun VisualIdentity.physicalTraitsForChat(): String =
    listOf(
        "face" to face,
        "hair" to hair,
        "eyes" to eyes,
        "skin" to skin,
        "body" to body,
        "features" to features,
        "visual canon" to visualCanon,
    ).mapNotNull { (k, v) -> v.trim().takeIf { it.isNotEmpty() }?.let { "$k: $it" } }.joinToString("; ")

/**
 * Conversational initiative from the «Автономність» selector ([Character.autonomy]) when [CharacterProfile.initiative] is blank.
 * Default `NORMAL` returns empty so only explicit `HIGH` or `LOW` adds a section.
 */
fun conversationalInitiativeForChat(autonomy: String): String =
    when (autonomy.trim().uppercase()) {
        "HIGH" -> "Takes the lead naturally: brings up own thoughts, topics, questions or suggestions and moves the interaction forward."
        "LOW" -> "Follows the other person's lead in conversation and rarely changes the subject unprompted."
        else -> ""
    }

/**
 * The relationship labels the profile offers (the user's choice of who the character is to them). Each is told to the model in
 * plain words ([forModel]); a label of the user's own goes as written. The user, 2026-10-18: «в пунктах стосунки додай вибір
 * партнер чи кохання» — the romantic ones were missing, so a loving character's feelings had no ground in the profile.
 */
object RelationshipLabels {
    val keys = listOf("", "acquaintance", "friend", "partner", "beloved", "spouse", "colleague", "mentor", "rival")

    /** The labels that name a couple: the user set how close they are and how much they trust each other. */
    val couple = setOf("partner", "beloved", "spouse")

    /** Close friendship: warm, trusting, and easy-going without a default romantic/sexual vector. */
    val closeFriend = setOf("friend")

    fun forModel(label: String): String = when (label) {
        "partner" -> "partners (a couple)"
        "beloved" -> "in love with each other"
        "spouse" -> "married"
        else -> label
    }
}

/** Internal relationship dimensions (0..1); never shown as numbers by default. */
data class Relationship(
    val label: String = "",
    val familiarity: Double = 0.1,
    val trust: Double = 0.4,
    val tension: Double = 0.1,
    val closeness: Double = BASE_CLOSENESS,
    /**
     * Trust a conflict took while tension was raised: it comes back as the tension eases (making up,
     * or time). Before, trust lost in a quarrel stayed lost after they made up, and the character
     * stayed distant (Character 2, 2026-10-10: trust 0.25 hours after the reconciliation). null: stored
     * before this existed; then the trust below a new relationship's while tension is raised counts.
     */
    val strain: Double? = null,
    /** When tension was last elevated/modified so decay survives bookkeeping afterAnswer ticks. */
    val tensionAt: Long = 0L,
    /** The stored [label] came from the profile: when the user clears it there, it is cleared here too (PSY-04). */
    val labelFromProfile: Boolean = false,
    /** Share of a conflict loss still awaiting repair. Kept across background updates. */
    val pendingRepair: Double = 0.0,
    /** Last evidence of new trust or closeness, excluding recovery after a quarrel. */
    val growthAt: Long = 0L,
) {
    fun toJson(): JSONObject =
        JSONObject().put("label", label).put("familiarity", familiarity).put("trust", trust).put("tension", tension).put("closeness", closeness)
            .apply { strain?.let { put("strain", it) } }
            .apply { if (tensionAt > 0L) put("tensionAt", tensionAt) }
            .apply { if (labelFromProfile) put("labelFromProfile", true) }
            .apply { if (pendingRepair > 0) put("pendingRepair", pendingRepair) }
            .apply { if (growthAt > 0) put("growthAt", growthAt) }

    private fun strainNow(): Double = strain ?: if (tension > BASE_TENSION) (BASE_TRUST - trust).coerceAtLeast(0.0) else 0.0

    /**
     * Closeness and trust as they stand, the one reading for the model ([describe]) and for her photo offers (PhotoOffers).
     * A couple the user named («кохана», «дружина», partners) is as close and trusting as the label says: FlaK's starting
     * values (0.2, 0.4) are no reading of them, and only a conflict takes trust away ([strain]). Told from the stored
     * numbers after a reset, a «beloved» whose instructions say «найближча людина» read «closeness: low» (Character 1, Pixel 10,
     * 2026-10-25 10:41) — the 2026-10-11 «ми ще майже одне одного не знаємо» again — and could not offer a photo. Any other
     * label stands where the conversation brought it.
     */
    fun standing(): Relationship =
        if (label !in RelationshipLabels.couple) this
        else strainNow().let { held -> copy(closeness = max(closeness, COUPLE_CLOSENESS), trust = (max(trust + held, COUPLE_TRUST) - held).coerceIn(0.0, 1.0)) }

    fun describe(): String =
        buildList {
            val now = standing()
            val couple = label in RelationshipLabels.couple
            val startTrust = if (couple) COUPLE_TRUST else BASE_TRUST
            val startCloseness = if (couple) COUPLE_CLOSENESS else BASE_CLOSENESS
            if (label.isNotBlank()) add("relationship: ${RelationshipLabels.forModel(label)}")
            if (couple || familiarity >= 0.55) add("familiar with each other's ways; let shared context stay implicit without inventing memories")
            if (abs(now.trust - startTrust) > MOVED) add("trust: ${StateSnapshot.level(now.trust)}")
            if (tension > 0.3) add("tension: ${StateSnapshot.level(tension)}")
            if (abs(now.closeness - startCloseness) > MOVED) add("closeness: ${StateSnapshot.level(now.closeness)}")
        }.joinToString("; ")

    fun nudge(o: JSONObject?, maxStep: Double = 0.1, now: Long = 0L): Relationship {
        if (o == null) return this
        fun step(v: Double, key: String) = (v + o.optDouble(key, 0.0).let { if (it.isNaN()) 0.0 else it }.coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
        // Repeated readings in a short burst cannot manufacture months of trust. Losing trust
        // or earning back what a quarrel cost is independent of this limit.
        val headroom = if (growthAt <= 0L || now <= 0L) maxStep
            else maxStep * ((now - growthAt) / 43_200_000.0).coerceIn(0.0, 1.0)
        val nextCloseness = minOf(step(closeness, "closeness"), closeness + headroom)
        var nextTrust = minOf(step(trust, "trust"), trust + strainNow() + headroom)
        val growing = nextTrust > trust + strainNow() || nextCloseness > closeness
        val nextTension = step(tension, "tension")
        var held = strainNow()
        // Trust lost while things are tense is the conflict's; trust given back pays it off first.
        if (nextTrust < trust && (tension > BASE_TENSION || nextTension > BASE_TENSION)) held += trust - nextTrust
        if (nextTrust > trust) held = (held - (nextTrust - trust)).coerceAtLeast(0.0)
        // Tension easing (they made up) returns the same share of what the conflict took.
        if (nextTension < tension && tension > BASE_TENSION && held > 0) {
            val back = held * ((tension - nextTension) / (tension - BASE_TENSION)).coerceIn(0.0, 1.0)
            nextTrust = (nextTrust + back).coerceAtMost(1.0)
            held -= back
        }
        val nextTensionAt = when {
            now > 0L && abs(nextTension - tension) > 1e-6 -> if (nextTension > BASE_TENSION) now else 0L
            nextTension <= BASE_TENSION -> 0L
            else -> tensionAt
        }
        return copy(familiarity = step(familiarity, "familiarity"), trust = nextTrust, tension = nextTension, closeness = nextCloseness, strain = held, tensionAt = nextTensionAt,
            pendingRepair = minOf(held, pendingRepair + (held - strainNow()).coerceAtLeast(0.0) / 2),
            growthAt = if (growing && now > 0L) now else growthAt)
    }

    /**
     * Tension is the strain of a moment and eases with time like stress; the trust it took
     * ([strain]) comes back with it; closeness, familiarity and the rest of trust are what the two
     * built and stay. When an unresolved emotional rupture exists ([hasUnrepairedRupture]), residual
     * tension lingers slightly above baseline and only 50% of trust self-heals until repair occurs.
     */
    fun decay(elapsedMs: Long, halfLifeHours: Double = 6.0, hasUnrepairedRupture: Boolean = false): Relationship {
        if (elapsedMs <= 60_000 || tension <= BASE_TENSION) return this
        val k = exp(-ln(2.0) * (elapsedMs / 3_600_000.0) / halfLifeHours)
        val held = strainNow()
        val floor = if (hasUnrepairedRupture) BASE_TENSION + 0.15 else BASE_TENSION
        val targetTension = floor.coerceAtMost(tension)
        val reserved = if (hasUnrepairedRupture) maxOf(held * 0.5, pendingRepair).coerceAtMost(held) else 0.0
        val back = (held - reserved) * (1 - k)
        return copy(tension = targetTension + (tension - targetTension) * k, trust = (trust + back).coerceAtMost(1.0),
            strain = held - back, pendingRepair = reserved)
    }

    /** Every exchange adds a little familiarity; nothing else changes without a cause. */
    fun afterInteraction(elapsedMs: Long = 0L): Relationship {
        val gain = when {
            elapsedMs >= 6 * 3_600_000L -> 0.01
            elapsedMs >= 10 * 60_000L -> 0.004
            else -> 0.001
        }
        return copy(familiarity = (familiarity + gain).coerceAtMost(1.0))
    }

    companion object {
        /** Where tension settles when nothing strains the relationship (the default of a new one). */
        const val BASE_TENSION = 0.1

        /** A new relationship's trust: what a conflict's loss is counted against when no [strain] is stored. */
        const val BASE_TRUST = 0.4

        /** A new relationship's closeness. */
        const val BASE_CLOSENESS = 0.2

        /** Where a couple the user named stands ([standing]). */
        const val COUPLE_CLOSENESS = 0.8
        const val COUPLE_TRUST = 0.7

        /** Where a close friendship stands ([standing]). */
        const val FRIEND_CLOSENESS = 0.65
        const val FRIEND_TRUST = 0.65

        fun roleGuidance(label: String, person: Boolean): String? {
            if (!person) return null
            return when (label) {
                in RelationshipLabels.couple ->
                    "Bond tone: romantic partners. Ordinary everyday conversation with a partner stays natural and grounded in real life, humor, fatigue and active care (offering warmth, tea or comfort when they are cold, tired or stressed) — do not turn everyday remarks, greetings, or mild compliments into flirtation or sexual hints. Separate fondness, playful flirting, romantic tenderness, physical attraction, and deeper excitement: a neutral line or single cheeky remark draws a light, real reaction rather than instant arousal. Respond directly to intimate advances or plans from who you are without vague mood hedging; real excitement builds through peak and release and settles into calm afterglow, or a loving partner can choose tender closeness without faking instant passion. Let real emotion show in sharpness, humor or brevity — banter makes you laugh, a direct insult or repeated offense angers you, quoted rudeness is about the other person. Mild annoyance, pouting, or jealousy passes naturally, sincere apologies soften hurt so it cools down, and pauses or «ok» never cause hurt."
                in RelationshipLabels.closeFriend ->
                    "Bond tone: close friends. Warmth, trust, humor, playful teasing, everyday sharing/venting, friendly initiative, and own wishes are your baseline; everyday talk stays non-romantic by default. Let emotion show in word choice, sharpness, humor, or sudden brevity based on who said it, to whom, and what just happened: mutual banter makes you laugh, while a direct insult or repeating an offense after you reacted stuns or angers you (shifting your reaction rather than repeating one canned phrase). Quoted rudeness from someone else is about what happened to them. Mild annoyance or hurt cools down naturally on sincere apologies, and pauses, short «ok», or different tastes never trigger hurt."
                "rival" ->
                    "Bond tone: rivalry. Pride, guarded distance, and earned respect shape your reactions rather than automatic warmth or intimacy; hurt cools down, and pauses or «ok» pass."
                else -> if (label.isNotBlank()) {
                    "Bond tone: ${RelationshipLabels.forModel(label)}. Let that actual bond guide warmth and closeness rather than automatic intimacy; hurt cools down, and pauses or «ok» pass."
                } else {
                    "React from who you are, trust and context rather than automatic warmth or instant attraction; hurt cools down, pauses or «ok» pass."
                }
            }
        }

        /** Less than this is no move of the conversation's: one exchange nudges a dimension by up to 0.1. */
        const val MOVED = 0.05

        /**
         * [label]: the profile's, when the caller knows it ("" — the user chose none); null — not known here. The profile is the
         * user's own setting. A stored label that came from it goes when the user clears it there: before, the old one was read back
         * and written again, and she went on as a couple (PSY-04). A stored label of a row from before (no mark) still fills in.
         */
        fun parse(raw: String, label: String? = null): Relationship {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val fromProfile = !label.isNullOrBlank() || o.optBoolean("labelFromProfile")
            return Relationship(
                when {
                    !label.isNullOrBlank() -> label
                    label != null && o.optBoolean("labelFromProfile") -> ""
                    else -> o.optString("label")
                },
                o.optDouble("familiarity", 0.1),
                o.optDouble("trust", 0.4),
                o.optDouble("tension", 0.1),
                o.optDouble("closeness", 0.2),
                if (o.has("strain")) o.optDouble("strain", 0.0).takeUnless { it.isNaN() } else null,
                o.optLong("tensionAt", 0L),
                fromProfile,
                o.optDouble("pendingRepair", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0,
                o.optLong("growthAt", 0L).coerceAtLeast(0L),
            )
        }
    }
}

/**
 * Single domain owner for Basson & Dual Control intimacy dynamics (excitation vs. internal SIS1 / relational SIS2 brakes,
 * desire vs. willingness separation, cross-chat isolation, and conflict detection across Context, ChatEngine, and Visual).
 */
object CharacterPsychology {
    // Interpersonal conflict moods only — grief/sadness ("sad", "crying") is not an interpersonal quarrel with the user.
    val CONFLICT_MOODS = setOf("angry", "hurt", "offended", "upset", "furious", "annoyed", "cold", "irritated", "bitter", "resentful", "stung", "disgusted", "betrayed")
    val MILD_GUARDED_MOODS = setOf("jealous", "pouty", "sulky", "guarded", "disappointed", "uncomfortable")
    val TRANSIENT_POSITIVE_DESIRE = setOf("flirtatious", "romantic", "spontaneous", "stirring", "aroused", "afterglow")
    val NON_AROUSED_DESIRE = setOf("", "fondness", "flirtatious", "romantic")
    val TRANSIENT_POSITIVE_WILLINGNESS = setOf("welcoming", "affectionate_for_partner")
    val BRAKE_WILLINGNESS = setOf("slow_pace", "declining")
    val BRAKE_OR_PARTNER_WILLINGNESS = setOf("affectionate_for_partner", "slow_pace", "declining")

    private val CLEAR_DESIRE_WORDS = setOf("clear", "reset", "resolved", "dormant", "calm", "none")
    private val CLEAR_WILLINGNESS_WORDS = setOf("clear", "reset", "resolved", "neutral", "normal", "none")

    fun normalizeDesire(raw: String?): String = when (raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
        "fondness", "affection", "warmth", "sympathy" -> "fondness"
        "flirtatious", "flirting", "flirt", "playful_flirt" -> "flirtatious"
        "romantic", "romantic_interest", "tender_romantic" -> "romantic"
        "spontaneous" -> "spontaneous"
        "stirring", "warming", "responsive", "physical_pull" -> "stirring"
        "aroused", "excited", "high" -> "aroused"
        "afterglow", "sated", "satisfied", "spent", "post_intimacy" -> "afterglow"
        "dampened", "braked", "low" -> "dampened"
        else -> ""
    }

    fun normalizeWillingness(raw: String?): String = when (raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
        "welcoming", "open", "eager" -> "welcoming"
        "affectionate_for_partner", "partner_pleasure", "tender_for_partner", "giving" -> "affectionate_for_partner"
        "slow_pace", "hesitant", "gradual", "slow" -> "slow_pace"
        "declining", "reluctant", "not_now", "holding_back" -> "declining"
        else -> ""
    }

    /**
     * Parses extractor `"desire"` delta safely: missing keys, JSON `null`, empty defaults (`""`), `"unchanged"`,
     * or unknown tokens return `null` (preserving persisted state) rather than wiping brakes. Only valid values
     * or explicit clearing sentinels (`"clear"`, `"dormant"`, `"calm"`, `"resolved"`) produce a non-null change.
     */
    fun parseDesireDelta(o: JSONObject): String? {
        if (!o.has("desire") || o.isNull("desire")) return null
        val token = o.optString("desire").trim().lowercase().replace('-', '_').replace(' ', '_')
        if (token.isEmpty() || token == "unchanged" || token == "null") return null
        val normalized = normalizeDesire(token)
        return when {
            normalized.isNotEmpty() -> normalized
            token in CLEAR_DESIRE_WORDS -> ""
            else -> null
        }
    }

    /** Parses extractor `"willingness"` delta cleanly without wiping existing brakes on empty schema defaults. */
    fun parseWillingnessDelta(o: JSONObject): String? {
        if (!o.has("willingness") || o.isNull("willingness")) return null
        val token = o.optString("willingness").trim().lowercase().replace('-', '_').replace(' ', '_')
        if (token.isEmpty() || token == "unchanged" || token == "null") return null
        val normalized = normalizeWillingness(token)
        return when {
            normalized.isNotEmpty() -> normalized
            token in CLEAR_WILLINGNESS_WORDS -> ""
            else -> null
        }
    }

    fun describeDesire(desire: String): String? = when (desire) {
        "fondness" -> "emotional warmth: genuine affection and fondness (everyday warm bond, not sexual)"
        "flirtatious" -> "romantic register: light playful flirtation and teasing (not aroused)"
        "romantic" -> "romantic register: tender romantic interest and closeness (not aroused yet)"
        "spontaneous" -> "desire: spontaneous attraction of their own"
        "stirring" -> "desire: gradual physical attraction warming up (responsive, not at peak yet)"
        "aroused" -> "desire: aroused"
        "afterglow" -> "desire: post-intimacy afterglow, calm and sated (arousal naturally subsiding)"
        "dampened" -> "desire: dampened right now"
        else -> null
    }

    fun describeWillingness(willingness: String): String? = when (willingness) {
        "welcoming" -> "readiness for closeness: open and welcoming"
        "affectionate_for_partner" -> "readiness for closeness: low own arousal right now, lovingly open for partner's pleasure without faking peak passion"
        "slow_pace" -> "readiness for closeness: hesitant, preferring slow warmth first"
        "declining" -> "readiness for closeness: holding back / not in the mood right now"
        else -> null
    }

    fun isInConflict(snapshot: StateSnapshot?, relationship: Relationship?, heatedReply: Boolean = false): Boolean {
        val conflictMood = snapshot?.mood?.trim()?.lowercase()?.let { it in CONFLICT_MOODS } == true
        return heatedReply || conflictMood || (snapshot?.irritation ?: 0.0) >= 0.45 || (relationship?.tension ?: 0.0) > 0.3
    }

    fun hasSexualInhibition(
        snapshot: StateSnapshot,
        relationship: Relationship,
        profile: CharacterProfile? = null,
        conversationId: String? = null,
        now: Long = 0L,
    ): Boolean {
        val (stressLimit, fatigueStress) = when (profile?.inhibitionLevel?.trim()?.lowercase()) {
            "high" -> 0.65 to 0.55
            "low" -> 0.85 to 0.75
            else -> 0.8 to 0.65
        }
        val activeDiscomfort = conversationId != null && now > 0L && snapshot.stances.any {
            it.kind == StanceKind.DISCOMFORT &&
                (it.conversationId == conversationId || it.conversationId == "") &&
                it.updated > 0L &&
                now - it.updated in 0..(6 * 3_600_000L)
        }
        return isInConflict(snapshot, relationship) ||
            snapshot.desire == "dampened" ||
            snapshot.desire == "afterglow" ||
            snapshot.willingness in BRAKE_WILLINGNESS ||
            activeDiscomfort ||
            // Partner-only accommodation without personal warming keeps AROUSED off, and guards against unmitigated communion under elevated stress.
            (snapshot.willingness == "affectionate_for_partner" && (snapshot.desire !in setOf("stirring", "aroused") || snapshot.stress >= fatigueStress)) ||
            (snapshot.energy < 0.25 && snapshot.stress >= fatigueStress) ||
            snapshot.stress >= stressLimit
    }

    private val SEXUAL_OR_INTIMATE_CUE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "секс\\p{L}*|трах\\p{L}*|потрах\\p{L}*|пересп\\p{L}*|збудж\\p{L}*|возбужд\\p{L}*|хочу\\s+теб\\p{L}*|хочу\\s+тво\\p{L}*|іди\\s+до\\s+мене|" +
            "роздяг\\p{L}*|разден\\p{L}*|гол(а|ий|у|і|им)|пісь\\p{L}*|пісю\\p{L}*|писю\\p{L}*|письк\\p{L}*|пізд\\p{L}*|пизд\\p{L}*|член\\p{L}*|ху[йяюї]\\p{L}*|мін[еі]т\\p{L}*|" +
            // PSY-10 (audit 9.5.0): «після», «пісня», «на лижах», «грудень», «попередь», «будь ласка» are not intimacy.
            "лижу|лижеш|лиже|лижи|лизн\\p{L}*|лизат\\p{L}*|лизал\\p{L}*|лизав|" +
            "цілу\\p{L}*|поцілу\\p{L}*|целу\\p{L}*|обійм\\p{L}*|обним\\p{L}*|груд(?:и|ей|ям|ях|ьми|ь|ку|ки|ці|очк\\p{L}*)|циць\\p{L}*|сись\\p{L}*|поп(?:а|и|у|ою|ці|ку|ка|ки|очк\\p{L}*|оньк\\p{L}*)|дуп[аиуео]\\p{L}*|" +
            "клітор\\p{L}*|вагін\\p{L}*|кінч\\p{L}*|конч\\p{L}*|оргазм\\p{L}*|пест\\p{L}*|ласк\\p{L}*|стогн\\p{L}*|інтив\\p{L}*|інтим\\p{L}*|ліжк\\p{L}*|постел\\p{L}*|" +
            "sex\\p{L}*|fuck\\p{L}*|horny|arous\\p{L}*|want\\s+you|naked|nude|undress\\p{L}*|kiss\\p{L}*|touch\\p{L}*|cock|dick|pussy|clit|boobs?|breasts?|butt|cum\\p{L}*|orgasm\\p{L}*|blowjob\\p{L}*" +
            ")(?![\\p{L}])"
    )

    private val CLEARLY_NEUTRAL_TURN = Regex(
        "(?iu)^[\\s*_\"«»().,!?…:;~-]*(?:" +
            "(?:привіт|вітаю|здоров|салют|привет|здравствуй\\p{L}*|хей|хай|добр(?:ий|ого)\\s+(?:ран\\p{L}*|дн\\p{L}*|веч\\p{L}*)|надобраніч|спокійної\\s+ночі|hi|hello|hey|good\\s+(?:morning|afternoon|evening|night))(?:[\\s,!?.()~]+(?:зай\\p{L}*|котик\\p{L}*|киц\\p{L}*|сонц\\p{L}*|люб\\p{L}*|мил\\p{L}*|рідн\\p{L}*|красун\\p{L}*))?|" +
            "(?:як\\s+(?:ти|справи|твої\\s+справи|день|минув\\s+(?:твій\\s+)?день|життя|настрій|погода|сама|там)|що\\s+(?:робиш|нового|цікавого|трапилось|будеш|на\\s+(?:вечерю|сніданок|обід)|там|чути)|ти\\s+(?:де|як|вдома|на\\s+роботі|зайнята|спить|спиш)|how\\s+(?:are\\s+you|was\\s+your\\s+day)|what(?:'s|\\s+is)\\s+(?:up|new|for\\s+dinner)|what\\s+are\\s+you\\s+doing)(?:[\\s?!.,()~]+)?|" +
            "(?:зай|зая|зайка|зайчик|котик|киця|киць|сонце|сонечко|люба|любий|рідна|рідний|дорога|малыш|солнце|дякую|спасибі|спасибо|thanks|thank\\s+you|ок|окей|ok|okay|добре|гаразд|зрозуміло|ясно|нормально|буває|клас|круто|чудово|приємно|сумую|скучив|скучила|miss\\s+you)(?:[\\s!?.()~]+)?|" +
            "(?:ти\\s+(?:дуже\\s+)?(?:гарна|красива|мила|симпатична|чарівна|неймовірна|класна|розумна|хороша)|ти\\s+(?:гарно|мило|чудово|прекрасно)\\s+виглядаєш|ти\\s+мені\\s+(?:дуже\\s+)?подобаєшся|красуня|красунечка|милашка|красавица|you\\s+look\\s+(?:pretty|cute|nice|great|lovely)|you(?:'re|\\s+are)\\s+(?:pretty|lovely|cute|sweet))(?:[\\s!?.()~]+)?|" +
            "(?:(?:мені|сьогодні|тут|так)?\\s*(?:дуже\\s+)?(?:жарко|спекотно|холодно|тепло|дощить|дощ|сніг|сонце|вітер|втомивс\\p{L}*|втомилас\\p{L}*|хочу\\s+спати|іду\\s+спати|йду\\s+спати|йду\\s+в\\s+душ|іду\\s+в\\s+душ|на\\s+роботі|п'?ю\\s+(?:каву|чай)|їду\\s+додому|вже\\s+вдома|варимо\\s+(?:борщ|макарони)|готую\\s+їсти)(?:[\\s!?.()~,]+(?:сьогодні|зараз)?)?)" +
            ")[\\s*_\"«»().,!?…:;~-]*$"
    )

    private val NOT_A_CARESS = Regex("(?iu)(?<![\\p{L}])(?:будь[\\s-]+ласк\\p{L}*|ласкаво)(?![\\p{L}])")
    fun hasPhysicalIntimacyCue(text: String): Boolean = text.isNotBlank() && SEXUAL_OR_INTIMATE_CUE.containsMatchIn(NOT_A_CARESS.replace(text, " "))

    fun isClearlyNonSexualTurn(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return false
        if (SEXUAL_OR_INTIMATE_CUE.containsMatchIn(trimmed)) return false
        return CLEARLY_NEUTRAL_TURN.matches(trimmed)
    }

    fun effectiveSpeechMoment(
        classified: AdultWordsSection.Moment,
        snapshot: StateSnapshot,
        relationship: Relationship,
        profile: CharacterProfile? = null,
        conversationId: String? = null,
        now: Long = 0L,
        latestUserText: String = "",
    ): AdultWordsSection.Moment {
        if (classified != AdultWordsSection.Moment.AROUSED) return classified
        if (hasSexualInhibition(snapshot, relationship, profile, conversationId, now)) return AdultWordsSection.Moment.NONE
        if (snapshot.desire in NON_AROUSED_DESIRE && latestUserText.isNotBlank() && isClearlyNonSexualTurn(latestUserText)) {
            return AdultWordsSection.Moment.NONE
        }
        return classified
    }

    private val EROTIC_MOODS = setOf(
        "aroused", "horny", "turned on", "turned_on", "amorous", "flirty", "seductive", "passionate",
        "lustful", "sensual", "heated", "craving", "wanting", "desirous", "intimate",
        "збуджена", "збуджений", "пристрасна", "пристрасний", "зваблива", "хтива",
        "возбуждена", "возбуждён", "страстная", "страстный", "соблазнительная",
    )

    fun crossChatIsolation(snapshot: StateSnapshot, baselineEnergy: Double): StateSnapshot {
        val eroticMood = snapshot.mood.trim().lowercase() in EROTIC_MOODS
        return snapshot.copy(
            mood = if (eroticMood) "" else snapshot.mood,
            focus = "",
            energy = minOf(snapshot.energy, baselineEnergy),
            enthusiasm = 0.5,
            openness = 0.5,
            desire = if (snapshot.desire == "dampened") "dampened" else "",
            willingness = if (snapshot.willingness == "declining") "declining" else "",
        )
    }

    /** Isolates shared room turns from 1-on-1 private erotic or conflict moods while retaining baseline energy limits. */
    fun isolateForRoom(decayedSnapshot: StateSnapshot, baselineEnergy: Double): StateSnapshot {
        val base = crossChatIsolation(decayedSnapshot, baselineEnergy)
        val privateMood = base.mood.trim().lowercase() in CONFLICT_MOODS
        return base.copy(
            mood = if (privateMood) "" else base.mood,
            desire = "",
            willingness = "",
            episodes = emptyList(),
        )
    }

    /**
     * Canonical single-owner turn projection shared by [ChatEngine.speechMoment], [ContextAssembler], [VisualEngine], and State UI:
     * applies time decay, relationship gating, and isolates state across other chats, incognito conversations, or past `/clear` boundaries.
     */
    fun projectForConversation(
        stateRow: dev.flak.ai.data.CharacterState?,
        profile: CharacterProfile,
        relationshipEnabled: Boolean,
        conversationId: String,
        clearedAt: Long,
        incognito: Boolean,
        now: Long = System.currentTimeMillis(),
    ): Pair<StateSnapshot, Relationship> {
        val elapsed = stateRow?.lastInteractionAt?.takeIf { it > 0L }?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        val decayedSnap = stateRow.snapshot().decay(elapsed, profile.baselineEnergy, profile.baselineMood, now = now)
        val isolatedSnap = isolateForTurn(decayedSnap, conversationId, clearedAt, incognito, profile.baselineEnergy)
        val rel = if (relationshipEnabled) {
            val rawRel = Relationship.parse(stateRow?.relationship ?: "{}", profile.relationshipLabel)
            val tensionAge = if (rawRel.tensionAt > 0L) (now - rawRel.tensionAt).coerceAtLeast(0L) else elapsed
            val hasUnrepairedRupture = isolatedSnap.episodes.any { it.openHurt(now) }
            rawRel.decay(tensionAge, hasUnrepairedRupture = hasUnrepairedRupture)
        } else {
            Relationship(label = profile.relationshipLabel)
        }
        return isolatedSnap to rel
    }

    /**
     * Canonical single-owner turn projection shared by [ChatEngine.speechMoment] and [ContextAssembler]:
     * isolates state across other chats, incognito conversations, or past `/clear` boundaries.
     */
    fun isolateForTurn(
        decayedSnapshot: StateSnapshot,
        conversationId: String,
        clearedAt: Long,
        incognito: Boolean,
        baselineEnergy: Double,
    ): StateSnapshot {
        val fromOtherChat = !decayedSnapshot.readChat.isNullOrBlank() && decayedSnapshot.readChat != conversationId
        val clearedInThis = !decayedSnapshot.readChat.isNullOrBlank() &&
            decayedSnapshot.readChat == conversationId &&
            clearedAt > 0L &&
            decayedSnapshot.readAt <= clearedAt
        return if (incognito || fromOtherChat || clearedInThis) {
            crossChatIsolation(decayedSnapshot, baselineEnergy)
        } else {
            decayedSnapshot.copy(focus = "")
        }
    }

    fun speechMomentHint(snapshot: StateSnapshot?, relationship: Relationship?, conflictFallbackMood: Boolean = true): String {
        snapshot ?: return "no prior sexual arousal (cold baseline — require sustained mutual intimate buildup before choosing AROUSED; a single cheeky or bold remark stays NONE)"
        val cues = buildList {
            if (isInConflict(snapshot, relationship)) {
                val moodNote = if (conflictFallbackMood) " (tension/irritation elevated)" else ""
                add("hurt, upset, or in unresolved tension$moodNote")
            } else if (snapshot.mood.trim().lowercase() in MILD_GUARDED_MOODS) {
                add("mildly ${snapshot.mood.trim().lowercase()} (keep NONE unless genuine mutual intimacy overrides it)")
            }
            if (snapshot.desire == "afterglow") add("in post-intimacy afterglow (arousal subsiding — keep NONE unless a new mutual intimate cycle genuinely begins)")
            if (snapshot.willingness == "declining") add("currently declining intimacy / not in the mood")
            if (snapshot.willingness == "slow_pace") add("hesitant and wanting slow warmth first")
            if (snapshot.willingness == "affectionate_for_partner") add("gently accommodating partner without high personal arousal")
            if (snapshot.desire == "dampened" || (snapshot.energy < 0.25 && snapshot.stress >= 0.65) || snapshot.stress >= 0.8) add("tired, overwhelmed, or desire dampened")
        }
        return if (cues.isNotEmpty()) {
            cues.joinToString("; ")
        } else if (snapshot.desire in setOf("stirring", "aroused")) {
            "mood: ${snapshot.mood.ifBlank { "warm" }}, desire: ${snapshot.desire}"
        } else if (snapshot.desire in setOf("fondness", "flirtatious", "romantic")) {
            "mood: ${snapshot.mood.ifBlank { "warm" }}, register: ${snapshot.desire} (not sexually aroused yet — keep NONE unless unmistakable mutual sexual intimacy is actively happening right now)"
        } else {
            "mood: ${snapshot.mood.ifBlank { "calm" }}, no prior sexual arousal (cold baseline — a single cheeky, playful or bold sexual remark from the user without prior mutual warmup stays NONE)"
        }
    }
}

/** How long since the last exchange, phrased as a fact (the model decides whether it matters). */
fun describeGap(elapsedMs: Long): String? {
    if (elapsedMs <= 0) return null
    val minutes = elapsedMs / 60_000
    return when {
        minutes < 10 -> null
        minutes < 60 -> "about $minutes minutes"
        // «About»: the nearest whole hour or day (2 days 23 h 59 min is about 3 days, not 2).
        minutes < 60 * 24 - 30 -> "about ${(minutes + 30) / 60} hours"
        minutes < 60 * 24 * 14 -> "about ${((minutes + 720) / (60 * 24)).coerceAtLeast(1)} days"
        else -> "more than two weeks"
    }
}

/** Precise short elapsed time (seconds and single-digit minutes) beside the clock, leaving [describeGap] unchanged. */
fun describeElapsed(elapsedMs: Long): String? {
    if (elapsedMs <= 0) return null
    val seconds = elapsedMs / 1_000L
    if (seconds < 60L) return if (seconds <= 1L) "1 second" else "$seconds seconds"
    val minutes = elapsedMs / 60_000L
    if (minutes < 10L) return if (minutes == 1L) "1 minute" else "$minutes minutes"
    return describeGap(elapsedMs)
}

/** A pause from this long on stands in the history where it happened ([gapNote]); a shorter one is said in the state. */
const val HISTORY_GAP_MS = 3 * 3_600_000L

/** Minimum pause or day-part shift for an inline history timestamp marker ([historyTimeNote]). */
const val HISTORY_TIME_MARKER_MS = 45 * 60_000L

/**
 * FlaK's note on a pause of hours between two messages of a chat, with the local time of the message after it: «[About 7
 * hours passed; the next message was written on Thursday at 06:28.]». Null for a shorter pause.
 */
fun gapNote(elapsedMs: Long, nextAt: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
    if (elapsedMs < HISTORY_GAP_MS) return null
    val gap = describeGap(elapsedMs) ?: return null
    val at = java.time.Instant.ofEpochMilli(nextAt).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("EEEE 'at' HH:mm", java.util.Locale.ENGLISH))
    return "[" + gap.replaceFirstChar { it.uppercase() } + " passed; the next message was written on " + at + ".]"
}

/**
 * Inline history time-and-daypart marker inserted when a pause reaches [HISTORY_TIME_MARKER_MS] or crosses
 * time-of-day / calendar day boundaries (even on gaps like 1–2 h where morning/lunch/evening otherwise blurred).
 */
fun historyTimeNote(prevAt: Long, nextAt: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
    if (prevAt <= 0L || nextAt <= prevAt) return null
    val elapsed = nextAt - prevAt
    val prevZoned = java.time.Instant.ofEpochMilli(prevAt).atZone(zone)
    val nextZoned = java.time.Instant.ofEpochMilli(nextAt).atZone(zone)
    val dayPartPrev = dev.flak.ai.domain.context.dayPartForChat(prevAt, zone)
    val dayPartNext = dev.flak.ai.domain.context.dayPartForChat(nextAt, zone)
    val partOrDayChanged = dayPartPrev != dayPartNext || prevZoned.toLocalDate() != nextZoned.toLocalDate()
    if (elapsed < HISTORY_TIME_MARKER_MS && !(elapsed >= 10 * 60_000L && partOrDayChanged)) return null
    val gap = describeElapsed(elapsed) ?: return null
    val at = nextZoned.format(java.time.format.DateTimeFormatter.ofPattern("EEEE 'at' HH:mm", java.util.Locale.ENGLISH))
    return if (elapsed >= HISTORY_GAP_MS) {
        "[" + gap.replaceFirstChar { it.uppercase() } + " passed; the next message was written on " + at + " (" + dayPartNext + ").]"
    } else {
        "[Elapsed: " + gap.replaceFirstChar { it.uppercase() } + " later — " + at + " (" + dayPartNext + ").]"
    }
}

fun CharacterState?.snapshot(): StateSnapshot = StateSnapshot.parse(this?.state ?: "{}")

/**
 * Memory ranking: lexical relevance, importance, recency, pinned status and type fit. Returns at
 * most [limit] records; never "the last N memories".
 */
object MemoryRanker {
    /** One older shared memory, only when two distinct details bring it back. The caller
     * has already checked private chat, relationship tracking and enabled memory. */
    internal fun sharedMoment(episodes: List<EmotionalEpisode>, chat: String, query: String,
                              now: Long, clearedAt: Long, historySince: Long, name: String): EmotionalEpisode? {
        val recent = now - 7L * 86_400_000
        val older = episodes.filter { e ->
            e.kind == "TENDERNESS" && !e.heightened && e.conversationId == chat &&
                e.updated > clearedAt && e.updated < recent && (historySince <= 0L || e.updated < historySince)
        }
        if (older.isEmpty()) return null
        val filler = setOf("біля", "коло", "поруч", "після", "перед", "разом", "тоді", "колись",
            "около", "рядом", "после", "вместе", "тогда", "помнишь", "near", "next", "before", "after", "together", "remember")
        val terms = topicTokens(query, listOf(name)).filterNot { it in filler }.takeLast(48)
        if (terms.size < 2) return null
        return older.mapNotNull { e ->
            val details = topicTokens(e.topic + " " + e.summary, listOf(name)).toMutableList()
            var hits = 0
            for (term in terms) {
                val match = details.firstOrNull { related(term, it) } ?: continue
                details.removeAll { related(it, match) }
                hits++
            }
            if (hits >= 2) e to hits else null
        }.maxWithOrNull(compareBy<Pair<EmotionalEpisode, Int>> { it.second }.thenBy { it.first.updated })?.first
    }

    /** The extractor identifies corrections by M1..M40. DAO order is unspecified, so reserve
     * room for old facts on the current topic before filling with recently updated facts. */
    internal fun forCorrection(records: List<MemoryRecord>, chat: String, query: String, now: Long): List<MemoryRecord> {
        val eligible = records.filter { m ->
            m.status == "ACTIVE" && (m.sourceConversationId == null || m.sourceConversationId == chat ||
                m.pinned || m.enteredByUser() || (m.certainty != "FICTIONAL" && m.type !in SCENE_TYPES))
        }
        if (eligible.size <= 40) return eligible
        val recent = eligible.sortedWith(compareByDescending<MemoryRecord> { it.updated }.thenBy { it.id })
        val terms = topicTokens(query).takeLast(48)
        val matches = if (terms.isEmpty()) emptyList() else recent.filter { m ->
            relevanceTokens(m.content).any { word -> terms.any { related(it, word) } }
        }
        return (rank(matches, terms.joinToString(" "), now, limit = 24) + recent).distinctBy { it.id }.take(40)
    }

    fun rank(candidates: List<MemoryRecord>, query: String, now: Long = System.currentTimeMillis(), limit: Int = 8, names: Collection<String> = emptyList(),
             sourceTerms: Map<String, List<String>> = emptyMap()): List<MemoryRecord> {
        val terms = topicTokens(query, names)
        return candidates
            .filter { it.status == "ACTIVE" }
            .map { m ->
                val words = relevanceTokens(m.content) + sourceTerms[m.id].orEmpty()
                val overlap = if (terms.isEmpty()) 0.0 else terms.count { t -> words.any { w -> related(t, w) } }.toDouble() / terms.size
                // Recency of the fact itself. lastUsed is set whenever a memory is injected, so ranking by
                // it kept last turn's memories in and the rest never surfaced.
                val ageDays = (now - m.updated).coerceAtLeast(0) / 86_400_000.0
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                val certainty = if (m.certainty in setOf("INFERENCE", "TEMPORARY")) -0.2 else 0.0
                val assoc = if (overlap == 0.0 && query.isNotBlank()) associativeBoost(query, m.content) else 0.0
                val score = overlap * 3.0 + assoc + m.importance / 5.0 + recency * 0.5 + (if (m.pinned) 2.0 else 0.0) + certainty
                m to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private val CONCEPT_CLUSTERS = listOf(
        setOf("робот", "офіс", "начальн", "бос", "аврал", "дедлайн", "звіт", "змін", "колег", "работ", "офис", "смен", "work", "job", "boss", "deadline", "shift", "office"),
        setOf("втом", "спат", "сон", "голов", "болит", "мігрен", "хвор", "лікар", "устал", "врач", "tired", "sleep", "headache", "sick", "exhausted", "doctor"),
        setOf("свар", "образ", "злюсь", "вибач", "конфлікт", "крик", "ігнор", "ссор", "обид", "извин", "fight", "argue", "hurt", "sorry", "angry", "upset"),
        setOf("любл", "коха", "суму", "скуч", "ніжн", "обійм", "цілу", "поруч", "нежн", "обним", "целу", "love", "miss", "hug", "kiss", "affection"),
        setOf("побач", "зустрі", "приїд", "план", "рестор", "кіно", "вихідн", "свидан", "встрет", "приед", "выходн", "date", "meet", "visit", "weekend", "dinner"),
        setOf("дом", "квартир", "кухн", "прибир", "готу", "борщ", "вечеря", "снідан", "уборк", "готов", "home", "kitchen", "cook", "clean", "dinner", "apartment"),
        setOf("мам", "тат", "батьк", "сестр", "брат", "подруг", "друг", "сім", "родит", "семь", "mom", "dad", "sister", "brother", "friend", "family"),
        setOf("тривог", "сумн", "плач", "стрес", "страх", "хвилю", "пережи", "настрій", "тревог", "груст", "волну", "anxious", "sad", "stress", "worry", "mood"),
        setOf("дощ", "сніг", "вітер", "погод", "гуля", "парк", "подор", "море", "дожд", "снег", "гуля", "rain", "snow", "weather", "walk", "travel", "sea"),
        setOf("інтим", "секс", "збуд", "доторк", "пест", "білизн", "душ", "интим", "возбу", "ласк", "бель", "intimate", "desire", "touch", "shower", "passion"),
    )

    private fun associativeBoost(query: String, content: String): Double {
        val qt = word.findAll(query.lowercase()).map { it.value }.toList()
        val ct = word.findAll(content.lowercase()).map { it.value }.toList()
        if (qt.isEmpty() || ct.isEmpty()) return 0.0
        val hit = CONCEPT_CLUSTERS.any { stems ->
            qt.any { t -> stems.any { t.startsWith(it) } } && ct.any { t -> stems.any { t.startsWith(it) } }
        }
        return if (hit) 0.9 else 0.0
    }

    /**
     * One Cyrillic word in another case: «кава» — «каву», «London» — «London», «кіт» — «кота». The five-letter start matched
     * «Львів» — «Львові» but never a short word whose ending changed (MEM-08, Character System 5.0 research). The words
     * differ only in their last two letters, and the vowels that alternate in a Ukrainian stem (і, о, е, є, ї) are one
     * letter here; «мама» — «мамонта» stays two words.
     */
    fun sameWord(a: String, b: String): Boolean {
        if (!cyrillic.matches(a) || !cyrillic.matches(b)) return false
        val x = a.map { if (it in alternating) '*' else it }.joinToString("")
        val y = b.map { if (it in alternating) '*' else it }.joinToString("")
        val prefix = x.commonPrefixWith(y).length
        return prefix >= 3 && prefix >= maxOf(x.length, y.length) - 2
    }

    /**
     * The one rule for «is this word that word» when a turn looks for a character's memories and topics (MEM-09): the same
     * word, the same word in another case ([sameWord]), or two words of at least [STEM] letters that begin alike. Before, the
     * first five letters of the query word were taken whatever its length, and six places did it each its own way: «зай» (a
     * term of endearment) began «зайшов» and «зайти», and «Зай я на роботі. Сумую за тобою» brought three memories of an
     * intimate scene into the turn (rc.43 backup, the audit of 2026-10-17).
     */
    fun related(a: String, b: String): Boolean = a == b || sameWord(a, b) || a.length >= STEM && b.length >= STEM && a.take(STEM) == b.take(STEM)

    /** Letters two different words must share at their start to be one topic. */
    const val STEM = 5

    /**
     * What a turn is about, for finding memories and topics: [relevanceTokens] without addresses — the character's name or
     * another name of its world ([names]) in any form, and a term of endearment. They are in nearly every message and every
     * memory («Анюш» and «Анюхи» are one word to [sameWord]), so they matched everything and importance and recency chose
     * what came in: the latest scene.
     */
    fun topicTokens(text: String, names: Collection<String> = emptyList()): List<String> {
        val nameWords = names.flatMap { tokens(it) }
        return relevanceTokens(text).filterNot { t -> t in dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy.endearments || nameWords.any { n -> nameForm(t, n) } }
    }

    /** [word] is [name] in another form («Анюш», «Анюні», «Анюшин» for «Character 1»), never a longer word that only starts like it. */
    private fun nameForm(word: String, name: String): Boolean =
        name.length >= 3 && word.length <= name.length + 3 && word.commonPrefixWith(name).length >= maxOf(3, name.length - 2)

    private val cyrillic = Regex("\\p{IsCyrillic}+")
    private val alternating = setOf('і', 'о', 'е', 'є', 'ї')

    fun tokens(text: String): List<String> =
        word.findAll(text.lowercase()).map { it.value }.filter { it !in stop }.distinct().toList()

    /**
     * [tokens] without the words of everyday talk («тебе», «зараз», «все», «сказав»): they say nothing about
     * what a memory is about. Matched on them, a short turn found 30–34 of 58 memories and importance chose
     * the rest: a settled quarrel came into an unrelated scene of another chat (Pixel 10, 2026-10-11).
     */
    fun relevanceTokens(text: String): List<String> = tokens(text).filter { it !in conversational }

    private val conversational = setOf(
        "тебе", "тебя", "тобою", "тобой", "мене", "меня", "мною", "мой", "мій", "моя", "моє", "мої", "мою", "твій", "твой", "твоя", "твоє", "твої", "твою",
        "свій", "свой", "своя", "свою", "все", "всі", "всё", "вся", "весь", "вже", "уже", "зараз", "сейчас", "тепер", "теперь", "коли", "когда",
        "тоді", "тогда", "тільки", "только", "лише", "дуже", "очень", "теж", "тоже", "також", "який", "яка", "яке", "які", "какой", "какая",
        "цей", "ця", "ці", "этот", "эта", "той", "тот", "бути", "буде", "була", "був", "було", "быть", "будет", "можна", "можно", "треба", "надо",
        "нас", "нам", "вас", "вам", "вони", "они", "нього", "неї", "него", "нее", "ней", "хто", "кто", "щось", "знаю", "знаєш", "знаешь",
        "давай", "сказав", "сказала", "сказал", "каже", "говорит", "раз", "ось", "вот", "просто", "навіть", "даже", "щоб", "чтобы", "якщо",
        "если", "тому", "мабуть", "наверное", "ніж", "чем", "нічого", "ничего", "ото", "оце", "this", "your", "just", "now", "what", "when",
        "have", "will", "not", "but", "all", "can", "get", "got", "from", "they", "she", "her", "him", "his",
    )

    /** Compiled once: tokens() runs for every memory, loop and section on every turn. */
    private val word = Regex("[\\p{L}\\p{N}]{3,}")

    val stopWords get() = stop

    private val stop =
        setOf("the", "and", "for", "that", "this", "with", "you", "are", "was", "що", "як", "але", "мені", "тобі", "його", "вона", "він", "так", "ще", "там", "тут", "для", "про", "это", "что", "как")
}

private val negation = Regex("(?iu)(?<![\\p{L}])(не|ні|ніколи|немає|нема|нет|никогда|not|never|no)(?![\\p{L}])|\\p{L}n['’]t(?![\\p{L}])")

/** Near-duplicate detection for memory candidates (token Jaccard). */
fun isDuplicateMemory(candidate: String, existing: List<String>, threshold: Double = 0.6): Boolean {
    val a = MemoryRanker.tokens(candidate).toSet()
    if (a.isEmpty()) return true
    // Tokens skip short words, so "25 years" and "26 years" met as one fact and the update was lost.
    fun numbers(t: String) = Regex("\\d+").findAll(t).map { it.value }.toSet()
    val n = numbers(candidate)
    // So is «не»: «не любить каву» met «любить каву» as one fact, and the change was lost or consolidated away (MEM-03).
    val negated = negation.containsMatchIn(candidate)
    return existing.any { e ->
        val b = MemoryRanker.tokens(e).toSet()
        if (b.isEmpty() || numbers(e) != n || negation.containsMatchIn(e) != negated) false else a.intersect(b).size.toDouble() / a.union(b).size >= threshold
    }
}

fun similarity(a: String, b: String): Double {
    val x = a.lowercase().trim()
    val y = b.lowercase().trim()
    if (x.isEmpty() || y.isEmpty()) return 0.0
    val n = minOf(x.length, y.length, 40)
    var same = 0
    for (i in 0 until n) if (x[i] == y[i]) same++
    return same.toDouble() / n - abs(x.length - y.length).coerceAtMost(40) / 400.0
}
