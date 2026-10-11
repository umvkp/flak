package dev.flak.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureView
import dev.flak.ai.domain.NormalizedError
import java.util.Locale

/**
 * A context whose system language is [tag] and whose in-app language stays «System», so
 * `AppLanguageSettings.text` resolves to that language without touching the stored preference.
 */
internal fun contextIn(tag: String): Context {
    val app = ApplicationProvider.getApplicationContext<Context>()
    val configuration = Configuration(app.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
    val localized = app.createConfigurationContext(configuration)
    return object : ContextWrapper(localized) { override fun getApplicationContext(): Context = this }
}

/** The failure card's texts in Ukrainian, the language these assertions were written in. */
internal fun FailurePresenter.present(e: NormalizedError, operation: FailureOperation, noImageModel: Boolean = false, adaptationTried: Boolean = false): FailureView =
    present(contextIn("uk"), e, operation, noImageModel, adaptationTried)

/** A string in the language the tests run with (the device locale; English under Robolectric). */
internal fun appText(id: Int, vararg args: Any): String = dev.flak.ai.data.AppLanguageSettings.text(ApplicationProvider.getApplicationContext(), id, *args)
