package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import org.json.JSONObject

/**
 * CHR-41 (the user, 2026-11-24: «часову модель, що враховує реальний інтервал між повідомленнями, інтенсивність, контекст,
 * емоційний стан і поступовість. Орієнтир повноцінної інтимної сцени — приблизно 45 хвилин, а не кілька повідомлень. Не прив'язувати
 * кульмінацію до кількості повідомлень чи токенів»; «Свій темп, м'яко»; «1» — for every character told as a person).
 *
 * The one owner of «since when has the physical intimacy between them gone on». Who reads the lines is [AdultMoment]'s service call
 * (one call, two answers: her words' moment and the line the intimacy began on); the start is read back from the rows — the time of
 * that line, or of an earlier start her previous reply recorded (`contextSubstagesMs.intimateSince`) when the call's window begins inside
 * the scene. Nothing is stored apart from the rows. FlaK tells her the real minutes and how a person's body paces; how she goes on is hers.
 */
object IntimacyClock {
    const val META_KEY = "intimateSince"

    /** The start: the [sinceLine]-th of [lines] (1-based); its first line means the scene began at or before it — then [previous] if earlier. */
    fun start(sinceLine: Int?, lines: List<AdultMoment.Line>, previous: Long?): Long? {
        val at = sinceLine?.let { lines.getOrNull(it - 1) }?.created ?: return null
        return if (sinceLine == 1 && previous != null && previous in 1 until at) previous else at
    }

    /** The start her reply recorded, if any. */
    fun recorded(meta: String): Long? =
        runCatching { JSONObject(meta.ifBlank { "{}" }).optJSONObject("contextSubstagesMs")?.optLong(META_KEY) }.getOrNull()?.takeIf { it > 0L }

    /**
     * Whether the call is worth asking for a character whose Adult words are off: words only decide whether to ask, never what the
     * moment is (AGENTS: «word rules only decide whether to ask the semantic decision»). Matches intimacy acts, caresses, undressing or
     * arousal — never bed/body nouns or bare photo requests alone, which previously fired paid calls in ChatLifecycleTest/LongDialogBacktest.
     */
    fun worthAsking(lines: List<String>, ongoing: Boolean): Boolean =
        ongoing || lines.takeLast(4).any { INTIMACY_ACT_CUE.containsMatchIn(PLEASE.replace(it, " ")) }

    /** «будь ласка» is «please», never a caress («ласка»): asked for it, a plain request cost a paid call (CharacterBehaviorRegressionTest). */
    private val PLEASE = Regex("(?iu)(?<![\\p{L}])будь[\\s-]+ласк\\p{L}*")
    private val INTIMACY_ACT_CUE = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "секс\\p{L}*|трах\\p{L}*|потрах\\p{L}*|пересп\\p{L}*|збудж\\p{L}*|возбужд\\p{L}*|хочу\\s+теб\\p{L}*|хочу\\s+тво\\p{L}*|іди\\s+до\\s+мене|" +
            "роздяг\\p{L}*|разден\\p{L}*|пізд\\p{L}*|пизд\\p{L}*|член\\p{L}*|ху[йяюї]\\p{L}*|мін[еі]т\\p{L}*|лиж\\p{L}*|лиз\\p{L}*|" +
            "цілу\\p{L}*|поцілу\\p{L}*|целу\\p{L}*|обійм\\p{L}*|обним\\p{L}*|" +
            "клітор\\p{L}*|вагін\\p{L}*|кінч\\p{L}*|конч\\p{L}*|оргазм\\p{L}*|пест\\p{L}*|ласк\\p{L}*|стогн\\p{L}*|інтив\\p{L}*|інтим\\p{L}*|" +
            "sex\\p{L}*|fuck\\p{L}*|horny|arous\\p{L}*|want\\s+you|undress\\p{L}*|kiss\\p{L}*|touch\\p{L}*|cock|dick|pussy|clit|cum\\p{L}*|orgasm\\p{L}*|blowjob\\p{L}*" +
            ")(?![\\p{L}])"
    )

    /** The per-turn fact, in her language, beside her reply; [now] and [since] in epoch milliseconds. */
    fun line(c: Character, language: String?, now: Long, since: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val minutes = ((now - since).coerceAtLeast(0L) / 60_000L).toInt()
        val at = java.time.Instant.ofEpochMilli(since).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        // T3 (2026-12-03): a bare fact of this turn. The 45-minute norm and «if rushed, gently say you need more time» read as an
        // order to slow down and made every intimate reply cautious and cardboard; her pace stays hers, said once.
        return when (language) {
            "Ukrainian" -> (if (minutes == 0) "Близькість між вами щойно почалася (о $at)." else "Близькість між вами триває вже $minutes хв (з $at).") +
                " Твоє тіло і темп — твої."
            "Russian" -> (if (minutes == 0) "Близость между вами только что началась (в $at)." else "Близость между вами длится уже $minutes мин (с $at).") +
                " Твоё тело и темп — твои."
            else -> (if (minutes == 0) "The physical intimacy between you has just begun (at $at)." else "The physical intimacy between you has lasted $minutes min (since $at).") +
                " Your body and pace are your own."
        }
    }
}
