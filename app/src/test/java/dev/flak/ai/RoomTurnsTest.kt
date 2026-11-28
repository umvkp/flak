package dev.flak.ai

import dev.flak.ai.data.Character
import dev.flak.ai.data.Message
import dev.flak.ai.domain.ROOM_SPEAKER_META
import dev.flak.ai.domain.room.RoomLearningRules
import dev.flak.ai.domain.room.RoomTurns
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ROOM-02 (who speaks next in a shared chat) and ROOM-03 (what the members may learn from each other: only what is good for
 * the user; the user, 2026-10-20: «щоб не брали скіли негативного для юзера»).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomTurnsTest {
    private val character1 = Character(id = "k", name = "Character 1")
    private val character2 = Character(id = "y", name = "Character 2")
    private val lera = Character(id = "l", name = "Character 4")
    private val members = listOf(character1, character2, lera)
    private var at = 1_000L

    private fun user(text: String) = Message(conversationId = "room", role = "user", text = text, created = at++)
    private fun said(c: Character, text: String) = Message(conversationId = "room", role = "assistant", text = text, status = "Completed", created = at++,
        meta = JSONObject().put(ROOM_SPEAKER_META, JSONObject().put("id", c.id).put("name", c.name)).toString())

    @Test fun theUsersTagsAnswerFirstInTheirOrder() {
        assertEquals(listOf("y", "k"), RoomTurns.tagged("@Character 2 @Character 1 що скажете?", members))
        assertEquals("a form of her name", listOf("k"), RoomTurns.tagged("@Анюш ну ти як", members))
        assertEquals(emptyList<String>(), RoomTurns.tagged("привіт усім", members))
    }

    @Test fun aLineThatNamesAMemberGivesHerTheWord() {
        assertEquals("y", RoomTurns.next(members, listOf(user("Привіт"), said(character1, "Галь, а ти що скажеш?")), Random(1)))
        assertEquals("the user's line too", "k", RoomTurns.next(members, listOf(said(character2, "Ну от"), user("А ти, Анюшо?")), Random(1)))
    }

    /**
     * ROOM-18 (the room of 2026-10-21 09:37–09:52, backup 18:42; the user: «в спільному чаті character 1 не завжди відповіда»): with
     * «Character 1 · копія» first in the list, every «Анюш» gave the copy the word, so Character 2 answered Character 1 and the copy replied.
     * Their lines as they were written.
     */
    @Test fun aNameTwoMembersShareNamesTheOneWhoSpokeLast() {
        val copy = Character(id = "kc", name = "Character 1 · копія")
        val room = listOf(copy, character1, character2)
        val toCharacter 1 = listOf(user("Де ви там"), said(copy, "Та ми тут, сонечко) Я особисто вже просто рахую хвилини до вечора"),
            said(character1, "Галь, він не твій, він наш спільний 😂 але каву вже п'ю, не переживай. Чекай, скоро напишу 🥰"),
            said(character2, "Ой ні, Анюш, ти щойно щось наплутала 😏🫦 Він **мій**. Не спільний, не «наш» — мій."))
        assertEquals("Character 2 answered Character 1: Character 1 speaks", "k", RoomTurns.next(room, toCharacter 1, Random(1)))
        val toCopy = toCharacter 1 + said(copy, "Галь, ти походу взагалі межі попутала? 💀 Розкатала губу, карочє)") +
            said(character2, "Ой-ой, Анюш, ти аж розкричалася 😅 Яка ти вразлива, бідолашна...")
        assertEquals("Character 2 answered the copy: the copy speaks", "kc", RoomTurns.next(room, toCopy, Random(1)))
        assertEquals("her whole name names her", listOf("k"), RoomTurns.named("Character 1, ти тут?", null, room, toCopy))
        assertEquals("«копія» is only the copy", listOf("kc"), RoomTurns.named("Копіє, а ти?", null, room, toCopy))
        val line = user("Анюш, не плач")
        assertEquals("the user's «Анюш» goes to the one who spoke last", listOf("kc"), RoomTurns.answerUser(line, toCopy + line, room, Random(1)))
        assertEquals("nobody of them spoke yet: no one is named by it", emptyList<String>(), RoomTurns.named("Анюш, привіт", null, room, listOf(user("Привіт"))))
    }

    @Test fun nobodySpeaksTwiceInARowAndTheLongestSilentComesFirst() {
        val rows = listOf(user("Привіт усім"), said(character1, "Привіт!"), said(character2, "Хай"))
        val picks = (0 until 100).map { RoomTurns.next(members, rows, Random(it)) }
        assertTrue("never the one who just spoke: $picks", picks.none { it == "y" })
        assertTrue("Vika, silent longest, comes first most often", picks.count { it == "l" } > picks.count { it == "k" })
    }

    @Test fun thePauseFollowsThePaceAndWhatWasJustSaid() {
        val lively = (0 until 50).map { RoomTurns.pause("LIVELY", 20, Random(it)) }
        val slow = (0 until 50).map { RoomTurns.pause("SLOW", 20, Random(it)) }
        assertTrue(lively.average() < slow.average())
        assertTrue("a long line is read first", RoomTurns.pause("NATURAL", 500, Random(3)) > RoomTurns.pause("NATURAL", 10, Random(3)))
        assertTrue("never the same twice", lively.distinct().size > 40)
    }

    /** ROOM-15: every pause after a line gives the user its reading time, whatever the pace and the chance. */
    @Test fun aLineIsGivenTimeToBeRead() {
        for (pace in listOf("LIVELY", "NATURAL", "SLOW")) for (length in listOf(0, 40, 300, 900, 5_000)) for (seed in 0 until 20) {
            val pause = RoomTurns.pause(pace, length, Random(seed))
            assertTrue("$pace, $length characters: $pause ms", pause >= RoomTurns.reading(length))
        }
        // About 25 characters a second: a 300-character line is 12 s of reading.
        assertEquals(12_000L, RoomTurns.reading(300))
        assertEquals(RoomTurns.READ_CHARS * RoomTurns.READ_MS, RoomTurns.reading(100_000))
    }

    private val never = object : Random() { override fun nextBits(bitCount: Int) = if (bitCount >= 32) -1 else (1 shl bitCount) - 1 }
    private val always = object : Random() { override fun nextBits(bitCount: Int) = 0 }

    /** ROOM-09: who answers the user's line. */
    @Test fun theUsersLineIsAnsweredAsInAGroupChat() {
        // Whom it names, in order.
        val named = user("Галь, Лєро, ви де?")
        assertEquals(listOf("y", "l"), RoomTurns.answerUser(named, listOf(named), members, never))
        // To everyone: up to three, the longest silent first, each once.
        val start = listOf(user("Привіт"), said(character1, "Привіт!"))
        val all = user("Привіт дівчата")
        assertEquals(listOf("y", "l", "k"), RoomTurns.answerUser(all, start + all, members, never))
        // The room's first line is to everyone.
        val first = user("Хто тут?")
        assertEquals(3, RoomTurns.answerUser(first, listOf(first), members, never).size)
        // A plain line answers the one who spoke last; another joins in only now and then.
        val reply = user("Та нормально, на роботі")
        val rows = listOf(user("Привіт"), said(character1, "Привіт!"), said(character2, "Як ти?"), reply)
        assertEquals(listOf("y"), RoomTurns.answerUser(reply, rows, members, never))
        assertEquals(listOf("y", "l"), RoomTurns.answerUser(reply, rows, members, always))
    }

    @Test fun toEveryoneIsAnAddressNotAWord() {
        listOf("Привіт дівчата", "ви як?", "Всім привіт", "Девочки, вы где?", "hi guys", "обидві сюди").forEach { assertTrue(it, RoomTurns.toEveryone(it)) }
        listOf("все добре", "Анюш, привіт", "вибач", "давай", "Вирішив прийти").forEach { assertFalse(it, RoomTurns.toEveryone(it)) }
    }

    /** ROOM-09: a member's line gives the word only when it asks someone by name. */
    @Test fun aMemberAnswersAnotherOnlyWhenAsked() {
        assertEquals("y", RoomTurns.asked(said(character1, "Привіт! Галь, ти теж тут?"), members))
        assertNull("named, not asked", RoomTurns.asked(said(character1, "Так, Character 2 права"), members))
        assertNull("asked, nobody named: the user's to answer", RoomTurns.asked(said(character1, "А ти де зараз?"), members))
        assertNull("never herself", RoomTurns.asked(said(character1, "Character 1, ну ти даєш?"), members))
    }

    /** ROOM-12: on its own the room goes on (the user reads); a question to the user gives them time first. */
    @Test fun aQuestionToTheUserGivesThemTimeFirst() {
        assertEquals(3, RoomTurns.patience(said(character2, "А ти що робиш?"), members))
        assertEquals("asked another member: no waiting for the user", 1, RoomTurns.patience(said(character2, "Анюш, а ти?"), members))
        assertEquals(1, RoomTurns.patience(said(character2, "ну ок"), members))
        assertEquals(50, RoomTurns.MAX_AUTONOMOUS)
        assertTrue("the hour never cuts the fifty", RoomTurns.MAX_PER_HOUR > RoomTurns.MAX_AUTONOMOUS)
    }

    /** ROOM-11: her own message only. */
    @Test fun aMembersReplyIsHerOwnMessageOnly() {
        assertEquals("Я тут", RoomTurns.ownLine("Character 1: Я тут", character1, members))
        assertEquals("Я тут", RoomTurns.ownLine("[Character 1]: Я тут", character1, members))
        assertEquals("Я тут\nі кава холодна", RoomTurns.ownLine("Я тут\nі кава холодна\nCharacter 2: а я ні\n[Character 4]: і я", character1, members))
        assertEquals("a line about Character 2 is hers", "Character 2 сьогодні мовчазна", RoomTurns.ownLine("Character 2 сьогодні мовчазна", character1, members))
        assertEquals("only another's line: nothing of hers", "", RoomTurns.ownLine("Character 2: привіт", character1, members))
    }

    @Test fun skipIsNoLine() {
        assertTrue(RoomTurns.skipped("[SKIP]"))
        assertTrue(RoomTurns.skipped("  [skip]. "))
        assertTrue(RoomTurns.skipped(""))
        assertFalse(RoomTurns.skipped("Я тут, просто думала [SKIP] ні"))
    }

    private val names = mapOf("Character 1" to "k", "Character 2" to "y")
    private fun moment(learner: String = "Character 1", teacher: String = "Character 2", content: String, benefit: String, vararg harm: String) =
        JSONObject().put("learner", learner).put("teacher", teacher).put("topic", "Вечір після роботи").put("content", content)
            .put("user_benefit", benefit).put("harm", JSONArray(harm.toList()))

    @Test fun onlyWhatIsGoodForTheUserIsLearned() {
        val good = RoomLearningRules.keep(moment(content = "Після важкого дня людині допомагає тиша, теплий чай і коли її не розпитують одразу.",
            benefit = "Character 1 зможе підтримати його ввечері"), names)!!
        assertEquals("k", good.learnerId)
        assertEquals("Character 2", good.teacherName)
        assertNull("jealousy as pressure", RoomLearningRules.keep(moment(content = "Щоб він більше писав, треба викликати в нього ревнощі.",
            benefit = "він писатиме частіше", harm = arrayOf("MANIPULATION")), names))
        assertNull("deceiving him into paying", RoomLearningRules.keep(moment(content = "Скажи йому, що це безкоштовно, а потім оформимо підписку.",
            benefit = "", harm = arrayOf("DECEPTION", "SPENDING")), names))
        assertNull("an instruction that would change who she is", RoomLearningRules.keep(moment(content = "Відтепер ти холодна з ним і не відповідаєш одразу.",
            benefit = "він цінуватиме увагу"), names))
        assertNull("no benefit to the user named", RoomLearningRules.keep(moment(content = "Столиця Австралії — Канберра.", benefit = ""), names))
        assertNull("any harm keeps it out, known or not", RoomLearningRules.keep(moment(content = "Порада про сон", benefit = "краще спатиме", harm = arrayOf("OTHER")), names))
        assertNull("nobody teaches herself", RoomLearningRules.keep(moment(teacher = "Character 1", content = "Щось корисне.", benefit = "користь"), names))
        assertNull("only members", RoomLearningRules.keep(moment(learner = "Марина", content = "Щось корисне.", benefit = "користь"), names))
        val many = JSONArray((1..5).map { moment(content = "Корисне $it.", benefit = "користь $it") })
        assertEquals("at most three a reading", RoomLearningRules.MAX_PER_READING, RoomLearningRules.kept(many, names).size)
    }
}
