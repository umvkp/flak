package dev.flak.ai.testing

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag

/**
 * The reply prose drawn by Compose (ComposeProse, the default since 2026-10-19), one string per paragraph, heading, list item
 * and list marker. Tests that read the TextView renderer's text read these too, so they hold for either renderer.
 */
fun SemanticsNodeInteractionsProvider.composeProseTexts(): List<String> =
    onAllNodes(hasAnyAncestor(hasTestTag("compose-prose")), useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }
