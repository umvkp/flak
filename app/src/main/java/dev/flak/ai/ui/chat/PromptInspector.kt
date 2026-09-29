package dev.flak.ai.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.ui.components.copyToClipboard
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
) {
    /** The provider received exactly what the user wrote. */
    val unchanged get() = final.isBlank() || final.trim() == original.trim()

    val referenceCount get() = references.values.sum()

    companion object {
        fun from(visual: JSONObject?, imageFailure: JSONObject?): PromptInspection? {
            val a = visual?.optJSONObject("adaptation") ?: imageFailure?.optJSONObject("adaptation")
            val trace = visual?.optJSONObject("trace") ?: imageFailure?.optJSONObject("trace")
            val sectionsJson = trace?.optJSONObject("sections")
            val sections = sectionsJson?.keys()?.asSequence()?.map { it to sectionsJson.optString(it) }?.toList().orEmpty()
            val diagnostics = trace?.keys()?.asSequence()?.filter { it != "sections" }?.map { it to trace.opt(it).toString() }?.toList().orEmpty()
            val original = visual?.optString("rawRequest")?.takeIf { it.isNotBlank() } ?: a?.optString("original")?.takeIf { it.isNotBlank() } ?: sectionsJson?.optString("USER IMAGE REQUEST").orEmpty()
            val final = a?.optString("adapted")?.takeIf { it.isNotBlank() } ?: visual?.optString("prompt")?.takeIf { it.isNotBlank() } ?: sectionsJson?.optString("FINAL COMPILED PROMPT").orEmpty()
            if (original.isBlank() && final.isBlank() && sections.isEmpty()) return null
            val reasons = a?.optJSONArray("reasons")?.let { r -> (0 until r.length()).map { r.getString(it) } }.orEmpty()
            val note =
                when {
                    a == null -> ""
                    a.optBoolean("afterBlock") -> "після відмови провайдера — одне чіткіше формулювання"
                    !a.optBoolean("changed") -> "без змін"
                    else -> reasons.joinToString("; ")
                }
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
            return PromptInspection(original, a?.optString("mode")?.takeIf { it.isNotBlank() }, note, final, refs, sections, diagnostics, ownership)
        }

        fun label(tag: String) =
            when (tag) {
                "USER_REFERENCE" -> "Ваше фото"
                "PREVIOUS_IMAGE" -> "Попереднє зображення"
                else -> ReferenceTag.entries.find { it.name == tag }?.label ?: tag
            }
    }
}

/** A thin, low-contrast "Промпт ⌄" in the message's action row; it never adds height when closed. */
@Composable
fun PromptDisclosure(expanded: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "prompt-chevron")
    Row(
        Modifier.height(40.dp)
            .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip))
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp)
            .alpha(0.6f)
            .testTag("prompt-disclosure")
            .semantics {
                contentDescription = "Промпт"
                stateDescription = if (expanded) "розгорнуто" else "згорнуто"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Промпт", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun PromptInspectorPanel(inspection: PromptInspection, expanded: Boolean) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    AnimatedVisibility(expanded, enter = expandVertically(motion.quick(220)) + fadeIn(motion.quick(220)), exit = shrinkVertically(motion.quick(180)) + fadeOut(motion.quick(120))) {
        Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp).testTag("prompt-inspector"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable
            fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Label("Оригінал")
            SelectionContainer { Text(inspection.original.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall) }
            inspection.mode?.let { mode ->
                Label("Адаптація")
                Text(AdaptationMode.of(mode).title + inspection.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodySmall)
            }
            if (inspection.unchanged) Text("Запит надіслано без змін", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                Label("Фінальний промпт")
                SelectionContainer { Text(inspection.final, style = MaterialTheme.typography.bodySmall) }
            }
            if (inspection.referenceCount > 0)
                Text(
                    "Референси: ${inspection.referenceCount} · " + inspection.references.entries.joinToString(" · ") { (k, v) -> "${PromptInspection.label(k)}: $v" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            TextButton({ copyToClipboard(context, inspection.final.ifBlank { inspection.original }, "FlaK prompt") }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text("Копіювати фінальний промпт", style = MaterialTheme.typography.labelMedium)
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
                        Text("Копіювати запит і діагностику", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
