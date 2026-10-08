package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.Credentials
import dev.flak.ai.data.Session
import dev.flak.ai.testing.FakeCredentials
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The selection (current chat, an owner chat still being made, «unavailable») changes as one step
 * and is read as one step. A sender that read the fields one by one could fall between them —
 * no current chat yet and no hold any more — and create a global chat instead of the owner's
 * (`ShellNewChatRaceTest` on a loaded CI runner).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SessionConcurrencyTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var session: Session

    @Before fun setUp() = hilt.inject()

    @Test
    fun aReaderOnAnotherThreadNeverSeesAHalfMadeOwnerChat() {
        repeat(3000) { i ->
            session.open(null)
            val pending = session.beginOwnerChat()
            val owner = Conversation(id = "owner-$i")
            val stop = AtomicBoolean(false)
            val started = CountDownLatch(1)
            val bad = AtomicReference<String?>(null)
            val reader = thread {
                started.countDown()
                while (!stop.get()) {
                    when (val t = session.target()) {
                        is Session.Target.Pending -> Unit
                        is Session.Target.Current -> if (t.id != owner.id) bad.compareAndSet(null, "current ${t.id}")
                        else -> bad.compareAndSet(null, t.toString())
                    }
                }
            }
            started.await()
            session.completeOwnerChat(pending, owner)
            // A few more reads after the switch, then stop.
            repeat(50) { assertEquals(Session.Target.Current(owner.id), session.target()) }
            stop.set(true)
            reader.join()
            assertNull("iteration $i: a reader saw ${bad.get()} between the hold and the owner chat", bad.get())
            assertTrue("the waiting sender gets the owner chat", runBlocking { pending.await() } === owner)
        }
    }

    @Test
    fun anUnavailableOwnerIsSeenAsUnavailableNeverAsNoChat() {
        repeat(3000) { i ->
            session.open(null)
            val pending = session.beginOwnerChat()
            val stop = AtomicBoolean(false)
            val started = CountDownLatch(1)
            val bad = AtomicReference<String?>(null)
            val reader = thread {
                started.countDown()
                while (!stop.get()) {
                    val t = session.target()
                    if (t !is Session.Target.Pending && t != Session.Target.Unavailable) bad.compareAndSet(null, t.toString())
                }
            }
            started.await()
            session.completeOwnerChat(pending, null)
            stop.set(true)
            reader.join()
            assertNull("iteration $i: a reader saw ${bad.get()}", bad.get())
            assertEquals(Session.Target.Unavailable, session.target())
        }
    }

    @Test
    fun openingAnotherChatReleasesAWaitingSenderWithNothing() {
        session.open(null)
        val pending = session.beginOwnerChat()
        session.open("other")
        assertNull("a newer selection wins; the held owner chat is not delivered", runBlocking { pending.await() })
        assertEquals(Session.Target.Current("other"), session.target())
        // A late completion of the replaced hold changes nothing.
        session.completeOwnerChat(pending, Conversation(id = "late"))
        assertEquals(Session.Target.Current("other"), session.target())
    }
}
