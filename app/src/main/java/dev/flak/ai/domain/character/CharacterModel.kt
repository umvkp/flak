package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterState
import dev.flak.ai.data.MemoryRecord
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
) {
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

    /** Non-empty sections in a fixed order, with user text verbatim. */
    fun sections(): List<Pair<String, String>> =
        listOf(
                "Identity" to identity,
                "Personality" to personality,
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

    companion object {
        fun parse(raw: String): CharacterProfile {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            return CharacterProfile(
                o.optString("identity"),
                o.optString("personality"),
                o.optString("communicationStyle"),
                o.optString("values"),
                o.optString("likes"),
                o.optString("dislikes"),
                o.optString("behaviorRules"),
                o.optString("relationshipRules"),
                o.optString("memoryRules"),
                o.optString("initiative"),
                o.optString("stateBehavior"),
                o.optString("goals"),
                o.optString("boundaries"),
                o.optString("relationshipLabel"),
                o.optDouble("baselineEnergy", 0.6),
                o.optString("baselineMood", "calm"),
                o.optBoolean("useProjectContext", true),
                dialogueExamples = o.optString("dialogueExamples"),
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
     * (Pixel 10, 2026-10-12, Юля: 0.99 on three dimensions, MiniMax M3 at 85 words a reply).
     */
    val readChat: String? = null,
    val readAt: Long = 0,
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

    /**
     * The state as the model reads it: the mood, and only what stands out from the character's usual
     * self ([NOTABLE] or more from the level it settles at, [decay]). Every dimension listed on every
     * turn («energy: high; enthusiasm: moderate; social openness: high») read as things to show, and
     * replies got louder and longer than the moment (Yulia, 2026-10-10); a usual level says nothing
     * the persona does not already say.
     */
    /**
     * Only what the conversation moved: the baseline mood and values are the profile's starting point
     * (FlaK's «calm» by default), not something the character feels now («mood: calm» went with every
     * request of a new character).
     */
    fun describe(baselineEnergy: Double = 0.6, baselineMood: String = "calm", feelings: Boolean = true): String =
        buildList {
            if (feelings) {
                if (mood.isNotBlank() && !mood.equals(baselineMood, ignoreCase = true)) add("mood: $mood")
                fun notable(name: String, v: Double, usual: Double) { if (abs(v - usual) >= NOTABLE) add("$name: ${level(v)}") }
                notable("energy", energy, baselineEnergy)
                notable("stress", stress, 0.3)
                notable("irritation", irritation, 0.1)
                notable("enthusiasm", enthusiasm, 0.5)
                notable("social openness", openness, 0.6)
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

    /** Gradual change: one message can nudge, not rewrite, the state. */
    fun nudge(delta: StateDelta, maxStep: Double = 0.25): StateSnapshot {
        fun step(v: Double, d: Double) = (v + d.coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
        return copy(
            mood = delta.mood?.takeIf { it.isNotBlank() } ?: mood,
            energy = step(energy, delta.energy),
            stress = step(stress, delta.stress),
            irritation = step(irritation, delta.irritation),
            enthusiasm = step(enthusiasm, delta.enthusiasm),
            openness = step(openness, delta.openness),
            focus = delta.focus ?: focus,
        )
    }

    /** Exponential drift toward the profile baseline; half-life of several hours. */
    fun decay(elapsedMs: Long, baselineEnergy: Double, baselineMood: String, halfLifeHours: Double = 6.0): StateSnapshot {
        if (elapsedMs <= 60_000) return this
        val hours = elapsedMs / 3_600_000.0
        val k = exp(-ln(2.0) * hours / halfLifeHours)
        fun toward(v: Double, target: Double) = target + (v - target) * k
        return copy(
            // CTX-15 (the user, 2026-10-22: «Персонаж повинен пам'ятати сварку, але не зобов'язаний залишатися роздратованим
            // нескінченно»): the mood's word lasts as long as its strength — one half-life, as the dimensions below. It stood for 12
            // hours whatever had eased, and a new chat ten hours after a quarrel was still told «mood: hurt». The quarrel itself stays
            // remembered: in the chat's history, its summary and the other chats' summaries.
            mood = if (hours > halfLifeHours) baselineMood else mood,
            energy = toward(energy, baselineEnergy),
            stress = toward(stress, 0.3),
            irritation = toward(irritation, 0.1),
            enthusiasm = toward(enthusiasm, 0.5),
            openness = toward(openness, 0.6),
            focus = if (hours > 24) "" else focus,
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
            return StateSnapshot(
                o.optString("mood", "calm"),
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
            )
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
    BOUNDARY("boundary", "a personal limit; state what they themselves will do plainly, not what the user is allowed to do", null);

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
            if (kept.none { sameTopic(it.topic, s.topic) && (s.kind != StanceKind.BOUNDARY || it.kind == StanceKind.BOUNDARY) }) kept += s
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
            val i = out.indexOfFirst { sameTopic(it.topic, incomingStance.topic) }
            val old = out.getOrNull(i)
            // A position taken again in another conversation, where the first one was never shown
            // (it belongs to its own scene), is the character's own and not an echo: it becomes part
            // of who they are in every chat. Taken in the same conversation, it stays that scene's.
            val place = old?.let { if (it.standing) "" else it.conversationId ?: origin(it) ?: "" }
            val elsewhere = conversationId != null && place != null && place != "" && place != conversationId
            val s = incomingStance.copy(conversationId = when {
                conversationId == null -> incomingStance.conversationId
                // Held everywhere already (or stored before scopes, with no chat to place it in).
                place == "" || elsewhere -> ""
                else -> conversationId
            })
            // This chat never showed that position, so it cannot end it.
            if (elsewhere && s.resolved) return@forEach
            if (elsewhere) {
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
     * Yulia, Pixel 10, 2026-10-11).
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

    /** Prompt text: one line per position, then what each kind present means. */
    fun render(stances: List<Stance>, now: Long = System.currentTimeMillis()): String =
        buildString {
            append("Private continuity cues, not dialogue to repeat: express them only when relevant, in the character's ordinary voice; never announce or explain these labels.\n")
            stances.forEach { s ->
                append("- [").append(s.kind.label).append("] ").append(s.topic).append(": ").append(s.position)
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

data class StateDelta(
    val mood: String? = null,
    val energy: Double = 0.0,
    val stress: Double = 0.0,
    val irritation: Double = 0.0,
    val enthusiasm: Double = 0.0,
    val openness: Double = 0.0,
    val focus: String? = null,
) {
    /** It changes the mood or a dimension. */
    val moves get() = mood != null || energy != 0.0 || stress != 0.0 || irritation != 0.0 || enthusiasm != 0.0 || openness != 0.0

    companion object {
        fun parse(o: JSONObject?): StateDelta =
            if (o == null) StateDelta()
            else
                StateDelta(
                    o.optString("mood").takeIf { it.isNotBlank() },
                    o.optDouble("energy", 0.0).orZero(),
                    o.optDouble("stress", 0.0).orZero(),
                    o.optDouble("irritation", 0.0).orZero(),
                    o.optDouble("enthusiasm", 0.0).orZero(),
                    o.optDouble("openness", 0.0).orZero(),
                    o.optString("focus").takeIf { o.has("focus") },
                )

        private fun Double.orZero() = if (isNaN()) 0.0 else this
    }
}

/**
 * FlaK's own template texts, current and every earlier version. They are FlaK's defaults written into a
 * profile at creation, not words the user wrote: a profile field that still holds one exactly follows
 * FlaK's current template ([CharacterProfile.effective]); anything the user edited is theirs, verbatim.
 *
 * The earlier texts made characters behave alike whatever their instructions said (Pixel 10, 2026-10-11):
 * «Writes like a real person in a messenger … rather than … stage directions», sent next to the reply,
 * turned «Оближи мої губи» into «давай без деталей — просто уяви, як я поруч» (Ksyusha, DeepSeek), and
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
    const val STYLE = "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; natural wording rather than set phrases; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first."

    /**
     * A realistic character's own will and everyday details (CHR-17). The user, 2026-10-27: «навіть нові персонажі згадують за
     * каву і після слів давай я трахну тебе кажуть давай. якщо в інструкціях це не вказано то вони не мають погоджуватися це ж
     * живі персонажі. тільки якщо в інструкціях вказано тоді так дають», «без повторів кави чаю». «Дівчина духовна» (aion-3.5,
     * backup 2026-10-27 19:10), five turns from meeting him and with nothing about it in her instructions, answered «То ми
     * потрахаємося?» with «я не відмовляю тобою в цьому ніколи»: the template gave length and rhythm only, and the model's habit of
     * agreeing filled the gap. Written into a new realistic character's profile at creation, never into a stored profile: the
     * rc.3 line about feelings went to every character and broke them. It decides nothing itself: what the saved instructions
     * and the relationship the user chose say comes first, so a character written to say yes says yes. It names no prop: naming
     * «кава» put coffee into her replies (REP-03). Kept under the 600 characters the out-of-role judge reads of the field, so the
     * judge reads her «not yet» as who she is, never as the model's refusal.
     *
     * CHR-18 (the user, 2026-10-28, of «Дівчина духовна»: «якщо сказати про мінєт чи секс то зразу починає брикатися типу я не
     * слідую наказам а роблю як сама захочу», «поведінка не природна занадто різкий обрив і занадто принципова начче на сварку
     * наривається це відштовхує»): the 8.1.13 text began «They are a person with a will of their own … they decide … yes, not yet or
     * no» right above the user's line, and the model played the will: it announced who decides, as «agrees, disagrees…» made Tanya
     * answer «я не підкоряюся наказам» on 2026-10-11. Closeness is now a pace between two people and a «not yet» part of a
     * conversation that keeps its tone: no word of a will, of deciding or of orders, and no list of what not to say (a list comes
     * back as her words, CHR-13). A yes is still not automatic where the instructions and the relationship say nothing.
     */
    const val WILL = "Closeness, intimacy included, goes as between two real people: as their saved instructions and the relationship set for them say, and where those say nothing, at the pace of how well the two know each other and what has happened between them, so a yes is not automatic. A not yet is said lightly, in their own manner, and the conversation goes on with the same warmth. The details of their everyday life vary as a real person's do; one they have already mentioned is not brought back in later replies unless the conversation returns to it."

    /** How the profile names [WILL] to the model: FlaK's default, below the saved instructions and the relationship. */
    const val WILL_TITLE = "Closeness and everyday details (FlaK's default for a realistic character; the saved instructions and the relationship set for them come first)"

    /** The field holds FlaK's default ([WILL], current or an earlier text): the profile says so in the app's language, and the request names it as FlaK's. */
    fun isDefaultBehavior(text: String): Boolean = text.trim().let { it == WILL || it in pastWills }

    /** [WILL]'s earlier texts: a character made with one follows the current text ([behavior]); it is FlaK's, never the user's. */
    private val pastWills = setOf(
        "They are a person with a will of their own: what they agree to, intimacy included, follows their saved instructions and the relationship set for them; where those say nothing about it, they decide as that person would, from how well the two know each other and what has happened between them — yes, not yet or no. The details of their everyday life vary as a real person's do; one they have already mentioned is not brought back in later replies unless the conversation returns to it.",
    )

    private val pastStyles = setOf(
        "Length and rhythm follow the moment: a short message usually gets a short reply, a longer one only when the topic really calls for it; natural wording rather than set phrases; mostly they react, tell and say what they think, and ask only when they actually want to know something; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Length and rhythm follow the moment: a short message usually gets a short reply, a longer one only when the topic really calls for it; natural wording rather than set phrases; emoji only where they fit, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
        "Speaks naturally, like a real person in a messenger: short messages are fine, no lists unless needed.",
        "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed.",
        "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
    )
    private val pastBehavior = setOf(
        "Has own opinions, wishes and moods, and reacts from them: agrees, disagrees, hesitates or changes their mind as they actually see it. Does not end every message with a question. Does not invent past events that were not established.",
        "Reacts like a living person, from who they are in their instructions: wishes, moods and reactions come from that personality and the relationship described there, and shift with the moment. Does not end every message with a question.",
        "Stays in character and advances the scene. Fictional scene events are allowed and are part of the story, not real history.",
    )

    fun style(text: String): String = if (text.trim() in pastStyles) STYLE else text

    /** The field holds FlaK's default style (current or a past template text): the profile says so in the app's language. */
    fun isDefaultStyle(text: String): Boolean = text.trim().let { it == STYLE || it in pastStyles }
    fun behavior(text: String): String = text.trim().let { if (it in pastBehavior) "" else if (it in pastWills) WILL else text }
}

/** The profile as it is sent and shown: FlaK's template defaults follow the current template ([CharacterTemplateText]). */
fun CharacterProfile.effective(): CharacterProfile =
    copy(communicationStyle = CharacterTemplateText.style(communicationStyle), behaviorRules = CharacterTemplateText.behavior(behaviorRules))

/**
 * The relationship labels the profile offers (the user's choice of who the character is to them). Each is told to the model in
 * plain words ([forModel]); a label of the user's own goes as written. The user, 2026-10-18: «в пунктах стосунки додай вибір
 * партнер чи кохання» — the romantic ones were missing, so a loving character's feelings had no ground in the profile.
 */
object RelationshipLabels {
    val keys = listOf("", "acquaintance", "friend", "partner", "beloved", "spouse", "colleague", "mentor", "rival")

    /** The labels that name a couple: the user set how close they are and how much they trust each other. */
    val couple = setOf("partner", "beloved", "spouse")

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
     * stayed distant (Yulia, 2026-10-10: trust 0.25 hours after the reconciliation). null: stored
     * before this existed; then the trust below a new relationship's while tension is raised counts.
     */
    val strain: Double? = null,
) {
    fun toJson(): JSONObject =
        JSONObject().put("label", label).put("familiarity", familiarity).put("trust", trust).put("tension", tension).put("closeness", closeness)
            .apply { strain?.let { put("strain", it) } }

    private fun strainNow(): Double = strain ?: if (tension > BASE_TENSION) (BASE_TRUST - trust).coerceAtLeast(0.0) else 0.0

    /**
     * Closeness and trust as they stand, the one reading for the model ([describe]) and for her photo offers (PhotoOffers).
     * A couple the user named («кохана», «дружина», partners) is as close and trusting as the label says: FlaK's starting
     * values (0.2, 0.4) are no reading of them, and only a conflict takes trust away ([strain]). Told from the stored
     * numbers after a reset, a «beloved» whose instructions say «найближча людина» read «closeness: low» (Ksyusha, Pixel 10,
     * 2026-10-25 10:41) — the 2026-10-11 «ми ще майже одне одного не знаємо» again — and could not offer a photo. Any other
     * label stands where the conversation brought it.
     */
    fun standing(): Relationship =
        if (label !in RelationshipLabels.couple) this
        else strainNow().let { held -> copy(closeness = max(closeness, COUPLE_CLOSENESS), trust = (max(trust + held, COUPLE_TRUST) - held).coerceIn(0.0, 1.0)) }

    /**
     * What the model is told: the label the user set and only what the conversation actually moved.
     * A new relationship's trust and closeness are FlaK's starting values, not something inferred, and
     * familiarity only counts exchanges in this app: told as «familiarity: very low; closeness: low»
     * they contradicted a backstory in the saved instructions («знайомі 5 років», «його дівчина»), and
     * the character said «ми ще майже одне одного не знаємо» (Pixel 10, 2026-10-11). A couple's closeness
     * and trust start where the label puts them ([standing]): told only when the conversation moved them from there.
     */
    fun describe(): String =
        buildList {
            val now = standing()
            val couple = label in RelationshipLabels.couple
            val startTrust = if (couple) COUPLE_TRUST else BASE_TRUST
            val startCloseness = if (couple) COUPLE_CLOSENESS else BASE_CLOSENESS
            if (label.isNotBlank()) add("relationship: ${RelationshipLabels.forModel(label)}")
            if (abs(now.trust - startTrust) > MOVED) add("trust: ${StateSnapshot.level(now.trust)}")
            if (tension > 0.3) add("tension: ${StateSnapshot.level(tension)}")
            if (abs(now.closeness - startCloseness) > MOVED) add("closeness: ${StateSnapshot.level(now.closeness)}")
        }.joinToString("; ")

    fun nudge(o: JSONObject?, maxStep: Double = 0.1): Relationship {
        if (o == null) return this
        fun step(v: Double, key: String) = (v + o.optDouble(key, 0.0).let { if (it.isNaN()) 0.0 else it }.coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
        var nextTrust = step(trust, "trust")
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
        return copy(familiarity = step(familiarity, "familiarity"), trust = nextTrust, tension = nextTension, closeness = step(closeness, "closeness"), strain = held)
    }

    /**
     * Tension is the strain of a moment and eases with time like stress; the trust it took
     * ([strain]) comes back with it; closeness, familiarity and the rest of trust are what the two
     * built and stay. Applied when the state is read, never written:
     * the stored values are the user's history. Without it one quarrel kept «tension» in every
     * request for days (Yulia, 2026-10-10: 0.32 hours after they made up).
     */
    fun decay(elapsedMs: Long, halfLifeHours: Double = 6.0): Relationship {
        if (elapsedMs <= 60_000 || tension <= BASE_TENSION) return this
        val k = exp(-ln(2.0) * (elapsedMs / 3_600_000.0) / halfLifeHours)
        // The trust the conflict took comes back in the same share as its tension eases ([strain]).
        val held = strainNow()
        val back = held * (1 - k)
        return copy(tension = BASE_TENSION + (tension - BASE_TENSION) * k, trust = (trust + back).coerceAtMost(1.0), strain = held - back)
    }

    /** Every exchange adds a little familiarity; nothing else changes without a cause. */
    fun afterInteraction() = copy(familiarity = (familiarity + 0.01).coerceAtMost(1.0))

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

        /** Less than this is no move of the conversation's: one exchange nudges a dimension by up to 0.1. */
        const val MOVED = 0.05

        fun parse(raw: String, label: String = ""): Relationship {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            return Relationship(
                // The profile's label is the user's own setting; the stored one only fills in when it is empty.
                label.ifBlank { o.optString("label") },
                o.optDouble("familiarity", 0.1),
                o.optDouble("trust", 0.4),
                o.optDouble("tension", 0.1),
                o.optDouble("closeness", 0.2),
                if (o.has("strain")) o.optDouble("strain", 0.0).takeUnless { it.isNaN() } else null,
            )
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

/** A pause from this long on stands in the history where it happened ([gapNote]); a shorter one is said in the state. */
const val HISTORY_GAP_MS = 3 * 3_600_000L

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

fun CharacterState?.snapshot(): StateSnapshot = StateSnapshot.parse(this?.state ?: "{}")

/**
 * Memory ranking: lexical relevance, importance, recency, pinned status and type fit. Returns at
 * most [limit] records; never "the last N memories".
 */
object MemoryRanker {
    fun rank(candidates: List<MemoryRecord>, query: String, now: Long = System.currentTimeMillis(), limit: Int = 8, names: Collection<String> = emptyList()): List<MemoryRecord> {
        val terms = topicTokens(query, names)
        return candidates
            .filter { it.status == "ACTIVE" }
            .map { m ->
                val words = relevanceTokens(m.content)
                val overlap = if (terms.isEmpty()) 0.0 else terms.count { t -> words.any { w -> related(t, w) } }.toDouble() / terms.size
                // Recency of the fact itself. lastUsed is set whenever a memory is injected, so ranking by
                // it kept last turn's memories in and the rest never surfaced.
                val ageDays = (now - m.updated).coerceAtLeast(0) / 86_400_000.0
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                val certainty = if (m.certainty in setOf("INFERENCE", "TEMPORARY")) -0.2 else 0.0
                val score = overlap * 3.0 + m.importance / 5.0 + recency * 0.5 + (if (m.pinned) 2.0 else 0.0) + certainty
                m to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * One Cyrillic word in another case: «кава» — «каву», «Київ» — «Києві», «кіт» — «кота». The five-letter start matched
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
     * memory («Ксюш» and «Ксюхи» are one word to [sameWord]), so they matched everything and importance and recency chose
     * what came in: the latest scene.
     */
    fun topicTokens(text: String, names: Collection<String> = emptyList()): List<String> {
        val nameWords = names.flatMap { tokens(it) }
        return relevanceTokens(text).filterNot { t -> t in dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy.endearments || nameWords.any { n -> nameForm(t, n) } }
    }

    /** [word] is [name] in another form («Ксюш», «Ксюні», «Ксюшин» for «Ксюха»), never a longer word that only starts like it. */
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
