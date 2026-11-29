package dev.flak.ai

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.agent.AgentReferenceStore
import dev.flak.ai.domain.android.AndroidToolRegistry
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.agents.AgentEditorViewModel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression & characterization tests for R-02 (CancellationException propagation).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CancellationHygieneTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var memoryDao: MemoryDao
    @Inject lateinit var notices: Notices
    @Inject lateinit var deviceTools: AndroidToolRegistry
    @Inject lateinit var agentReferenceDao: AgentReferenceDao
    @Inject lateinit var referenceStore: AgentReferenceStore

    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val posted = CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val viewModels = mutableListOf<ViewModel>()

    private class BlockingCredentials(
        context: Context,
        private val onPut: () -> Unit = {},
    ) : Credentials(context) {
        private val values = ConcurrentHashMap<String, String>()

        override fun put(id: String, secret: String) {
            onPut()
            values[id] = secret
        }

        override fun remove(id: String) {
            values.remove(id)
        }

        override fun get(id: String): String = values[id].orEmpty()
    }

    @Before
    fun setUp() {
        hilt.inject()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        posted.clear()
        noticeScope.launch { notices.events.collect { posted += it.text } }
    }

    @After
    fun tearDown() {
        noticeScope.cancel()
        synchronized(viewModels) {
            viewModels.forEach { it.viewModelScope.cancel() }
            viewModels.clear()
        }
        Dispatchers.resetMain()
    }

    private fun editor(creds: Credentials): AgentEditorViewModel {
        val vm = AgentEditorViewModel(
            app,
            SavedStateHandle(mapOf("id" to "new")),
            dao,
            creds,
            prefs,
            owners,
            memoryDao,
            notices,
            deviceTools,
            agentReferenceDao,
            referenceStore,
        ).also { synchronized(viewModels) { viewModels += it } }
        runBlocking { withTimeout(5_000) { vm.agent.first { it != null } } }
        return vm
    }

    @Test
    fun agentEditorSaveCancellationDoesNotPostErrorNotice() {
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)
        val vm = editor(BlockingCredentials(app) {
            putStarted.countDown()
            releasePut.await(5, TimeUnit.SECONDS)
        })
        var doneCalled = false
        val job = vm.save(
            Agent(id = "cancel-agent", name = "Аналітик", instruction = "Допомагай."),
            headers = """{"X-Test":"1"}""",
        ) { doneCalled = true }

        try {
            assertTrue("save entered credential write on Dispatchers.IO", putStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
        } finally {
            releasePut.countDown()
        }
        runBlocking { withTimeout(5_000) { job.join() } }

        assertTrue(job.isCancelled)
        assertFalse(doneCalled)
        assertTrue("cancellation must not post UI error notice (was: $posted)", posted.isEmpty())
        assertNull(runBlocking { dao.agent("cancel-agent") })
    }

    @Test
    fun agentEditorSaveInvalidInputStillPostsValidationNotice() {
        val vm = editor(credentials)
        var doneCalled = false
        val job = vm.save(
            Agent(id = "blank-name", name = "   ", instruction = "x"),
            headers = null,
        ) { doneCalled = true }
        runBlocking { withTimeout(5_000) { job.join() } }

        assertFalse(job.isCancelled)
        assertFalse(doneCalled)
        assertEquals(listOf(AppLanguageSettings.text(app, R.string.agents_name_required)), posted.toList())
    }
}
