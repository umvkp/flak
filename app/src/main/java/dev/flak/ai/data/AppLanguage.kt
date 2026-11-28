package dev.flak.ai.data

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

enum class AppLanguage(val code: String) {
    SYSTEM("system"), UKRAINIAN("uk"), ENGLISH("en"), RUSSIAN("ru");

    companion object {
        fun from(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: SYSTEM

        /** The preferred device locale only: never country, keyboard, SIM or location. */
        fun resolve(selected: AppLanguage, preferred: Locale): Locale = when (selected) {
            UKRAINIAN -> Locale.forLanguageTag("uk")
            RUSSIAN -> Locale.forLanguageTag("ru")
            ENGLISH -> Locale.ENGLISH
            SYSTEM -> when (preferred.language.lowercase(Locale.ROOT)) {
                "uk" -> Locale.forLanguageTag("uk")
                "ru" -> Locale.forLanguageTag("ru")
                else -> Locale.ENGLISH
            }
        }
    }
}

/** Synchronous selection is needed before Activity resources and Compose are created. */
object AppLanguageSettings {
    private const val FILE = "flak_language"
    private const val KEY = "selected"

    fun selected(context: Context): AppLanguage =
        AppLanguage.from(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    // commit, not apply: the language is read synchronously while the recreated Activity builds its resources.
    @android.annotation.SuppressLint("ApplySharedPref")
    fun set(context: Context, value: AppLanguage) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit(commit = true) { putString(KEY, value.code) }
    }

    fun resolved(context: Context): Locale {
        val preferred = context.resources.configuration.locales.get(0) ?: Locale.ENGLISH
        return AppLanguage.resolve(selected(context), preferred)
    }

    // FlaK ships as an APK with every language inside: no Play language split is ever downloaded.
    @android.annotation.SuppressLint("AppBundleLocaleChanges")
    fun localizedContext(base: Context): Context {
        val preferred = base.resources.configuration.locales.get(0) ?: Locale.ENGLISH
        val resolved = AppLanguage.resolve(selected(base), preferred)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocales(LocaleList(resolved))
        return base.createConfigurationContext(configuration)
    }

    /**
     * A user-visible string resolved against the in-app language, for code that only has an
     * application/service context (domain errors, notifications, engine fallbacks). Activity
     * composables keep using stringResource on their already-localized context.
     */
    fun text(context: Context, id: Int, vararg args: Any): String =
        localizedContext(context.applicationContext ?: context).getString(id, *args)

    fun plural(context: Context, id: Int, quantity: Int, vararg args: Any): String =
        localizedContext(context.applicationContext ?: context).resources.getQuantityString(id, quantity, *args)
}
