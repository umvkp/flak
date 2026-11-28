package dev.flak.ai

import dev.flak.ai.data.ThemeImportResult
import dev.flak.ai.data.ThemeStore
import dev.flak.ai.domain.theme.ThemeFormatException
import dev.flak.ai.domain.theme.ThemePackage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemePackageTest {
    @get:Rule val temp = TemporaryFolder()

    private fun manifest(id: String = "sample.theme", version: String = "1", capabilities: String = "[]") =
        """{"format":"FlaK Theme","schemaVersion":1,"id":"$id","name":"Sample","author":"Tester","version":"$version","themeMode":"dark","capabilities":$capabilities}"""

    private fun archive(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, body) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(body.toByteArray()); zip.closeEntry()
        } }
    }.toByteArray()

    private fun parsed(bytes: ByteArray) = ThemePackage.parse(File.createTempFile("input-", ".flaktheme", temp.root).apply { writeBytes(bytes) }, "input.flaktheme")
    private fun store() = ThemeStore(File(temp.root, "themes"), File(temp.root, "stage"))
    private fun install(store: ThemeStore, bytes: ByteArray, replace: Boolean = false) = store.import(ByteArrayInputStream(bytes), "input.flaktheme", replace)
    private inline fun rejects(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: ThemeFormatException) {} }

    @Test fun minimalThemeAndOptionalFallbacks() {
        val spec = parsed(archive("manifest.json" to manifest()))
        assertEquals("sample.theme", spec.id)
        assertTrue(spec.colors.isEmpty()); assertTrue(spec.icons.isEmpty()); assertNull(spec.motionPreset)
    }

    @Test fun fullTypedTheme() {
        val spec = parsed(archive(
            "manifest.json" to manifest(capabilities = "[\"colors\",\"typography\",\"shapes\",\"metrics\",\"motion\",\"icons\"]"),
            "colors.json" to """{"background":"#101010","surface":"#111111","textPrimary":"#ffffff","primary":"#00bb99"}""",
            "typography.json" to """{"body":{"sizeSp":16,"lineHeightSp":24,"weight":400}}""",
            "shapes.json" to """{"messageBubble":20,"card":18}""",
            "metrics.json" to """{"cardPaddingDp":14}""",
            "motion.json" to """{"preset":"calm"}""",
            "icons/slots.json" to """{"send":"arrowUp","stop":"stopCircle"}""",
            "preview/swatch.json" to """{"primary":"#00bb99"}""",
        ))
        assertEquals("#00BB99", spec.colors["primary"])
        assertEquals(20f, spec.shapes["messageBubble"])
        assertEquals("calm", spec.motionPreset)
        assertEquals("arrowUp", spec.icons["send"])
    }

    @Test fun appWideVisualTokensAreValidatedAndStored() {
        val spec = parsed(archive(
            "manifest.json" to manifest(capabilities = "[\"colors\",\"shapes\",\"metrics\"]"),
            "colors.json" to """{"background":"#101010","surface":"#111111","textPrimary":"#FFFFFF","mediaChrome":"#202830","mediaText":"#FFFFFF","generationBackground":"#101828","generationAccent":"#90C0E0","noticeBackground":"#303134","noticeText":"#FFFFFF"}""",
            "shapes.json" to """{"media":16,"notice":20,"row":14,"compact":11,"thumbnail":10,"panel":19,"micro":5}""",
            "metrics.json" to """{"messagePaddingDp":15,"rowHeightDp":52,"iconSizeDp":24,"elevationDp":4}""",
        ))
        val roundTrip = ThemePackage.readStored(ThemePackage.storedBytes(spec))
        assertEquals("#101828", roundTrip.colors["generationBackground"])
        assertEquals(16f, roundTrip.shapes["media"])
        assertEquals(11f, roundTrip.shapes["compact"])
        assertEquals(10f, roundTrip.shapes["thumbnail"])
        assertEquals(19f, roundTrip.shapes["panel"])
        assertEquals(5f, roundTrip.shapes["micro"])
        assertEquals(24f, roundTrip.metrics["iconSizeDp"])
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"colors\"]"),
            "colors.json" to """{"mediaChrome":"#FFFFFF","mediaText":"#FFFFFF"}""")) }
    }

    @Test fun rejectsMalformedZipAndMissingManifest() {
        rejects { parsed("not a zip".toByteArray()) }
        rejects { parsed(archive("colors.json" to "{}")) }
    }

    @Test fun rejectsMalformedManifestAndUnsupportedSchema() {
        rejects { parsed(archive("manifest.json" to "{")) }
        rejects { parsed(archive("manifest.json" to manifest().replace("\"schemaVersion\":1", "\"schemaVersion\":2"))) }
        rejects { parsed(archive("manifest.json" to manifest(id = "../unsafe"))) }
    }

    @Test fun rejectsZipTraversalAndUnsupportedPayloads() {
        rejects { parsed(archive("manifest.json" to manifest(), "../escape" to "x")) }
        rejects { parsed(archive("/absolute" to "x", "manifest.json" to manifest())) }
        rejects { parsed(archive("manifest.json" to manifest(), "icons/evil.svg" to "<svg/>")) }
        rejects { parsed(archive("manifest.json" to manifest(), "run.js" to "alert(1)")) }
    }

    @Test fun rejectsArchiveAndEntrySizeLimits() {
        rejects { parsed(archive("manifest.json" to manifest(), "colors.json" to "x".repeat(ThemePackage.MAX_ENTRY_BYTES + 1))) }
        rejects { parsed(archive("manifest.json" to manifest(), "colors.json" to "x".repeat(ThemePackage.MAX_PACKAGE_BYTES))) }
    }

    @Test fun rejectsInvalidColorsAndUnsafeContrast() {
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"colors\"]"), "colors.json" to """{"primary":"red"}""")) }
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"colors\"]"), "colors.json" to """{"textPrimary":"#111111","surface":"#111111"}""")) }
    }

    @Test fun rejectsBadTypographyMetricsAndIcons() {
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"typography\"]"), "typography.json" to """{"body":{"sizeSp":80,"lineHeightSp":90,"weight":400}}""")) }
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"metrics\"]"), "metrics.json" to """{"cardPaddingDp":500}""")) }
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"icons\"]"), "icons/slots.json" to """{"evil":"send"}""")) }
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"icons\"]"), "icons/slots.json" to """{"send":"remoteUrl"}""")) }
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"icons\"]"), "icons/slots.json" to """{"stop":"send"}""")) }
    }

    @Test fun capabilitiesMustMatchFiles() {
        rejects { parsed(archive("manifest.json" to manifest(capabilities = "[\"colors\"]"))) }
        rejects { parsed(archive("manifest.json" to manifest(), "colors.json" to "{}")) }
    }

    @Test fun duplicateIdAndSafeUpdate() {
        val store = store()
        val one = archive("manifest.json" to manifest(version = "1"))
        val two = archive("manifest.json" to manifest(version = "2"))
        assertTrue(install(store, one) is ThemeImportResult.Installed)
        assertTrue(install(store, one) is ThemeImportResult.Unchanged)
        assertTrue(install(store, two) is ThemeImportResult.Duplicate)
        assertEquals("1", store.get("sample.theme")?.version)
        assertEquals(true, (install(store, two, replace = true) as ThemeImportResult.Installed).updated)
        assertEquals("2", store.get("sample.theme")?.version)
        assertEquals(1, store.themes.value.size)
    }

    @Test fun failedReplacementKeepsOldInstalledTheme() {
        val store = store()
        install(store, archive("manifest.json" to manifest()))
        rejects { install(store, archive("manifest.json" to manifest(version = "2", capabilities = "[\"metrics\"]"), "metrics.json" to """{"cardPaddingDp":999}"""), replace = true) }
        assertEquals("1", store.get("sample.theme")?.version)
        assertEquals("1", store().get("sample.theme")?.version)
        assertTrue(File(temp.root, "stage").listFiles().orEmpty().isEmpty())
    }

    @Test fun persistentRegistrySurvivesSourceDeletionAndRestart() {
        val file = temp.newFile("source.flaktheme").apply { writeBytes(archive("manifest.json" to manifest())) }
        install(store(), file.inputStream())
        assertTrue(file.delete())
        assertEquals("Sample", store().get("sample.theme")?.name)
    }

    private fun install(store: ThemeStore, source: java.io.InputStream) = store.import(source, "source.flaktheme")

    @Test fun corruptStoredThemeIsExcludedAndDoesNotCrash() {
        install(store(), archive("manifest.json" to manifest()))
        File(temp.root, "themes/sample.theme.json").writeText("broken")
        assertNull(store().get("sample.theme"))
    }

    @Test fun interruptedAtomicUpdateRecoversLastValidTheme() {
        install(store(), archive("manifest.json" to manifest()))
        val base = File(temp.root, "themes/sample.theme.json")
        assertTrue(base.renameTo(File(temp.root, "themes/sample.theme.json.bak")))
        assertEquals("1", store().get("sample.theme")?.version)
    }

    @Test fun deletesOnlyImportedThemes() {
        val store = store()
        install(store, archive("manifest.json" to manifest()))
        assertFalse(store.delete("Default")); assertFalse(store.delete("Mint"))
        assertTrue(store.delete("sample.theme"))
        assertNull(store.get("sample.theme")); assertNull(store().get("sample.theme"))
    }

    @Test fun storedRecordRoundTripsValidatedTokens() {
        val spec = parsed(archive("manifest.json" to manifest(capabilities = "[\"icons\"]"), "icons/slots.json" to """{"send":"arrowUp"}"""))
        val recovered = ThemePackage.readStored(ThemePackage.storedBytes(spec.copy(importedAt = 5L)))
        assertEquals("arrowUp", recovered.icons["send"])
        assertEquals(5L, recovered.importedAt)
    }
}
