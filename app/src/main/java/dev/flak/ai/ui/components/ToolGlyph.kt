package dev.flak.ai.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Tools and attachment glyphs: FlaK's own line family ([FlakIcons]). */
enum class ToolGlyph { CAMERA, GALLERY, FILES, CLIPBOARD, RESEARCH, IMAGE, VIDEO, WEB, REASONING, MODEL, AUDIO }

@Composable
fun ToolGlyphIcon(glyph: ToolGlyph, modifier: Modifier = Modifier) {
    Icon(FlakIcons.of(glyph), contentDescription = null, modifier = modifier.size(24.dp))
}
