package dev.flak.ai.ui.chat

import dev.flak.ai.ui.components.labelRes
import dev.flak.ai.ui.components.titleRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.annotation.StringRes
import dev.flak.ai.R
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.ui.components.copyToClipboard
import dev.flak.ai.ui.components.FlakBottomSheet
import dev.flak.ai.ui.theme.LocalMotion
import org.json.JSONObject

/**
 * What the image model actually received, for one generation: the user's words, the prompt
 * adaptation that was applied and the final provider prompt, plus how many references of each kind
 * were sent. Only prompt text — never keys, auth, internal tokens or image bytes.
 */
data class PromptInspection(
    val original: String,
    val mode: String?,
    /** Free-form adaptation reasons (provider-neutral text from the trace); empty when [noteRes] applies. */
    val note: String,
    val final: String,
    val references: Map<String, Int>,
    /** Debug builds: the request as built, section by section (USER IMAGE REQUEST … PARAMETERS). */
    val sections: List<Pair<String, String>> = emptyList(),
    /** Debug builds: imageRequestId, scene source, identity/transport, timings… */
    val diagnostics: List<Pair<String, String>> = emptyList(),
    /**
     * Debug builds: which character/conversation/turn this exact request resolved to and what it
     * used (scene, references, previous shot) — so a future cross-character device repro can be
     * pinned down from this panel alone. Never keys/auth/secrets.
     */
    val ownership: List<Pair<String, String>> = emptyList(),
    /** A fixed, localized adaptation note ("after a provider refusal…", "unchanged") when one applies. */
    @StringRes val noteRes: Int? = null,
    /** PHOTO-QC-01: what the photo check named in each frame it saw (empty list: nothing named), in order; empty: no check ran. */
    val checkFrames: List<List<String>> = emptyList(),
    /** PHOTO-QC-01: the frame kept (1 or 2) when the check had a second frame made; null when it did not. */
    val checkKept: Int? = null,
    val qualityConfirmed: Boolean? = null,
) {
    /** The provider received exactly what the user wrote. */
    val unchanged get() = final.isBlank() || final.trim() == original.trim()

    val referenceCount get() = references.values.sum()

    companion object {
        fun fromVideo(meta: JSONObject): PromptInspection? =
            meta.optString("videoPrompt").takeIf { it.isNotBlank() }?.let { prompt ->
                PromptInspection(meta.optString("videoRequest"), null, "", prompt,
                    mapOf("CHARACTER_REFERENCE" to meta.optInt("videoReferenceCount")))
            }

        fun from(visual: JSONObject?, imageFailure: JSONObject?): PromptInspection? {
            val a = visual?.optJSONObject("adaptation") ?: imageFailure?.optJSONObject("adaptation")
            val trace = visual?.optJSONObject("trace") ?: imageFailure?.optJSONObject("trace")
            val sectionsJson = trace?.optJSONObject("sections")
            val sections = sectionsJson?.keys()?.asSequence()?.map { it to sectionsJson.optString(it) }?.toList().orEmpty()
            val diagnostics = trace?.keys()?.asSequence()?.filter { it != "sections" }?.map { it to trace.opt(it).toString() }?.toList().orEmpty()
            val original = visual?.optString("rawRequest")?.takeIf { it.isNotBlank() } ?: a?.optString("original")?.takeIf { it.isNotBlank() } ?: sectionsJson?.optString("USER IMAGE REQUEST").orEmpty()
            val final = visual?.optString("prompt")?.takeIf { it.isNotBlank() }
                ?: imageFailure?.optString("finalPrompt")?.takeIf { it.isNotBlank() }
                ?: a?.optString("adapted")?.takeIf { it.isNotBlank() }
                ?: sectionsJson?.optString("FINAL COMPILED PROMPT").orEmpty()
            if (original.isBlank() && final.isBlank() && sections.isEmpty()) return null
            val reasons = a?.optJSONArray("reasons")?.let { r -> (0 until r.length()).map { r.getString(it) } }.orEmpty()
            val noteRes =
                when {
                    a == null -> null
                    a.optBoolean("afterBlock") -> R.string.chat_pi_note_after_block
                    !a.optBoolean("changed") -> R.string.chat_pi_note_unchanged
                    else -> null
                }
            val note = if (a != null && noteRes == null) reasons.joinToString("; ") else ""
            val refs = visual?.optJSONObject("referenceTags")?.let { o -> o.keys().asSequence().associateWith { o.optInt(it) }.filterValues { it > 0 } }.orEmpty()
            fun ids(key: String): String {
                val arr = visual?.optJSONArray(key) ?: return "—"
                return (0 until arr.length()).map { arr.getString(it) }.joinToString(", ").ifBlank { "—" }
            }
            val ownership =
                visual?.let {
                    listOf(
                        "characterId" to it.optString("characterId").ifBlank { "—" },
                        "conversationId" to it.optString("conversationId").ifBlank { "—" },
                        "messageId" to it.optString("messageId").ifBlank { "—" },
                        "requestKind" to it.optString("requestKind").ifBlank { "—" },
                        "briefSource" to it.optString("briefSource").ifBlank { "—" },
                        "sceneContinuation" to it.optString("sceneContinuation").ifBlank { "—" },
                        "activeScene" to it.optString("activeScene").ifBlank { "—" },
                        "canonicalReferenceIds" to ids("canonicalReferenceIds"),
                        "secondaryReferenceIds" to ids("secondaryReferenceIds"),
                        "previousShotId" to it.optString("previousShotId").ifBlank { "—" },
                        "previousShotConversationId" to it.optString("previousShotConversationId").ifBlank { "—" },
                        "previousShotCharacterId" to it.optString("previousShotCharacterId").ifBlank { "—" },
                        "continuity" to it.optString("continuity").ifBlank { "—" },
                        "imageModel" to it.optString("imageModel").ifBlank { "—" },
                        "provider" to it.optString("provider").ifBlank { "—" },
                    )
                }.orEmpty()
            val check = visual?.optJSONObject("photoCheck")
            val frames = check?.optJSONArray("verdicts")?.let { v -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }.map(::checkDefects) }.orEmpty()
            val kept = check?.takeIf { it.optBoolean("regenerated") }?.optInt("kept")?.takeIf { it > 0 }
            return PromptInspection(original, a?.optString("mode")?.takeIf { it.isNotBlank() }, note, final, refs, sections, diagnostics, ownership, noteRes,
                frames, kept, check?.opt("qualityConfirmed") as? Boolean)
        }

        /** The defects a verdict names, as the check model wrote them; another face first, as «samePerson N/10». */
        private fun checkDefects(v: JSONObject): List<String> {
            fun list(key: String) = v.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
            val face = v.optInt("samePerson", -1).takeIf { it in 0..dev.flak.ai.domain.visual.PhotoVerdict.ANOTHER_FACE }?.let { "samePerson $it/10" }
            return listOfNotNull(face) + list("limbs") + list("physics")
        }

        @StringRes
        fun labelRes(tag: String): Int? =
            when (tag) {
                "USER_REFERENCE" -> R.string.chat_pi_tag_user_reference
                "PREVIOUS_IMAGE" -> R.string.chat_pi_tag_previous_image
                else -> ReferenceTag.entries.find { it.name == tag }?.labelRes()
            }
    }
}

@Composable
private fun referenceTagLabel(tag: String): String = PromptInspection.labelRes(tag)?.let { stringResource(it) } ?: tag

/** A thin, low-contrast "Промпт ⌄" in the message's action row; it never adds height when closed. */
@Composable
fun PromptDisclosure(expanded: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, animationSpec = LocalMotion.current.quick(), label = "prompt-chevron")
    val promptLabel = stringResource(R.string.chat_prompt)
    val state = stringResource(if (expanded) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    Row(
        Modifier.heightIn(min = 48.dp)
            .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip))
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp)
            .testTag("prompt-disclosure")
            .semantics {
                contentDescription = promptLabel
                stateDescription = state
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(promptLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun PromptInspectorPanel(inspection: PromptInspection, expanded: Boolean, onDismiss: () -> Unit = {}) {
    val context = LocalContext.current
    if (expanded) FlakBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Measure against the dialog's constraints, not Activity configuration (which changes
        // with the IME). One bounded viewport; scrolling never changes the sheet's anchors.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.8f)
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag("prompt-inspector"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable
            fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // The final prompt comes first. Expanding the inspector must not land at the tail of
            // the chat item (where only References and Copy were visible on a phone).
            Label(stringResource(R.string.chat_pi_final_prompt))
            SelectionContainer {
                Text(inspection.final.ifBlank { inspection.original }.ifBlank { "—" },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("final-prompt-text"))
            }
            // The owner, 2026-12-10 («немає кнопки скопіювати промт»): at the very end of the panel it was below the fold.
            // The owner, 2026-12-17 («кнопку копіювати промт перемісти вниз промту»): right under the final prompt's text, not above it.
            TextButton({ copyToClipboard(context, inspection.final.ifBlank { inspection.original }, "FlaK prompt") }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(stringResource(R.string.chat_pi_copy_final), style = MaterialTheme.typography.labelMedium)
            }
            Label(stringResource(R.string.chat_pi_original))
            SelectionContainer { Text(inspection.original.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface) }
            inspection.mode?.let { mode ->
                Label(stringResource(R.string.chat_pi_adaptation))
                val note = inspection.noteRes?.let { stringResource(it) } ?: inspection.note
                Text(stringResource(AdaptationMode.of(mode).titleRes()) + note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
            if (inspection.unchanged) Text(stringResource(R.string.chat_pi_sent_unchanged), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (inspection.referenceCount > 0)
                Text(
                    stringResource(R.string.chat_pi_references, inspection.referenceCount, inspection.references.entries.map { (k, v) -> "${referenceTagLabel(k)}: $v" }.joinToString(" · ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            val faceCount = inspection.references.filterKeys { it.contains("FACE", ignoreCase = true) }.values.sum()
            Text(stringResource(R.string.chat_pi_faces, faceCount), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (inspection.checkFrames.isNotEmpty() || inspection.qualityConfirmed == false) {
                Label(stringResource(R.string.chat_pi_photo_check))
                Column(Modifier.testTag("photo-check-verdicts"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    inspection.checkFrames.forEachIndexed { i, defects ->
                        Text(stringResource(R.string.chat_pi_photo_check_frame, i + 1, defects.joinToString("; ").ifBlank { stringResource(R.string.chat_pi_photo_check_clean) }),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                    if (inspection.qualityConfirmed == false) {
                        Text(stringResource(R.string.char_photo_unconfirmed), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    inspection.checkKept?.let { Text(stringResource(R.string.chat_pi_photo_check_kept, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            // Debug builds only: which character/conversation/turn this request actually resolved
            // to, and what it used (scene, references, previous shot) — ownership tracing for the
            // next cross-character device repro, never keys/secrets.
            if (dev.flak.ai.BuildConfig.DEBUG && inspection.ownership.isNotEmpty()) {
                Column(Modifier.testTag("image-request-ownership"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label("OWNERSHIP")
                    SelectionContainer { Text(inspection.ownership.joinToString("\n") { (k, v) -> "$k: $v" }, style = MaterialTheme.typography.bodySmall) }
                }
            }
            // Debug builds only: the exact request FlaK built, section by section, and its diagnostics
            // (no image bytes, no keys).
            if (dev.flak.ai.BuildConfig.DEBUG && inspection.sections.isNotEmpty()) {
                Column(Modifier.testTag("image-request-sections"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    inspection.sections.forEach { (name, value) ->
                        Label(name)
                        SelectionContainer { Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall) }
                    }
                    Label("DIAGNOSTICS")
                    SelectionContainer { Text(inspection.diagnostics.joinToString("\n") { (k, v) -> "$k: $v" }, style = MaterialTheme.typography.bodySmall) }
                    TextButton({ copyToClipboard(context, (inspection.sections + inspection.diagnostics).joinToString("\n\n") { (k, v) -> "$k\n$v" }, "FlaK image request") }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Text(stringResource(R.string.chat_pi_copy_request_diagnostics), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        }
    }
}
