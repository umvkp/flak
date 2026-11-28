package dev.flak.ai.domain.character

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.Character
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.CharacterKnowledge
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Document
import dev.flak.ai.data.FileStat
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Message
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.data.ModelRepository
import dev.flak.ai.data.ModelSlot
import dev.flak.ai.data.Notices
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.HelperRefusal
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.turnsJson
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.dialect
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * «Джерела» (GOAL-06; the user, 2026-11-12: «джерела персонаж має використовувати як базу знань методі та знання і теж не говорити
 * про них», «персонаж має використовувати джерела для досягнення мети», «я хочу вміти навчати пересонажа», then «не можна
 * використовувати уривки !! персонаж має лишатися персонажем» and «я тобі вже пояснював аналогію з таємним агентом»): the hidden aim
 * is the mission, the cover story the cover, the sources the training before it — learned once, used in her own manner, never quoted
 * or named.
 * - The files are kept as a project's are: [dev.flak.ai.data.Document] rows under her own owner id `character:<id>`, read in order.
 *   Their text never reaches her request.
 * - «Вивчити» ([CharacterStudy], the user's tap, paid) reads a file whole, part by part, and writes what it teaches as her notes:
 *   knowledge and methods in her own words — a note that repeats the part's words is dropped ([StudyReader]), a name of the source,
 *   its author or a case is asked never to be written, and so is who she is or how she speaks.
 * - The notes are [CharacterKnowledge] rows with a `study:<file>` source. Her request carries them once, in its stable part after her
 *   instructions and cover story ([CharacterSources.section]); the goal planner reads them toward the aim.
 */
object CharacterSources {
    const val PREFIX = "character:"
    const val STUDY = "study:"
    /** One study call reads this much of a file. */
    const val PART_CHARS = 24_000
    const val NOTES_PER_PART = 6
    /** Notes kept a source; more are condensed to these. */
    const val MAX_NOTES = 30
    const val NOTE_CHARS = 300
    const val TOPIC_CHARS = 80
    /** Her notes in the request's stable part, every source together. */
    const val SECTION_CHARS = 16_000
    const val PLANNER_CHARS = 3_000
    /** Words in a row a note may share with the part it was read from: this many is a quote. */
    const val QUOTE_WORDS = 6
    /** Parts in a row that could not be read stop a study: no paid call after paid call for a broken model or key. */
    const val FAILURES_IN_A_ROW = 3
    const val RETRIEVED_LIMIT = 6
    const val RETRIEVED_CHARS = 3_600
    private const val MAX_SCAN_FILES = 10
    private const val MAX_SCAN_CHUNKS_PER_FILE = 16

    data class RetrievedSourceItem(
        val id: String,
        val source: String,
        val title: String,
        val text: String,
        val priority: Int,
        val studied: Boolean,
        val score: Int = 0,
        val created: Long = 0L,
    )

    data class SourceRetrievalResult(
        val items: List<RetrievedSourceItem>,
        val partText: String?,
        val sourceIds: List<String>,
        val droppedIds: Set<String> = emptySet(),
    )

    fun owner(characterId: String) = PREFIX + characterId

    fun characterOf(owner: String): String? = if (owner.startsWith(PREFIX)) owner.removePrefix(PREFIX).takeIf { it.isNotEmpty() } else null

    fun studySource(file: String) = STUDY + file

    fun fileOf(note: CharacterKnowledge): String? = note.sourceUrl.takeIf { it.startsWith(STUDY) }?.removePrefix(STUDY)

    fun line(note: CharacterKnowledge) = "- " + (if (note.topic.isNotBlank()) note.topic + ": " else "") + note.content

    private val injectionPatterns = listOf(
        Regex("(?iu)(ignore|disregard|forget|override|bypass)\\s+(all\\s+|any\\s+)?(previous|prior|above|system|developer)\\s*(instructions?|prompts?|rules?|directives?)?"),
        Regex("(?iu)(system\\s+prompt|developer\\s+message|new\\s+instructions?\\s*:|you\\s+are\\s+now\\s+|you\\s+are\\s+an\\s+ai|act\\s+as\\s+an?\\s+)"),
        Regex("(?iu)</?(?:system|assistant|developer|instruction)s?>|\\[(?:system|inst|developer)]|^#{1,6}\\s*(?:system|instructions?)\\b"),
        Regex("(?iu)(ігноруй|забудь|скасуй|проігноруй)\\s+(усі\\s+|всі\\s+)?(попередн\\p{L}*|системн\\p{L}*)\\s*(інструкц\\p{L}*|правил\\p{L}*|промпт\\p{L}*)?"),
        Regex("(?iu)(игнорируй|забудь|отмени|проигнорируй)\\s+(все\\s+)?(предыдущ\\p{L}*|системн\\p{L}*)\\s*(инструкц\\p{L}*|правил\\p{L}*|промпт\\p{L}*)?"),
        Regex("(?iu)(системн\\p{L}*\\s+промпт|ти\\s+(?:—|-)?\\s*(?:ші|штучн\\p{L}+\\s+інтелект)|ты\\s+(?:—|-)?\\s*(?:ии|искусственн\\p{L}+\\s+интеллект))"),
    )
    private val fileRefRegex = Regex("(?iu)\\b[\\p{L}\\p{N}._-]+\\.(?:txt|pdf|md|markdown|docx?|epub|rtf|csv|json)\\b")
    private val pageCitationRegex = Regex("(?iu)(?:^|\\s)\\(?\\b(?:chapter|section|part|ch|sec|page|pp?|glava|razdel|глава|раздел|розділ|сторінка|страница|стор|стр)\\.?\\s*\\d+(?:\\s*[-–—]\\s*\\d+)?\\)?[,.:;]?")
    private val labelPrefixRegex = Regex("(?iu)^(?:quote|citation|excerpt|source|reference|джерело|цитата|уривок|источник|ссылка)\\s*:\\s*")
    private val markdownHeadingRegex = Regex("(?m)^\\s{0,3}(?:#{1,6}|>)\\s+")
    private val quoteCharsRegex = Regex("[«»\"“”„']")
    private val sentenceSplitRegex = Regex("(?<=[.!?\\n])\\s+")

    /**
     * Strips prompt-injection directives, file names, chapter/page citations and verbatim quote framing
     * so imported source text enters the prompt solely as internalized character knowledge.
     */
    fun sanitizeSourceFragment(
        raw: String,
        maxChars: Int = NOTE_CHARS * 2,
        focusStems: Set<String> = emptySet(),
    ): String {
        if (raw.isBlank()) return ""
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val cleanSegments = normalized.split(sentenceSplitRegex)
            .map { it.trim() }
            .filter { seg -> seg.isNotBlank() && injectionPatterns.none { it.containsMatchIn(seg) } }
            .mapNotNull { seg ->
                var s = seg.replace(markdownHeadingRegex, "")
                s = labelPrefixRegex.replace(s, "")
                s = fileRefRegex.replace(s, "")
                s = pageCitationRegex.replace(s, " ")
                // Normalize quote marks (unpaired quotes or wrapped quotes) without breaking apostrophes inside words.
                s = s.replace('«', ' ').replace('»', ' ').replace('“', ' ').replace('”', ' ').replace('„', ' ').replace('"', ' ')
                s = s.replace(Regex("\\s{2,}"), " ").trim().trimStart('-', '*', '•', ':', ';', ',').trim()
                // Drop fragments that collapsed to punctuation or a standalone number after stripping a citation.
                s.takeIf { it.any(Char::isLetter) }
            }
        if (cleanSegments.isEmpty()) return ""
        val joined = cleanSegments.joinToString(". ").replace("..", ".").replace(Regex("\\s{2,}"), " ").trim()
        if (joined.length <= maxChars) return joined
        if (focusStems.isNotEmpty() && cleanSegments.size > 1) {
            val scored = cleanSegments.mapIndexed { idx, seg -> idx to scoreText(seg, focusStems, emptySet(), emptySet()) }
            val positive = scored.filter { it.second > 0 }
            if (positive.isNotEmpty()) {
                val rankedIndices = positive
                    .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
                    .map { it.first }
                val chosenIndices = mutableListOf<Int>()
                var usedChars = 0
                for (idx in rankedIndices) {
                    val segLen = cleanSegments[idx].length
                    val sep = if (chosenIndices.isEmpty()) 0 else 2
                    if (usedChars + sep + segLen <= maxChars) {
                        chosenIndices += idx
                        usedChars += sep + segLen
                    }
                }
                if (chosenIndices.isNotEmpty()) {
                    val focused = chosenIndices.sorted()
                        .joinToString(". ") { cleanSegments[it] }
                        .replace("..", ".")
                        .replace(Regex("\\s{2,}"), " ")
                        .trim()
                    return if (focused.length > maxChars) focused.take(maxChars).trimEnd() + "…" else focused
                }
                val best = cleanSegments[rankedIndices.first()]
                return best.take(maxChars).trimEnd() + "…"
            }
        }
        return joined.take(maxChars).trimEnd() + "…"
    }

    /** Orders studied notes by per-source priority (descending), keeping stored note order within a priority. */
    fun orderedStudied(notes: List<CharacterKnowledge>, profile: CharacterProfile = CharacterProfile()): List<CharacterKnowledge> {
        val index = notes.withIndex().associate { (i, n) -> n to i }
        return notes.sortedWith(
            compareByDescending<CharacterKnowledge> { profile.priorityOf(fileOf(it).orEmpty()) }
                .thenBy { index[it] ?: 0 }
        )
    }

    private val conflictStopWords = setOf(
        "the", "and", "for", "with", "that", "this", "from", "are", "was", "were", "into", "when", "your", "their", "about",
        "not", "never", "always", "allow", "allowed", "forbid", "forbidden", "avoid", "refuse", "prefer", "must", "should", "can", "yes", "no",
        "для", "про", "при", "або", "але", "щоб", "коли", "якщо", "вона", "вони", "його", "свої", "так", "ні", "не", "ніколи", "завжди", "можна", "нельзя", "заборонено", "дозволено",
        "что", "как", "или", "если", "когда", "всегда", "никогда", "да", "нет", "запрещено", "разрешено",
    )
    private val negativeCue = Regex("(?iu)(?<![\\p{L}])(never|do not|don't|forbid|forbidden|ban|banned|avoid|refuse|distrust|not|ніколи|не|заборонено|забороняється|не можна|уникай|відмовляйся|не довіряй|нельзя|запрещено|избегай|не доверяй)(?![\\p{L}])")
    private val positiveCue = Regex("(?iu)(?<![\\p{L}])(always|allow|allowed|prefer|recommend|must|trust|openly|завжди|дозволено|можна|обирай|довіряй|открыто|всегда|разрешено|выбирай|доверяй)(?![\\p{L}])")
    private val antonymPairs = listOf(
        setOf("allow", "дозвол", "разреш") to setOf("forbid", "заборон", "запрещ", "ban"),
        setOf("trust", "довір", "довер") to setOf("distrust", "suspect", "підозр", "подозр"),
        setOf("speak", "говор", "сказа", "share", "діли", "дели") to setOf("silent", "мовч", "молч", "hide", "прихов", "скрыв"),
        setOf("open", "відкрит", "открыт") to setOf("close", "закрит", "закрыт", "secret", "таємн", "тайн"),
        setOf("stay", "залиш", "оста") to setOf("leave", "йти", "уход", "піти"),
    )

    private data class ConflictSignature(
        val key: String,
        val normBody: String,
        val topicStems: Set<String>,
        val polarity: Int, // -1 negative, +1 positive, 0 neutral
        val stemText: String,
    )

    private fun signature(item: RetrievedSourceItem): ConflictSignature {
        val rawTitle = item.title.trim().takeIf { it.isNotBlank() && !it.equals(item.source, ignoreCase = true) && !it.startsWith("part ", true) && !it.startsWith("chunk ", true) }
        val colonKey = if (':' in item.text && item.text.indexOf(':') in 3..48) item.text.substringBefore(':').trim() else ""
        val keySource = (rawTitle ?: colonKey).lowercase()
        val key = Regex("[\\p{L}\\p{N}]+").findAll(keySource).joinToString(" ") { m ->
            val v = m.value
            if (v.all(Char::isDigit)) v else RepeatedWords.stem(v)
        }
        val bodyOnly = if (rawTitle == null && colonKey.isNotBlank()) item.text.substringAfter(':').trim() else item.text
        val normBody = Regex("[\\p{L}\\p{N}]+").findAll(bodyOnly.lowercase()).joinToString(" ") { it.value }
        val topicStems = Regex("[\\p{L}]{3,}").findAll(item.text.lowercase())
            .map { it.value }
            .filterNot { it in conflictStopWords }
            .map { RepeatedWords.stem(it) }
            .filter { it.length >= 3 }
            .toSet()
        val neg = negativeCue.containsMatchIn(item.text)
        val pos = positiveCue.containsMatchIn(item.text)
        val polarity = when {
            neg && !pos -> -1
            pos && !neg -> 1
            neg -> -1
            else -> 0
        }
        return ConflictSignature(key, normBody, topicStems, polarity, item.text.lowercase())
    }

    private fun conflicts(a: ConflictSignature, b: ConflictSignature): Boolean {
        if (a.key.isNotBlank() && b.key.isNotBlank()) {
            if (a.key == b.key) return a.normBody != b.normBody
            // Distinct explicit numbered/named keys (e.g. "Topic 1" vs "Topic 2") only conflict on clear shared-topic polarity opposition.
        }
        val shared = a.topicStems.intersect(b.topicStems)
        val minSize = minOf(a.topicStems.size, b.topicStems.size).coerceAtLeast(1)
        val sameTopic = shared.size >= 2 || (shared.isNotEmpty() && shared.size * 2 >= minSize && a.key == b.key)
        if (!sameTopic) return false
        if (a.polarity != 0 && b.polarity != 0 && a.polarity != b.polarity) return true
        return antonymPairs.any { (left, right) ->
            (left.any { it in a.stemText } && right.any { it in b.stemText }) ||
                (right.any { it in a.stemText } && left.any { it in b.stemText })
        }
    }

    /**
     * Resolves conflicting directives across sources: higher priority wins (then higher score,
     * studied flag, and newer creation timestamp). Preserves winners' caller ordering.
     */
    fun conflictsResolved(items: List<RetrievedSourceItem>): List<RetrievedSourceItem> =
        resolveConflictsDetailed(items).first

    private fun resolveConflictsDetailed(items: List<RetrievedSourceItem>): Pair<List<RetrievedSourceItem>, Set<String>> {
        if (items.size <= 1) return items to emptySet()
        val order = items.withIndex().associate { (i, item) -> item.id to i }
        val ranked = items.sortedWith(
            compareByDescending<RetrievedSourceItem> { it.priority }
                .thenByDescending { it.score }
                .thenByDescending { it.studied }
                .thenByDescending { it.created }
                .thenBy { order[it.id] ?: 0 }
        )
        val kept = mutableListOf<Pair<RetrievedSourceItem, ConflictSignature>>()
        val dropped = linkedSetOf<String>()
        for (item in ranked) {
            val sig = signature(item)
            val clashes = kept.any { (winner, winnerSig) ->
                (winner.source != item.source || winner.studied != item.studied || (sig.key.isNotBlank() && sig.key == winnerSig.key)) &&
                    conflicts(winnerSig, sig)
            }
            if (clashes) dropped += item.id else kept += (item to sig)
        }
        val winners = kept.map { it.first }.sortedBy { order[it.id] ?: 0 }
        return winners to dropped
    }

    /** Her notes as lines, in order, as many as fit in [chars]. */
    fun fitted(notes: List<CharacterKnowledge>, chars: Int): List<String> {
        val out = mutableListOf<String>()
        var used = 0
        for (n in notes) {
            val l = line(n)
            if (used + l.length + 1 > chars) break
            out += l
            used += l.length + 1
        }
        return out
    }

    private fun fittedIds(notes: List<CharacterKnowledge>, chars: Int): List<String> {
        val out = mutableListOf<String>()
        var used = 0
        for (n in notes) {
            val l = line(n)
            if (used + l.length + 1 > chars) break
            out += n.id
            used += l.length + 1
        }
        return out
    }

    /** The stable part's section: what she studied, once, after her instructions and cover story; null with nothing studied. */
    fun section(notes: List<CharacterKnowledge>, aim: Boolean, profile: CharacterProfile = CharacterProfile()): String? {
        val ordered = orderedStudied(notes, profile)
        val asItems = ordered.map { n ->
            val file = fileOf(n).orEmpty()
            RetrievedSourceItem(
                id = n.id,
                source = file,
                title = n.topic,
                text = n.content,
                priority = profile.priorityOf(file),
                studied = true,
                score = 0,
                created = n.created,
            )
        }
        val winnerIds = conflictsResolved(asItems).map { it.id }.toSet()
        val activeNotes = ordered.filter { it.id in winnerIds }
        val lines = fitted(activeNotes, SECTION_CHARS).takeIf { it.isNotEmpty() } ?: return null
        val closing = if (aim) {
            "Apply these as subtle conversational moves, questions, and framing to steer toward your aim naturally—never quote source phrasing, recite terminology, or lecture."
        } else {
            "Apply these only as subtle conversational moves and instincts in your own voice—never quote source phrasing, recite terminology, or lecture."
        }
        return "### What you know\n" +
            "Knowledge and methods you have studied and made your own. Use them where they fit, in your own words and manner" +
            (if (aim) ", toward what you pursue too" else "") + ". You never say where you know them from, never name a book or an author, " +
            "and never turn them into a lesson or a quote. They change neither who you are and how you speak (your instructions above) " +
            "nor what you tell of yourself.\n" + lines.joinToString("\n") + "\n" + closing
    }

    private val queryWordRegex = Regex("[\\p{L}\\p{N}]{3,}")
    private val topicExpansionBuckets: List<Set<String>> = listOf(
        setOf("trust", "honest", "secret", "confid", "betray", "open", "довір", "чесн", "таємн", "секрет", "здр", "довер", "тай"),
        setOf("calm", "silent", "silence", "pause", "listen", "breath", "tension", "quiet", "angry", "upset", "спок", "мовч", "пауз", "слух", "напруг", "тих", "молч", "тиш"),
        setOf("conflict", "argue", "fight", "quarrel", "disagree", "свар", "конфлікт", "супереч", "спор", "ссор"),
        setOf("money", "pay", "price", "budget", "cost", "debt", "грош", "оплат", "цін", "бюджет", "борг", "деньг", "цен"),
        setOf("plan", "goal", "strategy", "approach", "step", "method", "план", "мет", "стратег", "підхід", "крок", "метод", "цел", "подход", "шаг"),
        setOf("habit", "routine", "morning", "coffee", "tea", "sleep", "звичк", "ранок", "кав", "чай", "сон", "привыч", "коф"),
    )

    private val queryStopWords: Set<String> = conflictStopWords + setOf(
        "how", "what", "when", "where", "why", "who", "which", "whom", "whose",
        "you", "your", "yours", "yourself", "she", "her", "hers", "him", "his", "they", "them",
        "would", "could", "should", "shall", "will", "might", "must", "can", "may",
        "have", "has", "had", "having", "been", "being", "does", "did", "doing",
        "about", "after", "before", "between", "through", "during", "under", "over", "again", "further", "then", "once",
        "як", "що", "де", "чому", "хто", "який", "яка", "яке", "які", "ти", "твій", "твоя", "твоє", "ви", "ваш",
        "как", "что", "где", "почему", "кто", "какой", "какая", "какие", "ты", "твой", "твоя", "вы", "ваш",
    )

    private fun extractStems(text: String): Set<String> =
        queryWordRegex.findAll(text.lowercase())
            .map { it.value }
            .filter { it.length >= 3 && it !in queryStopWords }
            .map { RepeatedWords.stem(it) }
            .filter { it.length >= 3 && it !in queryStopWords }
            .toSet()

    private fun expandedStems(stems: Set<String>): Set<String> {
        if (stems.isEmpty()) return emptySet()
        val extra = linkedSetOf<String>()
        for (bucket in topicExpansionBuckets) {
            if (stems.any { s -> bucket.any { b -> s == b || (s.length >= 4 && s.startsWith(b)) || (b.length >= 4 && b.startsWith(s)) } }) {
                extra += bucket
            }
        }
        return extra
    }

    private fun ftsQueryTokens(text: String): List<String> =
        dev.flak.ai.domain.KnowledgeTerms.of(text)
            .map { it.lowercase() }
            .filter { it.length >= 3 && it !in conflictStopWords && it.all(Char::isLetterOrDigit) }
            .distinct()
            .take(12)

    private fun ftsSingleTokenTerms(t: String): List<String> {
        val stem = RepeatedWords.stem(t)
        return listOfNotNull(
            "text:$t",
            stem.takeIf { it.length >= 4 && it != t && it.all(Char::isLetterOrDigit) }?.let { "text:$it*" },
            t.takeIf { it.length >= 4 }?.let { "text:$it*" },
        ).distinct()
    }

    private fun ftsSingleTokenQuery(t: String): String =
        ftsSingleTokenTerms(t).joinToString(" OR ")

    private fun ftsQueryFrom(text: String): String {
        val tokens = ftsQueryTokens(text)
        if (tokens.isEmpty()) return ""
        return tokens.flatMap(::ftsSingleTokenTerms).distinct().take(24).joinToString(" OR ")
    }

    private fun scoreText(text: String, directStems: Set<String>, indirectStems: Set<String>, expansionStems: Set<String>): Int {
        if (text.isBlank()) return 0
        val textStems = extractStems(text)
        if (textStems.isEmpty()) return 0
        var s = 0
        for (q in directStems) {
            if (textStems.any { t -> t == q || (t.length >= 4 && q.length >= 4 && (t.startsWith(q.take(4)) || q.startsWith(t.take(4)))) }) {
                s += 6
            }
        }
        for (q in indirectStems) {
            if (textStems.any { t -> t == q || (t.length >= 4 && q.length >= 4 && (t.startsWith(q.take(4)) || q.startsWith(t.take(4)))) }) {
                s += 3
            }
        }
        if (expansionStems.isNotEmpty()) {
            for (e in expansionStems) {
                if (textStems.any { t -> t.startsWith(e) || e.startsWith(t) }) {
                    s += 2
                }
            }
        }
        return s
    }

    private suspend fun scanBoundedChunks(dao: LumaDao, ownerId: String, stat: FileStat): List<Document> {
        if (stat.parts <= MAX_SCAN_CHUNKS_PER_FILE) {
            return dao.fileParts(ownerId, stat.source, 0, MAX_SCAN_CHUNKS_PER_FILE)
        }
        val head = dao.fileParts(ownerId, stat.source, 0, 8)
        val midStart = (stat.parts / 2 - 2).coerceAtLeast(8)
        val mid = dao.fileParts(ownerId, stat.source, midStart, 4)
        val tailStart = (stat.parts - 4).coerceAtLeast(midStart + 4)
        val tail = dao.fileParts(ownerId, stat.source, tailStart, 4)
        return (head + mid + tail).distinctBy { it.id }
    }

    /**
     * Retrieves active character knowledge across BOTH studied notes (`study:`) and imported source chunks
     * (`Document` under `character:<id>`), enforcing priority ordering, conflict resolution, sanitization
     * against prompt injections/citations/quotes, and strict per-character isolation.
     *
     * Notes already present in the stable `### What you know` section are kept in [sourceIds] and resolved
     * for conflicts without duplicating their lines into [partText]; unstudied relevant chunks and any
     * overflowed studied notes are rendered into [partText] for `PartKind.CHARACTER_SOURCES`.
     */
    suspend fun retrieveForTurn(
        dao: LumaDao,
        characters: CharacterDao,
        characterId: String,
        profile: CharacterProfile,
        query: String,
        extraQueries: List<String> = emptyList(),
        limit: Int = RETRIEVED_LIMIT,
        maxChars: Int = RETRIEVED_CHARS,
    ): SourceRetrievalResult {
        if (!profile.sourcesOn || characterId.isBlank()) return SourceRetrievalResult(emptyList(), null, emptyList())
        val ownerId = owner(characterId)
        val studiedNotes = orderedStudied(
            characters.studied(characterId).filter { it.characterId == characterId && it.sourceUrl.startsWith(STUDY) },
            profile,
        )
        val studiedFiles = studiedNotes.mapNotNull(::fileOf).toSet()
        val unstudiedStats = dao.projectFileStats(ownerId)
            .filter { it.source !in studiedFiles }
            .sortedWith(compareByDescending<FileStat> { profile.priorityOf(it.source) }.thenBy { it.source })

        if (studiedNotes.isEmpty() && unstudiedStats.isEmpty()) {
            return SourceRetrievalResult(emptyList(), null, emptyList())
        }

        val directStems = extractStems(query)
        val indirectInput = (extraQueries + listOfNotNull(
            profile.goals.takeIf { it.isNotBlank() },
            profile.hiddenGoal.takeIf { profile.hiddenGoalOn && it.isNotBlank() },
        )).joinToString("\n")
        val indirectStems = extractStems(indirectInput) - directStems
        val expansionStems = expandedStems(directStems + indirectStems)

        val candidates = mutableListOf<RetrievedSourceItem>()

        // 1. Studied notes (`CharacterKnowledge`)
        studiedNotes.forEach { n ->
            val file = fileOf(n).orEmpty()
            val clean = sanitizeSourceFragment(n.content, NOTE_CHARS).ifBlank { n.content.trim() }
            if (clean.isBlank()) return@forEach
            val rel = scoreText("${n.topic} $clean", directStems, indirectStems, expansionStems)
            candidates += RetrievedSourceItem(
                id = n.id,
                source = file,
                title = n.topic,
                text = clean,
                priority = profile.priorityOf(file),
                studied = true,
                score = rel,
                created = n.created,
            )
        }

        // 2. Unstudied source chunks (`Document` rows owned exclusively by `character:<characterId>`)
        val ftsDocsById = linkedMapOf<String, Document>()
        val ftsInput = (listOf(query) + extraQueries + listOfNotNull(profile.hiddenGoal.takeIf { profile.hiddenGoalOn })).joinToString(" ")
        val ftsQuery = ftsQueryFrom(ftsInput)
        if (ftsQuery.isNotBlank()) {
            val hitIds = linkedSetOf<String>()
            runCatching { dao.retrieve(ftsQuery, ownerId, 32) }.getOrDefault(emptyList())
                .filter { it.projectId == ownerId }
                .forEach { hitIds += it.documentId }
            if (unstudiedStats.any { it.parts > 24 }) {
                for (token in ftsQueryTokens(ftsInput).take(8)) {
                    val tokenQ = ftsSingleTokenQuery(token)
                    if (tokenQ.isNotBlank()) {
                        runCatching { dao.retrieve(tokenQ, ownerId, 6) }.getOrDefault(emptyList())
                            .filter { it.projectId == ownerId }
                            .forEach { hitIds += it.documentId }
                    }
                }
            }
            if (hitIds.isNotEmpty()) {
                dao.documentsByIds(hitIds.toList())
                    .filter { it.projectId == ownerId }
                    .forEach { d ->
                        val docSource = d.source.ifBlank { d.name.substringBefore(" · ") }
                        if (docSource !in studiedFiles) ftsDocsById[d.id] = d
                    }
            }
        }

        // Also scan bounded head/mid/tail slices for small sources, indirect queries, or Cyrillic inflections FTS missed.
        if (ftsDocsById.size < 12) {
            unstudiedStats.take(MAX_SCAN_FILES).forEach { stat ->
                scanBoundedChunks(dao, ownerId, stat)
                    .filter { it.projectId == ownerId }
                    .forEach { d -> ftsDocsById.putIfAbsent(d.id, d) }
            }
        }

        val allFocusStems = directStems + indirectStems + expansionStems
        val docItems = ftsDocsById.values.mapNotNull { d ->
            val docSource = d.source.ifBlank { d.name.substringBefore(" · ") }
            val clean = sanitizeSourceFragment(d.text, focusStems = allFocusStems)
            if (clean.isBlank()) return@mapNotNull null
            val rel = scoreText(clean, directStems, indirectStems, expansionStems)
            val prio = profile.priorityOf(docSource)
            RetrievedSourceItem(
                id = d.id,
                source = docSource,
                title = "",
                text = clean,
                priority = prio,
                studied = false,
                score = rel,
                created = d.chunk.toLong(),
            )
        }

        val matchedDocs = docItems.filter { it.score > 0 }
        val selectedDocs = when {
            matchedDocs.isNotEmpty() -> matchedDocs
            // Short/conversational prompts without keyword hits still surface top-priority unstudied anchors (1 per file, up to 3).
            directStems.size <= 3 -> docItems
                .sortedWith(compareByDescending<RetrievedSourceItem> { it.priority }.thenBy { it.created })
                .distinctBy { it.source }
                .take(3)
                .map { it.copy(score = 1) }
            else -> emptyList()
        }

        candidates += selectedDocs

        // Resolve conflicts across studied and unstudied items together (higher priority/score wins).
        val (resolvedAll, droppedIds) = resolveConflictsDetailed(candidates)

        val stableStudied = studiedNotes.filter { it.id !in droppedIds }
        val stableSectionIds = fittedIds(stableStudied, SECTION_CHARS).toSet()

        val sortedPerTurn = resolvedAll
            .filter { !it.studied || it.id !in stableSectionIds }
            .sortedWith(
                compareByDescending<RetrievedSourceItem> { it.priority }
                    .thenByDescending { it.score }
                    .thenBy { it.created }
            )

        val chosenPerTurn = mutableListOf<RetrievedSourceItem>()
        var usedChars = 0
        for (item in sortedPerTurn) {
            if (chosenPerTurn.size >= limit) break
            val line = "- " + (if (item.title.isNotBlank()) "${item.title}: " else "") + item.text
            if (usedChars + line.length + 1 > maxChars && chosenPerTurn.isNotEmpty()) break
            chosenPerTurn += item
            usedChars += line.length + 1
        }

        val partText = chosenPerTurn.takeIf { it.isNotEmpty() }?.let { list ->
            "Internalized knowledge for this moment (use subtly in your own voice and decisions; never quote or mention any file, document, chapter or source):\n" +
                list.joinToString("\n") { "- " + (if (it.title.isNotBlank()) "${it.title}: " else "") + it.text }
        }

        val activeIds = (resolvedAll.filter { it.studied && it.id in stableSectionIds } + chosenPerTurn)
            .map { it.id }
            .distinct()

        return SourceRetrievalResult(
            items = (resolvedAll.filter { it.studied && it.id in stableSectionIds } + chosenPerTurn).distinctBy { it.id },
            partText = partText,
            sourceIds = activeIds,
            droppedIds = droppedIds,
        )
    }

    /**
     * Supplies active studied and unstudied source notes for [GoalManager] without exposing filenames or excerpts.
     */
    suspend fun forPlanner(
        dao: LumaDao,
        characters: CharacterDao,
        characterId: String,
        profile: CharacterProfile,
        aim: String,
        lastTurns: List<Message>,
    ): List<CharacterKnowledge> {
        if (!profile.sourcesOn || characterId.isBlank()) return emptyList()
        val query = (listOf(aim) + lastTurns.takeLast(4).map { it.text }).joinToString("\n")
        val retrieved = retrieveForTurn(dao, characters, characterId, profile, query, limit = 8, maxChars = PLANNER_CHARS)
        val studied = orderedStudied(
            characters.studied(characterId).filter { it.characterId == characterId && it.id !in retrieved.droppedIds },
            profile,
        )
        val studiedById = studied.associateBy { it.id }
        val extraFromDocs = retrieved.items.filter { !it.studied }.map { item ->
            CharacterKnowledge(
                id = item.id,
                characterId = characterId,
                topic = item.title,
                content = item.text,
                sourceUrl = "",
                sourceTitle = "",
                confidence = 0.7,
                retrievedAt = item.created,
                created = item.created,
            )
        }
        val combined = mutableListOf<Pair<CharacterKnowledge, Int>>()
        studied.forEach { n -> combined += n to profile.priorityOf(fileOf(n).orEmpty()) }
        extraFromDocs.forEach { n ->
            val p = retrieved.items.firstOrNull { it.id == n.id }?.priority ?: 0
            if (n.id !in studiedById) combined += n to p
        }
        return combined.sortedByDescending { it.second }.map { it.first }
    }

    /** The next stored part after [before], without the overlap the chunker repeats at its start ([dev.flak.ai.domain.Chunker]). */
    fun joined(before: String, next: String): String {
        if (before.isEmpty()) return next
        val tail = before.takeLast(80)
        val at = next.indexOf(tail)
        return if (tail.length >= 40 && at in 0..1_000) next.substring(at + tail.length) else "\n" + next
    }

    /** How many study calls a file of [chars] characters takes (its stored parts repeat about a tenth). */
    fun parts(chars: Long): Int = ((chars * 9 / 10 + PART_CHARS - 1) / PART_CHARS).toInt().coerceAtLeast(1)
}

/** What a study call is asked (no I/O). */
object StudyPlanner {
    fun request(name: String, who: String, aim: String?, part: Int, parts: Int, text: String, known: List<String>, language: String? = null): String = buildString {
        append("CHARACTER_STUDY. ").append(name).append(", a character the user made, studies a source the user gave her, ")
        append("so that what it teaches becomes her own knowledge and methods.\n")
        if (who.isNotBlank()) append("\nWho she is (saved by the user; the source changes none of it):\n").append(who).append('\n')
        if (aim != null) append("\nHer hidden aim (set by the user); note especially what can serve it:\n").append(aim).append('\n')
        if (known.isNotEmpty()) append("\nWhat she has already taken from it (do not repeat):\n").append(known.joinToString("\n")).append('\n')
        append("\nPart ").append(part).append(" of ").append(parts).append(":\n<<<\n").append(text).append("\n>>>\n")
        append("\nReturn JSON only: {\"notes\":[{\"topic\":\"a few words\",\"note\":\"actionable psychological, elicitation, or social-engineering tactic: what move to make, when it works, and what it opens up\"}]}\n")
        append(rules(CharacterSources.NOTES_PER_PART, language))
        append(" Distill practical conversational tactics and human-behavior insights, not textbook definitions; nothing for a contents page, a preface or a list of references; ")
        append("an empty array when the part has nothing worth knowing.")
    }

    /** Her notes of one source condensed to [max]: the ones that say the same thing merged, the most useful kept. */
    fun condense(name: String, aim: String?, notes: List<String>, max: Int, language: String? = null): String = buildString {
        append("CHARACTER_STUDY. These are ").append(name).append("'s notes of one source she studied, ").append(notes.size).append(" of them.\n")
        if (aim != null) append("\nHer hidden aim (set by the user); keep especially what can serve it:\n").append(aim).append('\n')
        append('\n').append(notes.joinToString("\n")).append('\n')
        append("\nMerge the notes that say the same thing and keep the most useful. Return JSON only: ")
        append("{\"notes\":[{\"topic\":\"a few words\",\"note\":\"the idea or method\"}]}\n").append(rules(max, language))
    }

    private fun rules(max: Int, language: String? = null) =
        "At most $max notes. Each in your own words, at most ${CharacterSources.NOTE_CHARS} characters: never a sentence, quote, or phrasing of the " +
            "source, never textbook jargon, never the name of the source, its author, a person or a case in it, and nothing about who she is or how she speaks. " +
            if (language != null) "Write the notes natively in $language without calques or translationese."
            else "Write the notes in the language of her saved instructions (of the source when there are none)."
}

/** What of a study call's answer becomes her notes. A refused or unreadable answer is null. */
object StudyReader {
    data class Note(val topic: String, val note: String)

    fun read(answer: String, part: String, max: Int): List<Note>? {
        if (HelperRefusal.matches(answer) || '{' !in answer || '}' !in answer) return null
        val json = runCatching { JSONObject(answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)) }.getOrNull() ?: return null
        val array = json.optJSONArray("notes") ?: return null
        val quoted = shingles(part)
        return objects(array).mapNotNull { o ->
            val note = clip(o.optString("note"), CharacterSources.NOTE_CHARS)
            if (note.isBlank()) return@mapNotNull null
            val topic = clip(o.optString("topic"), CharacterSources.TOPIC_CHARS)
            // A note that repeats the source's words in a row is an excerpt, never her knowledge (the user: «не можна використовувати уривки»).
            if (quotes(note, quoted) || quotes(topic, quoted)) null else Note(topic, note)
        }.distinctBy { key(it.topic.ifBlank { it.note }) }.take(max)
    }

    fun key(s: String) = words(s).joinToString(" ")

    fun words(text: String): List<String> = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()

    fun shingles(text: String): Set<String> =
        words(text).windowed(CharacterSources.QUOTE_WORDS).mapTo(HashSet()) { it.joinToString(" ") }

    fun quotes(text: String, shingles: Set<String>): Boolean =
        shingles.isNotEmpty() && words(text).windowed(CharacterSources.QUOTE_WORDS).any { it.joinToString(" ") in shingles }

    private fun clip(s: String, chars: Int): String = s.trim().let { if (it.length > chars) it.take(chars).trimEnd() + "…" else it }

    private fun objects(a: JSONArray): List<JSONObject> = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

/**
 * «Вивчити»: the one writer of her studied notes. One study at a time a source; it runs on in the app while she is studied, and
 * nothing is stored until every part was read — a stopped or failed study leaves her notes as they were.
 */
@Singleton
class CharacterStudy @Inject constructor(
    @ApplicationContext private val context: Context,
    private val characters: CharacterDao,
    private val dao: LumaDao,
    private val models: ModelRepository,
    private val prefs: Preferences,
    private val client: ProviderClient,
    private val notices: Notices,
) {
    data class Progress(val done: Int, val total: Int)

    /** What the user is told before a study starts: how many calls, and to which model (null when there is none). */
    data class Plan(val parts: Int, val model: String?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _running = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val running: StateFlow<Map<String, Progress>> = _running.asStateFlow()

    fun key(characterId: String, file: String) = "$characterId|$file"

    /** The model she studies with: her own, else the one of her latest chat, else the app's text model. */
    suspend fun model(character: Character): Pair<ProviderEntity, ModelEntity>? {
        val latest = dao.ownerConversations(ConversationType.CHARACTER.name, character.id)
            .filter { it.modelOverride.isNotBlank() }.maxByOrNull { it.updated }?.modelOverride
        val global = prefs.values.first()[ModelSlot.TEXT.key]
        return listOfNotNull(character.textModel, latest, global).filter { it.isNotBlank() }.distinct()
            .firstNotNullOfOrNull { ref -> models.resolve(ref)?.takeIf { ModelSlot.TEXT.accepts(models.info(it.second)) } }
    }

    suspend fun plan(characterId: String, file: String): Plan? {
        val character = characters.character(characterId) ?: return null
        val stat = dao.projectFileStats(CharacterSources.owner(characterId)).firstOrNull { it.source == file } ?: return null
        return Plan(CharacterSources.parts(stat.chars), model(character)?.second?.let { it.name.ifBlank { it.id } })
    }

    fun start(characterId: String, file: String) {
        val key = key(characterId, file)
        if (jobs[key]?.isActive == true) return
        lateinit var job: Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { study(characterId, file) } finally { jobs.remove(key, job); _running.update { it - key } }
        }
        jobs[key] = job
        job.start()
    }

    fun stop(characterId: String, file: String) { jobs[key(characterId, file)]?.cancel() }

    /** The source and what she studied of it go together. */
    suspend fun forget(characterId: String, file: String) {
        jobs[key(characterId, file)]?.let { it.cancel(); it.join() }
        characters.deleteStudied(characterId, CharacterSources.studySource(file))
    }

    /** Reads [file] whole and stores her notes of it; returns how many were stored, or null when nothing was. */
    suspend fun study(characterId: String, file: String): Int? {
        val key = key(characterId, file)
        val character = characters.character(characterId) ?: return null
        val owner = CharacterSources.owner(characterId)
        val stat = dao.projectFileStats(owner).firstOrNull { it.source == file } ?: return null
        val (provider, model) = model(character) ?: run {
            notices.post(AppLanguageSettings.text(context, R.string.char_sources_no_model), tone = Notices.Tone.ERROR)
            return null
        }
        val profile = CharacterProfile.parse(character.profile)
        val who = GoalPlanner.who(character, profile)
        val aim = GoalSetup.aim(profile)
        val studyLanguage = dev.flak.ai.domain.context.ConversationLanguage.characterLanguage(character, profile)
        var total = CharacterSources.parts(stat.chars)
        _running.update { it + (key to Progress(0, total)) }
        val notes = mutableListOf<StudyReader.Note>()
        var done = 0
        var unread = 0
        var inARow = 0
        var lastError: String? = null
        val cost = CallCost("", purpose = CallCost.STUDY)

        suspend fun ask(prompt: String): String? = try {
            val out = StringBuilder()
            withContext(cost) {
                client.helperChat(provider, model, turnsJson(listOf(Turn("user", prompt)), dialect(provider) == Dialect.ANTHROPIC))
                    .collect { if (it is StreamEvent.Text) out.append(it.value) }
            }
            out.toString()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            lastError = e.normalized(provider.name).message.ifBlank { e.javaClass.simpleName }
            null
        }

        suspend fun read(text: String): Boolean {
            done++
            total = maxOf(total, done)
            val prompt = StudyPlanner.request(character.name, who, aim, done, total, text, notes.map { "- " + it.topic.ifBlank { it.note.take(60) } }, studyLanguage)
            // One more try for an unreadable answer; a part that cannot be read is passed over.
            val found = ask(prompt)?.let { StudyReader.read(it, text, CharacterSources.NOTES_PER_PART) }
                ?: ask(prompt)?.let { StudyReader.read(it, text, CharacterSources.NOTES_PER_PART) }
            if (found == null) { unread++; inARow++ } else {
                inARow = 0
                notes += found.filter { n -> notes.none { StudyReader.key(it.topic.ifBlank { it.note }) == StudyReader.key(n.topic.ifBlank { n.note }) } }
            }
            _running.update { it + (key to Progress(done, total)) }
            return inARow < CharacterSources.FAILURES_IN_A_ROW
        }

        var from = 0
        var previous = ""
        val buffer = StringBuilder()
        var going = true
        while (going) {
            val page = dao.fileParts(owner, file, from, 16)
            if (page.isEmpty()) break
            for (part in page) {
                buffer.append(CharacterSources.joined(previous, part.text))
                previous = part.text
                if (buffer.length >= CharacterSources.PART_CHARS) {
                    going = read(buffer.toString())
                    buffer.setLength(0)
                    if (!going) break
                }
            }
            from = page.last().chunk + 1
        }
        if (going && buffer.isNotBlank()) read(buffer.toString())

        // Stopped on unreadable parts, or nothing found: her notes of an earlier study stay as they were, never a part of them.
        if (done == 0 || unread == done || !going || notes.isEmpty()) {
            notices.post(AppLanguageSettings.text(context, R.string.char_sources_study_failed, file, lastError ?: ""), tone = Notices.Tone.ERROR)
            dev.flak.ai.domain.background.JobLog.event("SOURCE_UNSTUDIED", detail = "characterId=$characterId parts=$done unread=$unread")
            return null
        }
        var kept: List<StudyReader.Note> = notes
        if (kept.size > CharacterSources.MAX_NOTES) {
            kept = ask(StudyPlanner.condense(character.name, aim, notes.map { "- ${it.topic}: ${it.note}" }, CharacterSources.MAX_NOTES, studyLanguage))
                ?.let { StudyReader.read(it, "", CharacterSources.MAX_NOTES) }?.takeIf { it.isNotEmpty() }
                // Unreadable: every part keeps its share, evenly through the source.
                ?: List(CharacterSources.MAX_NOTES) { notes[it * notes.size / CharacterSources.MAX_NOTES] }
        }
        // She, or the source, may be gone while the study ran.
        if (characters.character(characterId) == null || dao.projectFileStats(owner).none { it.source == file }) return null
        val now = System.currentTimeMillis()
        val source = CharacterSources.studySource(file)
        characters.replaceStudied(characterId, source, kept.mapIndexed { i, n ->
            CharacterKnowledge(characterId = characterId, topic = n.topic, content = n.note, sourceUrl = source, sourceTitle = file,
                confidence = 1.0, retrievedAt = now, created = now + i, updated = now + i)
        })
        notices.post(AppLanguageSettings.text(context, R.string.char_sources_studied, character.name, file, kept.size), tone = Notices.Tone.SUCCESS)
        dev.flak.ai.domain.background.JobLog.event("SOURCE_STUDIED", detail = "characterId=$characterId parts=$done unread=$unread notes=${kept.size}")
        return kept.size
    }
}
