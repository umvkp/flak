package dev.flak.ai.domain.character

/**
 * What a character's latest replies keep saying that is not hers by her saved character (REP-01; the user, 2026-10-20:
 * «шаблонних фраз не має бути. тільки ті патерни які притаманні якомусь персонажу по характеру»). In the backups of 12–20.10
 * coffee came up in 9–35 % of the replies of Yulia, Lera, Alina and Ksyusha while the user hardly named it («кава вже холодна»,
 * «кава вже друга»); «нікуди не…», «я тут», «😌» came back the same way. The earlier replies travel verbatim, and a model goes
 * on with what it wrote.
 *
 * FlaK changes no reply. It tells her, in the per-turn part, which of her own words came back in at least [MIN_REPLIES] of her
 * latest [WINDOW] replies — an emoji, an interjection she opens with, a word in any of its forms — leaving out what her saved
 * texts quote or give as emoji (her own manner: «йой», «блін», «карочє»; REP-04), what the user's recent lines talk about (the topic is the
 * conversation's, not her habit) and names.
 */
object RepeatedWords {
    const val WINDOW = 8
    const val MIN_REPLIES = 3
    private const val MAX = 6

    private val word = Regex("[\\p{L}'’ʼ]+")
    private val emoji = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B50}]")
    private val sentenceEnd = Regex("(?<=[.!?…\\n])\\s*")

    /**
     * REP-04 (the user, 2026-10-22: «ЗНОВУ ЗГАДКИ ПРО КАВУ ПОСТІЙНІ»): her written manner is what her saved texts quote — «ало»,
     * «йой», «блін», «карочє», «Мм». A word that only describes her («власний смак (у музиці, кіно, каві)») is no manner: kept
     * out as hers, coffee came back in four of «Ксюша · копія»'s replies in half an hour and was never named.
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

    /** Words of four letters and more that every reply may have: pronouns, particles, auxiliaries (uk, ru, en). */
    private val common = setOf(
        "тобі", "тебе", "мене", "мені", "його", "вона", "воно", "вони", "тобою", "мною", "собі", "себе", "свою", "свій", "своя", "своє", "свої",
        "твоя", "твій", "твоє", "твої", "твою", "моєї", "моїй", "мого", "моєму", "нашу", "наша", "наше", "наші", "тому", "тоді", "коли", "якщо",
        "тільки", "лише", "просто", "дуже", "також", "зараз", "тепер", "навіть", "через", "після", "перед", "може", "можу", "можеш", "буде",
        "було", "була", "були", "бути", "буду", "будеш", "знаю", "знаєш", "хочу", "хочеш", "треба", "така", "такий", "таке", "такі", "цього",
        "цієї", "того", "який", "яка", "яке", "які", "чого", "чому", "нічого", "щось", "хтось", "десь", "якось", "трохи", "отак", "ніби",
        "наче", "хоча", "поки", "навіщо", "давай", "реально", "взагалі", "завжди", "ніколи", "тебя", "меня", "мене", "тоже", "очень",
        "только", "сейчас", "может", "будет", "было", "этот", "чтобы", "когда", "если", "просто", "тебе", "меня", "that", "this", "with",
        "have", "just", "your", "what", "when", "will", "would", "like", "about", "there", "here", "them", "they", "then", "than", "from",
        "into", "really", "know", "want",
    )

    /**
     * Swearing is a register, not a habit: whether she swears is the user's (Adult words, his request — MEM-16). Named here, the
     * words she swore with at his request came back as «Leave them out» after three replies (Yulia, 22.10 18:40–18:43: four of
     * seven replies swore, then none), REP-05.
     */
    private val obscene = Regex("^(бля|хуй|хуя|хує|хуї|хуйн|пізд|пизд|єба|їба|еба|ёба|йоба|заєб|заеб|наху|поху|охуї|охує|охуе|сука|суки|сучк|сучар|залуп|мудак|гандон|fuck|shit|cunt|bitch)")

    /** Whether [found] (a word, an emoji, an opening interjection «Мм…») is in one of [replies]. */
    private fun said(found: String, replies: List<String>): Boolean = when {
        found.endsWith("…") -> found.removeSuffix("…").let { o -> replies.any { r -> word.find(r)?.value?.let { interjection(it) == interjection(o) } == true } }
        emoji.matches(found) -> replies.any { it.contains(found) }
        else -> stem(found).let { s -> replies.any { r -> word.findAll(r).any { stem(it.value) == s } } }
    }

    /** A word without its ending: «кава», «каву», «кавою» → «кав»; «холодна», «холодною» → «холодн». */
    fun stem(w: String): String {
        var s = w.lowercase().replace('’', '\'').replace('ʼ', '\'')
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
        if (recent.size < MIN_REPLIES) return emptyList()
        val ownManner = manner(own)
        val ownStems = word.findAll(ownManner).map { stem(it.value) }.toSet()
        val userStems = userLines.flatMap { line -> word.findAll(line).map { stem(it.value) }.toList() }.toSet()
        // A name is capitalised inside a sentence: «Марина», «Макс» are who they talk about, never a habit.
        val names = recent.flatMap { reply ->
            reply.split(sentenceEnd).flatMap { s -> word.findAll(s).drop(1).map { it.value }.filter { it.first().isUpperCase() }.map(::stem).toList() }
        }.toSet()
        val count = LinkedHashMap<String, Int>()
        val shown = HashMap<String, String>()
        recent.forEach { reply ->
            val items = LinkedHashMap<String, String>()
            emoji.findAll(reply).forEach { items.putIfAbsent("e:" + it.value, it.value) }
            word.find(reply)?.value?.takeIf { interjection(it).length < 4 && reply.startsWith(it) }?.let { items["o:" + interjection(it)] = it + "…" }
            word.findAll(reply).map { it.value }.filter { it.length >= 4 && it.lowercase() !in common && !obscene.containsMatchIn(it.lowercase()) }
                .forEach { w -> items.putIfAbsent("w:" + stem(w), w.lowercase()) }
            items.forEach { (k, v) -> count[k] = (count[k] ?: 0) + 1; shown.putIfAbsent(k, v) }
        }
        return count.entries.filter { (k, n) ->
            n >= MIN_REPLIES && when (k[0]) {
                'e' -> k.substring(2) !in own
                'o' -> k.substring(2).let { o -> stem(o) !in ownStems && stem(o) !in userStems && word.findAll(ownManner).none { interjection(it.value) == o } }
                else -> k.substring(2).let { s -> s !in ownStems && s !in userStems && s !in names }
            }
        }.sortedByDescending { it.value }.take(MAX).map { shown.getValue(it.key) }
    }

    /**
     * The per-turn line, or null when nothing came back. [here]: her replies in this chat, when [replies] counts her other chats
     * too (REP-02): only what she has already said here is named (REP-03). Named in a chat or a room where nobody had said it,
     * «Leave out «кава»» put coffee into the request, and her first line in the room was about coffee nobody had mentioned
     * (Pixel 10, 7.0.2, 09:41; the user: «Нові персонажі без причини згадують каву»).
     */
    fun note(replies: List<String>, own: String, userLines: List<String>, here: List<String>? = null): String? =
        find(replies, own, userLines).filter { here == null || said(it, here) }.takeIf { it.isNotEmpty() }?.let { found ->
            "Came back in several of your latest replies, though not part of how you are written: " +
                found.joinToString(", ") { "«$it»" } + ". Leave them out unless the user brings them up."
        }
}
