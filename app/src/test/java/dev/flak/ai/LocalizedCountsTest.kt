package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import dev.flak.ai.data.AppLanguage
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.domain.android.ScreenCaptureService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The audit of 2026-11-03: a notification's words come from the language's resources, and a count takes its plural form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalizedCountsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After fun reset() = AppLanguageSettings.set(context, AppLanguage.SYSTEM)

    @Test fun theScreenCaptureNotificationSpeaksTheAppsLanguage() {
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        assertEquals("FlaK is taking a screenshot", ScreenCaptureService.notificationText(context).first)
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        assertEquals("FlaK робить знімок екрана", ScreenCaptureService.notificationText(context).first)
        AppLanguageSettings.set(context, AppLanguage.RUSSIAN)
        assertEquals("FlaK делает снимок экрана", ScreenCaptureService.notificationText(context).first)
    }

    @Test fun aTokenCountTakesItsPluralForm() {
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        val one = AppLanguageSettings.plural(context, R.plurals.network_inspector_tokens, 1, "Разом", 1)
        val few = AppLanguageSettings.plural(context, R.plurals.network_inspector_tokens, 3, "Разом", 3)
        val many = AppLanguageSettings.plural(context, R.plurals.network_inspector_tokens, 5, "Разом", 5)
        assertEquals("Разом · ≈1 токен", one)
        assertEquals("Разом · ≈3 токени", few)
        assertEquals("Разом · ≈5 токенів", many)
        AppLanguageSettings.set(context, AppLanguage.ENGLISH)
        assertEquals("Total · ≈1 token", AppLanguageSettings.plural(context, R.plurals.network_inspector_tokens, 1, "Total", 1))
    }
}
