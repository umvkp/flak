package dev.flak.ai.ui.theme

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import dev.flak.ai.R
import dev.flak.ai.domain.theme.BuiltinThemes

/**
 * FlaK's accent themes (the user, 2026-10-25, after ChatGPT's accent colours: «зроби таку акцентну тему. не міняй анімації чи
 * щось таке. е просто кольоровий акцент … за зразок візьми … мінт або дефолт», «Акцент не так а Blue», «додай ще тему Оранжевий
 * і Пурпурний i Sea green»). Each is Flak Mint with one colour changed: [accent] is the primary (send button, «Новий чат»,
 * switches, selection) and [bubble], a deep shade of it, the user's bubble. Colours read from the user's ChatGPT screenshots;
 * [onAccent] is what is drawn on the accent (the send arrow, «Новий чат»): white where it reads, a dark shade on a light accent, as Mint
 * does (white on #00A9B5 is 2.9:1, #00262E 5.6:1). Sea Green is #00A9B5 on #003E4C (the user chose it over his #20B2AA, which looked like Mint: «мінт і сі грін однакові виходять?»).
 */
enum class AccentTheme(val palette: String, val accent: String, val onAccent: String, val bubble: String, val tint: String, @StringRes val label: Int) {
    BLUE(BuiltinThemes.BLUE, "#3E6AF5", "#FFFFFF", "#0B1C86", "#D3DDFF", R.string.e9_settings_theme_blue_name),
    ORANGE(BuiltinThemes.ORANGE, "#FF7A59", "#FFFFFF", "#5C0A12", "#FFD6C9", R.string.e9_settings_theme_orange_name),
    PURPLE(BuiltinThemes.PURPLE, "#A05CF5", "#FFFFFF", "#3B0B6E", "#E4D4FF", R.string.e9_settings_theme_purple_name),
    SEA_GREEN(BuiltinThemes.SEA_GREEN, "#00A9B5", "#00262E", "#003E4C", "#BFEFF3", R.string.e9_settings_theme_sea_green_name),
    ;

    val color: Color get() = Color((accent.substring(1).toLong(16) or 0xFF000000L).toInt())

    /** The id its [ThemeSpec] carries (never an imported theme's: those are lower case with a vendor). */
    val id: String get() = "flak.accent.${name.lowercase()}"

    companion object {
        fun of(palette: String): AccentTheme? = entries.firstOrNull { it.palette == palette }
        fun isAccent(themeId: String?): Boolean = entries.any { it.id == themeId }
    }
}
