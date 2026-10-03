package dev.flak.ai

import dev.flak.ai.data.Notices
import dev.flak.ai.ui.components.noticePalette
import dev.flak.ai.ui.theme.ThemeSemanticColors
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class NoticesTest {
    @Test fun noticeToneIsExplicitAndActionsRemainAvailable() {
        assertEquals(Notices.Tone.INFO, Notices.Notice("Чат видалено").tone)
        val error = Notices.Notice("Помилка", details = "Provider rejected request", tone = Notices.Tone.ERROR,
            actionLabel = "Обрати", action = {})
        assertEquals(Notices.Tone.ERROR, error.tone)
        assertEquals("Provider rejected request", error.details)
        assertNotNull(error.action)
    }

    @Test fun everySemanticNoticeIsReadableInDarkAndLightThemes() {
        fun contrast(a: Color, b: Color): Float =
            (maxOf(a.luminance(), b.luminance()) + 0.05f) / (minOf(a.luminance(), b.luminance()) + 0.05f)
        for (scheme in listOf(darkColorScheme(), lightColorScheme())) for (tone in Notices.Tone.entries) {
            val palette = noticePalette(scheme, ThemeSemanticColors(), tone)
            for (foreground in listOf(palette.title, palette.secondary, palette.icon, palette.action, palette.disabledAction))
                assertTrue("Unreadable $tone contrast: ${contrast(foreground, palette.container)}",
                    contrast(foreground, palette.container) >= 4.5f)
        }
    }
}
