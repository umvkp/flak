package dev.flak.ai.ui.chat

import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

/** Shared geometry for the chat's message document and floating composer. */
internal object ChatSurfaceTokens {
    val compactSideInset = 16.dp
    val regularSideInset = 16.dp
    val messageGap = 20.dp
    val documentBlockGap = 8.dp
    // Reference controls begin about 78dp below the screen top on Pixel 10: status inset + 54dp.
    val topControlOffset = 54.dp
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
