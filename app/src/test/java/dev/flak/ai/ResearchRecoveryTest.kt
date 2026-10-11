package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ResearchWorker
import dev.flak.ai.domain.research.ResearchService
import dev.flak.ai.domain.research.ResearchStatus
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import java.util.concurrent.TimeUnit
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
 * A Research row (unlike a chat Message/GenerationJob/AgentRun) had no cold-start reconciliation at
 * all: a process kill that WorkManager could not resume (force-stop, revoked background jobs) left
 * its "active" state (SEARCHING, READING, …) in Room forever, so both the research list and the
 * in-chat research card kept showing it as running with no way to tell it apart from a genuinely
 * still-executing WorkManager job. [ResearchService.reconcileInterrupted] fixes this by checking
 * WorkManager's own truth for each active row on cold start.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ResearchRecoveryTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var research: ResearchService

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before
    fun setUp() {
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first()
        }
    }

    private fun research(state: ResearchStatus): Research =
        Research(question = "Хто винайшов транзистор?", providerId = provider.id, model = model.id, state = state.name, progress = "Шукаю джерела").also { runBlocking { dao.save(it) } }

    @Test
    fun researchLeftActiveByADeadProcessIsPausedNotResurrected() {
        val r = research(ResearchStatus.SEARCHING)
        // No WorkManager work exists for it at all — exactly what a force-stopped process leaves behind.
        runBlocking { research.reconcileInterrupted() }
        val after = runBlocking { dao.research(r.id)!! }
        assertEquals("PAUSED", after.state)
        assertFalse("no longer reads as running", ResearchStatus.of(after.state).active)
        assertTrue("says why, without pretending it resumed itself", after.progress.contains(appText(R.string.research_continue)))
    }

    @Test
    fun researchStillEnqueuedInWorkManagerIsLeftRunning() {
        val r = research(ResearchStatus.READING)
        // A delayed request stays ENQUEUED under Robolectric's synchronous executor instead of running
        // immediately — standing in for WorkManager genuinely having resumed the job already.
        WorkManager.getInstance(ApplicationProvider.getApplicationContext())
            .enqueueUniqueWork(
                "research-${r.id}",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ResearchWorker>().setInputData(workDataOf("id" to r.id)).setInitialDelay(1, TimeUnit.HOURS).build(),
            )
        runBlocking { research.reconcileInterrupted() }
        val after = runBlocking { dao.research(r.id)!! }
        assertEquals("READING", after.state)
        assertTrue(ResearchStatus.of(after.state).active)
    }

    @Test
    fun terminalResearchIsNeverTouched() {
        val r = research(ResearchStatus.COMPLETED)
        runBlocking { research.reconcileInterrupted() }
        assertEquals("COMPLETED", runBlocking { dao.research(r.id)!! }.state)
    }
}
