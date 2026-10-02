package dev.flak.ai.ui.chat

import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

/** Shared geometry for the chat's message document and floating composer. */
internal object ChatSurfaceTokens {
    val compactSideInset = 16.dp
    val regularSideInset = 16.dp
    val messageGap = 20.dp
    val documentBlockGap = 8.dp
    // Applied after the actual safeDrawing top inset; the controls stay below the status bar
    // without pinning them to one phone's status-bar height.
    val topControlOffset = 44.dp
    val topControlSize = 44.dp
    val topScrollClearance = 118.dp
    val composerRadius = 24.dp
    val darkBackground = Color.Black
    val darkControl = Color(0xFF303030)
    val darkUserBubble = Color(0xFF032B23)
    val codeRadius = 22.dp
    val codeHeaderHeight = 42.dp
    val codeBodyHorizontalPadding = 16.dp
    val codeBodyVerticalPadding = 14.dp
}
