package dev.flak.ai.domain.visual

/**
 * Who a line of the dialogue is about (docs/CHARACTER_ENGINE.md § 4.8). One place for every reader of the dialogue: the
 * models that read a transcript get the same legend ([legend]); the word rules that read places and garments into the
 * character's scene get only what is about her ([aboutCharacter]).
 *
 * Pixel 10, 2026-10-15, Character 1: the word rules read every line as hers — the user's «Я на кухні варю каву, у червоній сорочці»
 * became her video «place: home kitchen; outfit: red shirt», and «Я зараз на кухні. Скинь фото, як ти лежиш у ліжку» her photo
 * in the kitchen. Only the extraction and the summary were told whose «я» and «ти» a line has (rc.25).
 */
object Speakers {
    enum class Speaker { USER, CHARACTER }

    /** The lines of a transcript FlaK wrote as «User: …» / «Name: …» ([VisualEngine.exchangeSinceLastPhoto]), with their speakers. */
    fun exchange(transcript: String): List<Pair<Speaker, String>> = transcript.lines().filter { it.isNotBlank() }.map { line ->
        if (line.startsWith("User: ")) Speaker.USER to line.removePrefix("User: ") else Speaker.CHARACTER to line.substringAfter(": ", line)
    }

    /** Whose «я» and «ти» each line of a transcript has; the same words for every model that reads one. */
    fun legend(name: String): String = dev.flak.ai.domain.character.speakerRoles(name)

    /**
     * The same facts for the character itself, about the request it answers. Its summary and FlaK's notes call the person it
     * talks with «the user» («Користувач»), its saved instructions may give a name: one person. A fact about the request,
     * never a rule of behaviour.
     */
    fun forCharacter(): String =
        "The user's lines are the words of the person you talk with: «я», «мене», «мій» there are them and «ти», «тебе» are you; " +
            "in your own lines «я» is you. «The user» in FlaK's notes and in the summary is that same person."

    private val word = Regex("[\\p{L}']+")
    /** Clause boundaries: a sentence, a comma, a contrast («я на кухні, а ти на балконі»). */
    private val clause = Regex("(?iu)[.!?;:\\n,]+|\\s(?:а|але|зате|but|whereas)\\s")
    /**
     * The start of a clause of time, which goes with what follows it. Split only in the user's own line that also speaks to her: «Я на
     * кухні чекаю | коли скинеш фото з ліжка» — his kitchen is his, her bed hers (the independent verify of IMG-117: the whole line was
     * read as her scene once «скинеш» kept it).
     */
    private val timeClause = Regex("(?iu)\\s(?=(?:коли|поки|доки|когда|пока|when|while|until)\\s)")

    private val firstPerson = setOf("я", "мене", "мені", "мною", "мій", "моя", "моє", "мої", "мого", "моєї", "моїй", "моєму", "моїм", "моїх",
        "меня", "мне", "мой", "мое", "моё", "мои", "i", "me", "my", "mine", "myself", "i'm", "i've")
    private val secondPerson = setOf("ти", "тебе", "тобі", "тобою", "твій", "твоя", "твоє", "твої", "твого", "твоєї", "твоїй", "твоєму", "твоїм", "твоїх",
        "ты", "тебя", "твой", "твое", "твоё", "твои", "you", "your", "yours", "yourself", "you're", "себе", "собі", "свою", "своє", "свої", "свій")
    /** The subject «ти»/«ты»/"you": what she says with it is about the user. Her «твою футболку» is still her clothes. */
    private val secondSubject = setOf("ти", "ты", "you", "you're")
    private val firstSubject = setOf("я", "i", "i'm")
    /**
     * «Моя зайка», «Моя)», «Мій котик», "my love": the user's address to her, no clause about the user (IMG-117). 12.11, the scenes
     * of folder 1 replayed: «Моя зайка. Ррздягнися трошки). Покажи …» went to the generator as «Покажи …» — the address read as the
     * user's own clause, and «Ррздягнися трошки», with no pronoun, went with it; «Моя) а вигляд ззаду? Хочу бачити попу» lost the
     * view the same way. A possessive with at most one word more, and no other first person, is an address — unless that word is
     * a place or a garment («Моя кухня.», «Моя сорочка»): those are the user's own.
     */
    private val possessive = setOf("мій", "моя", "моє", "мої", "мой", "мое", "моё", "мои", "my")
    private fun address(words: List<String>) = words.size in 1..2 && words.any { it in possessive } && words.none { it in firstPerson && it !in possessive }

    /**
     * A request said to her as a verb, «скинеш», «покажеш», «зробиш», «покажешь» (the second person singular of sending, showing, making
     * a photo), as «ти» is: folder 1's _019 «Я повністю голу попку скинеш?)» asked her for the photo, and its «я» dropped the whole line
     * from «Current request». Any other verb of hers («бачиш», «уявляєш») keeps nothing of the user's own clause.
     */
    private val secondPersonVerb = Regex("(?:скин|скида|кин|покаж|показу|зроб|роб|надішл|надсила|відправ|сфотка|сфотограф|пришл|сдела|дела|отправ)\\p{L}*(?:еш|єш|иш|їш|ешь|ёшь|ишь)")
    private fun toHer(word: String) = secondPersonVerb.matches(word)

    /** A request framed in the first person still asks for her picture («я хочу фото на пляжі», «покажи мені»). */
    private val request = setOf("хочу", "хотів", "хотіла", "хотілось", "хотілося", "хочеться", "скинь", "скидай", "покажи", "покажись", "надішли",
        "зроби", "сфоткай", "сфоткайся", "сфотографуйся", "намалюй", "зніми", "знімай", "вдягни", "одягни", "надінь", "переодягнись", "хочется",
        "хочу", "покажи", "пришли", "сделай", "want", "show", "send", "take", "wear", "put")

    /**
     * The parts of [text] that can describe the character's scene. A clause the user writes about themselves (a first person
     * and no second person, and no request) is theirs; a clause she writes with «ти» as its subject is about the user.
     * Everything else stays: a request, a line about her. A clause without a pronoun or a request goes with the clause before
     * it: «Я на кухні варю каву, у червоній сорочці» — the shirt is the user's too.
     */
    fun aboutCharacter(text: String, speaker: Speaker): String {
        // Clauses with the separators after them, so what is kept stays exactly as typed (no local rewording).
        val spans = mutableListOf<Pair<String, String>>()
        var at = 0
        clause.findAll(text).forEach { m -> spans += text.substring(at, m.range.first) to m.value; at = m.range.last + 1 }
        spans += text.substring(at) to ""
        if (speaker == Speaker.USER) {
            val split = spans.flatMap { (part, separator) ->
                val w = word.findAll(part.lowercase()).map { it.value }.toSet()
                val own = w.any { it in firstPerson } && w.none { it in request } && (w.any { it in secondPerson } || w.any(::toHer))
                if (!own || !timeClause.containsMatchIn(part)) return@flatMap listOf(part to separator)
                val pieces = mutableListOf<Pair<String, String>>()
                var from = 0
                timeClause.findAll(part).forEach { m -> pieces += part.substring(from, m.range.first) to m.value; from = m.range.last + 1 }
                pieces += part.substring(from) to separator
                pieces
            }
            spans.clear(); spans += split
        }
        var keepPrevious = true
        val kept = spans.filter { (part, _) ->
            val all = word.findAll(part.lowercase()).map { it.value }.toList()
            val words = all.toSet()
            val keep = when (speaker) {
                Speaker.USER -> when {
                    words.any { it in request } || words.any { it in secondPerson } || words.any(::toHer) -> true
                    address(all) && ExplicitAttributes.extract(part).isEmpty -> true
                    words.any { it in firstPerson } -> false
                    words.isEmpty() -> keepPrevious
                    else -> keepPrevious
                }
                Speaker.CHARACTER -> when {
                    words.any { it in firstSubject } -> true
                    words.any { it in secondSubject } -> false
                    else -> keepPrevious
                }
            }
            keepPrevious = keep
            keep
        }
        if (kept.size == spans.size) return text
        return kept.joinToString("") { (part, separator) -> part + separator }.trim().trimEnd(',', ';', ':').trim()
    }
}
