package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.ThemeImportResult
import dev.flak.ai.data.ThemeRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ThemeRepositoryTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val prefs get() = Preferences(context)
    private lateinit var previous: String
    private val id = "test.t${System.nanoTime()}"

    private fun packageBytes(): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"format":"FlaK Theme","schemaVersion":1,"id":"$id","name":"Persistence","version":"1","themeMode":"dark","capabilities":[]}""".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    @Before fun before() = runBlocking { previous = prefs.values.first()["palette"] ?: "Default" }
    @After fun after() { runBlocking {
        prefs.set("palette", previous)
        ThemeRepository(context, prefs).delete(id)
        File(context.filesDir, "themes-v1/$id.json").delete()
    } }

    @Test fun selectedImportedThemeSurvivesRepositoryRestartWithoutSourceFile() = runBlocking {
        val source = File.createTempFile("theme-source", ".flaktheme", context.cacheDir).apply { writeBytes(packageBytes()) }
        val repo = ThemeRepository(context, prefs)
        assertTrue(repo.import(source.inputStream(), source.name) is ThemeImportResult.Installed)
        assertTrue(source.delete())
        assertTrue(repo.select(id))
        assertEquals(id, prefs.values.first()["palette"])
        val restarted = ThemeRepository(context, prefs)
        assertEquals("Persistence", restarted.get(id)?.name)
        assertEquals(id, restarted.recoverSelection(prefs.values.first()["palette"]!!))
        assertEquals(id, prefs.values.first()["palette"])
    }

    @Test fun missingSelectedThemeRecoversToDefaultAndMintRemainsAvailable() = runBlocking {
        val repo = ThemeRepository(context, prefs)
        prefs.set("palette", "missing.theme")
        assertEquals("Default", repo.recoverSelection(prefs.values.first()["palette"]!!))
        assertEquals("Default", prefs.values.first()["palette"])
        assertTrue(repo.available("Mint"))
        assertTrue(repo.select("Mint"))
        assertEquals("Mint", prefs.values.first()["palette"])
    }

    /** «Flak G» (Graphite) was removed on 2026-10-25 (the user: «видали тему графіт взагалі»): a phone that had it opens on Default. */
    @Test fun theRemovedGraphiteThemeRecoversToDefault() = runBlocking {
        val repo = ThemeRepository(context, prefs)
        prefs.set("palette", "Graphite")
        assertFalse(dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin("Graphite"))
        assertFalse(repo.select("Graphite"))
        assertEquals("Default", repo.recoverSelection(prefs.values.first()["palette"]!!))
        assertEquals("Default", prefs.values.first()["palette"])
    }

    @Test fun corruptInstalledThemeRecoversToDefault() = runBlocking {
        val repo = ThemeRepository(context, prefs)
        repo.import(ByteArrayInputStream(packageBytes()), "sample.flaktheme")
        repo.select(id)
        File(context.filesDir, "themes-v1/$id.json").writeText("broken")
        val restarted = ThemeRepository(context, prefs)
        assertNull(restarted.get(id))
        assertEquals("Default", restarted.recoverSelection(prefs.values.first()["palette"]!!))
    }

    @Test fun deletingActiveThemeChangesSelectionBeforeRemovingRecord() = runBlocking {
        val repo = ThemeRepository(context, prefs)
        repo.import(ByteArrayInputStream(packageBytes()), "sample.flaktheme")
        repo.select(id)
        assertTrue(repo.delete(id))
        assertEquals("Default", prefs.values.first()["palette"])
        assertNull(ThemeRepository(context, prefs).get(id))
        assertFalse(repo.delete("Default"))
        assertFalse(repo.delete("Mint"))
    }

    @Test fun concurrentSelectAndDeleteCannotLeaveDanglingSelection() = runBlocking {
        val repo = ThemeRepository(context, prefs)
        repo.import(ByteArrayInputStream(packageBytes()), "sample.flaktheme")
        repo.select(id)
        coroutineScope {
            val selecting = launch(Dispatchers.Default) { repeat(20) { repo.select(id) } }
            val deleting = launch(Dispatchers.Default) { repo.delete(id) }
            selecting.join(); deleting.join()
        }
        assertNull(repo.get(id))
        assertEquals("Default", prefs.values.first()["palette"])
    }
}
