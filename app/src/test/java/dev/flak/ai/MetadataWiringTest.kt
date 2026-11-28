package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.privacy.ExportGate
import dev.flak.ai.domain.privacy.MetadataNotRemoved
import dev.flak.ai.domain.privacy.MetadataPolicy
import dev.flak.ai.domain.privacy.MetadataSanitizer
import dev.flak.ai.network.ImageInput
import dev.flak.ai.network.VideoInput
import dev.flak.ai.ui.components.MetadataExportHost
import dev.flak.ai.ui.settings.MetadataGroup
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * «Метадані файлів» in the app: a photo or a video goes to a model without its metadata, a file leaves FlaK (share, «Зберегти
 * як…») as a cleaned copy, a file that cannot be cleaned is never sent on its own, and the switches decide each channel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h2400dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MetadataWiringTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun fixture(name: String, dir: File = context.filesDir): File =
        File(dir, name).apply { parentFile!!.mkdirs(); writeBytes(this@MetadataWiringTest.javaClass.getResourceAsStream("/fixtures/metadata/$name")!!.readBytes()) }

    private fun decoded(url: String) = android.util.Base64.decode(url.substringAfter(','), android.util.Base64.DEFAULT)

    @Before @After fun defaults() = MetadataPolicy.apply(emptyMap())

    @Test fun aPhotoGoesToTheModelWithoutItsMetadataAndAsItIsWhenTheUserTurnedCleaningOff() {
        val photo = fixture("photo_gps.jpg")
        val sent = decoded(ImageInput.dataUrl(photo.absolutePath))
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("Pixel 10"))
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("GPS"))
        assertEquals(240, android.graphics.BitmapFactory.decodeByteArray(sent, 0, sent.size).height)
        // The orientation the camera wrote stays (6: turned 90°).
        val exif = androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(sent))
        assertEquals(90, exif.rotationDegrees)
        MetadataPolicy.apply(mapOf(MetadataPolicy.PHOTOS to "false"))
        assertArrayEquals(photo.readBytes(), decoded(ImageInput.dataUrl(photo.absolutePath)))
        MetadataPolicy.apply(mapOf(MetadataPolicy.AUTO to "false"))
        assertArrayEquals(photo.readBytes(), decoded(ImageInput.dataUrl(photo.absolutePath)))
    }

    @Test fun aVideoGoesCleanAndOneThatCannotBeCleanedIsNotSent() {
        val video = fixture("video_apple.mov")
        val sent = decoded(VideoInput.dataUrl("video/quicktime", video))
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("Ivan Petrenko"))
        assertEquals(video.length().toInt(), sent.size)
        val avi = File(context.filesDir, "clip.avi").apply { writeBytes("RIFF\u0000\u0000\u0000\u0000AVI LIST".toByteArray(Charsets.ISO_8859_1) + ByteArray(64)) }
        val e = try { VideoInput.dataUrl("video/mp4", avi); null } catch (t: MetadataNotRemoved) { t }
        assertEquals(MetadataNotRemoved.Reason.UNSUPPORTED, e!!.reason)
        val n = e.normalized("OpenRouter")
        assertEquals(ErrorKind.MetadataNotRemoved, n.kind)
        assertEquals(FailureCategory.METADATA_NOT_REMOVED, FailurePresenter.category(n))
        assertEquals(FailureSource.LOCAL, FailurePresenter.source(n))
        MetadataPolicy.apply(mapOf(MetadataPolicy.VIDEOS to "false"))
        assertArrayEquals(video.readBytes(), decoded(VideoInput.dataUrl("video/quicktime", video)))
    }

    @Test fun aSharedFileLeavesAsACleanedCopyAndFlaksOwnFileStaysAsItWas() = runBlocking {
        val doc = fixture("doc_meta.docx")
        val before = doc.readBytes()
        val out = ExportGate.prepare(context, doc)!!
        assertNotEquals(doc.absolutePath, out.absolutePath)
        assertTrue(out.absolutePath.startsWith(File(context.cacheDir, "exports/clean").absolutePath))
        assertEquals("doc_meta.docx", out.name)
        assertArrayEquals(before, doc.readBytes())
        val core = java.util.zip.ZipFile(out).use { z -> z.getInputStream(z.getEntry("docProps/core.xml")).readBytes().toString(Charsets.UTF_8) }
        assertFalse(core.contains("Ivan"))
        // Text is not cleaned and not copied.
        val notes = File(context.filesDir, "notes.md").apply { writeText("# notes") }
        assertEquals(notes, ExportGate.prepare(context, notes))
        // «Очищати експортовані файли» off: the file itself.
        MetadataPolicy.apply(mapOf(MetadataPolicy.EXPORTED to "false"))
        assertEquals(doc, ExportGate.prepare(context, doc))
    }

    @Test fun aFileThatCannotBeCleanedIsSharedOnlyWhenTheUserSaysSo() {
        val avi = File(context.filesDir, "clip.avi").apply { writeBytes("RIFF\u0000\u0000\u0000\u0000AVI LIST".toByteArray(Charsets.ISO_8859_1) + ByteArray(64)) }
        compose.setContent { FlakTheme { Surface { MetadataExportHost() } } }
        runBlocking {
            val declined = async { ExportGate.prepare(context, avi) }
            withTimeout(5_000) { while (ExportGate.asks.value == null) kotlinx.coroutines.delay(10) }
            compose.waitForIdle()
            compose.onNodeWithTag("metadata-export-dialog").assertIsDisplayed()
            compose.onNodeWithText("clip.avi", substring = true).assertIsDisplayed()
            compose.onRoot().captureRoboImage("build/screens/metadata_export_dialog.png")
            compose.onNodeWithText("Не ділитися").performClick()
            assertNull(withTimeout(5_000) { declined.await() })
            val shared = async { ExportGate.prepare(context, avi) }
            withTimeout(5_000) { while (ExportGate.asks.value == null) kotlinx.coroutines.delay(10) }
            compose.waitForIdle()
            compose.onNodeWithTag("metadata-share-original").performClick()
            assertEquals(avi, withTimeout(5_000) { shared.await() })
        }
    }

    @Test fun theSettingsGroupHoldsEverySwitchAndTheLatestCleanings() {
        MetadataSanitizer.cleanBytes(javaClass.getResourceAsStream("/fixtures/metadata/photo_gps.jpg")!!.readBytes(), "photo_gps.jpg")
        val settings = mutableStateMapOf<String, String>()
        compose.setContent {
            FlakTheme { Surface { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { MetadataGroup(settings) { k, v -> settings[k] = v } } } }
        }
        for (title in listOf("Автоматично очищати", "Очищати фотографії", "Очищати відео", "Очищати документи", "Очищати експортовані файли", "Показувати результат очищення"))
            compose.onNodeWithText(title).assertIsDisplayed()
        compose.onAllNodesWithText("photo_gps.jpg · JPEG").onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Геолокація", substring = true).onFirst().assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/screens/metadata_settings.png")
        compose.onNodeWithTag("meta-auto").assertIsOn().performClick()
        compose.waitForIdle()
        assertEquals("false", settings[MetadataPolicy.AUTO])
        compose.onNodeWithTag("meta-auto").assertIsOff()
    }

    @Test fun aSignedDocumentIsNeverChanged() {
        val docx = javaClass.getResourceAsStream("/fixtures/metadata/doc_meta.docx")!!.readBytes()
        val signed = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.ZipOutputStream(o).use { z ->
                java.util.zip.ZipInputStream(docx.inputStream()).use { i -> while (true) { val e = i.nextEntry ?: break; z.putNextEntry(java.util.zip.ZipEntry(e.name)); z.write(i.readBytes()); z.closeEntry() } }
                z.putNextEntry(java.util.zip.ZipEntry("_xmlsignatures/sig1.xml")); z.write("<Signature/>".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        try { MetadataSanitizer.cleanBytes(signed, "signed.docx"); fail() } catch (e: MetadataNotRemoved) { assertEquals(MetadataNotRemoved.Reason.SIGNED, e.reason) }
    }
}
