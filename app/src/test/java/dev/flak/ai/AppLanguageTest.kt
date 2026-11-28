package dev.flak.ai

import dev.flak.ai.data.AppLanguage
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {
    @Test fun systemUsesOnlySupportedPreferredDeviceLanguage() {
        mapOf("uk-UA" to "uk", "ru-RU" to "ru", "en-US" to "en",
            "zh-CN" to "en", "zh-TW" to "en", "ja-JP" to "en", "ko-KR" to "en",
            "de-DE" to "en", "fr-FR" to "en", "pl-PL" to "en", "es-ES" to "en",
            "und" to "en").forEach { (tag, expected) ->
            assertEquals(tag, expected, AppLanguage.resolve(AppLanguage.SYSTEM, Locale.forLanguageTag(tag)).language)
        }
    }

    @Test fun explicitLanguageOverridesEveryDeviceLocale() {
        val chinese = Locale.forLanguageTag("zh-CN")
        assertEquals("uk", AppLanguage.resolve(AppLanguage.UKRAINIAN, chinese).language)
        assertEquals("ru", AppLanguage.resolve(AppLanguage.RUSSIAN, chinese).language)
        assertEquals("en", AppLanguage.resolve(AppLanguage.ENGLISH, chinese).language)
    }
}
