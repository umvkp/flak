package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.Credentials
import dev.flak.ai.data.Preferences
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Concurrency audit №9: a check still running when the user changed the update source wrote the old
 * source's answer under the new one (setSource was four separate writes, the check wrote after its
 * request without looking), and a cancelled check was saved as its error.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class UpdateCheckRaceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var updates: UpdateChecker
    @Inject lateinit var prefs: Preferences
    private val arrived = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
            MockResponse().setResponseCode(500).setBody("{}")
        }
        updates.githubApi = TestServer.baseUrl()
    }

    @After fun tearDown() = runBlocking { updates.setSource(""); TestServer.reset() }

    @Test fun aCheckForTheOldSourceWritesNothingUnderTheNewOne() = runBlocking {
        updates.setSource("flak-dev/old")
        val check = async(Dispatchers.IO) { updates.check() }
        assertTrue(arrived.await(10, TimeUnit.SECONDS))
        updates.setSource("flak-dev/new")
        release.countDown()
        check.await()
        val s = updates.state()
        assertEquals("flak-dev/new", s.source)
        assertEquals("the new source is not checked yet", 0L, s.checkedAt)
        assertEquals("no error of the old source", "", s.error)
    }

    @Test fun aCancelledCheckIsNotAnError() = runBlocking {
        updates.setSource("flak-dev/old")
        val check = async(Dispatchers.IO) { updates.check() }
        assertTrue(arrived.await(10, TimeUnit.SECONDS))
        check.cancel()
        release.countDown()
        runCatching { check.await() }
        kotlinx.coroutines.delay(200)
        assertEquals("", updates.state().error)
    }
}
