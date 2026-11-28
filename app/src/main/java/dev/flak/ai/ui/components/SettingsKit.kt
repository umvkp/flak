package dev.flak.ai.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.ui.theme.LocalThemeShapes
import dev.flak.ai.ui.theme.LocalThemeLayout
import dev.flak.ai.ui.theme.LocalThemeMetrics
import androidx.compose.ui.draw.drawBehind

/**
 * The settings design system (FlaK 4.0). Every settings screen and every sub-screen is built from
 * these pieces only, so a sub-item looks exactly like the settings home it was opened from:
 *
 * - [SettingsGroup]: a primary-coloured label, one card (the home's tone and radius) and an optional
 *   footer under it. Explanations live in the footer, never as loose text between controls.
 * - Rows: [SettingsRow] (navigation or a value), [SettingsSwitch], [SettingsRadio], [SettingsCheck],
 *   [SettingsAction] (a command, destructive in error colour), [SettingsValue] (label · value) and
 *   [SettingsField] (a text field inside the card). One height, one padding, one type scale.
 *
 * Before, sub-screens mixed ListItem rows, FilterChips, pill buttons, segmented buttons, two kinds of
 * group label and free-floating hints at three different left edges (user, 2026-10-11).
 */
object SettingsKit {
    val RowMinHeight = 48.dp
    /** Outer inset of a row inside its card (the pressed shape) and the inner padding of its content. */
    val RowOuter = 4.dp
    val RowInnerH = 14.dp
    val RowInnerV = 8.dp
    /** Left edge of group labels and footers: the text edge of the rows inside the card. */
    val TextEdge = 18.dp
    val IconSize = 22.dp
    val LeadingGap = 14.dp
}

/** The card colour of [SettingsGroup]: the settings home's tone, or one tone higher inside a sheet of that tone. */
val LocalSettingsCardColor = androidx.compose.runtime.staticCompositionLocalOf<Color?> { null }

@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    footer: String? = null,
    info: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var explain by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        if (title != null)
            Row(Modifier.fillMaxWidth().padding(start = SettingsKit.TextEdge, end = 4.dp, top = 8.dp, bottom = 4.dp).heightIn(min = 24.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = groupTitleColor())
                if (info != null) IconButton({ explain = true }, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Icon(Icons.Outlined.Info, stringResource(R.string.e9_settings_what_is_this, title), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(LocalThemeShapes.current.card), color = LocalSettingsCardColor.current ?: MaterialTheme.colorScheme.surfaceContainerLow) {
            if (LocalThemeLayout.current.dividedRows) DividedColumn(MaterialTheme.colorScheme.outlineVariant, content)
            else Column(Modifier.padding(vertical = 4.dp), content = content)
        }
        if (footer != null) SettingsFooter(footer)
    }
    if (explain && title != null && info != null)
        AlertDialog(onDismissRequest = { explain = false }, title = { Text(title) },
            text = { Text(info, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ explain = false }) { Text(stringResource(R.string.about_got_it)) } })
}

/** A group's title: the theme's accent, or muted like the rows' secondary text (a theme's metrics). */
@Composable
private fun groupTitleColor(): Color =
    if (LocalThemeLayout.current.mutedGroupTitles) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary

/**
 * The rows of a group stacked like a Column, with a hairline between two rows at the rows' text edge (a theme's metrics, after
 * the Kimi settings the user gave). The edges are recorded where the rows are placed and drawn behind them, so no screen
 * adds dividers itself. A row of no height (a hidden one) gets no line.
 */
@Composable
private fun DividedColumn(divider: Color, content: @Composable ColumnScope.() -> Unit) {
    val edges = remember { mutableListOf<Int>() }
    androidx.compose.ui.layout.Layout(
        content = { StackScope.content() },
        modifier = Modifier.fillMaxWidth().drawBehind {
            val x = (SettingsKit.RowOuter + SettingsKit.RowInnerH).toPx()
            edges.forEach { y -> drawLine(divider, androidx.compose.ui.geometry.Offset(x, y.toFloat()), androidx.compose.ui.geometry.Offset(size.width - x, y.toFloat()), 1.dp.toPx()) }
        },
    ) { measurables, constraints ->
        val rows = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val width = rows.maxOfOrNull { it.width }?.coerceAtLeast(constraints.minWidth) ?: constraints.minWidth
        val height = rows.sumOf { it.height }
        layout(width, height) {
            edges.clear()
            var y = 0
            rows.forEach { row ->
                if (y > 0 && row.height > 0) edges += y
                row.place(0, y)
                y += row.height
            }
        }
    }
}

/** A stack's rows ignore Column-only modifiers (no group row uses them). */
private object StackScope : ColumnScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Horizontal): Modifier = this
    override fun Modifier.alignBy(alignmentLine: androidx.compose.ui.layout.VerticalAlignmentLine): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (androidx.compose.ui.layout.Measured) -> Int): Modifier = this
}

/** An explanation under a group, at the rows' text edge. */
@Composable
fun SettingsFooter(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier.fillMaxWidth().padding(start = SettingsKit.TextEdge, end = SettingsKit.TextEdge, top = 6.dp),
        style = MaterialTheme.typography.bodySmall, color = color)

private fun Modifier.rowFrame(
    shape: Shape,
    minHeight: androidx.compose.ui.unit.Dp,
    interaction: Modifier,
    dividedRows: Boolean = false,
): Modifier =
    fillMaxWidth()
        .let { if (dividedRows) it else it.padding(horizontal = SettingsKit.RowOuter) }
        .clip(if (dividedRows) androidx.compose.ui.graphics.RectangleShape else shape)
        .then(interaction)
        .heightIn(min = minHeight)
        .padding(
            horizontal = if (dividedRows) SettingsKit.RowOuter + SettingsKit.RowInnerH else SettingsKit.RowInnerH,
            vertical = SettingsKit.RowInnerV,
        )

@Composable
private fun RowScope.RowText(title: String, subtitle: String?, enabled: Boolean, titleColor: Color = MaterialTheme.colorScheme.onSurface,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (LocalThemeLayout.current.dividedRows) FontWeight.Normal else FontWeight.Medium),
            color = if (enabled) titleColor else titleColor.copy(alpha = 0.38f))
        if (!subtitle.isNullOrBlank())
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = subtitleColor.copy(alpha = if (enabled) 1f else 0.38f))
    }
}

@Composable
private fun Leading(icon: ImageVector?, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    if (icon == null) return
    Icon(icon, null, Modifier.size(SettingsKit.IconSize), tint = tint)
    Spacer(Modifier.width(SettingsKit.LeadingGap))
}

/**
 * A row that opens something (chevron) or shows a [value] at the end. [extra] is drawn under the
 * text (a model id, a status badge).
 */
@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    value: String? = null,
    enabled: Boolean = true,
    chevron: Boolean = true,
    modifier: Modifier = Modifier,
    extra: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val divided = LocalThemeLayout.current.dividedRows
    Row(modifier.rowFrame(RoundedCornerShape(LocalThemeShapes.current.row), LocalThemeMetrics.current.rowHeight, if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier, divided),
        verticalAlignment = Alignment.CenterVertically) {
        Leading(icon)
        Column(Modifier.weight(1f)) {
            Row { RowText(title, subtitle, enabled) }
            extra?.invoke()
        }
        if (value != null) {
            Spacer(Modifier.width(12.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        else if (onClick != null && chevron) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsSwitch(title: String, subtitle: String? = null, checked: Boolean, enabled: Boolean = true, icon: ImageVector? = null, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val divided = LocalThemeLayout.current.dividedRows
    Row(modifier.rowFrame(RoundedCornerShape(LocalThemeShapes.current.row), LocalThemeMetrics.current.rowHeight, Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange), divided),
        verticalAlignment = Alignment.CenterVertically) {
        Leading(icon)
        RowText(title, subtitle, enabled)
        Spacer(Modifier.width(12.dp))
        Switch(checked, null, enabled = enabled)
    }
}

/** One option of a single choice; group several in one [SettingsGroup]. */
@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsRadio(title: String, subtitle: String? = null, selected: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val divided = LocalThemeLayout.current.dividedRows
    Row(modifier.rowFrame(RoundedCornerShape(LocalThemeShapes.current.row), LocalThemeMetrics.current.rowHeight, Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick), divided),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, null, enabled = enabled, modifier = Modifier.size(SettingsKit.IconSize))
        Spacer(Modifier.width(SettingsKit.LeadingGap))
        RowText(title, subtitle, enabled)
    }
}

/** One option of a multiple choice. */
@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsCheck(title: String, subtitle: String? = null, checked: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier,
    /** The subtitle says why the option will not work as set (error colour). */
    warning: Boolean = false, onChange: (Boolean) -> Unit) {
    val divided = LocalThemeLayout.current.dividedRows
    Row(modifier.rowFrame(RoundedCornerShape(LocalThemeShapes.current.row), LocalThemeMetrics.current.rowHeight, Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange), divided),
        verticalAlignment = Alignment.CenterVertically) {
        RowText(title, subtitle, enabled, subtitleColor = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Checkbox(checked, null, enabled = enabled)
    }
}

/** A command: primary colour, or error colour when it removes something. */
@android.annotation.SuppressLint("ModifierParameter")
@Composable
fun SettingsAction(title: String, icon: ImageVector? = null, subtitle: String? = null, destructive: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier,
    /** The icon's colour in every state, the disabled one too (the Clear icon); null follows the row. */
    iconTint: Color? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val divided = LocalThemeLayout.current.dividedRows
    Row(modifier.rowFrame(RoundedCornerShape(LocalThemeShapes.current.row), LocalThemeMetrics.current.rowHeight, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick), divided),
        verticalAlignment = Alignment.CenterVertically) {
        Leading(icon, iconTint ?: if (enabled) color else color.copy(alpha = 0.38f))
        RowText(title, subtitle, enabled, color)
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
    }
}

/** A fact: label on the left, value on the right. */
@Composable
fun SettingsValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 6.dp).heightIn(min = 28.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), textAlign = TextAlign.End)
    }
}

/** A text field (or any custom control) inside a group's card, aligned to the rows' edges. */
@Composable
fun SettingsField(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(modifier.fillMaxWidth().padding(horizontal = SettingsKit.TextEdge, vertical = 5.dp)) { content() }

/** A group's label alone, for a list whose items are cards of their own (memory records, runs). */
@Composable
fun SettingsLabel(title: String, modifier: Modifier = Modifier) =
    Text(title, modifier.fillMaxWidth().padding(start = SettingsKit.TextEdge, end = SettingsKit.TextEdge, top = 8.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

/** Plain text inside a group's card at the rows' text edge: a note, an empty list, a warning. */
@Composable
fun SettingsNote(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = color)

/** A value on a slider: the title and the current value on one line, the slider under them. */
@Composable
fun SettingsSlider(
    title: String,
    value: Float,
    valueText: String,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
    onChangeFinished: (() -> Unit)? = null,
    onChange: (Float) -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = SettingsKit.RowOuter + SettingsKit.RowInnerH, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
            Text(valueText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Slider(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, valueRange = range, steps = steps, onValueChangeFinished = onChangeFinished)
    }
}
