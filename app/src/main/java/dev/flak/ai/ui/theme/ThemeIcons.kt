package dev.flak.ai.ui.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/** Only curated built-in vectors may replace a semantic glyph. The control and callback stay in FlaK. */
private val glyphs: Map<String, ImageVector> = mapOf(
    "arrowUp" to Icons.Outlined.ArrowUpward,
    "send" to Icons.Outlined.Send,
    "stop" to Icons.Outlined.Stop,
    "stopCircle" to Icons.Outlined.StopCircle,
    "add" to Icons.Outlined.Add,
    "attachFile" to Icons.Outlined.AttachFile,
    "menu" to Icons.Outlined.Menu,
    "arrowBack" to Icons.Outlined.ArrowBack,
    "settings" to Icons.Outlined.Settings,
    "contentCopy" to Icons.Outlined.ContentCopy,
    "refresh" to Icons.Outlined.Refresh,
    "volumeUp" to Icons.Outlined.VolumeUp,
    "delete" to Icons.Outlined.Delete,
    "face" to Icons.Outlined.Face,
    "image" to Icons.Outlined.Image,
    "smartToy" to Icons.Outlined.SmartToy,
    "search" to Icons.Outlined.Search,
    "close" to Icons.Outlined.Close,
    "moreVert" to Icons.Outlined.MoreVert,
    "autoAwesome" to Icons.Outlined.AutoAwesome,
)

@Composable
fun themedIcon(slot: String, fallback: ImageVector): ImageVector =
    LocalThemeIconNames.current[slot]?.let(glyphs::get) ?: fallback
