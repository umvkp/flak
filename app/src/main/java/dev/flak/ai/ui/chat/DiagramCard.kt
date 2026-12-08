package dev.flak.ai.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flak.ai.R

internal data class DiagramNode(val id: String, val title: String, val subtitle: String = "")
internal data class DiagramEdge(val from: String, val to: String, val bidirectional: Boolean = false, val label: String = "")
internal data class ParsedDiagram(val layers: List<List<DiagramNode>>, val edges: List<DiagramEdge>)

/** A node with the label of any of Mermaid's shapes; quoted labels may hold brackets. */
private val DIAGRAM_NODE = Regex("([\\p{L}\\p{N}_]+(?:[-.][\\p{L}\\p{N}_]+)*)" +
    "(?:\\s*(?:\\[\"([^\"]*)\"]|\\(\"([^\"]*)\"\\)|\\{\"([^\"]*)\"\\}|\\[\\[(.+?)]]|\\[\\((.+?)\\)]|\\(\\[(.+?)]\\)|\\[(.+?)]|\\(\\((.+?)\\)\\)|\\((.+?)\\)|\\{\\{(.+?)\\}\\}|\\{(.+?)\\}))?(?::::[\\w-]+)?")

/** An arrow: «-->», «==>», «-.->», «<-->», with its label inside («-- Ні -->») or after it («-->|Так|»). */
private val DIAGRAM_LINK = Regex("\\s*(<)?(?:--\\s+([^|]+?)\\s+--+>|==\\s+([^|]+?)\\s+==+>|-\\.\\s+([^|]+?)\\s+\\.-+>|(?:--+|==+|-\\.+-)>)(?:\\|([^|]*)\\|)?\\s*")
private val DIAGRAM_ANY_LINK = Regex("--|==|-\\.")

/**
 * Parses Mermaid `flowchart` / `graph` blocks into layered cards for native Compose rendering.
 * Returns null for unsupported diagram types or incomplete streaming blocks so the caller falls back to [CodeBlock].
 */
internal fun parseMermaidFlowchart(raw: String): ParsedDiagram? {
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
    val header = lines.firstOrNull() ?: return null
    if (!Regex("(?i)^(?:flowchart|graph)\\s+(?:TD|TB|BT|LR|RL)\\b").containsMatchIn(header)) return null

    val nodes = linkedMapOf<String, DiagramNode>()
    val edges = mutableListOf<DiagramEdge>()

    fun cleanText(text: String): Pair<String, String> {
        val unquoted = text.trim().removeSurrounding("\"").removeSurrounding("'")
            .replace("<br/>", "\n").replace("<br>", "\n").replace("\\n", "\n")
        val parts = unquoted.split('\n', limit = 2).map { it.trim() }.filter { it.isNotEmpty() }
        return when (parts.size) {
            0 -> "" to ""
            1 -> parts[0] to ""
            else -> parts[0] to parts[1].replace('\n', ' ')
        }
    }

    fun addNode(m: MatchResult): String {
        val id = m.groupValues[1]
        val rawLabel = (2 until m.groupValues.size).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotEmpty() } }
        if (rawLabel != null) {
            val (title, sub) = cleanText(rawLabel)
            if (title.isNotBlank()) nodes[id] = DiagramNode(id, title, sub)
            else nodes.getOrPut(id) { DiagramNode(id, id) }
        } else if (id !in nodes) {
            nodes[id] = DiagramNode(id, id)
        }
        return id
    }

    for (raw in lines.drop(1)) {
        val line = raw.trimEnd(';').trimEnd()
        if (line.startsWith("subgraph ", true) || line.equals("end", true) ||
            line.startsWith("style ", true) || line.startsWith("classDef ", true) || line.startsWith("class ", true)) continue
        // «A --> B -->|Так| C»: a node, then a link and a node as often as they follow. A line with a link that cannot be read whole
        // leaves the diagram to its code: drawn without it, the picture said something else (UIR-04).
        val first = DIAGRAM_NODE.matchAt(line, 0)
        if (first == null) { if (DIAGRAM_ANY_LINK.containsMatchIn(line)) return null else continue }
        var at = first.range.last + 1
        if (at < line.length && DIAGRAM_LINK.matchAt(line, at) == null) { if (DIAGRAM_ANY_LINK.containsMatchIn(line)) return null else continue }
        var from = addNode(first)
        while (at < line.length) {
            val link = DIAGRAM_LINK.matchAt(line, at) ?: return null
            val next = DIAGRAM_NODE.matchAt(line, link.range.last + 1) ?: return null
            val to = addNode(next)
            val label = (2..5).firstNotNullOfOrNull { link.groupValues[it].takeIf(String::isNotBlank) }.orEmpty()
            edges += DiagramEdge(from, to, bidirectional = link.groupValues[1].isNotEmpty(), label = cleanText(label).first)
            from = to
            at = next.range.last + 1
        }
    }
    if (nodes.size < 2 || edges.isEmpty()) return null

    val inDegree = nodes.keys.associateWith { 0 }.toMutableMap()
    val outAdj = nodes.keys.associateWith { mutableListOf<String>() }.toMutableMap()
    edges.forEach { e ->
        if (e.from != e.to && e.to !in outAdj.getValue(e.from)) {
            outAdj.getValue(e.from) += e.to
            inDegree[e.to] = inDegree.getValue(e.to) + 1
        }
    }

    val layers = mutableListOf<List<DiagramNode>>()
    val placed = mutableSetOf<String>()
    var frontier = nodes.keys.filter { inDegree.getValue(it) == 0 }.ifEmpty { listOf(nodes.keys.first()) }
    while (frontier.isNotEmpty()) {
        val current = frontier.distinct().filter { it !in placed }
        if (current.isEmpty()) break
        layers += current.map { nodes.getValue(it) }
        placed += current
        val next = mutableListOf<String>()
        current.forEach { u ->
            outAdj.getValue(u).forEach { v ->
                if (v !in placed) {
                    inDegree[v] = (inDegree.getValue(v) - 1).coerceAtLeast(0)
                    if (inDegree.getValue(v) == 0) next += v
                }
            }
        }
        frontier = next.ifEmpty { nodes.keys.filter { it !in placed }.take(2) }
    }
    if (layers.isEmpty()) return null
    return ParsedDiagram(layers, edges)
}

@Composable
internal fun MermaidDiagramCard(raw: String) {
    val parsed = remember(raw) { runCatching { parseMermaidFlowchart(raw) }.getOrNull() }
    if (parsed == null) {
        CodeBlock("mermaid", raw)
        return
    }
    var showRaw by remember { mutableStateOf(false) }
    if (showRaw) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton({ showRaw = false }) { Text(stringResource(R.string.diagram_view_visual)) }
            }
            CodeBlock("mermaid", raw)
        }
        return
    }
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("mermaid-diagram-card"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AccountTree, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.diagram_label), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ showRaw = true }, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Icon(Icons.Outlined.Code, stringResource(R.string.diagram_view_code), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(8.dp))
            parsed.layers.forEachIndexed { index, layer ->
                if (index > 0) {
                    val prevIds = parsed.layers[index - 1].map { it.id }.toSet()
                    val currIds = layer.map { it.id }.toSet()
                    val between = parsed.edges.filter { it.from in prevIds && it.to in currIds }
                    val bidirectional = between.any { it.bidirectional }
                    val edgeLabel = between.map { it.label }.firstOrNull { it.isNotBlank() }.orEmpty()
                    Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            if (bidirectional) Icons.Outlined.SwapVert else Icons.Outlined.ArrowDownward,
                            null,
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (edgeLabel.isNotBlank()) {
                            Text(edgeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    layer.forEach { node ->
                        Surface(
                            Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    node.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (node.subtitle.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        node.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
