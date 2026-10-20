package dev.flak.ai.domain.room

import dev.flak.ai.data.Character
import dev.flak.ai.data.Message
import dev.flak.ai.domain.roomSpeaker
import kotlin.random.Random

/**
 * Who speaks next in a shared chat (ROOM-02, docs/CHARACTER_ROOM_DESIGN.md § 3), decided from the rows alone — no model call:
 * the members the user tags («@Юля @Ксюша») answer first, in that order; a line that names a member («Юль, а ти що
 * скажеш?») gives her the word; otherwise the one silent longest, never the one who just spoke.
 */
object RoomTurns {
    /** A member's reply that is only this: she has nothing to add now, and no line is shown. */
    const val SKIP = "[SKIP]"

    /** Without the user, the room stops after this many members' lines and waits for them. */
    const val MAX_AUTONOMOUS = 12

    /** At most this many members' lines an hour, whatever happens (the user's money). */
    const val MAX_PER_HOUR = 30

    private val word = Regex("[\\p{L}'’ʼ]+")
    private val tag = Regex("@([\\p{L}'’ʼ]+)")

    /**
     * A word that names [member]: her name or a form of it («Ксюш», «Ксюня» for Ксюша, «Юль» for Юля) — the same stem as an
     * address to her ([dev.flak.ai.domain.visual.MediaAuthorization.isAddress]).
     */
    fun names(w: String, member: Character): Boolean {
        val a = w.lowercase()
        return a.length >= 3 && word.findAll(member.name.lowercase()).any { n ->
            n.value.length >= 3 && a.startsWith(n.value.take(minOf(3, n.value.length - 1).coerceAtLeast(2)))
        }
    }

    /** The members [text] tags with «@», in the order it names them, each once. */
    fun tagged(text: String, members: List<Character>): List<String> =
        tag.findAll(text).mapNotNull { m -> members.firstOrNull { names(m.groupValues[1], it) }?.id }.distinct().toList()

    /** The member a line names (not its own speaker), when it names exactly one. */
    fun addressed(text: String, speakerId: String?, members: List<Character>): String? {
        val words = word.findAll(text).map { it.value }.toList()
        return members.filter { it.id != speakerId && words.any { w -> names(w, it) } }.singleOrNull()?.id
    }

    /** Who speaks next after [rows] (oldest first). */
    fun next(members: List<Character>, rows: List<Message>, random: Random = Random.Default): String? {
        if (members.isEmpty()) return null
        val lines = rows.filter { it.role == "user" || it.role == "assistant" && roomSpeaker(it) != null }
        val last = lines.lastOrNull()
        val lastSpeaker = last?.let { roomSpeaker(it)?.first }
        last?.let { addressed(it.text, lastSpeaker, members) }?.let { return it }
        val candidates = members.filter { it.id != lastSpeaker }.ifEmpty { members }
        // The one silent longest; the next in line sometimes, as people do not take turns in order.
        val silence = candidates.sortedBy { m -> lines.indexOfLast { roomSpeaker(it)?.first == m.id } }
        return if (silence.size > 1 && random.nextDouble() < 0.3) silence[1].id else silence.first().id
    }

    /** How long the room waits before a member speaks on her own, ms: longer after a long line, never the same twice. */
    fun pause(pace: String, lastLength: Int, random: Random = Random.Default): Long {
        val base = when (pace) { "SLOW" -> 9_000L; "LIVELY" -> 2_500L; else -> 5_000L }
        val reading = (lastLength.coerceAtMost(600) * 12L)
        return ((base + reading) * (0.6 + random.nextDouble())).toLong()
    }

    /** The member's reply said nothing for the room ([SKIP], or nothing at all). */
    fun skipped(text: String): Boolean = text.isBlank() || text.trim().equals(SKIP, ignoreCase = true) ||
        text.trim().startsWith(SKIP, ignoreCase = true) && text.trim().length <= SKIP.length + 3
}
