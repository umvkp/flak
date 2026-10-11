package dev.flak.ai.domain

import android.content.Context
import dev.flak.ai.data.AppLanguageSettings

/** Resolves user-visible words (string resources) in the app's language, for code that runs outside Compose. */
fun interface UiText {
    fun t(id: Int, vararg args: Any): String

    companion object {
        fun of(context: Context) = UiText { id, args -> AppLanguageSettings.text(context, id, *args) }
    }
}
