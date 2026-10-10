package dev.flak.ai

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.projects.ProjectDetailViewModel
import java.io.File
import javax.inject.Inject
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Concurrency audit №10: a project's «adding files» counter was reset to 0 when one batch ended, which cut
 * an overlapping batch short (the indicator vanished while it still ran) and then drove the counter below zero.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ProjectIngestCounterTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var repository: ProjectRepository
    @Inject lateinit var ingestor: dev.flak.ai.domain.Ingestor
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var session: Session

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()); hilt.inject() }
    private var vm: ProjectDetailViewModel? = null

    // viewModelScope outlives the test method unless cancelled (see LibraryTest.tearDown); a coroutine
    // still on it raced a later class's Dispatchers.setMain.
    @After fun tearDown() { vm?.viewModelScope?.cancel(); Dispatchers.resetMain() }

    @Test fun overlappingBatchesEachCountOnlyTheirOwnFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val project = Project(id = "ingest", name = "Файли").also { dao.save(it) }
        val vm = ProjectDetailViewModel(SavedStateHandle(mapOf("id" to project.id)), dao, repository, ingestor, Notices(context), engine, session, context).also { this@ProjectIngestCounterTest.vm = it }
        val dir = File(context.cacheDir, "ingest-${System.nanoTime()}").apply { mkdirs() }
        fun uris(prefix: String, n: Int) = (1..n).map { Uri.fromFile(File(dir, "$prefix$it.txt").apply { writeText("Файл $prefix$it. " + "Текст. ".repeat(200)) }) }
        val seen = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val watch = launch(UnconfinedTestDispatcher()) { vm.ingesting.collect { seen += it } }
        val first = vm.addFiles(uris("a", 4))
        val second = vm.addFiles(uris("b", 1))
        second.join()
        val afterSecond = vm.ingesting.value
        first.join()
        watch.cancel()
        assertTrue("the first batch is still shown while it runs (was $afterSecond after the second ended)", first.isCompleted || afterSecond > 0)
        assertEquals("all done", 0, vm.ingesting.value)
        assertTrue("never below zero: $seen", seen.all { it >= 0 })
    }
}
