package dev.flak.ai.domain.room

import dev.flak.ai.data.Character
import dev.flak.ai.data.Message
import dev.flak.ai.domain.roomSpeaker
import kotlin.random.Random

/**
 * Who speaks next in a shared chat (ROOM-02, ROOM-09; docs/CHARACTER_ROOM_DESIGN.md § 3), decided from the rows alone — no
 * model call. A group chat of people: whoever the user names answers; a line to everyone gets a few answers; any other line of
 * the user is answered by the one they reply to, and sometimes another joins in. Members answer one another only when asked;
 * on its own the room goes on a little, with pauses, then waits. Every member sees what the others said (ROOM-08).
 */
object RoomTurns {
    /** A member's reply that is only this: she has nothing to add now, and no line is shown. */
    const val SKIP = "[SKIP]"

    /**
     * When the room talks on its own: at most this many members' lines after the user's last line (the answers included). The
     * user: «якщо я не пишу це не значить що я не читаю нехай переписуються між собою … до 50 повідомлень без мене» (2026-10-20);
     * «Зупинити чат» stops them at any time.
     */
    const val MAX_AUTONOMOUS = 50

    /** When it does not: members still answer the user and one another when asked, at most this many lines after the user's. */
    const val MAX_ANSWERS = 5

    /** A line to everyone gets at most this many answers, as in a group chat (not one from each of ten). */
    const val MAX_GROUP_ANSWERS = 3

    /** At most this many members' lines an hour, whatever happens (the user's money); above [MAX_AUTONOMOUS], never cutting it. */
    const val MAX_PER_HOUR = 120

    /** How often a second member joins in on the user's line meant for one. */
    const val JOIN_IN = 0.4

    private val word = Regex("[\\p{L}'’ʼ]+")
    private val tag = Regex("@([\\p{L}'’ʼ]+)")

    /** Words that speak to everyone: «дівчата», «ви», «всім», "guys". Not «все» (uk «все добре» is no address). */
    private val everyone = Regex(
        "(?iu)(?<![\\p{L}])(дівчат\\p{L}*|дівчатк\\p{L}*|хлопц\\p{L}*|хлопці|всі|усі|всім|усім|всіх|усіх|народ|друзі|друзяк\\p{L}*|ви|вас|вам|вами|" +
            "обидв\\p{L}*|обоє|обох|девочк\\p{L}*|девчонк\\p{L}*|девчат\\p{L}*|ребят\\p{L}*|всем|всех|вы|оба|обе|guys|everyone|everybody|y'?all|girls|both)(?![\\p{L}])",
    )

    /**
     * A word that names [member]: her name or a form of it («Анюш», «Анюня» for Character 1, «Галь» for Character 2) — the same stem as an
     * address to her ([dev.flak.ai.domain.visual.MediaAuthorization.isAddress]).
     */
    fun names(w: String, member: Character): Boolean {
        val a = w.lowercase()
        return a.length >= 3 && word.findAll(member.name.lowercase()).any { n ->
            val len = n.value.length
            when {
                len >= 4 -> a.startsWith(n.value.take(minOf(3, len - 1).coerceAtLeast(3)))
                len == 3 -> a.length <= 4 && a.startsWith(n.value.take(2))
                else -> false
            }
        }
    }

    /**
     * The member a word names among [candidates] (ROOM-18). One whose whole name it is, or the only one it fits. A word that fits
     * several — «Анюш» in a room with «Character 1» and «Character 1 · копія» — names the one of them who spoke last in [lines]: she is the one
     * answered. It named the first of the list: Character 2 answered Character 1 and the copy took the word every time, so Character 1 spoke 5
     * lines of 32 (Pixel 10, 7.0.2, the room of 2026-10-21 09:37–09:52; the user: «в спільному чаті character 1 не завжди відповіда»).
     * None of them spoke yet: the word names none of them.
     */
    private fun one(w: String, candidates: List<Character>, lines: List<Message>): String? {
        val fits = candidates.filter { names(w, it) }
        if (fits.size <= 1) return fits.singleOrNull()?.id
        fits.singleOrNull { it.name.trim().equals(w, ignoreCase = true) }?.let { return it.id }
        return lines.lastOrNull { l -> fits.any { it.id == roomSpeaker(l)?.first } }?.let { roomSpeaker(it)?.first }
    }

    /**
     * BACKLOG (names of several words or with digits): «Character 2», «Anna Maria», «Bot1». A word alone stopped at the space or the
     * digit, so «@Character 2» named whoever's name starts with «Character», and «Character 1» never matched itself. Such a name is found
     * whole first, the longest first («Character 1 · копія» before «Character 1»); its span is then out of the word-by-word reading.
     */
    private fun whole(text: String, members: List<Character>): List<Triple<IntRange, String, Boolean>> {
        val found = mutableListOf<Triple<IntRange, String, Boolean>>()
        members.filter { m -> m.name.trim().let { it.length >= 2 && (it.any(Char::isWhitespace) || it.any(Char::isDigit)) } }
            .sortedByDescending { it.name.trim().length }
            .forEach { m ->
                Regex("(?iu)(?<![\\p{L}\\p{N}])" + Regex.escape(m.name.trim()) + "(?![\\p{L}\\p{N}])").findAll(text).forEach { hit ->
                    if (found.none { it.first.first <= hit.range.last && hit.range.first <= it.first.last })
                        found += Triple(hit.range, m.id, hit.range.first > 0 && text[hit.range.first - 1] == '@')
                }
            }
        return found.sortedBy { it.first.first }
    }

    /** [text] with the [spans] blanked, so a word inside a whole name is not read again. */
    private fun masked(text: String, spans: List<IntRange>): String =
        if (spans.isEmpty()) text else buildString { text.forEachIndexed { i, c -> append(if (spans.any { i in it }) ' ' else c) } }

    /** The members [text] tags with «@», in the order it names them, each once. */
    fun tagged(text: String, members: List<Character>, lines: List<Message> = emptyList()): List<String> {
        val wholes = whole(text, members)
        val rest = masked(text, wholes.map { it.first })
        val byTag = tag.findAll(rest).mapNotNull { m -> one(m.groupValues[1], members, lines)?.let { m.range.first to it } }
        return (wholes.filter { it.third }.map { it.first.first to it.second } + byTag).sortedBy { it.first }.map { it.second }.distinct()
    }

    /** The members a line tags or names, tags first, in the order it names them, never its own speaker. */
    fun named(text: String, speakerId: String?, members: List<Character>, lines: List<Message> = emptyList()): List<String> {
        val others = members.filter { it.id != speakerId }
        val wholes = whole(text, others)
        val rest = masked(text, wholes.map { it.first })
        val byName = (wholes.filterNot { it.third }.map { it.first.first to it.second } +
            word.findAll(rest).mapNotNull { w -> one(w.value, others, lines)?.let { w.range.first to it } }).sortedBy { it.first }.map { it.second }
        return (tagged(text, members, lines) + byName).filter { it != speakerId }.distinct()
    }

    /** The member a line names (not its own speaker), when it names exactly one. */
    fun addressed(text: String, speakerId: String?, members: List<Character>, lines: List<Message> = emptyList()): String? =
        named(text, speakerId, members, lines).singleOrNull()

    /** The line speaks to everyone in the room («Привіт дівчата», «ви як?»). */
    fun toEveryone(text: String): Boolean = everyone.containsMatchIn(text)

    /** The room's lines, oldest first: the user's and the members' (an agent named with «@» is no member). */
    fun lines(rows: List<Message>): List<Message> = rows.filter { it.role == "user" || it.role == "assistant" && roomSpeaker(it) != null }

    /** Members ordered by how long they have been silent, longest first. */
    private fun bySilence(members: List<Character>, lines: List<Message>): List<String> =
        members.sortedBy { m -> lines.indexOfLast { roomSpeaker(it)?.first == m.id } }.map { it.id }

    /**
     * Who answers the user's [line] (the newest of [rows]), in order. Whom it names; to everyone (or the room's first line) —
     * up to [MAX_GROUP_ANSWERS], the longest silent first; otherwise the member the user answers (the last who spoke before
     * them), and another joins in now and then ([JOIN_IN]). Each sees the answers before hers and may say [SKIP].
     */
    fun answerUser(line: Message, rows: List<Message>, members: List<Character>, random: Random = Random.Default): List<String> {
        val all = lines(rows)
        named(line.text, null, members, all).takeIf { it.isNotEmpty() }?.let { return it }
        val before = all.takeWhile { it.id != line.id }
        val silence = bySilence(members, all)
        if (toEveryone(line.text) || before.none { roomSpeaker(it) != null }) return silence.take(MAX_GROUP_ANSWERS)
        val answered = before.lastOrNull { roomSpeaker(it) != null }?.let { roomSpeaker(it)?.first }?.takeIf { id -> members.any { it.id == id } }
        val first = answered ?: silence.first()
        val second = silence.firstOrNull { it != first }?.takeIf { random.nextDouble() < JOIN_IN }
        return listOfNotNull(first, second)
    }

    /** A member's line gives the word to another only when it asks her: names her and asks («Галь, ти теж тут?»). */
    fun asked(line: Message, members: List<Character>, rows: List<Message> = emptyList()): String? =
        if (!line.text.contains('?')) null else named(line.text, roomSpeaker(line)?.first, members, lines(rows)).firstOrNull()

    /**
     * On its own the room goes on: the user reads even when they do not write. A question to the user (no member named in it)
     * gives them time to answer first — this many ordinary pauses — and then the others go on.
     */
    fun patience(line: Message, members: List<Character>, rows: List<Message> = emptyList()): Int =
        if (line.text.contains('?') && named(line.text, roomSpeaker(line)?.first, members, lines(rows)).isEmpty()) 3 else 1

    /**
     * Who speaks next on her own: never the one who just spoke — nobody else left (the others said [SKIP]) is null, the room
     * waits; picking her again looped without a pause. The one silent longest, the next in line sometimes.
     */
    fun next(members: List<Character>, rows: List<Message>, random: Random = Random.Default): String? {
        val all = lines(rows)
        val last = all.lastOrNull()
        val lastSpeaker = last?.let { roomSpeaker(it)?.first }
        last?.let { addressed(it.text, lastSpeaker, members, all) }?.let { return it }
        val candidates = members.filter { it.id != lastSpeaker }
        if (candidates.isEmpty()) return null
        val silence = bySilence(candidates, all)
        return if (silence.size > 1 && random.nextDouble() < 0.3) silence[1] else silence.first()
    }

    /** Reading speed the room allows for a line, ms a character (about 25 characters a second). */
    const val READ_MS = 40L

    /** A line longer than this is given this much reading time. */
    const val READ_CHARS = 1_200

    /** How long the user needs to read a line of [length] characters, ms (ROOM-15). */
    fun reading(length: Int): Long = length.coerceIn(0, READ_CHARS) * READ_MS

    /**
     * How long the room waits before a member speaks after a line, ms (ROOM-15): the pace's own pause, never the same twice,
     * and then the time to read that line. Before, a line got 12 ms a character of the pause's random share, and a second
     * answer to the same line came a third of a short pause after the first, whatever its length (the user, 2026-10-21:
     * «зроби таймаут між повідомленнями персонажів трошки довший бо не встигаєш читати»).
     */
    fun pause(pace: String, lastLength: Int, random: Random = Random.Default): Long {
        val base = when (pace) { "SLOW" -> 9_000L; "LIVELY" -> 2_500L; else -> 5_000L }
        return (base * (0.6 + random.nextDouble())).toLong() + reading(lastLength)
    }

    /** The member's reply said nothing for the room ([SKIP], or nothing at all). */
    fun skipped(text: String): Boolean = text.isBlank() || text.trim().equals(SKIP, ignoreCase = true) ||
        text.trim().startsWith(SKIP, ignoreCase = true) && text.trim().length <= SKIP.length + 3

    /**
     * Her own message only (ROOM-11): a label with her name before it («Character 1: …», «[Character 1]: …») is the transcript's format,
     * not her words; from a line that starts with another member's label («Character 2: …») on, she was writing someone else's
     * message. Nothing else of the reply is touched.
     */
    fun ownLine(text: String, self: Character, members: List<Character>): String {
        fun label(name: String) = Regex("^\\s*\\[?\\s*" + Regex.escape(name) + "\\s*]?\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
        val own = label(self.name).replace(text.trimStart(), "")
        val others = members.filter { it.id != self.id }.map { label(it.name) }
        val kept = own.lines().takeWhile { l -> others.none { it.containsMatchIn(l) } }
        return kept.joinToString("\n").trimEnd()
    }
}
