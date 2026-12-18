package dev.flak.ai.domain.character

import dev.flak.ai.domain.character.AdultWordsSection.Moment

/**
 * SPEAK-03: the one owner of «is this a moment for her adult words» — sex or arousal, anger or another strong feeling, or neither —
 * read by the chat's own model as a service call from the latest lines' meaning (the user, 2026-11-13: «нехай розуміє контекст»;
 * never a word list). Asked only for a character with Adult words on; one short answer, the least reasoning the model allows.
 */
object AdultMoment {
    const val MARK = "CHARACTER_SPEECH_MOMENT"

    /**
     * CHR-24 (backup 2026-11-15, Character 1): the moment had no anchor. The service model read the last lines as one mood, so her own
     * heated lines made a tender «Моя красунечка.» AROUSED (12:38, after his request for a photo), a «Зай» after two hours' silence
     * AROUSED (14:42, from the lines of 12:59) and «Зай це занадто» AROUSED (12:54); FlaK then told her «Ти зараз збуджена», and the next
     * reply turned to sex whatever he wrote — a loop of her own momentum. Now the moment is the user's newest line, read in the lines
     * before it, and only the lines since the last pause of [PAUSE_MS] are the moment at all ([sincePause]).
     */
    const val PAUSE_MS = 30 * 60_000L

    /** The lines of the moment: those after the last silence of [PAUSE_MS] or more ([at]: when each was written, oldest first). */
    fun <T> sincePause(lines: List<T>, at: (T) -> Long): List<T> {
        val cut = (lines.size - 1 downTo 1).firstOrNull { at(lines[it]) - at(lines[it - 1]) >= PAUSE_MS } ?: 0
        return lines.drop(cut)
    }

    /** One line of the chat as the moment reads it. */
    data class Line(val fromUser: Boolean, val text: String, val created: Long)

    /**
     * The lines of this moment, oldest first, and whether the user's newest message has no words (a picture alone). Her reply being
     * written is a blank row of hers made before the moment is read: it is no line and no part of the pause (the independent verify
     * of 8.7.2 — read as the newest row, it hid a wordless message and, on a Retry 30 minutes later, cut every line away).
     */
    private val CONTINUATION_CUE = Regex("(?iu)^(?:ну\\s+|і\\s+|а\\s+)?(давай|продовжуй|ще|го|потім|далі|continue|go\\s+on|more)[.!?\\s]*$")

    fun lines(rows: List<Line>): Pair<List<Line>, Boolean> {
        val nonBlankAll = rows.filter { it.fromUser || it.text.isNotBlank() }
        val moment = sincePause(nonBlankAll) { it.created }
        val wordless = moment.lastOrNull()?.let { it.fromUser && it.text.isBlank() } == true
        val cleaned = moment.filter { it.text.isNotBlank() }
        if (cleaned.size == 1 && !wordless && CONTINUATION_CUE.matches(cleaned.single().text.trim())) {
            val allText = nonBlankAll.filter { it.text.isNotBlank() }
            if (allText.size > 1 && cleaned.single().created - allText[allText.size - 2].created <= 2 * PAUSE_MS) {
                return allText.takeLast(3) to false
            }
        }
        return cleaned to wordless
    }

    /**
     * The service prompt: [lines] («who: text», oldest first) end with the user's newest line, which is the moment; the lines before
     * it are given apart as what led to it (CHR-24), so her own momentum is context and never the answer.
     */
    /**
     * [clock] (CHR-41): the lines are numbered and the call also answers since which line the physical intimacy between them has gone
     * on ([IntimacyClock]) — whatever her mood or pace, which the moment for her words weighs and the clock does not. Without it the
     * prompt is word for word as before.
     */
    /**
     * [earlier] (State Engine, the owner 2026-12-18): the lines before the pause, with their times, when the user promised something
     * there and this is the first line after it; [nowAt] is the time now. Only with [signals]: the letdown signal reads them.
     */
    fun prompt(name: String, lines: List<String>, wordless: Boolean = false, stateHint: String = "", clock: Boolean = false, signals: Boolean = false,
               earlier: List<String> = emptyList(), nowAt: String = ""): String = buildString {
        append(MARK).append("\n")
        append("Below are the latest lines of a chat between ").append(name).append(" and the user. Read their meaning, not single words. ")
        append("In the moment of the user's newest line, for ").append(name).append(", is it: ")
        append("AROUSED — unambiguous, explicit mutual sexual activity, physical intimacy, or mutually active erotic excitement between ").append(name).append(" and the user is actually happening right now (consensual dirty talk or humiliation inside mutual sexual play that ").append(name).append(" enjoys still counts as AROUSED; NEVER choose AROUSED on ambiguous half-hints, mild flirtation, playful compliments like looking pretty/good, warm affection, everyday remarks about heat/clothing/shower/bed/tiredness, or one-sided suggestive remarks; NEVER on a single cheeky, playful, or bold opening remark/compliment/proposition when the prior lines were calm, everyday, working, or affectionate with no mutual sexual warmup yet; NEVER during post-intimacy afterglow, cuddling, resting, or winding down after climax; NEVER on mild annoyance, pouting, jealousy, or playful teasing; NEVER when the user describes physical pain, injury, trauma, coercion, revulsion, or an anatomically/physically impossible or absurd act, or directs an unwanted/unprovoked insult, humiliation, mockery, or disgust at ").append(name).append(", or quotes someone else's swearing, even if sexual or anatomical words are used; ALSO NEVER when ").append(name).append(" is hesitant, tired, overwhelmed, pulling back, offering gentle affection only for the partner without mutual excitement, in an unresolved quarrel/tension, or when only the user pushes sexually before ").append(name).append(" shows mutual attraction or readiness); ")
        append("HEATED — anger, a quarrel, sharp physical pain, shock, outrage, disgust at a direct insult/humiliation, or another strong feeling that ").append(name).append(" voices crudely (never quiet grief, sorrow, or empathy); ")
        append("NONE — anything else (everyday conversation, warmth and fondness, tender gentle closeness, compliments, mild or ambiguous flirtation, innuendo or half-hints without explicit mutual sexual engagement, single cheeky/bold remarks without prior mutual warmup, romantic tenderness without sexual escalation, post-intimacy afterglow/cuddling/winding down, mild annoyance/pouting/jealousy, grief/sadness, playful non-sexual banter, plans, a memory of sex told calmly, quoting someone else's rude words to the user, disbelief, hurt or confusion without swearing). ")
        append("The newest line decides; ").append(name).append("'s own earlier lines never make it AROUSED by themselves. Ambiguous or everyday turns stay NONE unless explicit mutual sexual intimacy is unmistakably active right now. ")
        if (!clock) append("Answer with one word: AROUSED, HEATED or NONE.\n\n")
        else {
            append("Then, on a second line, answer INTIMATE_SINCE: the number of the line where the physical intimacy between ").append(name)
            append(" and the user that still goes on in the newest line began — kissing that leads on, undressing, sexual touching or sex itself, ")
            append("whatever her mood or pace (slow, tired, tender or gentle intimacy is still intimacy) — or INTIMATE_SINCE: none when no physical ")
            append("intimacy is going on now (talk or plans about sex, flirting, a memory, or after it has ended and they rest). ")
            // Refactor stage 3.4 ([signals], only with the State Engine's experiment on): a third line of what the newest line does.
            if (!signals) append("Answer with exactly two lines: AROUSED, HEATED or NONE, then INTIMATE_SINCE: <number or none>.\n\n")
            else append(dev.flak.ai.domain.character.state.StateTurn.PROMPT)
                .append(" Answer with exactly three lines: AROUSED, HEATED or NONE, then INTIMATE_SINCE: <number or none>, then SIGNALS: ….\n\n")
        }
        if (stateHint.isNotBlank()) append("Current state before this turn: ").append(stateHint).append("\n\n")
        val numbered = if (clock) lines.mapIndexed { i, l -> "[${i + 1}] $l" } else lines
        // [wordless]: the user's newest message has no words (a picture, a voice note, a file); the lines are all what led to it.
        val before = if (wordless) numbered else numbered.dropLast(1)
        if (signals && earlier.isNotEmpty()) {
            append("Before a pause in the chat (their times):\n").also { earlier.forEach { append(it).append("\n") } }
            if (nowAt.isNotBlank()) append("Now it is ").append(nowAt).append(".\n")
            append("\n")
        }
        if (before.isNotEmpty()) append("What led to it:\n").also { before.forEach { append(it).append("\n") } }.append("\n")
        append("The user's newest line:\n").append(if (wordless) "(no words: a picture, a voice note or a file)" else numbered.last()).append("\n")
    }

    private val SINCE = Regex("(?i)INTIMATE_SINCE\\s*:\\s*(\\d+|none)")

    /** CHR-41: the line (1..[lineCount]) the intimacy began on, or null — none, unreadable or a line that is not there. */
    fun parseSince(answer: String?, lineCount: Int): Int? =
        SINCE.find(answer.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..lineCount }

    /** The service model's answer read as a moment; anything unreadable is UNKNOWN so the episode can fill in. */
    fun parse(answer: String?): Moment {
        val token = answer.orEmpty().uppercase().trim().split(Regex("[^A-Z]+"))
            .firstOrNull { it == "AROUSED" || it == "HEATED" || it == "NONE" }
        return when (token) {
            "AROUSED" -> Moment.AROUSED
            "HEATED" -> Moment.HEATED
            "NONE" -> Moment.NONE
            else -> Moment.UNKNOWN
        }
    }

    /**
     * When [classified] is UNKNOWN (e.g. classifier timeout), inherits an active heightened moment only when the user's
     * newest turn is a short continuation cue or wordless attachment within [PAUSE_MS], failing safe to [Moment.NONE]
     * on ordinary or topic-shift messages so timeouts never trap a chat in a sticky AROUSED loop.
     */
    fun resolveEpisodeMoment(
        classified: Moment,
        history: List<dev.flak.ai.data.Message>,
        now: Long = System.currentTimeMillis(),
        lastUserText: String = history.lastOrNull { it.role == "user" }?.text.orEmpty(),
    ): Moment {
        if (classified != Moment.UNKNOWN) return classified
        val userTrimmed = lastUserText.trim()
        val isContinuationOrBlank = userTrimmed.isEmpty() || CONTINUATION_CUE.matches(userTrimmed)
        if (!isContinuationOrBlank) return Moment.NONE
        var nextAt = now
        for (i in history.indices.reversed()) {
            val m = history[i]
            if (nextAt - m.created > PAUSE_MS) break
            nextAt = m.created
            if (m.role == "assistant") {
                val recorded = recordedSpeechMoment(m.meta)
                if (recorded == Moment.AROUSED || recorded == Moment.HEATED) return recorded
                if (recorded == Moment.NONE) return Moment.NONE
            }
        }
        return Moment.NONE
    }
}
