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

class ImageReferentMissing(
    message: String,
    val ambiguous: Boolean = false,
    val candidateIds: List<String> = emptyList(),
) : IllegalArgumentException(message)

/** Resolves references against delivered images only. Explicit misses are errors, never "latest". */
object ImageReferentResolver {
    private val imageWord = "(?:image|photo|picture|shot|фото|зображенн[\\p{L}]*|світлин[\\p{L}]*|кадр[\\p{L}]*|знім[\\p{L}]*)"
    private val absoluteAfter = Regex("(?iu)$imageWord\\s*(?:№|#)?\\s*(\\d+)")
    // Z4-01: a bare number before the word is a count («скинь 2 фото», "send me 2 photos"), never a picture's number: only an
    // ordinal («2-ге фото», "2nd photo") or «№2 фото» points at one.
    private val absoluteBefore = Regex("(?iu)(?:(?:№|#)\\s*(\\d+)|(?<![\\p{L}\\d])(\\d+)(?:st|nd|rd|th|-?(?:й|ий|ій|а|е|є|ге|те|тє)))\\s*$imageWord")
    private val wordOrdinal = listOf(
        Regex("(?iu)(?<![\\p{L}\\p{N}])(перш[\\p{L}]*|first)(?![\\p{L}\\p{N}])") to 1,
        Regex("(?iu)(?<![\\p{L}\\p{N}])(друг[\\p{L}]*|second)(?![\\p{L}\\p{N}])") to 2,
        Regex("(?iu)(?<![\\p{L}\\p{N}])(трет[\\p{L}]*|third)(?![\\p{L}\\p{N}])") to 3,
        Regex("(?iu)(?<![\\p{L}\\p{N}])(четверт[\\p{L}]*|fourth)(?![\\p{L}\\p{N}])") to 4,
        Regex("(?iu)(?<![\\p{L}\\p{N}])(п.ят[\\p{L}]*|fifth)(?![\\p{L}\\p{N}])") to 5,
    )
    /**
     * An ordinal that names a picture stands next to the picture's word: «перше фото», «друге зображення», "the second shot", «фото
     * друге», "photo #3 … ". Far from it, the word is the description's own: «(this framing comes first)» … «shot from a step back» made a
     * described new picture an edit of the chat's first picture (defect `main-image-prompt-ordinal-word`, Pixel 10, 8.6.2, 13.11 05:41).
     */
    private fun ordinalPicture(ordinal: Regex): Regex {
        val word = ordinal.pattern.removePrefix("(?iu)")
        return Regex("(?iu)$word(?:\\s+[\\p{L}'’]+)?\\s+$imageWord|$imageWord\\s+(?:№\\s*|#\\s*)?$word")
    }
    private val wordOrdinalPicture = wordOrdinal.map { (r, n) -> ordinalPicture(r) to n }
    private val latest = Regex("(?iu)(?<![\\p{L}])(останн[\\p{L}]*|найновіш[\\p{L}]*|latest|newest)(?![\\p{L}])")
    private val previous = Regex("(?iu)(?<![\\p{L}])(попередн[\\p{L}]*|минул[\\p{L}]*|previous|prior|earlier)(?![\\p{L}])")
    private val penultimate = Regex("(?iu)(?<![\\p{L}])(передостанн[\\p{L}]*|penultimate|second[- ]to[- ]last)(?![\\p{L}])")
    private val ago = Regex("(?iu)(\\d+|one|two|three|four|five|одне|два|дві|три|чотири|п.ять)\\s+(?:images?|photos?|pictures?|зображенн[\\p{L}]*|фото|кадр[\\p{L}]*)\\s+(?:ago|тому|назад)")
    private val fieldSource = Regex("(?iu)(pose|posture|clothes|clothing|outfit|lighting|background|style|face(?:/style)?|поз[уаи]|одяг|вбрання|освітлення|фон|стиль|обличчя(?:/стиль)?)\\s+(?:from|з|із)\\s+([^,;]+)")
    private val semanticCue = Regex("(?iu)($imageWord\\s+(?:from|in|with|at|з|із|у|в|на)(?![\\p{L}])|(?:the|that|той|те|ту|це)\\s+(?:[\\p{L}]+\\s+){0,3}$imageWord|selfie\\s+(?:from|in|at)(?![\\p{L}])|селфі\\s+(?:з|із|у|в|на)(?![\\p{L}])|one\\s+(?:in|with|at|from)(?![\\p{L}])|(?:той|те|ту)\\s*,?\\s*де)")
    private val deicticImage = Regex("(?iu)(?<![\\p{L}\\p{N}])(це|цей|ця|цю|цього|цьому|цієї|цім|те|той|та|ту|того|тому|тієї|this|that|these|those)\\s+(?:(?:саме|самий|сама|саму|самого|same|exact)\\s+)?$imageWord(?![\\p{L}\\p{N}])")
    /**
     * «це буде наша фоточка», "that is the photo": a demonstrative followed by a linking verb is the sentence's subject, never a pointer at
     * an older photo (Pixel 10, 8.5.3, 2026-11-11 13:29: «а попу покажеш?) це буде наша фоточка)» — the decision's GENERATE_NEW stopped at
     * «Уточніть зображення» between two older photos).
     */
    private const val COPULA = "(?:буде|будуть|був|була|було|були|є|стане|станемо|is|was|will|would|'s)(?![\\p{L}])"
    /** A demonstrative phrase naming an existing artifact ("те фото з кухні", "the studio photo"),
     * left-bounded so the "те" inside "романтичне" cannot fake a pointer. */
    private val demonstrativeCue = Regex("(?iu)(?<![\\p{L}])(?:the|that|той|те|ту|це)\\s+(?!$COPULA)(?:[\\p{L}]+\\s+){0,3}$imageWord")
    private val visualQualifier = Regex("(?iu)(?<![\\p{L}])(де|where|with|in|at|from|з|із|у|в|на)(?![\\p{L}])")
    private val selfie = Regex("(?iu)(selfie|селфі)")
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val noise = setOf("the", "a", "an", "one", "in", "with", "at", "from", "of", "to", "use", "make", "edit", "take", "that", "this", "photo", "image", "picture", "shot", "self", "selfie", "variant", "pose", "posture", "clothes", "clothing", "outfit", "latest", "previous", "and", "for", "show", "фото", "селфі", "той", "та", "те", "ту", "де", "цей", "цю", "це", "з", "із", "у", "в", "на", "від", "зроби", "поверни", "використай", "позу", "одяг", "варіант")

    /** «останнє фото», "the previous shot", «кадр попередній»: the position stands by the picture's word. */
    private val positionedPicture = listOf(latest, previous, penultimate).map { ordinalPicture(it) }

    /**
     * [hasTargetedReference] that is about a picture. «Останні», "latest" or «попередній» alone is said of news, prices and letters
     * (RTE-01): without the picture's word it points at one only in a few words right after it ([afterImage]).
     */
    fun pointsAtPicture(text: String, afterImage: Boolean): Boolean =
        fieldSource.containsMatchIn(text) || absoluteAfter.containsMatchIn(text) || absoluteBefore.containsMatchIn(text) || ago.containsMatchIn(text) ||
            deicticImage.containsMatchIn(text) || semanticCue.containsMatchIn(text) || positionedPicture.any { it.containsMatchIn(text) } ||
            afterImage && hasTargetedReference(text) && text.trim().split(Regex("\\s+")).size <= 4

    fun hasTargetedReference(text: String): Boolean =
        fieldSource.containsMatchIn(text) || absoluteAfter.containsMatchIn(text) || absoluteBefore.containsMatchIn(text) || latest.containsMatchIn(text) || previous.containsMatchIn(text) || penultimate.containsMatchIn(text) || ago.containsMatchIn(text) || deicticImage.containsMatchIn(text) || semanticCue.containsMatchIn(text)

    fun pointsToAttachedImage(text: String): Boolean = deicticImage.containsMatchIn(text) &&
        !fieldSource.containsMatchIn(text) && !absoluteAfter.containsMatchIn(text) && !absoluteBefore.containsMatchIn(text) &&
        !latest.containsMatchIn(text) && !previous.containsMatchIn(text) && !penultimate.containsMatchIn(text) && !ago.containsMatchIn(text)

    /**
     * What may come before the request's verb: an address («Галь,», «Сонце моє,») and politeness
     * («будь ласка», «ну», «давай»). Anchoring the verb at the very start made «Галь, скинь фото в
     * маєчці» a pointer into history, and FlaK stopped on an ambiguous referent.
     */
    private const val LEAD = "^\\s*(?:[\\p{L}\\p{N}'’]+(?:\\s+[\\p{L}\\p{N}'’]+){0,2}\\s*[,!]\\s*)*(?:(?:будь\\s+ласка|пожалуйста|please|ну|давай|а)\\s*,?\\s+)*"

    /**
     * A request for a new image, wherever its verb stands: «Character 2 зроби фото…» (an address without a
     * comma), «фото в бікіні на пляжі зроби», «можеш зробити…», «хочу фото…», ru and en. The verb
     * used to be anchored after an optional «Ім'я,» at the very start, so «Character 2 зроби фото в бікіні на
     * пляжі» became a pointer into history and stopped on «кілька зображень підходять» (device).
     */
    private val creation = Regex("(?iu)(?<![\\p{L}\\p{N}])(?:зроби|зробіть|зробити|зробиш|створи|створіть|створити|намалюй|намалювати|згенеруй|згенерувати|покажи|покажіть|показати|скинь|скиньте|скидай|скинеш|кинь|надішли|надішліть|пришли|відправ|зніми|зняти|сфоткай|сфоткайся|сфоткати|сфотографуй|сфотографуйся|сфотографувати|хочу|хочеться|хотів би|хотіла б|" +
        "сделай|сделать|сделаешь|создай|нарисуй|сгенерируй|покажи|скинь|пришли|отправь|сними|сфоткай|сфоткайся|сфотографируй|хочу|" +
        "make|create|draw|generate|render|show|send|take|snap|shoot|i want|i'd like|give me)(?![\\p{L}\\p{N}])")
    /** Words that name an artifact already in the chat; with them a request edits or reuses it. */
    private val pointerWord = Regex("(?iu)(?<![\\p{L}])(цей|ця|це|цю|цього|цьому|цієї|той|та|те|ту|того|тому|тієї|этот|эта|это|эту|тот|та|ту|that|this|the one|як на|как на|like the|like in)(?![\\p{L}])")

    private fun pointsByPosition(text: String) = fieldSource.containsMatchIn(text) || absoluteAfter.containsMatchIn(text) || absoluteBefore.containsMatchIn(text) ||
        latest.containsMatchIn(text) || previous.containsMatchIn(text) || penultimate.containsMatchIn(text) || ago.containsMatchIn(text) ||
        // IMG-136: one reading of «does an ordinal name a picture» — next to the picture's word, or a bare one- or two-word turn.
        wordOrdinalPicture.any { it.first.containsMatchIn(text) } || text.trim().split(Regex("\\s+")).size <= 2 && wordOrdinal.any { it.first.containsMatchIn(text) }

    /** Creating a new scene with a descriptive noun is not a pointer into image history. */
    fun isFreshDescription(text: String): Boolean =
        (Regex("(?iu)$LEAD(?:тепер\\s+|(?:красив|гарн|класн|чудов|супер|крут|мил|ніжн|гаряч|nice|good|great|beautiful|lovely|cute|hot|amazing|pretty)\\p{L}*\\s+)?(?:фото|зображення|photo|image)\\s+(?:з|із|у|в|на|from|in|at)(?![\\p{L}])").containsMatchIn(text) &&
            TurnConstraints.from(text).hasSceneChange &&
            !Regex("(?iu)(?<![\\p{L}])(той|те|ту|цей|це|твоє|твою|своє|моє|that|this|the one|your|my)(?![\\p{L}])").containsMatchIn(text)) ||
        creation.containsMatchIn(text) && !pointerWord.containsMatchIn(text) && !pointsByPosition(text)

    private fun number(raw: String): Int? = raw.toIntOrNull() ?: when (raw.lowercase()) {
        "one", "одне" -> 1; "two", "два", "дві" -> 2; "three", "три" -> 3; "four", "чотири" -> 4; "five", "п'ять", "п’ять" -> 5; else -> null
    }

    private fun tokens(text: String): Set<String> = words.findAll(text.lowercase()).map { it.value }.filter { it !in noise && it.length >= 3 }.map { word ->
        if (word.first() in 'а'..'я' && word.length >= 5) word.take(4)
        else if (word.length > 5) word.take(5) else word
    }.toSet()

    /**
     * Token-overlap scoring of [part] against delivered-image tags — the same match the main path
     * uses for a semantic cue. Shared so a field-source reference ("одяг з …") that names its
     * source in words no pointer regex recognizes still resolves against real history instead of
     * dying with "Не можу визначити джерело" while valid delivered images exist (section 3).
     * Returns null when nothing matches; throws on a genuine ambiguity.
     */
    private fun scoreSemantic(part: String, list: List<VisualCandidate>): Pair<VisualCandidate, String>? {
        val wanted = tokens(part)
        if (wanted.isEmpty()) return null
        val scored = list.map { candidate -> candidate to wanted.intersect(tokens(candidate.tags)).size }.filter { it.second > 0 }.sortedByDescending { it.second }
        if (scored.isEmpty()) return null
        if (scored.size > 1 && scored[0].second == scored[1].second) throw ImageReferentMissing(
            "За описом «${part.trim()}» підходять кілька зображень; уточніть номер або деталь",
            ambiguous = true,
            candidateIds = scored.filter { it.second == scored[0].second }.map { it.first.snapshotId.ifBlank { it.first.image } },
        )
        return scored[0].first to "SEMANTIC"
    }

    /** [history] is chronological, so image 2 is absolute; "second variant" uses [lastBatch]. */
    /**
     * [bySimilarity] false: the route says this turn is a new frame, so words it shares with an older photo's tags name no photo
     * (IMG-97); a position, a demonstrative or a field source still does.
     */
    /**
     * [newPicture]: the route says this turn makes a new picture. With no delivered picture in the chat its words point at nothing, so a
     * photographer's description («this photo's light», «(this framing comes first)», «shot from …») is no missing reference (IMG-120).
     * A picture named by its number («фото 2», "photo #3") still says it is missing: that is a pointer, never a description.
     */
    fun select(text: String, active: String?, lastBatch: List<String>, history: List<VisualCandidate>, bySimilarity: Boolean = true, newPicture: Boolean = false): VisualSelection {
        if (newPicture && history.isEmpty() && absoluteAfter.find(text) == null && absoluteBefore.find(text) == null)
            return VisualSelection(null, emptyList(), false, "LATEST_DELIVERED")
        val byImage = history.associateBy { it.image }
        // A stale active pointer can survive cancellation or process death. It is usable only if
        // the image still belongs to the reconstructed successful history of this conversation.
        val activeCandidate = active?.let { byImage[it] }
        fun resolve(part: String): Pair<VisualCandidate, String>? {
            val t = part.trim()
            val list = if (selfie.containsMatchIn(t)) history.filter { selfie.containsMatchIn(it.tags) } else history
            val absolute = absoluteAfter.find(t)?.groupValues?.get(1)?.toIntOrNull() ?: absoluteBefore.find(t)?.let { m -> m.groupValues[1].ifBlank { m.groupValues[2] } }?.toIntOrNull()
            if (absolute != null) return (list.getOrNull(absolute - 1) ?: throw ImageReferentMissing("Зображення №$absolute не знайдено серед успішних зображень цього чату")) to "ABSOLUTE_ORDINAL"
            val word = wordOrdinal.firstOrNull { it.first.containsMatchIn(t) }
            if (word != null && Regex("(?iu)(варіант|variant|з них|of them|оцей|оця|цей)").containsMatchIn(t) && lastBatch.size > 1)
                return (lastBatch.getOrNull(word.second - 1)?.let { byImage[it] } ?: throw ImageReferentMissing("Варіант №${word.second} не знайдено")) to "BATCH_ORDINAL"
            val named = wordOrdinalPicture.firstOrNull { it.first.containsMatchIn(t) }
                ?: word?.takeIf { t.trim().split(Regex("\\s+")).size <= 2 }
            if (named != null)
                return (list.getOrNull(named.second - 1) ?: throw ImageReferentMissing("Зображення №${named.second} не знайдено")) to "ABSOLUTE_ORDINAL"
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
            if (!deicticImage.containsMatchIn(t) && !semanticCue.containsMatchIn(t)) return null
            // A demonstrative points to the active delivered artifact. Action words around it
            // (show, discuss, edit) do not turn it into a semantic description search. A trailing
            // place/object qualifier still requires history matching and must fail if absent —
            // except when the demonstrative is intensified ("це саме фото") or followed by a
            // contrastive conjunction ("це саме фото але погляд в камеру"): both mark a direct
            // pointer at the delivered image whose remainder is the requested change, never a
            // description to search history by (device fail: the qualifier "в камеру" diverted a
            // same-photo request into token matching that could never match and hard-failed).
            val deictic = deicticImage.find(t)
            if (deictic != null) {
                val after = t.substring(deictic.range.last + 1)
                val intensified = Regex("(?iu)(?<![\\p{L}])(саме|самий|сама|саму|самого|same|exact)(?![\\p{L}])").containsMatchIn(deictic.value)
                val contrasted = Regex("(?iu)^\\s*[,.;:!?]?\\s*(але|проте|однак|тільки|лише|only|just|but)(?![\\p{L}])").containsMatchIn(after)
                if (!visualQualifier.containsMatchIn(after) || intensified || contrasted)
                    return (activeCandidate ?: history.lastOrNull() ?: throw ImageReferentMissing("У цьому чаті ще немає успішного зображення")) to "DEICTIC_DELIVERED"
            }
            if (history.isEmpty() && !Regex("(?iu)(?<![\\p{L}])(те|той|ту|this|that|the one)(?![\\p{L}])").containsMatchIn(t)) return null
            if (Regex("(?iu)^\\s*(?:а\\s+)?тепер\\s+$imageWord\\s+(?:з|із|у|в|на|from|in|at)").containsMatchIn(t)) return null
            if (!bySimilarity && deictic == null && !demonstrativeCue.containsMatchIn(t)) return null
            val wanted = tokens(t)
            if (wanted.isEmpty()) return null
            // Only a demonstrative («те фото…», «this photo») names one existing artifact. Without
            // one, several equal matches mean the words describe a photo the user wants, so the
            // turn proceeds as a new image instead of asking to pick an old one.
            val scored = try { scoreSemantic(t, list) } catch (tie: ImageReferentMissing) {
                if (tie.ambiguous && deictic == null && !demonstrativeCue.containsMatchIn(t)) return null else throw tie
            }
            if (scored == null) {
                // A descriptive cue that matches nothing delivered ("фото в білизні", "селфі на
                // кухні") describes the WANTED new photo; it does not point at an existing
                // artifact. The request must proceed on the non-explicit latest base instead of
                // dying with ReferentNotFound before any provider call (device fail: «Тепер
                // романтичне фото в білизні» and the character's own autonomous photo retry both
                // hard-failed here while successful photos existed in the chat). Only a
                // demonstrative pointer ("те/це/this photo …") names an existing artifact and
                // keeps failing loudly.
                if (deictic == null && !demonstrativeCue.containsMatchIn(t)) return null
                throw ImageReferentMissing("Не знайшла зображення за описом «$t» у цьому чаті")
            }
            return scored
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
            // Section 3: a field source whose pointer words no regex recognizes ("одяг з фото
            // зверху") still resolves through the same token scoring against delivered history
            // before failing; only a genuine miss (nothing delivered matches) stays an error.
            val part = match.groupValues[2]
            val found = resolve(part) ?: scoreSemantic(part, history) ?: throw ImageReferentMissing("Не можу визначити джерело для $field")
            VisualSource(field, found.first)
        }.toList()
        if (sources.isNotEmpty()) {
            val first = fieldSource.find(text)!!
            val base = resolve(text.substring(0, first.range.first))?.first ?: sources.first().candidate
            return VisualSelection(base, sources, true, "MULTI_SOURCE")
        }
        val found = resolve(text)
        return if (found != null) VisualSelection(found.first, emptyList(), true, found.second)
        else VisualSelection(activeCandidate ?: history.lastOrNull(), emptyList(), false, if (activeCandidate != null) "ACTIVE_IMAGE" else "LATEST_DELIVERED")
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
    suspend fun resolve(conversation: Conversation, text: String, characterOnly: Boolean = false, allDelivered: Boolean = false, bySimilarity: Boolean = true, newPicture: Boolean = false): VisualSelection {
        val state = visual.state(conversation.id)
        // The delivered assistant artifact is the authority. A snapshot is rich execution
        // metadata, but older app versions/backups may have delivered an image before its
        // snapshot was committed. Rebuild from the conversation's own completed messages so
        // changing providers (or restarting) cannot make a visible success disappear.
        val fullHistory = allDelivered || ImageReferentResolver.hasTargetedReference(text) && !ImageReferentResolver.isFreshDescription(text)
        val messages = (if (fullHistory) dao.history(conversation.id) else dao.recentHistory(conversation.id, 40)).let { all ->
            all.drop(all.indexOfLast { it.role == dev.flak.ai.data.Message.CONTEXT_RESET } + 1)
        }
        val latest = if (fullHistory) null else dao.latestDeliveredImage(conversation.id)
        val selectedSnapshot = if (fullHistory) null else state?.activeSnapshotId?.takeIf { it.isNotBlank() }?.let { visual.snapshot(it) }
        val selectedMessage = selectedSnapshot?.takeIf { dao.deliveredAfterContextReset(conversation.id, it.messageId) }?.let { dao.message(it.messageId) }
        val snapshots = ((if (fullHistory) visual.allSnapshots(conversation.id) else visual.snapshots(conversation.id, 20)) + listOfNotNull(selectedSnapshot)).associateBy { it.messageId }
        val delivered = ((listOfNotNull(selectedMessage, latest).filter { candidate -> messages.none { it.id == candidate.id } } + messages).distinctBy { it.id })
            .sortedWith(compareBy<dev.flak.ai.data.Message> { it.created }.thenBy { it.id })
            .filter { it.role == "assistant" && it.status == "Completed" && it.images != "[]" }
        val imageRows = delivered.flatMap { message ->
            val a = runCatching { JSONArray(message.images) }.getOrDefault(JSONArray())
            (0 until a.length()).mapNotNull { i -> a.optString(i).substringAfter('|', "").takeIf { it.isNotBlank() } }
        }.distinct().chunked(500).flatMap { dao.imagesAtPaths(it) }.associateBy { it.path }
        val seen = mutableSetOf<String>()
        val history = buildList {
            delivered.forEach { message ->
                val snapshot = snapshots[message.id]
                val deliveredCharacter = snapshot?.characterId ?: runCatching {
                    org.json.JSONObject(message.meta.ifBlank { "{}" }).optJSONObject("visual")?.optString("characterId")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                if (conversation.kind == ConversationType.CHARACTER && deliveredCharacter != null && deliveredCharacter != conversation.ownerId) return@forEach
                if (characterOnly && conversation.kind != ConversationType.CHARACTER) return@forEach
                // A generic image delivered inside a Character chat is still visible in that
                // conversation, but cannot silently become that Character's own photo.
                if (characterOnly && deliveredCharacter != conversation.ownerId) return@forEach
                val request = snapshot?.requestMessageId?.takeIf { it.isNotBlank() }?.let { dao.message(it) }?.text
                    ?: messages.lastOrNull { it.role == "user" && it.created <= message.created }?.text.orEmpty()
                val artifacts = runCatching { JSONArray(message.images) }.getOrDefault(JSONArray())
                repeat(artifacts.length()) { i ->
                    val value = artifacts.optString(i)
                    val path = value.substringAfter('|', "")
                    if (path.isBlank() || !java.io.File(path).isFile || path in seen) return@repeat
                    val image = imageRows[path]
                    // A plain attachment or a re-display of an image is not a newly generated
                    // artifact. Legacy delivery without a snapshot still requires its image row.
                    if (image == null) return@repeat
                    seen.add(path)
                    val context = snapshot?.context ?: if (state?.activeImage?.substringAfter('|') == path) {
                        if (conversation.kind == ConversationType.CHARACTER) state.scene else state.context
                    } else "{}"
                    // The provider prompt is execution metadata. Even in a legacy delivery with
                    // no snapshot, semantic tags come from the user's turn and delivered scene.
                    add(VisualCandidate(value, snapshot?.id.orEmpty(), context, listOf(snapshot?.subject.orEmpty(), context, request).joinToString(" "), deliveredCharacter))
                }
            }
        }
        val active = state?.activeImage?.takeIf { value -> history.any { it.image == value } }
        val batch = state?.activeSnapshotId?.let { id -> history.filter { it.snapshotId == id }.map { it.image } }.orEmpty()
        val choice = ImageReferentResolver.select(text, active, batch, history, bySimilarity, newPicture)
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
