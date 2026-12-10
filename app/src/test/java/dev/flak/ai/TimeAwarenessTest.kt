package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real time in every request, from the device clock (the user, 2026-10-14: characters mixed up morning and evening, went
 * on with a night scene in the day). A character's request carried «Local time» already; what it could not see was when
 * the conversation itself paused: the history has no times, and «Time since the last exchange» was the character's last
 * exchange in any chat. Agents and the main chat had no time at all.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class TimeAwarenessTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler

    private val hour = 3_600_000L
    private val now = System.currentTimeMillis()
    private lateinit var character: Character
    private lateinit var chat: Conversation

    @Before
    fun setUp() = runBlocking {
        hilt.inject()
        character = Character(id = "anyu-time", name = "Character 1")
        characters.save(character)
        chat = Conversation.character(character).also { dao.save(it) }
    }

    private fun say(c: Conversation, role: String, text: String, at: Long) = runBlocking {
        dao.save(Message(conversationId = c.id, role = role, text = text, status = "Completed", created = at))
    }

    private fun assemble(c: Conversation) = runBlocking { assembler.assemble(c.id, ContextAssembler.Options(model = "test", now = now)) }

    private fun notes(c: Conversation) = assemble(c).turns.filter { it.note }.map { it.text }

    /** Night scene, then morning: the pause stands where it happened, with the time of the message after it. */
    @Test fun aLongPauseInsideTheHistoryIsMarkedWhereItHappened() {
        say(chat, "user", "Іди до мене", now - 8 * hour)
        say(chat, "assistant", "Вже йду, тільки халат накину", now - 8 * hour + 60_000)
        say(chat, "user", "Доброго ранку", now - 20 * 60_000)
        say(chat, "assistant", "Ммм, ранок вже", now - 19 * 60_000)
        say(chat, "user", "Як спалося?", now - 60_000)
        val turns = assemble(chat).turns
        val night = turns.indexOfFirst { it.text.contains("халат накину") }
        val morning = turns.indexOfFirst { it.text == "Доброго ранку" }
        val between = turns.subList(night + 1, morning)
        assertEquals("one note between the night and the morning: ${turns.map { it.text.take(40) }}", 1, between.size)
        assertTrue(between.single().note)
        assertTrue(between.single().text, between.single().text.contains("About 8 hours passed"))
        val at = java.time.Instant.ofEpochMilli(now - 20 * 60_000).atZone(java.time.ZoneId.systemDefault())
        assertTrue(between.single().text, between.single().text.contains(at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))))
        assertEquals("a short pause is no note", 1, turns.count { it.note && it.text.contains("passed") })
    }

    /**
     * A chat reopened after days, while the character talked with the user in another chat minutes ago: the pause of THIS
     * chat is told. Before, «Time since the last exchange» read the character's last exchange anywhere (5 min: nothing).
     */
    @Test fun anOldChatReopenedKnowsItsOwnPause() {
        say(chat, "user", "Добраніч", now - 3 * 24 * hour)
        say(chat, "assistant", "Солодких снів", now - 3 * 24 * hour + 60_000)
        runBlocking { characters.save(CharacterState(characterId = character.id, state = "{}", relationship = "{}", visualScene = "{}", lastInteractionAt = now - 5 * 60_000, updated = now - 5 * 60_000)) }
        val other = Conversation.character(character).also { runBlocking { dao.save(it) } }
        say(other, "user", "Привіт", now - 6 * 60_000)
        say(other, "assistant", "Привіт)", now - 5 * 60_000)
        say(chat, "user", "Ти тут?", now - 30_000)
        val note = notes(chat).single { it.contains("passed") }
        assertTrue(note, note.contains("About 3 days passed"))
    }

    /** A pause under the note threshold is said once, in the state, measured in this chat. */
    @Test fun aShortPauseIsSaidOnceForThisChat() {
        say(chat, "user", "Піду в душ", now - 50 * 60_000)
        say(chat, "assistant", "Йди)", now - 49 * 60_000)
        say(chat, "user", "Я все", now - 30_000)
        val assembled = assemble(chat)
        assertTrue(assembled.system, assembled.system.contains("Time since the previous message in this chat: about 49 minutes"))
        assertTrue(assembled.turns.none { it.note && it.text.contains("passed") })
        assertTrue("the device's local time", assembled.system.contains("Local time: "))
    }

    /**
     * CHR-42 (TIME-U2): the reply that ends a pause of hours may touch her own hours in passing, never as a report; the reply after
     * it is not told again, so it is never said every time.
     */
    @Test fun onlyTheReplyAfterAPauseMayTouchHerOwnHours() {
        say(chat, "user", "Йду спати", now - 9 * hour)
        say(chat, "assistant", "Добраніч)", now - 9 * hour + 60_000)
        say(chat, "user", "Привіт", now - 30_000)
        val first = assemble(chat).system
        assertTrue(first, first.contains("This reply ends a pause of hours"))
        assertTrue(first, first.contains("Never an account of the day"))
        say(chat, "assistant", "Привіт, щойно прокинулась", now - 20_000)
        say(chat, "user", "Як спалося?", now - 10_000)
        val next = assemble(chat).system
        assertFalse(next, next.contains("This reply ends a pause of hours"))
    }

    /**
     * CHR-42: the first reply of a new chat is told she is in the middle of her day — the owner's new chat at 16:20 opened with
     * «щойно прокинулася і про тебе думаю».
     */
    @Test fun aNewChatIsToldSheIsInTheMiddleOfHerDay() {
        say(chat, "user", "Привіт", now - 10_000)
        val system = assemble(chat).system
        assertTrue(system, system.contains("This reply opens a new chat"))
        assertTrue(system, system.contains("No stock opener"))
    }

    /**
     * A scene of no known time, stored by an older version (updated 0), is from before the night: the owner's existing chat, updated
     * to 9.5.1, answered «привіт» at 16:20 with «я сплю».
     */
    @Test fun aSceneOfNoKnownTimeIsOlderThanTheNight() {
        val asleep = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "у ліжку", characterActivity = "спить")
        val morning = asleep.forChat(now - 13 * hour, now)
        assertEquals("", morning.characterActivity)
        assertEquals("у ліжку", morning.characterLocation)
        assertTrue(morning.pausedHours > 0)
        assertEquals("no pause: kept", "спить", asleep.forChat(0, now).characterActivity)
        assertTrue("a clear drops it", asleep.sinceClear(now - hour).isEmpty)
    }

    /** Agents and the main chat get the same compact local time, right before the message, never in the stable prefix. */
    @Test fun anAgentAndTheMainChatKnowTheLocalTime() {
        val agent = Agent(id = "time-agent", name = "Марк", instruction = "You are an assistant.").also { runBlocking { dao.save(it) } }
        val agentChat = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        say(agentChat, "user", "Яке сьогодні число?", now - 30_000)
        val main = Conversation().also { runBlocking { dao.save(it) } }
        say(main, "user", "Котра година?", now - 30_000)
        val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", java.util.Locale.ENGLISH))
        for (c in listOf(agentChat, main)) {
            val turns = assemble(c).turns
            val time = turns.single { it.role == "system" && it.text.contains("Local time: ") }
            assertTrue(time.text, time.text.contains(day))
            assertTrue("per turn, not in the cached prefix", time.perTurn)
            assertFalse("the leading prompt has no time", turns.first().takeIf { it.role == "system" && !it.perTurn }?.text.orEmpty().contains("Local time: "))
        }
    }
}
