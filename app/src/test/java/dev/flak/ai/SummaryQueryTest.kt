package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SummaryQueryTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao

    @Test fun cursorReadsOnlyNewEligibleTurnsAfterClear() = runBlocking {
        hilt.inject()
        val chat = Conversation(id = "summary-query")
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "old, before clear", created = 1))
        dao.save(Message(conversationId = chat.id, role = Message.CONTEXT_RESET, created = 2))
        (3..8).forEach { n -> dao.save(Message(conversationId = chat.id, role = if (n % 2 == 0) "assistant" else "user", text = "turn $n", created = n.toLong())) }
        dao.save(Message(conversationId = chat.id, role = "tool", text = "tool detail", created = 9))
        val window = dao.summaryWindow(chat.id, 3)
        assertEquals(listOf("turn 8", "turn 7", "turn 6"), window.map { it.message.text })
        val cutoff = window.last().seq
        assertEquals(listOf("turn 3", "turn 4", "turn 5", "turn 6"), dao.summaryDelta(chat.id, 0, cutoff, 40).map { it.message.text })
        assertEquals(listOf("turn 5", "turn 6"), dao.summaryDelta(chat.id, dao.summaryDelta(chat.id, 0, cutoff, 2).last().seq, cutoff, 40).map { it.message.text })
    }
}
