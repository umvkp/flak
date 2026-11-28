package dev.flak.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.MemoryRecord
import dev.flak.ai.domain.theme.ThemeSpec
import dev.flak.ai.ui.characters.MemoryRecordCard
import dev.flak.ai.ui.components.BadgeTone
import dev.flak.ai.ui.components.colors
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.MIN_TEXT_CONTRAST
import dev.flak.ai.ui.theme.contrastRatio
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Memory tab badges: light text on a light green badge could not be read. A badge took its background from the
 * caller and kept the secondary text colour, and a theme pack that sets a container but not its text colour got
 * the base scheme's text (light, on a dark base) on its own light container.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BadgeContrastTest {
    @get:Rule val compose = createComposeRule()

    private fun pack(id: String, mode: String, colors: Map<String, String>) =
        ThemeSpec(id, id, "test", "1", "", mode, setOf("colors"), colors, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())

    /** Light containers, no text colours for them; follows a dark phone (themeMode «system»). */
    private val lightPackOnDark = pack("light-pack", "system", mapOf("primaryContainer" to "#BFF5D8", "secondaryContainer" to "#CFF3DF",
        "tertiaryContainer" to "#D9F7E6", "errorContainer" to "#FFE1DC"))
    /** Dark containers, no text colours for them, on a light phone. */
    private val darkPackOnLight = pack("dark-pack", "system", mapOf("primaryContainer" to "#12382B", "secondaryContainer" to "#1E3B30",
        "tertiaryContainer" to "#163A2E", "errorContainer" to "#5C0F0A"))

    private data class Setup(val name: String, val mode: String, val palette: String, val imported: ThemeSpec? = null)

    private val setups = listOf(
        Setup("light", "Light", "Default"), Setup("dark", "Dark", "Default"), Setup("mint", "Dark", "Mint"),
        Setup("light-pack-on-dark", "Dark", lightPackOnDark.id, lightPackOnDark), Setup("dark-pack-on-light", "Light", darkPackOnLight.id, darkPackOnLight),
    )

    @Test fun everyBadgeToneIsReadableInEveryTheme() {
        val seen = mutableMapOf<String, List<Pair<Color, Color>>>()
        compose.setContent {
            setups.forEach { s -> FlakTheme(mode = s.mode, palette = s.palette, imported = s.imported) { seen[s.name] = BadgeTone.entries.map { it.colors() } } }
        }
        compose.waitForIdle()
        assertTrue(seen.keys.toString(), seen.size == setups.size)
        for ((name, pairs) in seen) pairs.forEachIndexed { i, (background, text) ->
            val ratio = contrastRatio(text, background)
            assertTrue("$name/${BadgeTone.entries[i]}: contrast $ratio", ratio >= MIN_TEXT_CONTRAST)
        }
    }

    @Test fun aPackWithoutContainerTextGetsTextForItsOwnContainer() {
        var pair: Pair<Color, Color>? = null
        compose.setContent { FlakTheme(mode = "Dark", palette = lightPackOnDark.id, imported = lightPackOnDark) { pair = MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer } }
        compose.waitForIdle()
        val (container, text) = pair!!
        assertTrue("the scheme itself, not only badges: ${contrastRatio(text, container)}", contrastRatio(text, container) >= MIN_TEXT_CONTRAST)
    }

    private val record = MemoryRecord(id = "m1", ownerType = "CHARACTER", ownerId = "c", type = "PREFERENCE", certainty = "INFERENCE",
        content = "Олег п’є каву без цукру й любить гори взимку, особливо Карпати після снігопаду.", importance = 5, sourceConversationId = "chat", status = "DISABLED")

    /** Every theme above in one screenshot (build/outputs) for review: two cards with every kind of badge. */
    @Config(qualifiers = "w411dp-h2400dp-xxhdpi")
    @Test fun memoryCardScreenshots() {
        compose.setContent {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                setups.forEach { s ->
                    FlakTheme(mode = s.mode, palette = s.palette, imported = s.imported) {
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MemoryRecordCard(record, reading = false, subjectLabel = "Користувач", pin = {}, toggle = {}, edit = {}, delete = {})
                            MemoryRecordCard(record.copy(id = "m2", type = "EVENT", certainty = "FICTIONAL", status = "CONSOLIDATED", pinned = true), reading = true, subjectLabel = "Невідомо", pin = {}, toggle = {}, edit = {}, delete = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/memory-cards-themes.png")
    }
}
