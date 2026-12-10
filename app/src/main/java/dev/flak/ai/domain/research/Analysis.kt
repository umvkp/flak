package dev.flak.ai.domain.research

import org.json.JSONArray
import org.json.JSONObject

/** Tokenization shared by ranking, overlap checks and duplicate detection. */
object Text {
    private val stop =
        setOf(
            "the", "and", "for", "that", "this", "with", "from", "are", "was", "were", "has", "have", "had", "its", "into", "than", "then", "also", "but", "not", "which", "who", "what", "when", "where",
            "how", "why", "about", "been", "their", "they", "there", "will", "would", "can", "could", "may", "might", "our", "your", "his", "her", "she", "him", "per", "via", "such", "these", "those",
            "що", "як", "але", "або", "для", "про", "цей", "ця", "це", "ці", "він", "вона", "вони", "був", "була", "було", "були", "має", "мають", "який", "яка", "яке", "які", "також", "від", "при", "над", "під",
            "что", "это", "как", "для", "или", "его", "она", "они", "был", "была", "было", "были",
        )

    fun normalize(s: String) =
        s.lowercase()
            .replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"').replace('«', '"').replace('»', '"')
            .replace('–', '-').replace('—', '-').replace(' ', ' ')
            .replace(Regex("\\s+"), " ").trim()

    fun tokens(s: String): List<String> = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}.,%$€£-]*").findAll(normalize(s)).map { it.value.trimEnd('.', ',', '-') }.filter { it.length > 2 && it !in stop }.toList()

    fun overlap(a: String, b: String): Double {
        val x = tokens(a).map { it.take(6) }.toSet()
        val y = tokens(b).map { it.take(6) }.toSet()
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return x.intersect(y).size.toDouble() / minOf(x.size, y.size)
    }

    fun similar(a: String, b: String, threshold: Double = 0.8) = overlap(a, b) >= threshold
}

/** Page-aware chunking so every passage keeps its location (PDF page). */
object Chunker {
    fun chunk(pages: List<Page>, size: Int = 1600, overlap: Int = 200): List<Pair<Int?, String>> {
        val out = mutableListOf<Pair<Int?, String>>()
        pages.forEach { p ->
            val text = p.text.trim()
            if (text.isEmpty()) return@forEach
            var start = 0
            while (start < text.length) {
                var end = minOf(text.length, start + size)
                if (end < text.length) {
                    val cut = text.lastIndexOf('\n', end).takeIf { it > start + size / 2 } ?: text.lastIndexOf(". ", end).takeIf { it > start + size / 2 }?.plus(1)
                    if (cut != null) end = cut
                }
                out += p.page to text.substring(start, end).trim()
                if (end >= text.length) break
                start = maxOf(end - overlap, start + 1)
            }
        }
        return out.filter { it.second.isNotBlank() }
    }

    /** Most relevant chunks for a set of questions (lexical scoring; deterministic). */
    fun <T> rank(items: List<T>, text: (T) -> String, queries: List<String>, limit: Int): List<T> {
        val terms = queries.flatMap { Text.tokens(it) }.map { it.take(6) }.toSet()
        if (terms.isEmpty()) return items.take(limit)
        return items.withIndex().sortedByDescending { (i, item) ->
            val words = Text.tokens(text(item)).map { it.take(6) }
            val hits = words.count { it in terms }.toDouble()
            val coverage = terms.count { it in words }.toDouble() / terms.size
            coverage * 10 + hits / (words.size + 10) * 5 - i * 0.001
        }.take(limit).map { it.value }
    }
}

/** Anti-fabrication: an extracted passage must literally occur in the chunk it claims to come from. */
object QuoteVerifier {
    fun verify(quote: String, chunk: String): Boolean {
        val q = Text.normalize(quote).trim('"', '.', ' ', '…').removeSuffix("...")
        if (q.length < 20) return false
        val c = Text.normalize(chunk)
        if (c.contains(q)) return true
        // Allow an ellipsis joining two verbatim parts.
        val parts = q.split(Regex("\\s*(\\.\\.\\.|…)\\s*")).filter { it.length >= 12 }
        return parts.size >= 2 && parts.all { c.contains(it) }
    }
}

/** Union–find over sources: duplicates and "A merely cites B" collapse into one lineage. */
class Lineages(sources: List<ResearchSource>) {
    private val parent = HashMap<String, String>()

    private fun find(x: String): String {
        var r = x
        while (parent[r] != null && parent[r] != r) r = parent[r]!!
        return r
    }

    private fun union(a: String, b: String) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[ra] = rb
    }

    init {
        sources.forEach { parent.putIfAbsent(it.id, it.id) }
        sources.forEach { s ->
            s.lineageId?.let { if (parent.containsKey(it)) union(s.id, it) }
            s.citedBy?.let { if (parent.containsKey(it)) union(s.id, it) }
        }
    }

    fun root(id: String) = find(id)
}

object ClaimEvaluator {
    data class Result(val status: ClaimStatus, val supportLineages: Int, val contraLineages: Int)

    fun evaluate(evidence: List<ResearchEvidence>, lineages: Lineages, minIndependent: Int): Result {
        val sup = evidence.filter { it.stance == Stance.SUPPORTS.name }.map { lineages.root(it.sourceId) }.toSet()
        val con = evidence.filter { it.stance == Stance.CONTRADICTS.name }.map { lineages.root(it.sourceId) }.toSet() - sup
        val status =
            when {
                sup.isEmpty() && con.isEmpty() -> ClaimStatus.INSUFFICIENT_EVIDENCE
                sup.isNotEmpty() && con.isNotEmpty() -> ClaimStatus.DISPUTED
                sup.isEmpty() -> ClaimStatus.CONTRADICTED
                sup.size >= maxOf(1, minIndependent) -> ClaimStatus.SUPPORTED
                else -> ClaimStatus.PARTIALLY_SUPPORTED
            }
        return Result(status, sup.size, con.size)
    }
}

/** A purposeful follow-up task: every follow-up query must have a reason. */
data class GapTask(val key: String, val kind: String, val subQuestion: String, val claimId: String?, val description: String, val priority: Int)

object GapAnalyzer {
    private val secondaryTypes = setOf(SourceType.NEWS.name, SourceType.BLOG.name, SourceType.OTHER.name, SourceType.FORUM.name, SourceType.SOCIAL.name)

    fun tasks(
        plan: ResearchPlan,
        claims: List<ResearchClaim>,
        evidence: List<ResearchEvidence>,
        sources: Map<String, ResearchSource>,
        config: ResearchConfig,
        attempted: Set<String>,
        pendingInstructions: List<String>,
        now: Long,
    ): List<GapTask> {
        val out = mutableListOf<GapTask>()
        pendingInstructions.forEachIndexed { i, ins -> out += GapTask("instruction:${ins.hashCode()}", "USER_INSTRUCTION", "", null, ins, 100 - i) }
        plan.subQuestions.forEach { sq ->
            val answered = claims.any { it.subQuestion == sq.id && it.status in setOf(ClaimStatus.SUPPORTED.name, ClaimStatus.PARTIALLY_SUPPORTED.name, ClaimStatus.DISPUTED.name) }
            if (!answered) out += GapTask("unanswered:${sq.id}", "UNANSWERED", sq.id, null, sq.text, 80)
        }
        claims.forEach { c ->
            val ev = evidence.filter { it.claimId == c.id }
            val supporting = ev.filter { it.stance == Stance.SUPPORTS.name }.mapNotNull { sources[it.sourceId] }
            when (c.status) {
                ClaimStatus.DISPUTED.name, ClaimStatus.CONTRADICTED.name ->
                    if (config.contradictionSearch) out += GapTask("contradiction:${c.id}", "RESOLVE_CONTRADICTION", c.subQuestion, c.id, c.statement, 90)
                ClaimStatus.PARTIALLY_SUPPORTED.name ->
                    if (c.importance >= 3) out += GapTask("second:${c.id}", "SECOND_INDEPENDENT_SOURCE", c.subQuestion, c.id, c.statement, 60 + c.importance)
            }
            if (config.followPrimarySources && supporting.isNotEmpty() && supporting.all { it.sourceType in secondaryTypes } && c.importance >= 3)
                out += GapTask("primary:${c.id}", "FIND_PRIMARY_SOURCE", c.subQuestion, c.id, c.statement, 70 + c.importance)
            if (config.contradictionSearch && c.status == ClaimStatus.SUPPORTED.name && c.importance >= 4)
                out += GapTask("counter:${c.id}", "COUNTER_EVIDENCE", c.subQuestion, c.id, c.statement, 40 + c.importance)
            if (plan.timeSensitive && supporting.isNotEmpty()) {
                val newest = supporting.mapNotNull { it.publishedAt }.maxOrNull()
                if (newest == null || now - newest > 365L * 86_400_000L) out += GapTask("fresh:${c.id}", "VERIFY_CURRENT", c.subQuestion, c.id, c.statement, 75)
            }
        }
        return out.filter { it.key !in attempted }.distinctBy { it.key }.sortedByDescending { it.priority }
    }
}

object ConvergenceEvaluator {
    data class Stats(val wave: Int, val queries: Int, val pagesRead: Int, val sources: Int, val tokens: Int, val cost: Double, val startedAt: Long, val gains: List<Int>)

    /** Returns a stop reason, or null to keep researching. */
    fun stopReason(config: ResearchConfig, stats: Stats, openTasks: List<GapTask>, now: Long, text: dev.flak.ai.domain.UiText): String? {
        if (openTasks.isEmpty()) return text.t(dev.flak.ai.R.string.rs_stop_covered)
        if (config.maxWaves > 0 && stats.wave >= config.maxWaves) return text.t(dev.flak.ai.R.string.rs_stop_waves, config.maxWaves)
        if (config.maxQueries > 0 && stats.queries >= config.maxQueries) return text.t(dev.flak.ai.R.string.rs_stop_queries, config.maxQueries)
        if (config.maxPages > 0 && stats.pagesRead >= config.maxPages) return text.t(dev.flak.ai.R.string.rs_stop_pages, config.maxPages)
        if (config.maxSources > 0 && stats.sources >= config.maxSources) return text.t(dev.flak.ai.R.string.rs_stop_sources, config.maxSources)
        if (config.maxTokens > 0 && stats.tokens >= config.maxTokens) return text.t(dev.flak.ai.R.string.rs_stop_tokens)
        if (config.maxCostUsd > 0 && stats.cost >= config.maxCostUsd) return text.t(dev.flak.ai.R.string.rs_stop_cost)
        if (config.maxRuntimeMinutes > 0 && now - stats.startedAt >= config.maxRuntimeMinutes * 60_000L) return text.t(dev.flak.ai.R.string.rs_stop_time)
        // Low marginal information gain: the last waves produced no new independent evidence.
        val g = stats.gains
        if (g.size >= 2 && g.takeLast(2).all { it == 0 }) return text.t(dev.flak.ai.R.string.rs_stop_no_gain)
        // Hard safety net even with "unlimited" settings.
        if (stats.wave >= 25) return text.t(dev.flak.ai.R.string.rs_stop_safety)
        return null
    }
}

/** Citation validation: every [n] must point at a read source whose evidence supports the sentence. */
object CitationValidator {
    data class Check(val number: Int, val sourceId: String?, val sentence: String, val valid: Boolean, val reason: String)

    data class Result(val report: String, val checks: List<Check>, val uncitedFactual: List<String>)

    private val marker = Regex("\\[(\\d{1,3}(?:\\s*[,;]\\s*\\d{1,3})*)\\]")

    /**
     * BGA-11 (audit 9.5.0): a citation right after the full stop («…5 млн осіб. [3]») belongs to that sentence — split off, it was checked
     * as an empty sentence and dropped, or matched against the next one.
     */
    fun sentences(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?…])\\s+(?=[\\p{Lu}\\p{N}\"«(\\[*#-])|\\n+")).map { it.trim() }.filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        for (p in parts) {
            val lead = Regex("^(?:\\[\\d{1,3}(?:\\s*[,;]\\s*\\d{1,3})*\\]\\s*)+").find(p)
            if (lead != null && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + " " + lead.value.trim()
                p.substring(lead.range.last + 1).trim().takeIf { it.isNotBlank() }?.let { out += it }
            } else out += p
        }
        return out
    }

    fun validate(report: String, byNumber: Map<Int, ResearchSource>, evidenceBySource: Map<String, List<ResearchEvidence>>, chunksBySource: Map<String, List<String>> = emptyMap()): Result {
        val checks = mutableListOf<Check>()
        val uncited = mutableListOf<String>()
        val lines = report.split("\n")
        val fixed =
            lines.joinToString("\n") { line ->
                if (line.trimStart().startsWith("#") || line.trimStart().startsWith("|---")) return@joinToString line
                // BGA-11: a nested item keeps its indentation.
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                indent + sentences(line).joinToString(" ") { sentence ->
                    val numbers = marker.findAll(sentence).flatMap { m -> m.groupValues[1].split(',', ';').mapNotNull { it.trim().toIntOrNull() } }.toList()
                    val plain = marker.replace(sentence, "").trim()
                    if (numbers.isEmpty()) {
                        if (Regex("\\d").containsMatchIn(plain) && Text.tokens(plain).size >= 4 && !plain.trimStart().startsWith("-") && !plain.startsWith("|")) uncited += plain
                        return@joinToString sentence
                    }
                    val results =
                        numbers.distinct().map { n ->
                            val source = byNumber[n]
                            when {
                                source == null -> Check(n, null, plain, false, "no such source")
                                source.status != SourceStatus.READ.name -> Check(n, source.id, plain, false, "source was not read (${source.status})")
                                else -> {
                                    val evidences = evidenceBySource[source.id].orEmpty()
                                    val passages = evidences.map { it.passage } + chunksBySource[source.id].orEmpty()
                                    val best = passages.maxOfOrNull { Text.overlap(plain, it) } ?: 0.0
                                    if (best >= 0.34) Check(n, source.id, plain, true, "passage overlap %.2f".format(best))
                                    else if (crossScriptSupported(plain, passages, evidences)) Check(n, source.id, plain, true, "cross-script evidence verified")
                                    else Check(n, source.id, plain, false, "cited passage does not support this sentence (overlap %.2f)".format(best))
                                }
                            }
                        }
                    checks += results
                    val invalid = results.filter { !it.valid }.map { it.number }.toSet()
                    if (invalid.isEmpty()) sentence
                    else marker.replace(sentence) { m ->
                        val kept = m.groupValues[1].split(',', ';').mapNotNull { it.trim().toIntOrNull() }.filter { it !in invalid }
                        if (kept.isEmpty()) "" else "[" + kept.joinToString(", ") + "]"
                    }.replace(Regex("\\s+([.,;:])"), "$1").trimEnd()
                }
            }
        return Result(fixed, checks, uncited)
    }

    private fun crossScriptSupported(plain: String, passages: List<String>, evidences: List<ResearchEvidence>): Boolean {
        if (evidences.isEmpty() || passages.isEmpty()) return false
        val plainScript = dominantScript(plain) ?: return false
        val joined = passages.joinToString("\n")
        val sourceScript = dominantScript(joined) ?: return false
        if (plainScript == sourceScript) return false
        val numRegex = Regex("\\d+(?:[.,]\\d+)?")
        fun normNum(s: String) = s.replace(',', '.')
        val plainNums = numRegex.findAll(plain).map { normNum(it.value) }.filter { it.length >= 2 || '.' in it }.toList()
        val sourceNums = numRegex.findAll(joined).map { normNum(it.value) }.toSet()
        return plainNums.isEmpty() || plainNums.any { it in sourceNums }
    }

    private fun dominantScript(text: String): java.lang.Character.UnicodeScript? {
        val counts = mutableMapOf<java.lang.Character.UnicodeScript, Int>()
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            val s = java.lang.Character.UnicodeScript.of(cp)
            if (s == java.lang.Character.UnicodeScript.COMMON || s == java.lang.Character.UnicodeScript.INHERITED || s == java.lang.Character.UnicodeScript.UNKNOWN) continue
            counts[s] = (counts[s] ?: 0) + 1
        }
        return counts.maxByOrNull { it.value }?.key
    }
}

/** Parses the reader model's evidence JSON and keeps only verifiable passages. */
object EvidenceParser {
    data class Item(val chunkIndex: Int, val quote: String, val claim: String, val claimRef: String?, val subQuestion: String, val stance: Stance, val importance: Int, val date: String, val numeric: JSONObject?)

    fun parse(raw: String): List<Item> {
        val json = extractJson(raw) ?: return emptyList()
        val arr = runCatching { if (json.trimStart().startsWith("[")) JSONArray(json) else JSONObject(json).optJSONArray("evidence") ?: JSONArray() }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val quote = o.optString("quote").trim()
            val claim = o.optString("claim").trim()
            if (quote.isBlank() || (claim.isBlank() && o.optString("claimId").isBlank())) return@mapNotNull null
            Item(
                o.optInt("chunk", -1),
                quote,
                claim,
                o.optString("claimId").takeIf { it.isNotBlank() },
                o.optString("subQuestion"),
                when (o.optString("stance").uppercase()) { "CONTRADICTS", "AGAINST", "REFUTES" -> Stance.CONTRADICTS; "CONTEXT", "CONTEXTUAL" -> Stance.CONTEXT; else -> Stance.SUPPORTS },
                o.optInt("importance", 3).coerceIn(1, 5),
                o.optString("date"),
                o.optJSONObject("numeric"),
            )
        }
    }
}

/** Candidate primary sources linked from a secondary page (report, paper, filing, dataset, statement). */
object PrimaryLinks {
    private val hint = Regex("(?i)(report|study|paper|survey|filing|statement|press release|dataset|data|white ?paper|document|decision|ruling|judgment|official|full text|звіт|дослідження|рішення|заява|документ|pdf)")

    fun candidates(page: FetchedDocument, maxLinks: Int = 4): List<Link> {
        val pageDomain = UrlNormalizer.domain(page.finalUrl)
        return page.links
            .filter { l ->
                val d = UrlNormalizer.domain(l.url)
                val path = l.url.lowercase()
                val strong = path.endsWith(".pdf") || d == "doi.org" || d.endsWith(".gov") || d.contains(".gov.") || d == "arxiv.org" || d.endsWith("europa.eu")
                (strong || hint.containsMatchIn(l.anchor)) && d != pageDomain && !d.endsWith("facebook.com") && !d.endsWith("twitter.com") && !d.endsWith("x.com") && !d.endsWith("linkedin.com")
            }
            .sortedByDescending { l -> (if (l.url.lowercase().endsWith(".pdf")) 2 else 0) + (if (hint.containsMatchIn(l.anchor)) 1 else 0) }
            .take(maxLinks)
    }
}
