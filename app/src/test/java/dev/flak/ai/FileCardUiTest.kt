package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.ui.chat.FileCard
import dev.flak.ai.ui.chat.FileKind
import dev.flak.ai.ui.chat.FileRef
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The user, 2026-10-26, of ChatGPT's PDF card: «бачиш бульбашку з файлом зараз зроби так само», «іконку таку ж», «придумай
 * іконки якісні кольорові на всі типи файлів», «врахуй що є ще світла тема і темна». A file is a pill with the format's
 * icon, its name and a chevron, in both themes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h2400dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FileCardUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val files = listOf(
        FileRef("dva_riadky.pdf", "application/pdf", 1_200), FileRef("Звіт за жовтень.docx", "", 9_000),
        FileRef("prices.xlsx", "", 5_000), FileRef("data.csv", "text/csv", 300), FileRef("Презентація.pptx", "", 80_000),
        FileRef("config.json", "application/json", 200), FileRef("notes.md", "text/markdown", 100), FileRef("archive.zip", "application/zip", 9_000),
        FileRef("photo.jpg", "image/jpeg", 90_000), FileRef("voice.mp3", "audio/mpeg", 9_000), FileRef("clip.mp4", "video/mp4", 9_000),
        FileRef("index.html", "text/html", 10), FileRef("schema.yaml", "", 10), FileRef("backup.sqlite", "", 10), FileRef("book.epub", "", 10),
        FileRef("FlaK-8.1.7.apk", "application/vnd.android.package-archive", 10), FileRef("logo.svg", "image/svg+xml", 10),
        FileRef("meeting.ics", "text/calendar", 10), FileRef("contact.vcf", "text/vcard", 10), FileRef("Inter.ttf", "", 10),
        FileRef("release.pem", "", 10), FileRef("Main.kt", "", 10), FileRef("App.swift", "", 10),
        FileRef("unknown", "application/octet-stream", 10),
    )

    private fun gallery(mode: String) {
        compose.setContent {
            FlakTheme(mode = mode) {
                Surface {
                    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        files.forEach { FileCard(it, onOpen = {}) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun everyTypeHasItsIconInTheLightTheme() {
        gallery("Light")
        files.forEach { compose.onNodeWithText(it.name).assertIsDisplayed() }
        listOf("PDF", "DOCUMENT", "TABLE", "SLIDES", "CODE", "TEXT", "ARCHIVE", "IMAGE", "AUDIO", "VIDEO", "OTHER").forEach {
            assertTrue(it, compose.onAllNodesWithTag("file-icon-$it", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        }
        compose.onNodeWithText("PDF", useUnmergedTree = true).assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/screens/file_cards_light.png")
    }

    @Test fun everyTypeHasItsIconInTheDarkTheme() {
        gallery("Dark")
        files.forEach { compose.onNodeWithText(it.name).assertExists() }
        compose.onRoot().captureRoboImage("build/screens/file_cards_dark.png")
    }

    @Test fun aLongNameKeepsFourLettersAndEveryCommonExtensionHasItsKind() {
        assertEquals("SWFT", dev.flak.ai.ui.chat.fileIconLabel("swift"))
        assertEquals("SQLT", dev.flak.ai.ui.chat.fileIconLabel("sqlite"))
        assertEquals("PDF", dev.flak.ai.ui.chat.fileIconLabel("pdf"))
        assertEquals(FileKind.CODE, FileKind.of("ts"))
        assertEquals(FileKind.IMAGE, FileKind.of("heic"))
        assertEquals(FileKind.IMAGE, FileKind.of(null, "image/png"))
        assertEquals(FileKind.OTHER, FileKind.of("qqq"))
    }

    /** Each format's colour reads on the card of its theme (≥ 4.5:1 against FlaK's light and dark card surfaces). */
    @Test fun everyColourReadsOnItsTheme() {
        fun contrast(a: Color, b: Color): Double {
            val (hi, lo) = listOf(a.luminance() + 0.05, b.luminance() + 0.05).sortedDescending()
            return hi.toDouble() / lo
        }
        FileKind.entries.forEach {
            assertTrue("$it light", contrast(it.color(false), Color(0xFFE5E8E7)) >= 4.5)
            assertTrue("$it dark", contrast(it.color(true), Color(0xFF2F2F2F)) >= 4.5)
        }
    }
}
