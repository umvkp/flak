package dev.flak.ai.domain.visual

import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.VisualDao
import dev.flak.ai.domain.character.VisualScene
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray

/** Successful images in one conversation, oldest first. Tags come from delivered snapshots. */
data class VisualCandidate(val image: String, val snapshotId: String, val context: String, val tags: String, val characterId: String? = null)

data class VisualSource(val field: String, val candidate: VisualCandidate)

data class VisualSelection(val primary: VisualCandidate?, val sources: List<VisualSource>, val explicit: Boolean, val source: String, val history: List<VisualCandidate> = emptyList())

class ImageReferentMissing(message: String) : IllegalArgumentException(message)

/** Resolves references against delivered images only. Explicit misses are errors, never "latest". */
object ImageReferentResolver {
    private val imageWord = "(?:image|photo|picture|shot|фото|зображенн[\\p{L}]*|світлин[\\p{L}]*|кадр[\\p{L}]*|знім[\\p{L}]*)"
    private val absoluteAfter = Regex("(?iu)$imageWord\\s*(?:№|#)?\\s*(\\d+)")
    private val absoluteBefore = Regex("(?iu)(?<![\\p{L}\\d])(\\d+)(?:st|nd|rd|th|-?(?:й|ий|а|е|ге|те))?\\s*$imageWord")
    private val wordOrdinal = listOf(
        Regex("(?iu)(перш[\\p{L}]*|first)") to 1,
        Regex("(?iu)(друг[\\p{L}]*|second)") to 2,
        Regex("(?iu)(трет[\\p{L}]*|third)") to 3,
        Regex("(?iu)(четверт[\\p{L}]*|fourth)") to 4,
        Regex("(?iu)(п.ят[\\p{L}]*|fifth)") to 5,
    )
    private val latest = Regex("(?iu)(?<![\\p{L}])(останн[\\p{L}]*|найновіш[\\p{L}]*|latest|newest)(?![\\p{L}])")
    private val previous = Regex("(?iu)(?<![\\p{L}])(попередн[\\p{L}]*|минул[\\p{L}]*|previous|prior|earlier)(?![\\p{L}])")
    private val penultimate = Regex("(?iu)(?<![\\p{L}])(передостанн[\\p{L}]*|penultimate|second[- ]to[- ]last)(?![\\p{L}])")
    private val ago = Regex("(?iu)(\\d+|one|two|three|four|five|одне|два|дві|три|чотири|п.ять)\\s+(?:images?|photos?|pictures?|зображенн[\\p{L}]*|фото|кадр[\\p{L}]*)\\s+(?:ago|тому|назад)")
    private val fieldSource = Regex("(?iu)(pose|posture|clothes|clothing|outfit|lighting|background|style|face(?:/style)?|поз[уаи]|одяг|вбрання|освітлення|фон|стиль|обличчя(?:/стиль)?)\\s+(?:from|з|із)\\s+([^,;]+)")
    private val semanticCue = Regex("(?iu)($imageWord\\s+(?:from|in|with|at|з|із|у|в|на)|(?:the|that|той|те|ту|це)\\s+(?:[\\p{L}]+\\s+){0,3}$imageWord|selfie\\s+(?:from|in|at)|селфі\\s+(?:з|із|у|в|на)|one\\s+(?:in|with|at|from)|(?:той|те|ту)\\s*,?\\s*де)")
    private val selfie = Regex("(?iu)(selfie|селфі)")
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val noise = setOf("the", "a", "an", "one", "in", "with", "at", "from", "of", "to", "use", "make", "edit", "take", "that", "this", "photo", "image", "picture", "shot", "self", "variant", "pose", "posture", "clothes", "clothing", "outfit", "latest", "previous", "and", "for", "show", "фото", "той", "та", "те", "ту", "де", "цей", "цю", "це", "з", "із", "у", "в", "на", "від", "зроби", "поверни", "використай", "позу", "одяг", "варіант")

    fun hasTargetedReference(text: String): Boolean =
        fieldSource.containsMatchIn(text) || absoluteAfter.containsMatchIn(text) || absoluteBefore.containsMatchIn(text) || latest.containsMatchIn(text) || previous.containsMatchIn(text) || penultimate.containsMatchIn(text) || ago.containsMatchIn(text) || semanticCue.containsMatchIn(text)

    /** Creating a new scene with a descriptive noun is not a pointer into image history. */
    fun isFreshDescription(text: String): Boolean =
        (Regex("(?iu)^\\s*(?:а\\s+)?(?:тепер\\s+)?(?:фото|зображення|photo|image)\\s+(?:з|із|у|в|на|from|in|at)(?![\\p{L}])").containsMatchIn(text) &&
            TurnConstraints.from(text).hasSceneChange &&
            !Regex("(?iu)(?<![\\p{L}])(той|те|ту|цей|це|that|this|the one)(?![\\p{L}])").containsMatchIn(text)) ||
        Regex("(?iu)^\\s*(?:а\\s+)?(?:тепер\\s+)?(зроби|зробити|створи|створити|намалюй|намалювати|згенеруй|згенерувати|покажи|показати|скинь|скидай|зніми|сфоткай|сфотографувати|make|create|draw|generate|show|send|take)(?![\\p{L}\\p{N}])").containsMatchIn(text) &&
            !Regex("(?iu)(?<![\\p{L}])(цей|ця|це|цю|той|та|те|ту|that|this|the one|як на|like the)(?![\\p{L}])").containsMatchIn(text) &&
            !fieldSource.containsMatchIn(text) && !absoluteAfter.containsMatchIn(text) && !absoluteBefore.containsMatchIn(text) &&
            !latest.containsMatchIn(text) && !previous.containsMatchIn(text) && !penultimate.containsMatchIn(text) && !ago.containsMatchIn(text)

    private fun number(raw: String): Int? = raw.toIntOrNull() ?: when (raw.lowercase()) {
        "one", "одне" -> 1; "two", "два", "дві" -> 2; "three", "три" -> 3; "four", "чотири" -> 4; "five", "п'ять", "п’ять" -> 5; else -> null
    }

    private fun tokens(text: String): Set<String> = words.findAll(text.lowercase()).map { it.value }.filter { it !in noise && it.length >= 3 }.map { word ->
        if (word.first() in 'а'..'я' && word.length >= 5) word.take(4)
        else if (word.length > 5) word.take(5) else word
    }.toSet()

    /** [history] is chronological, so image 2 is absolute; "second variant" uses [lastBatch]. */
    fun select(text: String, active: String?, lastBatch: List<String>, history: List<VisualCandidate>): VisualSelection {
        val byImage = history.associateBy { it.image }
        val activeCandidate = active?.let { byImage[it] ?: VisualCandidate(it, "", "{}", "") }
        fun resolve(part: String): Pair<VisualCandidate, String>? {
            val t = part.trim()
            val list = if (selfie.containsMatchIn(t)) history.filter { selfie.containsMatchIn(it.tags) } else history
            val absolute = absoluteAfter.find(t)?.groupValues?.get(1)?.toIntOrNull() ?: absoluteBefore.find(t)?.groupValues?.get(1)?.toIntOrNull()
            if (absolute != null) return (list.getOrNull(absolute - 1) ?: throw ImageReferentMissing("Зображення №$absolute не знайдено серед успішних зображень цього чату")) to "ABSOLUTE_ORDINAL"
            val word = wordOrdinal.firstOrNull { it.first.containsMatchIn(t) }
            if (word != null && Regex("(?iu)(варіант|variant|з них|of them|оцей|оця|цей)").containsMatchIn(t) && lastBatch.size > 1)
                return (lastBatch.getOrNull(word.second - 1)?.let { byImage[it] } ?: throw ImageReferentMissing("Варіант №${word.second} не знайдено")) to "BATCH_ORDINAL"
            if (word != null && (Regex("(?iu)$imageWord").containsMatchIn(t) || t.trim().split(Regex("\\s+")).size <= 2))
                return (list.getOrNull(word.second - 1) ?: throw ImageReferentMissing("Зображення №${word.second} не знайдено")) to "ABSOLUTE_ORDINAL"
            if (penultimate.containsMatchIn(t)) return (list.getOrNull(list.size - 2) ?: throw ImageReferentMissing("Передостаннє зображення не знайдено")) to "PENULTIMATE"
            ago.find(t)?.let { match ->
                val steps = number(match.groupValues[1]) ?: throw ImageReferentMissing("Не можу визначити кількість зображень назад")
                val anchor = active?.let { key -> list.indexOfLast { it.image == key }.takeIf { it >= 0 } } ?: list.lastIndex
                return (list.getOrNull(anchor - steps) ?: throw ImageReferentMissing("У цьому чаті немає зображення на $steps кроки раніше")) to "RELATIVE_OFFSET"
            }
            if (latest.containsMatchIn(t)) return (list.lastOrNull() ?: throw ImageReferentMissing("У цьому чаті ще немає успішного зображення")) to "LATEST"
            if (previous.containsMatchIn(t)) {
                val anchor = active?.let { key -> list.indexOfLast { it.image == key }.takeIf { it >= 0 } } ?: list.lastIndex
                return (list.getOrNull(anchor - 1) ?: throw ImageReferentMissing("Попереднє успішне зображення не знайдено")) to "PREVIOUS"
            }
            if (Regex("(?iu)$imageWord\\s+до\\s+цього").containsMatchIn(t)) {
                val anchor = active?.let { key -> list.indexOfLast { it.image == key }.takeIf { it >= 0 } } ?: list.lastIndex
                return (list.getOrNull(anchor - 1) ?: throw ImageReferentMissing("Попереднє успішне зображення не знайдено")) to "PREVIOUS"
            }
            if (isFreshDescription(t)) return null
            if (!semanticCue.containsMatchIn(t)) return null
            if (history.isEmpty() && !Regex("(?iu)(?<![\\p{L}])(те|той|ту|this|that|the one)(?![\\p{L}])").containsMatchIn(t)) return null
            if (Regex("(?iu)^\\s*(?:а\\s+)?тепер\\s+$imageWord\\s+(?:з|із|у|в|на|from|in|at)").containsMatchIn(t)) return null
            val wanted = tokens(t)
            if (wanted.isEmpty()) return null
            val scored = list.map { candidate -> candidate to wanted.intersect(tokens(candidate.tags)).size }.filter { it.second > 0 }.sortedByDescending { it.second }
            if (scored.isEmpty()) throw ImageReferentMissing("Не знайшла зображення за описом «$t» у цьому чаті")
            if (scored.size > 1 && scored[0].second == scored[1].second) throw ImageReferentMissing("За описом «$t» підходять кілька зображень; уточніть номер або деталь")
            return scored[0].first to "SEMANTIC"
        }

        val sources = fieldSource.findAll(text).map { match ->
            val field = when (match.groupValues[1].lowercase()) {
                "clothes", "clothing", "outfit", "одяг", "вбрання" -> "CLOTHING"
                "pose", "posture", "позу", "поза", "пози" -> "POSE"
                "background", "фон" -> "BACKGROUND"
                "lighting", "освітлення" -> "LIGHTING"
                "face", "обличчя" -> "FACE"
                "face/style", "обличчя/стиль" -> "FACE_STYLE"
                else -> "STYLE"
            }
            val found = resolve(match.groupValues[2]) ?: throw ImageReferentMissing("Не можу визначити джерело для $field")
            VisualSource(field, found.first)
        }.toList()
        if (sources.isNotEmpty()) {
            val first = fieldSource.find(text)!!
            val base = resolve(text.substring(0, first.range.first))?.first ?: sources.first().candidate
            return VisualSelection(base, sources, true, "MULTI_SOURCE")
        }
        val found = resolve(text)
        return if (found != null) VisualSelection(found.first, emptyList(), true, found.second)
        else VisualSelection(activeCandidate, emptyList(), false, "ACTIVE_IMAGE")
    }

    /** Compatibility for existing single-batch callers and tests. */
    fun resolve(text: String, active: String?, lastBatch: List<String>, successfulHistory: List<String> = emptyList()): String? {
        if (previous.containsMatchIn(text)) return successfulHistory.firstOrNull { it != active } ?: active
        if (lastBatch.size > 1) {
            val ordinal = wordOrdinal.firstOrNull { it.first.containsMatchIn(text) }?.second
            if (ordinal != null) return lastBatch.getOrNull(ordinal - 1) ?: active
        }
        return active
    }
}

/** One read path shared by prompt assembly and both image pipelines. */
@Singleton
class VisualReferenceHistory @Inject constructor(private val dao: LumaDao, private val visual: VisualDao) {
    suspend fun resolve(conversation: Conversation, text: String, characterOnly: Boolean = false): VisualSelection {
        val state = visual.state(conversation.id)
        val snapshots = if (ImageReferentResolver.hasTargetedReference(text) && !ImageReferentResolver.isFreshDescription(text)) visual.allSnapshots(conversation.id)
        else visual.snapshots(conversation.id, 10).asReversed().let { recent ->
            val active = state?.activeSnapshotId?.takeIf { id -> recent.none { it.id == id } }?.let { visual.snapshot(it) }
            if (active == null) recent else listOf(active) + recent
        }
        val history = buildList {
            snapshots.forEach { snapshot ->
                if (conversation.kind == ConversationType.CHARACTER && (snapshot.characterId != null && snapshot.characterId != conversation.ownerId || characterOnly && snapshot.characterId != conversation.ownerId)) return@forEach
                val message = dao.message(snapshot.messageId) ?: return@forEach
                if (message.status != "Completed" || message.images == "[]") return@forEach
                val request = snapshot.requestMessageId.takeIf { it.isNotBlank() }?.let { dao.message(it) }?.text.orEmpty()
                val ids = runCatching { JSONArray(snapshot.images) }.getOrDefault(JSONArray())
                repeat(ids.length()) { i ->
                    val image = dao.image(ids.optString(i)) ?: return@repeat
                    if (!java.io.File(image.path).isFile) return@repeat
                    add(VisualCandidate("${image.mime}|${image.path}", snapshot.id, snapshot.context, listOf(snapshot.subject, snapshot.context, request).joinToString(" "), snapshot.characterId))
                }
            }
        }
        val batch = snapshots.lastOrNull { it.id == state?.activeSnapshotId }?.let { snapshot ->
            val ids = runCatching { JSONArray(snapshot.images) }.getOrDefault(JSONArray())
            (0 until ids.length()).mapNotNull { i -> dao.image(ids.optString(i))?.let { "${it.mime}|${it.path}" } }
        }.orEmpty()
        val choice = ImageReferentResolver.select(text, state?.activeImage?.takeIf { java.io.File(it.substringAfter('|')).isFile }, batch, history)
        val delta = TurnConstraints.from(text).takeIf { TurnConstraints.isCorrection(text) }
        val primary = choice.primary?.let { candidate ->
            val active = candidate.snapshotId == state?.activeSnapshotId
            val context = if (conversation.kind == ConversationType.CHARACTER && candidate.characterId != null) {
                val original = runCatching { org.json.JSONObject(candidate.context) }.getOrDefault(org.json.JSONObject())
                val scene = VisualScene.parse(if (active && !state?.scene.isNullOrBlank()) state!!.scene else candidate.context)
                (delta?.scene(scene) ?: scene).toJson().put("photoType", original.optString("photoType")).put("style", original.optString("style")).toString()
            } else {
                val base = if (active && !state?.context.isNullOrBlank()) state!!.context else candidate.context
                (delta?.visual(VisualContext.parse(base)) ?: VisualContext.parse(base)).toJson().toString()
            }
            candidate.copy(context = context)
        }
        return choice.copy(primary = primary, history = history)
    }
}
