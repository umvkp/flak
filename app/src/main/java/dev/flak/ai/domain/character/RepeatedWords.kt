package dev.flak.ai.domain.character

/**
 * What a character's latest replies keep saying that is not hers by her saved character (REP-01; the user, 2026-10-20:
 * «шаблонних фраз не має бути. тільки ті патерни які притаманні якомусь персонажу по характеру»). In the backups of 12–20.10
 * coffee came up in 9–35 % of the replies of Character 2, Vika, Olena and Character 1 while the user hardly named it («кава вже холодна»,
 * «кава вже друга»); «нікуди не…», «я тут», «😌» came back the same way. The earlier replies travel verbatim, and a model goes
 * on with what it wrote.
 *
 * FlaK changes no reply. It tells her, in the per-turn part, which of her own words came back in at least [MIN_REPLIES] of her
 * latest [WINDOW] replies — an emoji, an interjection she opens with, a phrase word for word, a word in any of its forms that is not
 * the language's everyday word (REP-06) — leaving out what her saved
 * texts quote or give as emoji (her own manner: «йой», «блін», «карочє»; REP-04), what the user's recent lines talk about (the topic is the
 * conversation's, not her habit) and names.
 */
object RepeatedWords {
    const val WINDOW = 8
    const val MIN_REPLIES = 3
    /** REP-07: a reason or motif («після зміни») is counted over her last 12 replies; on 8 it reached 3 on 5 turns of 83, on 12 on 11. */
    const val MOTIF_WINDOW = 12
    /** REP-07: a short turn of speech («аж», «тільки не») is named only from 4 of 8 replies: the language's own short words run often. */
    const val TURN_MIN = 4
    private const val MAX = 6
    private const val MAX_TEMPLATES = 3
    private const val MAX_PHRASE = 14

    private val word = Regex("[\\p{L}'’ʼ]+")
    private val emoji = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B50}]")
    private val sentenceEnd = Regex("(?<=[.!?…\\n])\\s*")

    /**
     * REP-04 (the user, 2026-10-22: «ЗНОВУ ЗГАДКИ ПРО КАВУ ПОСТІЙНІ»): her written manner is what her saved texts quote — «ало»,
     * «йой», «блін», «карочє», «Мм». A word that only describes her («власний смак (у музиці, кіно, каві)») is no manner: kept
     * out as hers, coffee came back in four of «Character 1 · копія»'s replies in half an hour and was never named.
     */
    private val quoted = Regex("[«\"“„]([^»\"”“]{1,60})[»\"”“]")
    private fun manner(own: String): String = quoted.findAll(own).joinToString(" ") { it.groupValues[1] }

    /**
     * What the user saved for her as text: a field stored as JSON (the profile, the instruction sections) gives its values, so
     * the quotes read by [manner] are the user's own and never JSON's — a short field such as «"personality":"любить каву"»
     * was a quote of hers, and its words were kept out as her manner.
     */
    fun own(vararg saved: String): String = saved.joinToString("\n") { text ->
        runCatching { org.json.JSONObject(text) }.getOrNull()?.let(::values)?.joinToString("\n") ?: text
    }

    private fun values(v: Any?): List<String> = when (v) {
        is org.json.JSONObject -> v.keys().asSequence().flatMap { values(v.opt(it)) }.toList()
        is org.json.JSONArray -> (0 until v.length()).flatMap { values(v.opt(it)) }
        is String -> listOf(v)
        else -> emptyList()
    }

    /**
     * The language's everyday words (uk, ru, en), compared by [stem]: pronouns, particles, auxiliaries, «добре», «значить», «сама»,
     * «лежу», «чекаю», and the words she calls him by («мась», «зай», «любий», «солоденький»). They are language, never a habit
     * (REP-06; the user, 2026-10-24: «українська … якась неправильна», «Ти часто повторюєш фрази одні і ті ж»): named, «Leave them
     * out» took «добре» and «значить» from Character 1 (24.10 01:49) and «мась», «любий», «сама», «лежу» from others, and the model wrote
     * around its own language. What repeats as a template is the phrase («сама не своя від думок про тебе», «ну все, мій
     * солоденький» — MiniMax M3, one reply in eight), named whole by [phrases].
     */
    private val common: Set<String> = listOf(
        "тобі", "тебе", "мене", "мені", "його", "вона", "воно", "вони", "тобою", "мною", "собі", "себе", "свою", "свій", "своя", "своє", "свої",
        "твоя", "твій", "твоє", "твої", "твою", "моєї", "моїй", "мого", "моєму", "нашу", "наша", "наше", "наші", "тому", "тоді", "коли", "якщо",
        "тільки", "лише", "просто", "дуже", "також", "зараз", "тепер", "навіть", "через", "після", "перед", "може", "можу", "можеш", "буде",
        "було", "була", "були", "бути", "буду", "будеш", "знаю", "знаєш", "хочу", "хочеш", "треба", "така", "такий", "таке", "такі", "цього",
        "цієї", "того", "який", "яка", "яке", "які", "чого", "чому", "нічого", "щось", "хтось", "десь", "якось", "трохи", "отак", "ніби",
        "наче", "хоча", "поки", "навіщо", "давай", "реально", "взагалі", "завжди", "ніколи",
        "добре", "гаразд", "окей", "значить", "тобто", "звісно", "звичайно", "правда", "чесно", "мабуть", "напевно", "точно", "справді",
        "серйозно", "здається", "сама", "самі", "саме", "весь", "вся", "всього", "всю", "всім", "усе", "усі", "кожен", "інший", "інша", "інше",
        "нікуди", "ніхто", "ніде", "ніяк", "знову", "знов", "хоч", "нехай", "ледве", "майже", "зовсім", "геть", "разом", "поруч", "сюди",
        "туди", "звідси", "тихо", "повільно", "швидко", "швидше", "трішки", "багато", "більше", "менше", "сьогодні", "завтра", "вчора",
        "зранку", "ввечері", "вночі", "потім", "спочатку", "спершу", "ранок", "вечір", "кажу", "кажи", "скажу", "скажи", "сказала", "сказав",
        "думаю", "думала", "думав", "хотіла", "хотів", "можна", "потрібно", "будь", "будемо", "іди", "йди", "іду", "йду", "піду", "прийду",
        "приходь", "чекаю", "чекай", "чекала", "бачу", "бачиш", "бачила", "дивлюсь", "дивлюся", "дивись", "слухаю", "слухай", "лежу", "стою",
        "сиджу", "тримаю", "тримай", "люблю", "любиш", "відчуваю", "розумієш", "розумію", "роблю", "зроблю", "кладу", "казала", "подобається",
        "один", "одна", "одне", "одно", "одну", "цілий", "ціла", "краще", "гірше", "день", "шось", "рука", "руки", "голова", "плече", "очі",
        "обличчя", "серце",
        "мась", "зай", "зая", "зайка", "зайчик", "зайчику", "котик", "котику", "киця", "кицю", "сонечко", "сонце", "любий", "люба",
        "коханий", "кохана", "коханий", "милий", "мила", "рідний", "рідна", "солоденький", "солоденька", "малий", "малюк",
        "тебя", "меня", "тоже", "очень", "только", "сейчас", "может", "будет", "было", "этот", "чтобы", "когда", "если", "хорошо", "ладно",
        "значит", "сама", "потом", "сегодня", "вообще", "медленно", "совсем", "честно", "давай", "жду", "смотрю", "сижу", "держу", "люблю",
        "хочу", "знаю", "милый", "любимый", "любимая", "солнце", "котик", "зайка",
        "that", "this", "with", "have", "just", "your", "what", "when", "will", "would", "like", "about", "there", "here", "them", "they",
        "then", "than", "from", "into", "really", "know", "want", "okay", "baby", "honey",
    ).map(::stem).toSet()

    private fun everyday(w: String) = stem(w) in common

    /**
     * Swearing is a register, not a habit: whether she swears is the user's (Adult words, his request — MEM-16). Named here, the
     * words she swore with at his request came back as «Leave them out» after three replies (Character 2, 22.10 18:40–18:43: four of
     * seven replies swore, then none), REP-05.
     */
    // REP-05: the crude names of sex play are swearing too («шльондра», 2026-11-20 20:10: the user's own word in the scene, named
    // back to her as a habit to leave out).
    private val obscene = Regex("^(бля|хуй|хуя|хує|хуї|хуйн|пізд|пизд|єба|їба|еба|ёба|йоба|заєб|заеб|наху|поху|охуї|охує|охуе|сука|суки|сучк|сучар|залуп|мудак|гандон|шльондр|шлюх|шалав|курв|fuck|shit|cunt|bitch|whore|slut)")
    private val negatedUserLine = Regex("(?iu)(?<![\\p{L}])(без\\s+\\p{L}|не\\s+в\\s+\\p{L}|немає?\\s+\\p{L}|нет\\s+\\p{L}|without\\s+\\p{L}|not\\s+(?:wearing|in)\\s+\\p{L})")
    private val shortPrepositions = setOf("в", "у", "з", "с", "к", "о", "на", "до", "по", "за", "із", "зі", "об", "от", "из", "со", "во", "ко", "не", "ні", "та", "in", "on", "at", "by", "to", "of", "no")
    private val leadingOneLetterPronouns = setOf("я", "i")

    /** Whether [found] (a word, a phrase, an emoji, an opening interjection «Мм…») is in one of [replies]. */
    private fun said(found: String, replies: List<String>): Boolean = when {
        found.endsWith("…") -> found.removeSuffix("…").let { o -> replies.any { r -> word.find(r)?.value?.let { interjection(it) == interjection(o) } == true } }
        emoji.matches(found) -> replies.any { it.contains(found) }
        found.contains(' ') -> phrase(word.findAll(found).map { it.value.lowercase() }.toList()).let { re -> replies.any { re.containsMatchIn(it) } }
        else -> stem(found).let { s -> replies.any { r -> word.findAll(r).any { stem(it.value) == s } } }
    }

    /** [words] as they stand in a text, whatever punctuation is between them: «ну все мій солоденький» finds «Ну все, мій солоденький». */
    private fun phrase(words: List<String>) =
        Regex("(?iu)(?<![\\p{L}'’ʼ])" + words.joinToString("[^\\p{L}'’ʼ\\n.!?…]+") { Regex.escape(it) } + "(?![\\p{L}'’ʼ])")

    private fun norm(w: String) = w.lowercase().replace('’', '\'').replace('ʼ', '\'')

    /**
     * REP-06: the phrases of three to [MAX_PHRASE] words, within one sentence, that came back word for word in at least [MIN_REPLIES]
     * of [recent] — a template, the user's «фрази одні і ті ж». A phrase needs three words of three letters or more («сама не своя
     * від думок про тебе», «ну все, мій солоденький»): «ти ж знаєш», «я вся твоя», «бо я вже» are how the language runs, never
     * named. The longest of overlapping ones is kept, as she wrote it in her latest reply that has it.
     */
    private fun phrases(recent: List<String>, own: String, userLines: List<String>): List<Pair<String, Int>> {
        val gramsByReply = recent.map { grams(it) }
        val count = HashMap<List<String>, Int>()
        gramsByReply.forEach { replyGrams -> replyGrams.forEach { count[it] = (count[it] ?: 0) + 1 } }
        val consecutiveLastTwo = if (gramsByReply.size >= 2) {
            gramsByReply[gramsByReply.lastIndex].intersect(gramsByReply[gramsByReply.lastIndex - 1])
        } else emptySet()
        // What the user wrote or her saved texts quote is the conversation's and hers: no phrase that has three words of it in a row.
        val theirs = (userLines + own).flatMap { grams(it, longest = 3) }.toSet()
        val picked = mutableListOf<Pair<List<String>, Int>>()
        count.entries.filter { (g, n) -> n >= MIN_REPLIES || (g in consecutiveLastTwo && g.size >= 3) }
            .sortedWith(compareByDescending<Map.Entry<List<String>, Int>> { it.value }.thenByDescending { it.key.size })
            .forEach { (g, n) ->
                val threes = g.windowed(3).toSet()
                if (threes.none { it in theirs } && picked.none { (p, _) -> p.windowed(3).any { it in threes } }) picked += g to n
            }
        return picked.map { (g, n) -> (recent.asReversed().firstNotNullOfOrNull { phrase(g).find(it)?.value } ?: g.joinToString(" ")) to n }
    }

    /**
     * The runs of three to [longest] words of [text], each within a sentence, with three words of three letters or more and no
     * swearing (REP-05). With `longest = 3`, every three words in a row of it.
     */
    private fun grams(text: String, longest: Int = MAX_PHRASE): Set<List<String>> = buildSet {
        text.split(sentenceEnd).forEach { sentence ->
            val ws = word.findAll(sentence).map { norm(it.value) }.toList()
            for (n in 3..longest) for (i in 0..ws.size - n) {
                val g = ws.subList(i, i + n)
                val qualifies = g.count { it.length >= 3 } >= 3 ||
                    (g.size == 3 && g.count { it.length >= 3 } == 2 && g.any { it in shortPrepositions } && g.any { it.length >= 3 && !everyday(it) }) ||
                    (g.size == 3 && g[0] in leadingOneLetterPronouns && g[1].length >= 3 && g[2].length >= 3 && g.any { it.length >= 3 && !everyday(it) })
                if (longest == 3 || (qualifies && g.none { obscene.containsMatchIn(it) })) add(g.toList())
            }
        }
    }

    /** A word without its ending: «кава», «каву», «кавою» → «кав»; «холодна», «холодною» → «холодн»; English -ing/-ed/-ies/-s. */
    fun stem(w: String): String {
        var s = w.lowercase().replace('’', '\'').replace('ʼ', '\'')
        if (s.all { it in 'a'..'z' } && s.length >= 5) {
            return when {
                s.endsWith("ies") && s.length > 5 -> s.dropLast(3) + "y"
                s.endsWith("ing") && s.length > 5 -> s.dropLast(3)
                s.endsWith("ed") && s.length > 4 -> s.dropLast(2)
                s.endsWith("es") && s.length > 4 -> s.dropLast(2)
                s.endsWith("s") && !s.endsWith("ss") -> s.dropLast(1)
                else -> s
            }
        }
        var cut = 0
        while (cut < 3 && s.length > 3 && s.last() in "аяуюоеєиіїйьыэ") { s = s.dropLast(1); cut++ }
        return s
    }

    /** «Мммм» and «Мм» are one interjection. */
    private fun interjection(w: String) = w.lowercase().replace(Regex("(\\p{L})\\1+"), "$1$1")

    /**
     * [replies]: her visible replies, oldest first. [own]: what the user saved for her, read as text by `own(...)`.
     * [userLines]: the user's latest lines, the one being answered included. At most six, the most repeated first.
     */
    fun find(replies: List<String>, own: String, userLines: List<String>): List<String> {
        val recent = replies.map(String::trim).filter(String::isNotBlank).takeLast(WINDOW)
        if (recent.size < 2) return emptyList()
        val ownManner = manner(own)
        val ownStems = word.findAll(ownManner).map { stem(it.value) }.toSet()
        val topicUserLines = userLines.filterNot { negatedUserLine.containsMatchIn(it) }
        val userStems = topicUserLines.flatMap { line -> word.findAll(line).map { stem(it.value) }.toList() }.toSet()
        val recentUserStems = topicUserLines.takeLast(2).flatMap { line -> word.findAll(line).map { stem(it.value) }.toList() }.toSet()
        // A name is capitalised inside a sentence: «Марина», «Олег» are who they talk about, never a habit. So is a word she never
        // writes in lower case: «Мась» opening her replies is how she calls him.
        val names = recent.flatMap { reply ->
            reply.split(sentenceEnd).flatMap { s -> word.findAll(s).drop(1).map { it.value }.filter { it.first().isUpperCase() }.map(::stem).toList() }
        }.toSet() + recent.flatMap { r -> word.findAll(r).map { it.value }.toList() }.groupBy(::stem)
            .filterValues { forms -> forms.all { it.first().isUpperCase() } }.keys
        val templates = phrases(recent, ownManner, topicUserLines)
        val inTemplates = templates.flatMap { (p, _) -> word.findAll(p).map { stem(it.value) }.toList() }.toSet()
        val count = LinkedHashMap<String, Int>()
        val shown = HashMap<String, String>()
        recent.forEach { reply ->
            val items = LinkedHashMap<String, String>()
            emoji.findAll(reply).forEach { items.putIfAbsent("e:" + it.value, it.value) }
            word.find(reply)?.value?.takeIf { interjection(it).length < 4 && reply.startsWith(it) }?.let { items["o:" + interjection(it)] = it + "…" }
            word.findAll(reply).map { it.value }.filter { (it.length >= 4 || norm(it) in SHORT_HABIT_WORDS) && !everyday(it) && !obscene.containsMatchIn(it.lowercase()) }
                .forEach { w -> items.putIfAbsent("w:" + stem(w), w.lowercase()) }
            items.forEach { (k, v) -> count[k] = (count[k] ?: 0) + 1; shown.putIfAbsent(k, v) }
        }
        val single = count.entries.filter { (k, n) ->
            n >= MIN_REPLIES && when (k[0]) {
                'e' -> k.substring(2) !in own
                'o' -> k.substring(2).let { o -> stem(o) !in ownStems && stem(o) !in userStems && word.findAll(ownManner).none { interjection(it.value) == o } }
                else -> k.substring(2).let { s ->
                    s !in ownStems && s !in names && s !in inTemplates &&
                        (s !in userStems || (n >= 4 && s !in recentUserStems))
                }
            }
        }.map { shown.getValue(it.key) to it.value }
        // REP-07: a reason that keeps coming back is read over a longer window than single words.
        val motifReplies = replies.map(String::trim).filter(String::isNotBlank).takeLast(MOTIF_WINDOW)
        val twoWordHabits = twoWordFormulas(motifReplies, ownStems, topicUserLines, names, inTemplates)
        val dangling = danglingPossessives(recent, ownManner, topicUserLines)
        val shortTurns = turns(recent, ownStems, userStems, names, inTemplates)
        // A template first: it is what she copies; then dangling possessives; then 2-word formulas; then short turns; then what came back most.
        return (templates.take(MAX_TEMPLATES) + dangling + twoWordHabits + shortTurns + single.sortedByDescending { it.second })
            .distinctBy { it.first.lowercase() }.take(MAX).map { it.first }
    }

    /**
     * The closed-class words and everyday connectors every sentence of uk/ru/en is built from: never a turn of hers, alone (2-3 letter
     * function words/pronouns/possessives/prepositions) or as an ordinary pair (REP-06: «бо я вже», «коли ти», «ти просто», «and then»,
     * «when you»). Restrictive/hedging words such as «тільки», «только», «аж» stay out of [core] so «аж» and «тільки не» are caught.
     */
    private val core = setOf(
        // Ukrainian pronouns, possessives, prepositions, conjunctions, particles, auxiliaries, everyday adverbs
        "я", "ти", "він", "вона", "воно", "ми", "ви", "вони", "і", "й", "а", "та", "але", "бо", "що", "це", "не", "ні", "в", "у", "на",
        "з", "с", "к", "о", "із", "зі", "до", "по", "за", "від", "для", "про", "без", "під", "над", "при", "між",
        "як", "ж", "же", "то", "чи", "або", "тож", "ось", "ніж", "би", "б",
        "мене", "тебе", "мені", "тобі", "його", "її", "їй", "їм", "їх", "нам", "нас", "вам", "вас", "них", "ним", "ній", "мною", "тобою", "собі", "себе",
        "мій", "моя", "моє", "мої", "мого", "твій", "твоя", "твоє", "твої", "наш", "наша", "наше", "наші", "ваш", "ваша", "ваше", "ваші", "свій", "своя", "своє", "свої",
        "так", "вже", "ще", "ой", "ну", "от", "тут", "там", "все", "усе", "всі", "усі", "вся", "хто", "де", "тим", "тій", "тих", "той", "того", "ті",
        "цей", "ця", "ці", "цього", "коли", "якщо", "тоді", "потім", "добре", "гаразд", "просто", "дуже", "зараз", "тепер", "також", "навіть", "може", "буде", "було", "був", "була", "треба", "можна",
        // Russian closed-class 2-3 letter words & everyday clause starters
        "ты", "мы", "вы", "он", "она", "оно", "они", "его", "ее", "её", "их", "им", "ей", "ему", "мне", "мной", "тебя", "меня", "тебе", "тобой", "нам", "нас", "вам", "вас", "них", "ним", "ней",
        "мой", "моя", "моё", "мои", "твой", "твоя", "твоё", "твои", "наш", "ваш", "свой",
        "об", "от", "из", "со", "во", "ко", "для", "без", "при", "под", "над", "или", "ли", "бы", "уж",
        "и", "а", "но", "что", "как", "где", "кто", "чем", "это", "этот", "эта", "эти", "тут", "там", "все", "всё", "так", "уже", "еще", "ещё", "ну", "вот", "да", "нет", "то",
        "когда", "если", "тогда", "потом", "ладно", "хорошо", "просто", "очень", "сейчас", "может", "будет", "было", "надо", "можно",
        // English closed-class 2-3 letter words & everyday clause starters
        "i", "you", "he", "she", "it", "we", "they", "me", "him", "her", "us", "them", "my", "his", "our", "your", "its",
        "and", "or", "but", "the", "a", "an", "to", "of", "in", "on", "at", "by", "as", "for", "from", "with", "out", "up", "off",
        "is", "am", "are", "was", "were", "be", "been", "do", "did", "does", "can", "will", "would", "have", "has", "had",
        "no", "not", "now", "all", "any", "if", "so", "oh", "too", "who", "why", "how", "what", "where", "when", "then", "than", "that", "this", "there", "here", "just", "very", "good", "well", "fine", "like", "know", "want",
    )
    private val clauseEnd = Regex("[.!?…,;:\n—–()«»\"]+")

    /**
     * REP-07: short turns of speech she keeps using — a word of two or three letters («аж») or the two words a clause opens with
     * («тільки не …») — in at least [TURN_MIN] of her latest replies; never the language's core words, her own saved manner, his words,
     * names, swearing (REP-05) or what a template already names.
     */
    private fun turns(recent: List<String>, ownStems: Set<String>, userStems: Set<String>, names: Set<String>, inTemplates: Set<String>): List<Pair<String, Int>> {
        val count = LinkedHashMap<String, Int>()
        recent.forEach { reply ->
            val seen = HashSet<String>()
            word.findAll(reply).map { norm(it.value) }.filter { it.length in 2..3 && it !in core && !everyday(it) }.forEach { seen += it }
            reply.split(clauseEnd).forEach { clause ->
                val ws = word.findAll(clause).map { norm(it.value) }.take(2).toList()
                if (ws.size == 2 && !(ws[0] in core && ws[1] in core)) seen += ws.joinToString(" ")
            }
            seen.forEach { count[it] = (count[it] ?: 0) + 1 }
        }
        fun allowed(key: String) = key.split(' ').let { ws ->
            ws.none { obscene.containsMatchIn(it) || stem(it) in names || stem(it) in userStems } && !ws.all { stem(it) in ownStems || stem(it) in inTemplates } &&
                !(ws.size == 1 && stem(ws[0]) in ownStems)
        }
        return count.entries.filter { it.value >= TURN_MIN && allowed(it.key) }.sortedByDescending { it.value }.map { it.key to it.value }
    }

    private val danglingPossessiveRx = Regex("(?iu)(?<![\\p{L}])((?:я\\s+)?(?:вся\\s+)?твоя|ти\\s+мій|ты\\s+мой|твоя\\s*,\\s*(?:вся\\s+)?твоя)(?=\\s*(?:$|[.!?,…;:\\n—–-]|[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B50}]))")

    private fun danglingPossessives(recent: List<String>, ownManner: String, topicUserLines: List<String>): List<Pair<String, Int>> {
        val ownHits = danglingPossessiveRx.findAll(ownManner).map { it.groupValues[1].lowercase().replace(Regex("\\s+"), " ") }.toSet()
        val userHits = topicUserLines.flatMap { line ->
            danglingPossessiveRx.findAll(line).map { it.groupValues[1].lowercase().replace(Regex("\\s+"), " ") }
        }.toSet()
        val counts = LinkedHashMap<String, Int>()
        val forms = HashMap<String, String>()
        recent.forEach { reply ->
            val seen = HashSet<String>()
            danglingPossessiveRx.findAll(reply).forEach { m ->
                val raw = m.groupValues[1].trim()
                val key = raw.lowercase().replace(Regex("\\s+"), " ")
                if (key !in ownHits && key !in userHits && seen.add(key)) {
                    counts[key] = (counts[key] ?: 0) + 1
                    forms.putIfAbsent(key, raw.lowercase())
                }
            }
        }
        // The owner, 2026-12-17 («ти мій і далі хто саме не пише а просто мій»): a bare possessive is flagged the first time it
        // comes, not on its second — the next reply then names who or finishes the phrase.
        return counts.entries.filter { it.value >= 1 }.sortedByDescending { it.value }.map { forms.getValue(it.key) to it.value }
    }

    private fun twoWordFormulas(
        recent: List<String>,
        ownStems: Set<String>,
        topicUserLines: List<String>,
        names: Set<String>,
        alreadyMatched: Set<String>,
    ): List<Pair<String, Int>> {
        val userBigrams = topicUserLines.flatMap { line ->
            val ws = word.findAll(line).map { stem(it.value) }.toList()
            ws.windowed(2).map { (a, b) -> "$a $b" }
        }.toSet()
        val pairCounts = LinkedHashMap<String, Int>()
        val pairForms = HashMap<String, String>()
        recent.forEach { reply ->
            val seen = HashSet<String>()
            val ws = word.findAll(reply).map { it.value }.toList()
            ws.windowed(2).forEach { (w1, w2) ->
                val s1 = stem(w1)
                val s2 = stem(w2)
                if (s1 in names || s2 in names) return@forEach
                if (s1 in alreadyMatched && s2 in alreadyMatched) return@forEach
                val significant = (w1.length >= 3 && w2.length >= 5) || (w1.length >= 5 && w2.length >= 3)
                if (!significant || (everyday(w1) && everyday(w2))) return@forEach
                if (obscene.containsMatchIn(w1.lowercase()) || obscene.containsMatchIn(w2.lowercase())) return@forEach
                if (s1 in ownStems && s2 in ownStems) return@forEach
                val key = "$s1 $s2"
                if (key !in userBigrams && seen.add(key)) {
                    pairCounts[key] = (pairCounts[key] ?: 0) + 1
                    pairForms.putIfAbsent(key, "${w1.lowercase()} ${w2.lowercase()}")
                }
            }
        }
        return pairCounts.entries
            .filter { it.value >= MIN_REPLIES }
            .sortedByDescending { it.value }
            .map { pairForms.getValue(it.key) to it.value }
    }

    private val SHORT_HABIT_WORDS = setOf("чай", "чаю", "чаї", "tea", "mug", "cup")
    private val DOMESTIC_PROP_GROUPS = listOf(
        Regex("(?iu)(?<![\\p{L}])(?:кав\\p{L}*|коф\\p{L}*|чай\\p{L}*|чаю|чаєм|чаш[кц]\\p{L}*|круж[кц]\\p{L}*|горнят\\p{L}*|лат+е|капуч\\p{L}*|еспресо|эспрессо|coffee|tea|latte|cappuccino|espresso|mug|cup\\s+of)(?![\\p{L}])"),
        Regex("(?iu)(?<![\\p{L}])(?:плед\\p{L}*|ковдр\\p{L}*|свіч[кц]\\p{L}*|дощ\\p{L}*\\s+за\\s+вікн\\p{L}*|blanket|candle)(?![\\p{L}])"),
    )
    private val openingEcho = Regex("(?iu)^[\\s*_«\"]*([\\p{L}]{2,})\\s*(?:[,—–-]\\s*|\\s+)(?:то\\s+(?:й\\s+)?|так\\s+)\\1(?![\\p{L}])")
    private val stallingWardrobeMotif = Regex("(?iu)(?:переодяг|перевдяг|переоден)\\p{L}*[^.!?\n]{0,35}(?:зручн|удобн|комфорт)")

    private fun styleTics(scope: List<String>, userLines: List<String>): List<String> {
        if (scope.size < MIN_REPLIES) return emptyList()
        val tics = mutableListOf<String>()
        val motifScope = scope.takeLast(MOTIF_WINDOW)
        if (DOMESTIC_PROP_GROUPS.any { rx -> motifScope.count { rx.containsMatchIn(it) } >= 2 && userLines.none { rx.containsMatchIn(it) } }) {
            tics += "Drop recurring domestic filler props (drinks, mugs, cozy background clichés) unless the other person brings them up — react directly to what they actually said."
        }
        if (motifScope.count { stallingWardrobeMotif.containsMatchIn(it) } >= 2) {
            tics += "Several of your recent replies stall or ask to change into something more comfortable; drop that motif completely."
        }
        val tail4 = scope.takeLast(4)
        val tail3 = scope.takeLast(3)
        // NOTE: Do NOT emit an emoji-count tic ("Your last four replies all carried emoji.") — models echo it as in-character
        // meta-commentary ("🙃 — ні, без емодзі. Приберу.") in production chats.
        shape(scope.takeLast(WINDOW))?.let { tics += it }
        if (tail3.any { openingEcho.containsMatchIn(it) }) {
            tics += "Several of your replies open by mirroring the other person's opening word back in a formula («X — то й X»)."
        }
        echo(scope.takeLast(WINDOW), userLines)?.let { tics += it }
        val recentUserLower = userLines.takeLast(3).joinToString("\n").lowercase()
        fun extractBigrams(reply: String): Map<String, String> =
            word.findAll(reply).map { it.value.lowercase() }.toList().windowed(2)
                .filter { (a, b) -> (a.length >= 3 && b.length >= 5) || (a.length >= 5 && b.length >= 3) }
                .associate { (a, b) -> "$a $b" to "${stem(a)} ${stem(b)}" }
        val ignoredBigrams = setOf("я не", "і я", "ти ж")
        val tailMaps = tail4.map(::extractBigrams)
        val streakCount = if (tailMaps.size == 4) 4 else 3
        val streakMaps = if (tailMaps.size == 4) tailMaps else tail3.map(::extractBigrams)
        val fourCommon = if (tailMaps.size == 4) {
            tailMaps[0].values.toSet().filter { s -> s !in ignoredBigrams && tailMaps.drop(1).all { s in it.values } }
        } else emptyList()
        val matched = fourCommon.firstOrNull()?.let { stemPair ->
            tailMaps[0].entries.first { it.value == stemPair }.key to "four"
        } ?: run {
            val maps3 = tail3.map(::extractBigrams)
            val threeCommon = if (maps3.size == 3) {
                maps3[0].values.toSet().filter { s -> s !in ignoredBigrams && maps3.drop(1).all { s in it.values } }
            } else emptyList()
            threeCommon.firstNotNullOfOrNull { stemPair ->
                val form = maps3[0].entries.first { it.value == stemPair }.key
                if (recentUserLower.contains(form)) null else form to "three"
            }
        }
        if (matched != null && (streakCount >= 3 && streakMaps.isNotEmpty())) {
            tics += "Your own phrase «${matched.first}» was in each of your last ${matched.second} replies."
        }
        return tics
    }

    private val NUMBER = mapOf(2 to "two", 3 to "three", 4 to "four", 5 to "five")

    /** REP-07, one owner of her replies' shape: [MIN_SHAPE] or more of her last replies with the same number (2+) of paragraphs, or 4 straight. */
    private fun shape(recent: List<String>): String? {
        val paragraphs = recent.map { r -> r.split(Regex("\n\\s*\n")).count { it.isNotBlank() } }
        val best = paragraphs.filter { it >= 2 }.groupingBy { it }.eachCount().maxByOrNull { it.value }
        if (best != null && best.value >= MIN_SHAPE) {
            val k = best.key
            val n = best.value
            return "$n of your last ${recent.size} replies have the same shape: ${NUMBER[k] ?: k.toString()} short paragraphs one after another."
        }
        val tail4 = paragraphs.takeLast(4)
        if (tail4.size == 4 && tail4.first() >= 2 && tail4.all { it == tail4.first() }) {
            val k4 = tail4.first()
            return "Your last four replies all have the same shape: ${NUMBER[k4] ?: k4.toString()} short paragraphs one after another."
        }
        return null
    }

    private const val MIN_SHAPE = 5
    private val quote = Regex("[«\"“„]([^»\"”“\n]{1,60})[»\"”“]")

    /** REP-07: her replies that quote his own words back in quotes («не буду зай» — це ти так відмовився?), from two of her last replies. */
    private fun echo(recent: List<String>, userLines: List<String>): String? {
        val his = userLines.joinToString("\n").lowercase()
        val quoted = recent.mapNotNull { r -> quote.findAll(r).map { it.groupValues[1].trim() }.firstOrNull { it.length >= 3 && his.contains(it.lowercase()) } }
        if (quoted.size < 2) return null
        return "In ${quoted.size} of your last ${recent.size} replies you quoted the user's own words back in quotes (" + quoted.joinToString(", ") { "«$it»" } + ")."
    }

    /**
     * The per-turn line, or null when nothing came back. [here]: her replies in this chat, when [replies] counts her other chats
     * too (REP-02): only what she has already said here is named (REP-03). Named in a chat or a room where nobody had said it,
     * «Leave out «кава»» put coffee into the request, and her first line in the room was about coffee nobody had mentioned
     * (Pixel 10, 7.0.2, 09:41; the user: «Нові персонажі без причини згадують каву»).
     */
    /**
     * Profile items (e.g. from Likes/Dislikes/Goals) whose content stem repeated in at least [MIN_REPLIES] of [replies]
     * without being introduced in [latestUserLines]: suppressing the whole item avoids single-word "pink elephant" substitution.
     */
    fun repeatedProfileItems(replies: List<String>, latestUserLines: List<String>, items: List<String>): Set<String> {
        if (items.isEmpty()) return emptySet()
        val recent = replies.map(String::trim).filter(String::isNotBlank).takeLast(WINDOW)
        if (recent.size < MIN_REPLIES) return emptySet()
        val userStems = latestUserLines.filterNot { negatedUserLine.containsMatchIn(it) }
            .flatMap { line -> word.findAll(line).map { stem(it.value) }.toList() }.toSet()
        val count = HashMap<String, Int>()
        recent.forEach { reply ->
            word.findAll(reply).map { it.value }.filter { it.length >= 4 && !everyday(it) }
                .map(::stem).distinct().forEach { s -> count[s] = (count[s] ?: 0) + 1 }
        }
        val repeatedStems = count.entries.filter { (s, n) -> n >= MIN_REPLIES && s !in userStems }.map { it.key }.toSet()
        if (repeatedStems.isEmpty()) return emptySet()
        return items.filter { item ->
            word.findAll(item).map { it.value }.filter { it.length >= 4 && !everyday(it) }
                .any { w -> val s = stem(w); s in repeatedStems || repeatedStems.any { r -> r.length >= 4 && s.length >= 4 && r.take(4) == s.take(4) } }
        }.toSet()
    }

    /** Content stems of [items] for filtering out redundant "Leave them out" hints after whole-item suppression. */
    fun profileStems(items: Collection<String>): Set<String> = items.flatMap { item ->
        word.findAll(item).map { it.value }.filter { it.length >= 4 && !everyday(it) }.map(::stem).toList()
    }.toSet()

    fun note(
        replies: List<String>,
        own: String,
        userLines: List<String>,
        here: List<String>? = null,
        suppressedStems: Set<String> = emptySet(),
    ): String? {
        val found = find(replies, own, userLines)
            .filter { here == null || said(it, here) }
            .filterNot { item ->
                suppressedStems.isNotEmpty() && word.findAll(item).any { stem(it.value) in suppressedStems }
            }
        val tics = styleTics(here ?: replies, userLines)
        if (found.isEmpty() && tics.isEmpty()) return null
        return buildList {
            if (found.isNotEmpty()) {
                add(
                    "Came back in several of your latest replies, though not part of how you are written: " +
                        found.joinToString(", ") { "«$it»" } + ". Leave them out unless the user brings them up.",
                )
            }
            addAll(tics)
            add("Apply silently without mentioning or commenting on this note.")
        }.joinToString(" ")
    }
}
