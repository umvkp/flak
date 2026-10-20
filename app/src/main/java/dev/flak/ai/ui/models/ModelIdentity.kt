@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.R
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.ui.components.copyToClipboard

/**
 * How a model is named in the UI, as three separate facts: the provider it is served through, the
 * display name the provider published (metadata, never derived by chopping the id) and the exact
 * API id. Similar models differ only in the id's suffix, so wherever the id is shown it is shown
 * whole: it wraps, it is never cut to a common prefix.
 */
@Immutable
data class ModelIdentity(val provider: String, val id: String, val displayName: String = "", val servedBy: String = "") {
    /**
     * The provider's display name when it published one, otherwise the exact id. The display
     * name is normalised so it never begins with the provider's name twice — chat-action rows
     * used to render "DeepSeek: DeepSeek V4.1 Flash" because OpenRouter publishes model names
     * like "DeepSeek: DeepSeek V4.1 Flash" (the actual vendor is in the id's first segment),
     * and stripping the matching prefix cleans both forms ("Vendor: Model" → "Model").
     */
    val title: String
        get() {
            val raw = displayName.ifBlank { id }
            val stripped = stripVendorPrefix(raw, id, provider)
            if (stripped != raw) return stripped
            // Also try stripping the provider name when the catalog already stripped the id
            // (so "OpenRouter" + "DeepSeek: DeepSeek V4.1 Flash" still collapses correctly).
            val p = provider.trim()
            if (p.isBlank() || raw == id) return raw
            val barePrefix = "$p "
            if (raw.startsWith(barePrefix) && raw.length > barePrefix.length) return raw.removePrefix(barePrefix).trim()
            return raw
        }

    /** True when [title] is not already the id (so the id needs a line of its own). */
    val hasDisplayName: Boolean
        get() = displayName.isNotBlank() && displayName != id

    companion object {
        fun of(e: CatalogEntry) = ModelIdentity(e.providerName, e.entity.id, e.info.name.takeIf { it != e.entity.id }.orEmpty())
    }
}

/** The name FlaK shows for a model everywhere in the UI: the catalog name without a doubled vendor prefix. */
val CatalogEntry.displayName: String get() = ModelIdentity.of(this).title

/**
 * If a display name looks like "Vendor: Model Name" (the format OpenRouter and several
 * multi-vendor catalogs use), and the part after the colon is non-empty, return just the
 * model-name half. Otherwise return the input unchanged. The "Vendor" half is identified by
 * being a single word without spaces, so legitimate model names like "GPT-5: Turbo" or
 * "Llama 3.1: 8B" pass through untouched (the part after ":" contains a space).
 */
private fun stripVendorPrefix(raw: String, id: String, provider: String): String {
    val colon = raw.indexOf(':')
    if (colon <= 0) return raw
    val prefix = raw.substring(0, colon).trim()
    if (prefix.isEmpty()) return raw
    val rest = raw.substring(colon + 1).trim()
    if (rest.isEmpty()) return raw
    // Multiword catalog vendors exist (e.g. "ByteDance Seed: Seedream 5.0 Pro").
    // Remove the prefix only when its first word matches the model ID vendor or the
    // serving provider; keep genuine model variants such as "GPT-5: Turbo" intact.
    val leading = prefix.substringBefore(' ').filter(Char::isLetterOrDigit).lowercase()
    val idVendor = id.substringBefore('/').filter(Char::isLetterOrDigit).lowercase()
    val providerName = provider.filter(Char::isLetterOrDigit).lowercase()
    val publishedAlias = (leading == "kling" && idVendor == "kwaivgi") || (leading == "spacexai" && idVendor == "xai")
    return if (publishedAlias || leading == idVendor || (leading.length >= 4 && idVendor.startsWith(leading)) || leading == providerName) rest else raw
}

/**
 * Display names from the provider catalogs, for models that are known only by provider name and
 * id (stored messages, image results). A name is used only when the catalog has one for exactly
 * that model; otherwise the exact id is shown.
 */
@Immutable
class ModelNames private constructor(private val byProvider: Map<String, String>, private val byId: Map<String, String>) {
    fun identity(provider: String, id: String): ModelIdentity = ModelIdentity(provider, id, byProvider["$provider|$id"] ?: byId[id].orEmpty())

    companion object {
        val EMPTY = ModelNames(emptyMap(), emptyMap())

        fun of(catalog: List<CatalogEntry>): ModelNames {
            val named = catalog.filter { it.info.name.isNotBlank() && it.info.name != it.entity.id }
            return ModelNames(
                named.associate { "${it.providerName}|${it.entity.id}" to it.info.name },
                // By id alone only when every provider that serves this id calls it the same.
                named.groupBy { it.entity.id }.mapNotNull { (id, entries) -> entries.map { it.info.name }.distinct().singleOrNull()?.let { id to it } }.toMap(),
            )
        }
    }
}

/**
 * Label for a stored model reference ("providerId|modelId") in settings rows: "name · provider"
 * and the exact id on its own line; the exact id alone when the catalog does not know the model.
 */
@Composable
fun modelRefLabel(ref: String, empty: String): String {
    val vm: ModelsViewModel = androidx.hilt.navigation.compose.hiltViewModel()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    if (ref.isBlank()) return empty
    val identity = catalog?.find { it.ref == ref }?.let { ModelIdentity.of(it) } ?: return ref.substringAfter('|')
    return if (identity.hasDisplayName) "${identity.title} · ${identity.provider}\n${identity.id}" else "${identity.id} · ${identity.provider}"
}

/** Catalog display names for model labels inside a screen (empty: labels fall back to exact ids). */
val LocalModelNames = compositionLocalOf { ModelNames.EMPTY }

/** Text style for an exact model id: wraps anywhere it must, never adds hyphens that are not in the id. */
@Composable
fun modelIdStyle() = MaterialTheme.typography.bodySmall.copy(hyphens = Hyphens.None)

private const val BREAK_OPPORTUNITY = '\u200B'

/**
 * Display form of an exact id: an invisible break opportunity (zero-width space) after each
 * separator, so a long id wraps between its parts ("…-vision-" / "thinking") instead of after the
 * vendor prefix and then mid-word (Android does not break after "-" when hyphenation is off). Only
 * for drawing: semantics, copying and every comparison use the exact id.
 */
fun breakableId(id: String): String =
    buildString(id.length + 16) {
        id.forEachIndexed { i, c ->
            append(c)
            if (c in "/-_.:@" && i < id.lastIndex) append(BREAK_OPPORTUNITY)
        }
    }

/** An exact model id, whole and wrapping between its parts; accessibility reads the exact id. */
@Composable
fun ModelIdText(
    id: String,
    modifier: Modifier = Modifier,
    style: TextStyle = modelIdStyle(),
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    Text(breakableId(id), modifier.semantics { text = AnnotatedString(id) }, style = style.copy(hyphens = Hyphens.None), color = color, maxLines = maxLines, overflow = overflow)
}

/** A model's title: its display name, or (when the provider published none) its exact id. */
@Composable
fun ModelTitleText(
    identity: ModelIdentity,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    if (identity.hasDisplayName) Text(identity.title, modifier, style = style, color = color, maxLines = maxLines, overflow = overflow)
    else ModelIdText(identity.id, modifier, style, color, maxLines, overflow)
}

/** "Копіювати ID моделі": copies the exact API id; the label confirms it was copied. */
@Composable
fun CopyModelIdButton(id: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var copied by remember(id) { mutableStateOf(false) }
    FilledTonalButton(
        {
            copyToClipboard(context, id, "Model ID")
            copied = true
        },
        modifier.testTag("copy-model-id"),
    ) {
        Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (copied) stringResource(R.string.model_identity_id_copied) else stringResource(R.string.model_identity_copy_id))
    }
}

/**
 * Compact sheet with the full identity of a model: provider, display name and the exact id (all
 * wrapping, selectable) plus a copy action. Opened wherever a model name cannot be shown whole.
 */
@Composable
fun ModelIdentitySheet(identity: ModelIdentity, flakMark: String = "", timing: dev.flak.ai.domain.ReplyTiming? = null, dismiss: () -> Unit) {
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).testTag("model-identity-sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.model_identity_title), style = MaterialTheme.typography.titleLarge)
            IdentityField(stringResource(R.string.model_identity_provider), identity.provider.ifBlank { stringResource(R.string.agent_run_unknown) })
            IdentityField(stringResource(R.string.model_identity_model), identity.displayName.ifBlank { stringResource(R.string.model_identity_no_name) })
            // The id is copied with the button (exactly, without the display-only break marks).
            IdentityField(stringResource(R.string.model_identity_id)) { ModelIdText(identity.id, Modifier.testTag("model-identity-id"), MaterialTheme.typography.bodyLarge) }
            // Which of the provider's upstreams answered this reply (OpenRouter routes one model to many).
            if (identity.servedBy.isNotBlank()) IdentityField(stringResource(R.string.model_identity_served_by), identity.servedBy)
            // Where this reply's time went: FlaK's own part apart from the provider's and the model's (DIAG-03, 2026-10-20).
            timing?.let { t -> Box(Modifier.testTag("model-identity-timing")) { IdentityField(stringResource(R.string.model_identity_timing), replyTimingText(t)) } }
            // FlaK's reading of this reply in a character chat (out of role, the model's own addition): diagnostics, not a caption.
            if (flakMark.isNotBlank()) Box(Modifier.testTag("model-identity-flak-mark")) { IdentityField(stringResource(R.string.model_identity_flak_mark), flakMark) }
            CopyModelIdButton(identity.id, Modifier.fillMaxWidth())
        }
    }
}

private const val SHOWN_LATE_MS = 300L

/** One line per part of the reply's time; the writing line carries its speed when the provider reported the tokens. */
@Composable
private fun replyTimingText(t: dev.flak.ai.domain.ReplyTiming): String {
    fun s(ms: Long) = String.format(java.util.Locale.getDefault(), "%.1f", ms / 1000.0)
    val lines = mutableListOf(
        stringResource(R.string.model_identity_timing_flak, s(t.flakMs)),
        stringResource(R.string.model_identity_timing_wait, s(t.providerWaitMs)),
        stringResource(R.string.model_identity_timing_thinking, s(t.thinkingMs)),
        t.tokensPerSecond?.toInt()?.let { rate -> androidx.compose.ui.res.pluralStringResource(R.plurals.model_identity_timing_writing_speed, rate, s(t.writingMs), rate) }
            ?: stringResource(R.string.model_identity_timing_writing, s(t.writingMs)),
    )
    if (t.reasoningTokens > 0) lines += androidx.compose.ui.res.pluralStringResource(R.plurals.model_identity_timing_reasoning_tokens, t.reasoningTokens, t.reasoningTokens)
    // A streamed reply is on screen with its first word; only a wait FlaK made is worth a line.
    t.shownAfterMs?.takeIf { it >= SHOWN_LATE_MS }?.let { lines += stringResource(R.string.model_identity_timing_shown, s(it)) }
    return lines.joinToString("\n")
}

/** Label above its value: the value always gets the full width and wraps (narrow screens, large fonts). */
@Composable
private fun IdentityField(label: String, value: String) = IdentityField(label) { SelectionContainer { Text(value, style = MaterialTheme.typography.bodyLarge) } }

@Composable
private fun IdentityField(label: String, value: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        value()
    }
}
