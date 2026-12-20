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
    fun line(
        c: Character,
        language: String?,
        now: Long,
        since: Long,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        phase: dev.flak.ai.domain.character.state.Phase? = null,
    ): String {
        val minutes = ((now - since).coerceAtLeast(0L) / 60_000L).toInt()
        val at = java.time.Instant.ofEpochMilli(since).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        val started = when (language) {
            "Ukrainian" -> if (minutes == 0) "Близькість між вами щойно почалася (о $at)." else "Близькість між вами триває вже $minutes хв (з $at)."
            "Russian" -> if (minutes == 0) "Близость между вами только что началась (в $at)." else "Близость между вами длится уже $minutes мин (с $at)."
            else -> if (minutes == 0) "The physical intimacy between you has just begun (at $at)." else "The physical intimacy between you has lasted $minutes min (since $at)."
        }
        val bodyPace = when {
            phase == dev.flak.ai.domain.character.state.Phase.AFTERGLOW ||
                phase == dev.flak.ai.domain.character.state.Phase.REFRACTORY -> when (language) {
                "Ukrainian" -> " Тіло щойно дійшло розрядки й відпочиває — новий оргазм одразу фізично неможливий. Твоє тіло і темп — твої."
                "Russian" -> " Тело только что дошло до разрядки и отдыхает — новый оргазм сразу физически невозможен. Твоё тело и темп — твои."
                else -> " Your body has just climaxed and needs rest — another orgasm right away is not physically possible. Your body and pace are your own."
            }
            phase == dev.flak.ai.domain.character.state.Phase.PEAK || (phase == null && minutes >= 15) -> when (language) {
                "Ukrainian" -> " Твоє тіло і темп — твої."
                "Russian" -> " Твоё тело и темп — твои."
                else -> " Your body and pace are your own."
            }
            phase == dev.flak.ai.domain.character.state.Phase.PLATEAU -> when (language) {
                "Ukrainian" -> " Збудження вже високе й наростає, але сам пік і оргазм ще не настали — тіло ще не дійшло розрядки. Твоє тіло і темп — твої."
                "Russian" -> " Возбуждение уже высокое и нарастает, но сам пик и оргазм ещё не наступили — тело ещё не дошло до разрядки. Твоё тело и темп — твои."
                else -> " Arousal is high and building, but peak and orgasm have not arrived yet — your body has not reached climax. Your body and pace are your own."
            }
            else -> when (language) {
                "Ukrainian" -> " Зараз ще ранній етап — тіло лише розігрівається й набирає темп; до піку й оргазму ще далеко, розрядка й фініш на такому ранньому етапі фізично неможливі. Твоє тіло і темп — твої."
                "Russian" -> " Сейчас ещё ранний этап — тело только разогревается и набирает темп; до пика и оргазма ещё далеко, разрядка и финиш на таком раннем этапе физически невозможны. Твоё тело и темп — твои."
                else -> " It is still early — your body is only warming up and building pace; peak and orgasm are still far off, and climax this early is not physically possible. Your body and pace are your own."
            }
        }
        return started + bodyPace
    }
}
