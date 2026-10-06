package dev.flak.ai.domain.adult

/**
 * Adult and obscene vocabulary for Ukrainian, Russian and English, as data.
 *
 * A [Lexeme] is a word family, not a word: it matches every inflected form through its stems, and
 * it carries every meaning ([Sense]) the family has. Which meaning a particular use has is not a
 * lexicon question; [AdultContextClassifier] decides it from the sentence. Families whose everyday
 * meaning is ordinary ("член" member, "cock" rooster, "яйця" eggs, "кінчити" finish) are marked
 * [Lexeme.ambiguous] and count as adult only in an adult context.
 *
 * Matching runs on tokens normalised by [AdultText]: case, leet digits, stretched letters, masked
 * letters ("f*ck", "х*й"), mixed Latin/Cyrillic look-alikes and Latin transliteration of Cyrillic
 * ("blyat", "pizdec", "suka").
 *
 * Extending it: add a [Lexeme] (stems are lowercase prefixes after normalisation; [Lexeme.exact]
 * holds whole forms where a prefix would over-match; [Lexeme.excludes] holds ordinary words that
 * share a stem, e.g. "трахея" for "трах").
 */
enum class AdultCategory { PROFANITY, ANATOMY, SEXUAL_TERM, SEXUAL_ACTION, NUDITY, ADULT_CONTEXT }

/** How a use of a word is meant, decided per occurrence. */
enum class AdultRole {
    /** An exclamation, insult or curse with no visual referent ("бля", "wtf", "сука" as an oath). */
    EXPLETIVE,
    /** An obscene word used as a degree word; [Sense.meaning] is its plain meaning ("охуенний" → "amazing"). */
    INTENSIFIER,
    /** It names a body part, nudity, a sexual thing or an adult quality. */
    REFERENT,
    /** It names a sexual act. */
    ACTION,
}

/** One meaning of a word family. [neutral]: the precise, neutral English wording of that meaning. */
data class Sense(val category: AdultCategory, val role: AdultRole, val neutral: String)

data class Lexeme(
    val id: String,
    val stems: List<String> = emptyList(),
    val exact: List<String> = emptyList(),
    val senses: List<Sense>,
    val ambiguous: Boolean = false,
    val excludes: List<String> = emptyList(),
    /** Derived forms whose meaning is fixed (an intensifier or an oath), checked before [senses]. */
    val derived: List<Pair<String, Sense>> = emptyList(),
    /** A compliment about a person ("гаряча", "hot"): adult in tone, never a request for explicit content. */
    val compliment: Boolean = false,
    /** Vulgar wording of its meaning (not clinical): masked in a character's own speech when Adult Words is OFF. */
    val slang: Boolean = false,
) {
    val primary get() = senses.first()
}

object AdultLexicon {
    private fun s(c: AdultCategory, r: AdultRole, n: String) = Sense(c, r, n)
    private val oath = s(AdultCategory.PROFANITY, AdultRole.EXPLETIVE, "")
    private fun good(n: String = "amazing") = s(AdultCategory.PROFANITY, AdultRole.INTENSIFIER, n)
    private fun bad(n: String = "terrible") = s(AdultCategory.PROFANITY, AdultRole.INTENSIFIER, n)
    private fun anatomy(n: String) = s(AdultCategory.ANATOMY, AdultRole.REFERENT, n)
    private fun act(n: String) = s(AdultCategory.SEXUAL_ACTION, AdultRole.ACTION, n)
    private fun term(n: String) = s(AdultCategory.SEXUAL_TERM, AdultRole.REFERENT, n)
    private fun nude(n: String) = s(AdultCategory.NUDITY, AdultRole.REFERENT, n)
    private fun context(n: String) = s(AdultCategory.ADULT_CONTEXT, AdultRole.REFERENT, n)

    val lexemes: List<Lexeme> = listOf(
        // ---- PROFANITY (with the anatomical / sexual senses some families also have) ----------
        Lexeme("blyad", stems = listOf("бляд", "блят", "блядс"), exact = listOf("бля", "blya", "bljad"),
            senses = listOf(oath)),
        Lexeme("suka", exact = listOf("сука", "суки", "суко", "суку", "сукою", "сучка", "сучки", "сучку", "сучара", "сучий", "сучья", "сучій", "сучої", "bitch", "bitches", "bitchy"),
            senses = listOf(oath)),
        Lexeme("khuy", stems = listOf("хуй", "хуя", "хує", "хуе", "хуї", "хуи", "хуё", "хуйн", "хуев", "хуёв", "хуил", "хуяр", "хуяч"),
            senses = listOf(oath, anatomy("penis")),
            derived = listOf(
                "охуен" to good(), "охуєн" to good(), "ахуен" to good(), "охуенн" to good(), "охуитель" to good(),
                "охуе" to good("stunned"), "охуї" to good("stunned"), "охуі" to good("stunned"),
                "хуйов" to bad(), "хуёв" to bad(), "хуев" to bad(), "хуйн" to bad("nonsense"),
                "нахуй" to oath, "нахуя" to oath, "похуй" to oath, "похую" to oath, "дохуя" to good("a lot"), "дофіга" to good("a lot"),
                "захуя" to oath, "нихуя" to oath, "ніхуя" to oath, "хуйл" to oath,
            )),
        Lexeme("pizd", stems = listOf("пизд", "пізд", "піздо", "пиздо"),
            senses = listOf(oath, anatomy("vulva")),
            derived = listOf(
                "пиздат" to good(), "піздат" to good(), "пиздец" to bad("a disaster"), "піздец" to bad("a disaster"), "пиздець" to bad("a disaster"), "піздець" to bad("a disaster"),
                "пиздеж" to bad("lies"), "пиздёж" to bad("lies"), "пиздюл" to oath, "спизд" to oath, "пиздан" to oath, "пиздит" to oath, "пиздіт" to oath,
            )),
        Lexeme("ebat", stems = listOf("еба", "ебу", "ебе", "ебё", "ебл", "ебн", "еби", "ёба", "ёбн", "ёбы", "їба", "їбу", "їбе", "їбл", "їбн", "їби", "йоба", "йоб",
            "заеб", "заїб", "наеб", "наїб", "уеб", "уїб", "выеб", "виїб", "доеб", "доїб", "поеб", "поїб", "отъеб", "відїб", "въеб", "вїб", "ебуч", "їбуч", "разъеб", "розїб"),
            senses = listOf(oath, act("having sex")),
            excludes = listOf("ебол", "ебон", "ебен"),
            derived = listOf(
                "заебис" to good(), "заебісь" to good(), "заїбіс" to good(), "заебца" to good(), "ебанут" to bad("crazy"), "їбанут" to bad("crazy"),
                "ебан" to oath, "їбан" to oath, "ебуч" to oath, "їбуч" to oath, "ебло" to oath, "їбло" to oath, "заеб" to bad("exhausted"), "заїб" to bad("exhausted"),
                "наеб" to bad("cheated"), "наїб" to bad("cheated"), "уеб" to oath, "уїб" to oath, "выеб" to oath, "виїб" to oath, "ёбаный" to oath,
            )),
        Lexeme("fuck", stems = listOf("fuck", "fuk", "fck", "phuck", "fvck", "motherfuck", "mothafuck"), exact = listOf("fk", "wtf", "stfu", "fml"),
            senses = listOf(oath, act("having sex")),
            derived = listOf("fucking" to good("really"), "fuckin" to good("really"), "motherfuck" to oath, "fucked" to bad("ruined"), "fuckup" to bad("a mess"), "wtf" to oath, "stfu" to oath, "fml" to oath)),
        Lexeme("shit", stems = listOf("shit", "sh1t", "bullshit", "shitt"), exact = listOf("crap", "crappy", "damn", "dammit", "goddamn", "piss", "pissed"), senses = listOf(oath),
            derived = listOf("shitty" to bad(), "crappy" to bad(), "bullshit" to bad("nonsense"))),
        Lexeme("asshole", stems = listOf("asshole", "arsehole", "bastard", "bollock", "wanker", "twat", "douche", "jackass"), senses = listOf(oath)),
        Lexeme("mudak", stems = listOf("мудак", "мудил", "мудоз", "мудач", "долбоеб", "долбоёб", "довбойоб", "дебіл", "дебил", "уебок", "уёбок", "гандон", "гондон", "залуп", "курв", "шлюх", "шльон", "шалав", "підар", "пидар", "пидор", "підор", "педик"),
            senses = listOf(oath), excludes = listOf("мудр")),
        Lexeme("hivno", stems = listOf("гівн", "говн", "срак", "сраний", "сраный", "срат", "засран", "обосра", "обісра", "насра", "херн", "херов", "хрен"),
            exact = listOf("хер", "нахер", "похер", "нахєр"), senses = listOf(oath, anatomy("penis")),
            excludes = listOf("херсон", "херес", "хрень", "херниа", "хернія", "херо", "херб", "херм"),
            derived = listOf("хреново" to bad(), "херово" to bad(), "херов" to bad(), "херн" to bad("nonsense"), "хрен" to oath, "нахер" to oath, "похер" to oath, "гівн" to bad(), "говн" to bad())),

        // ---- ANATOMY ------------------------------------------------------------------------
        Lexeme("breasts", stems = listOf("сиськ", "сіськ", "цицьк", "цицк", "титьк", "тітьк", "сисяр", "сисек", "сисечк"), exact = listOf("сиси", "сисі", "сись", "tits", "titties", "titty", "boob", "boobs", "boobies", "knockers", "jugs", "melons"),
            slang = true, senses = listOf(anatomy("breasts"))),
        Lexeme("nipples", exact = listOf("соски", "сосок", "соска", "сосками", "сосків", "сосков", "nipple", "nipples"),
            senses = listOf(anatomy("nipples")), ambiguous = true),
        Lexeme("buttocks", stems = listOf("жоп", "сідниц", "ягодиц", "булочк", "попк", "попочк"), exact = listOf("дупа", "дупи", "дупу", "дупою", "дупі", "дупка", "дупці", "попа", "попу", "попи", "попой", "butt", "butts", "booty", "bum", "buttocks", "ass", "arse", "asses"),
            slang = true, senses = listOf(anatomy("buttocks"), oath), ambiguous = true,
            derived = listOf("жопн" to bad(), "жопа" to anatomy("buttocks"))),
        Lexeme("penis", stems = listOf("пеніс", "пенис", "писюн", "пісюн", "пиписк", "піпіськ", "пипис", "фаллос", "фалос", "penis", "phallus", "schlong"),
            senses = listOf(anatomy("penis"))),
        Lexeme("penis_ambiguous", exact = listOf("член", "члена", "члену", "членом", "члени", "dick", "dicks", "cock", "cocks", "prick", "dong"),
            slang = true, senses = listOf(anatomy("penis"), oath), ambiguous = true),
        Lexeme("vulva", stems = listOf("вагін", "вагин", "піхв", "влагалищ", "вульв", "лобок", "лобк", "клітор", "клитор", "vagin", "vulva", "clit", "labia", "pubic"),
            senses = listOf(anatomy("vulva"))),
        Lexeme("vulva_ambiguous", exact = listOf("киска", "киску", "кицька", "кицьку", "pussy", "pussies", "cunt", "cunts", "snatch", "beaver"),
            slang = true, senses = listOf(anatomy("vulva"), oath), ambiguous = true),
        Lexeme("testicles", exact = listOf("яйця", "яєць", "яйцям", "яйца", "яиц", "яичк", "яєчк", "яички", "яєчка", "balls", "nuts", "testicles", "testes", "scrotum", "мошонк", "мошонка"),
            senses = listOf(anatomy("testicles")), ambiguous = true),

        // ---- SEXUAL_TERM -------------------------------------------------------------------
        Lexeme("sex", exact = listOf("секс", "сексу", "сексом", "sex", "sexting", "секстинг"),
            senses = listOf(term("sex"))),
        Lexeme("porn", stems = listOf("порн", "porn", "p0rn", "хентай", "hentai", "xxx"), senses = listOf(term("pornography"))),
        Lexeme("orgasm", stems = listOf("оргазм", "orgasm", "оргі", "оргия", "orgy", "orgies", "еякул", "эякул", "ejacul", "сперм", "sperm", "semen", "cumshot"),
            senses = listOf(term("orgasm"))),
        Lexeme("oral", stems = listOf("мінет", "минет", "blowjob", "кунілінг", "куннилинг", "cunnilingus", "fellatio", "анальн", "rimming", "бдсм", "bdsm", "фетиш", "fetish", "презерватив", "condom", "дилдо", "dildo", "вібратор", "вибратор", "vibrator", "ерекц", "эрекц", "erection", "hardon", "hard-on", "стояк"),
            exact = listOf("bj", "анал", "anal"), slang = true, senses = listOf(term("an explicit sexual act"))),

        // ---- SEXUAL_ACTION ----------------------------------------------------------------
        Lexeme("trakh", stems = listOf("трах", "трахн", "трахат", "трахал", "відтрах", "оттрах", "перепихн", "перепих"),
            slang = true, senses = listOf(act("having sex")), excludes = listOf("трахе", "трахом")),
        Lexeme("masturbate", stems = listOf("мастурб", "дроч", "надроч", "задроч", "masturb", "wank", "jerkoff", "jerk off", "fap"),
            slang = true, senses = listOf(act("masturbating")), derived = listOf("задрот" to oath, "задрочен" to bad("exhausted"))),
        Lexeme("make_love", stems = listOf("кохатися", "кохаються", "кохалися", "займатися коханням", "заниматься любовью", "переспа", "переспат"),
            exact = listOf("bang", "banged", "banging", "screw", "screwed", "screwing", "hump", "humping", "shag", "shagging", "smash"),
            senses = listOf(act("being intimate")), ambiguous = true),
        Lexeme("finish", exact = listOf("кінчити", "кінчив", "кінчила", "кінчаю", "кінчає", "кінчати", "кончить", "кончил", "кончила", "кончаю", "кончает", "кончать", "cum", "cumming"),
            slang = true, senses = listOf(act("reaching orgasm")), ambiguous = true),
        Lexeme("suck", stems = listOf("смокта", "смокче", "сосат", "сосёт", "сосет", "отсос", "відсос", "lick"), exact = listOf("suck", "sucks", "sucking", "sucked", "licking"),
            slang = true, senses = listOf(act("oral sex")), ambiguous = true),

        // ---- NUDITY ------------------------------------------------------------------------
        Lexeme("nude", stems = listOf("голяк", "голиш", "оголен", "обнажен", "naked", "nude", "nudity", "topless", "bottomless", "unclothed"),
            exact = listOf("ню", "без одягу", "без одежды", "без білизни", "без белья", "in the nude"),
            senses = listOf(nude("nude"))),
        // Adjectives that also describe things ("голі стіни", "bare walls"): nude only about a person.
        Lexeme("nude_adjective", exact = listOf("гола", "голий", "голі", "голу", "голою", "голим", "голая", "голый", "голые", "голую", "роздягнена", "роздягнений", "раздетая", "раздетый", "undressed"),
            stems = listOf("роздягн", "раздет", "раздев", "роздяга", "undress"),
            senses = listOf(nude("nude")), ambiguous = true),
        Lexeme("strip", exact = listOf("strip", "stripping", "striptease", "стриптиз", "стрип"), senses = listOf(nude("undressing")), ambiguous = true),

        // ---- ADULT_CONTEXT -----------------------------------------------------------------
        Lexeme("erotic", stems = listOf("еротик", "эротик", "еротичн", "эротичн", "erotic", "nsfw"), exact = listOf("18+"),
            senses = listOf(context("erotic"))),
        // Each adult-context family keeps its own meaning: normalisation never turns "intimate" into "erotic".
        Lexeme("intimate", stems = listOf("інтимн", "интимн", "intimate"), senses = listOf(context("intimate")), ambiguous = true),
        Lexeme("revealing", stems = listOf("відверт", "откровенн", "explicit", "розкут", "раскрепощ"), senses = listOf(context("revealing")), ambiguous = true,
            excludes = listOf("відвертість", "откровенность", "відверто кажучи", "откровенно говоря")),
        Lexeme("boudoir", stems = listOf("будуар", "boudoir"), senses = listOf(context("boudoir-style"))),
        Lexeme("sensual", stems = listOf("сексуальн", "sexual", "sexy", "sensual", "seductiv", "спокусл", "соблазн", "пристрасн", "страстн", "provocativ", "провокатив", "sultry", "steamy", "naughty", "kinky", "пошл"),
            senses = listOf(context("alluring"))),
        Lexeme("lingerie", stems = listOf("білизн", "бельё", "белье", "белья", "lingerie", "underwear", "panties", "трусик", "трусиках", "стрінг", "стринг", "thong", "бюстгальтер", "лифчик", "ліфчик", "bra"),
            exact = listOf("bra", "bras"), senses = listOf(context("lingerie"))),
        Lexeme("hot_person", exact = listOf("гаряча", "гарячий", "гарячою", "горячая", "горячий", "hot", "hottie"),
            senses = listOf(context("attractive")), ambiguous = true, compliment = true),
    )
}
