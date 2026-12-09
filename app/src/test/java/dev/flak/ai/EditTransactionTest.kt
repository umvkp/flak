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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CVM-11 (audit 9.5.0): an edit replaces the tail of a chat whole, or not at all. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class EditTransactionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao

    @Before fun setUp() = hilt.inject()

    @Test fun aFailedWriteOfTheEditedLineKeepsTheOldLineAndItsReplies() = runBlocking {
        val chat = Conversation(title = "edit").also { dao.save(it) }
        val line = Message(conversationId = chat.id, role = "user", text = "старий текст", created = 1_000)
        val reply = Message(conversationId = chat.id, role = "assistant", text = "відповідь", created = 2_000)
        dao.save(line); dao.save(reply)
        // A line for a chat that does not exist breaks the foreign key: the write fails after the deletes.
        val broken = line.copy(id = "edited", conversationId = "no-such-chat", text = "новий текст")
        runCatching { dao.replaceTail(listOf(line, reply), line.created, broken) }
        assertEquals(listOf("старий текст", "відповідь"), dao.history(chat.id).map { it.text })
    }

    @Test fun anEditReplacesTheTailWithTheNewLine() = runBlocking {
        val chat = Conversation(title = "edit").also { dao.save(it) }
        val line = Message(conversationId = chat.id, role = "user", text = "старий текст", created = 1_000)
        val reply = Message(conversationId = chat.id, role = "assistant", text = "відповідь", created = 2_000)
        dao.save(line); dao.save(reply)
        dao.replaceTail(listOf(line, reply), line.created, line.copy(id = "edited", text = "новий текст", created = 3_000))
        assertEquals(listOf("новий текст"), dao.history(chat.id).map { it.text })
    }
}
