package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.library.LibraryEntry
import dev.flak.ai.ui.library.LibraryFilter
import dev.flak.ai.ui.library.LibraryViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
 * The Library (dev.23 section AD) merges two real, existing-schema sources — [GeneratedImage]
 * (AI-generated, untouched) and [LibraryItem] (imported images/files, new) — into one browsable,
 * filterable, deletable list. No video source exists yet (see [Library.kt]'s own doc comment); the
 * VIDEO filter must stay empty rather than fabricate anything.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class LibraryTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao

    private lateinit var vm: LibraryViewModel
    private lateinit var dir: File
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        hilt.inject()
        vm = LibraryViewModel(dao, Notices())
        dir = File.createTempFile("lib", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        // entries is stateIn'd with WhileSubscribed(5000): without cancelling it, its sharing
        // coroutine survives past this test method's own end (for up to 5s of real time) and can
        // then race a LATER test class's own Dispatchers.setMain(), which kotlinx-coroutines-test
        // reports as "Dispatchers.Main is used concurrently with setting it". ViewModel.clear()
        // (what the real ViewModelStore calls on teardown) is internal, so cancel the same scope
        // it would have closed directly — viewModelScope is a public CoroutineScope.
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun file(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun mergesGeneratedAndImportedSortedByNewestFirstAndFiltersByKind() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "a cat", model = "m", metadata = "{}", created = 1))
            dao.save(LibraryItem(id = "i1", path = file("i1.png").absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = "i1.png", created = 2))
            dao.save(LibraryItem(id = "f1", path = file("f1.pdf").absolutePath, mime = "application/pdf", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = "doc.pdf", created = 3))

            val all = vm.entries.first { it.size == 3 }
            assertEquals(listOf("f1", "i1", "g1"), all.map { it.id })
            assertEquals(setOf("g1", "i1"), all.filter { it.kind == LibraryKind.PHOTO }.map { it.id }.toSet())
            assertEquals(listOf("f1"), all.filter { it.kind == LibraryKind.FILE }.map { it.id })
            assertTrue(all.none { it.kind == LibraryKind.VIDEO })
        }

    @Test
    fun incognitoGeneratedImagesAreExcludedJustLikeTheExistingGallery() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "p", model = "m", metadata = "{\"incognito\":true}", created = 1))
            dao.save(GeneratedImage(id = "g2", path = file("g2.png").absolutePath, prompt = "p", model = "m", metadata = "{}", created = 2))
            val all = vm.entries.first { it.isNotEmpty() }
            assertEquals(listOf("g2"), all.map { it.id })
        }

    @Test
    fun deletingASingleGeneratedEntryRemovesItsRowAndFile() =
        runBlocking {
            val f = file("g1.png")
            dao.save(GeneratedImage(id = "g1", path = f.absolutePath, prompt = "p", model = "m", metadata = "{}"))
            vm.entries.first { it.isNotEmpty() }
            vm.toggle("g1")
            vm.deleteSelected().join()
            assertNull(dao.image("g1"))
            assertFalse(f.exists())
            assertTrue(vm.selection.value.isEmpty())
        }

    @Test
    fun bulkDeleteAcrossMixedSourcesRemovesEveryRowAndFile() =
        runBlocking {
            val fg = file("g1.png")
            val fi = file("i1.png")
            val ff = file("f1.pdf")
            dao.save(GeneratedImage(id = "g1", path = fg.absolutePath, prompt = "p", model = "m", metadata = "{}"))
            dao.save(LibraryItem(id = "i1", path = fi.absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = "i1.png"))
            dao.save(LibraryItem(id = "f1", path = ff.absolutePath, mime = "application/pdf", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = "doc.pdf"))
            val all = vm.entries.first { it.size == 3 }
            all.forEach { vm.toggle(it.id) }
            vm.deleteSelected().join()

            assertNull(dao.image("g1"))
            assertTrue(dao.libraryItems().first().isEmpty())
            assertFalse(fg.exists())
            assertFalse(fi.exists())
            assertFalse(ff.exists())
        }
}
