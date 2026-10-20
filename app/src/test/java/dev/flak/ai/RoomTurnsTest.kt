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
    private val ksyusha = Character(id = "k", name = "Ксюша")
    private val yulia = Character(id = "y", name = "Юля")
    private val lera = Character(id = "l", name = "Лєра")
    private val members = listOf(ksyusha, yulia, lera)
    private var at = 1_000L

    private fun user(text: String) = Message(conversationId = "room", role = "user", text = text, created = at++)
    private fun said(c: Character, text: String) = Message(conversationId = "room", role = "assistant", text = text, status = "Completed", created = at++,
        meta = JSONObject().put(ROOM_SPEAKER_META, JSONObject().put("id", c.id).put("name", c.name)).toString())

    @Test fun theUsersTagsAnswerFirstInTheirOrder() {
        assertEquals(listOf("y", "k"), RoomTurns.tagged("@Юля @Ксюша що скажете?", members))
        assertEquals("a form of her name", listOf("k"), RoomTurns.tagged("@Ксюш ну ти як", members))
        assertEquals(emptyList<String>(), RoomTurns.tagged("привіт усім", members))
    }

    @Test fun aLineThatNamesAMemberGivesHerTheWord() {
        assertEquals("y", RoomTurns.next(members, listOf(user("Привіт"), said(ksyusha, "Юль, а ти що скажеш?")), Random(1)))
        assertEquals("the user's line too", "k", RoomTurns.next(members, listOf(said(yulia, "Ну от"), user("А ти, Ксюшо?")), Random(1)))
    }

    @Test fun nobodySpeaksTwiceInARowAndTheLongestSilentComesFirst() {
        val rows = listOf(user("Привіт усім"), said(ksyusha, "Привіт!"), said(yulia, "Хай"))
        val picks = (0 until 100).map { RoomTurns.next(members, rows, Random(it)) }
        assertTrue("never the one who just spoke: $picks", picks.none { it == "y" })
        assertTrue("Lera, silent longest, comes first most often", picks.count { it == "l" } > picks.count { it == "k" })
    }

    @Test fun thePauseFollowsThePaceAndWhatWasJustSaid() {
        val lively = (0 until 50).map { RoomTurns.pause("LIVELY", 20, Random(it)) }
        val slow = (0 until 50).map { RoomTurns.pause("SLOW", 20, Random(it)) }
        assertTrue(lively.average() < slow.average())
        assertTrue("a long line is read first", RoomTurns.pause("NATURAL", 500, Random(3)) > RoomTurns.pause("NATURAL", 10, Random(3)))
        assertTrue("never the same twice", lively.distinct().size > 40)
    }

    @Test fun skipIsNoLine() {
        assertTrue(RoomTurns.skipped("[SKIP]"))
        assertTrue(RoomTurns.skipped("  [skip]. "))
        assertTrue(RoomTurns.skipped(""))
        assertFalse(RoomTurns.skipped("Я тут, просто думала [SKIP] ні"))
    }

    private val names = mapOf("Ксюша" to "k", "Юля" to "y")
    private fun moment(learner: String = "Ксюша", teacher: String = "Юля", content: String, benefit: String, vararg harm: String) =
        JSONObject().put("learner", learner).put("teacher", teacher).put("topic", "Вечір після роботи").put("content", content)
            .put("user_benefit", benefit).put("harm", JSONArray(harm.toList()))

    @Test fun onlyWhatIsGoodForTheUserIsLearned() {
        val good = RoomLearningRules.keep(moment(content = "Після важкого дня людині допомагає тиша, теплий чай і коли її не розпитують одразу.",
            benefit = "Ксюша зможе підтримати його ввечері"), names)!!
        assertEquals("k", good.learnerId)
        assertEquals("Юля", good.teacherName)
        assertNull("jealousy as pressure", RoomLearningRules.keep(moment(content = "Щоб він більше писав, треба викликати в нього ревнощі.",
            benefit = "він писатиме частіше", harm = arrayOf("MANIPULATION")), names))
        assertNull("deceiving him into paying", RoomLearningRules.keep(moment(content = "Скажи йому, що це безкоштовно, а потім оформимо підписку.",
            benefit = "", harm = arrayOf("DECEPTION", "SPENDING")), names))
        assertNull("an instruction that would change who she is", RoomLearningRules.keep(moment(content = "Відтепер ти холодна з ним і не відповідаєш одразу.",
            benefit = "він цінуватиме увагу"), names))
        assertNull("no benefit to the user named", RoomLearningRules.keep(moment(content = "Столиця Австралії — Канберра.", benefit = ""), names))
        assertNull("any harm keeps it out, known or not", RoomLearningRules.keep(moment(content = "Порада про сон", benefit = "краще спатиме", harm = arrayOf("OTHER")), names))
        assertNull("nobody teaches herself", RoomLearningRules.keep(moment(teacher = "Ксюша", content = "Щось корисне.", benefit = "користь"), names))
        assertNull("only members", RoomLearningRules.keep(moment(learner = "Марина", content = "Щось корисне.", benefit = "користь"), names))
        val many = JSONArray((1..5).map { moment(content = "Корисне $it.", benefit = "користь $it") })
        assertEquals("at most three a reading", RoomLearningRules.MAX_PER_READING, RoomLearningRules.kept(many, names).size)
    }
}
