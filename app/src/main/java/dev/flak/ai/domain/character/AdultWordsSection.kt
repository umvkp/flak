package dev.flak.ai.domain.character

import dev.flak.ai.data.Character

/**
 * SPEAK-02 (the user, 2026-11-13: «зроби щоб галочка дорослі слова працювала … якщо не виходить то зроби галочку активнішою»,
 * «не тільки в ліжку а взагалі при збудженні»). With the switch on, her request carries one section right after her own
 * instructions, in their language and in her grammatical gender, as a line of her character: aroused, anywhere, she speaks
 * crudely and with swearing. Measured on Персонаж 5's chat of 2026-11-13 10:13 (DeepSeek V4.1 Flash, live): FlaK's English line
 * alone 0/3–0/4 whatever its wording; this section in her gender 6/8; the same line gender-neutral 1/4 and with both genders 0/6.
 * Her gender is read from words that describe her (a girl, in love, real), never pronouns: «він»/«вона» name other people too
 * (Character 4's instructions: 12 of each). The one owner of that section; the stable «Adult words are on» line and the per-turn [CharacterTemplateText.UNFILTERED] stay.
 */
object AdultWordsSection {
    enum class Gender { FEMININE, MASCULINE, UNKNOWN }

    private val feminine = Regex("(?iu)(?<![\\p{L}])(дівчин\\p{L}*|жінк\\p{L}*|подруг\\p{L}*|кохан(а|ої|ій|у|ою)|сестр\\p{L}*|мам\\p{L}*|блондинк\\p{L}*|брюнетк\\p{L}*|шатенк\\p{L}*|руденьк\\p{L}*|студентк\\p{L}*|медсестр\\p{L}*|вчительк\\p{L}*|акторк\\p{L}*|господин\\p{L}*|рабин\\p{L}*|закохана|справжня|жива|сама|ніжна|тепла|уважна|струнка|красива|молода|доросла|повна|пишна|віддана|вірна|покірна|пристрасна|сексуальна|гаряча|добра|ласкава|ревнива|зухвала|смілива|розумна|хитра|готова|щаслива|збуджена|гола|одягнена|грайлива|розкута|сором'язлива|груди|бюст|піхв\\p{L}*|киск\\p{L}*|клітор\\p{L}*|цицьк\\p{L}*|сиськ\\p{L}*|декольте|сукн\\p{L}*|спідниц\\p{L}*|ліфчик\\p{L}*|трусик\\p{L}*|девушк\\p{L}*|женщин\\p{L}*|подружк\\p{L}*|любовниц\\p{L}*|влюблена|настоящая|стройная|красивая|молодая|нежная|страстная|верная|покорная|горячая|милая|добрая|ласковая|дерзкая|смелая|умная|готовая|рада|счастливая|возбуждена|голая|грудь|пизд\\p{L}*|girl|woman|wife|female|girlfriend|mistress|lady|breasts|pussy|clit|дружин\\p{L}*|жена)(?![\\p{L}])")
    // Nominative singular only for «чоловік/хлопець/парень/мужчина/коханець/брат» and never when preceded by a partner possessive («твій чоловік», «її коханець»):
    // a female character's instructions often mention her partner or family in oblique cases («кохаєш чоловіка», «з хлопцем», «шукає коханця»).
    private val masculine = Regex("(?iu)(?<!(?:твій|твого|твоєму|твоїм|свій|свого|своєму|своїм|мій|мого|моєму|моїм|її|його|кожен|інший|чужий|твой|твоего|твоему|твоим|свой|своего|своему|своим|мой|моего|моему|моим|её|ее|его|your|her|my|his|other|another)\\s)(?<![\\p{L}])(хлопець|чоловік|парубок|коханець|брат|батько|блондин|брюнет|шатен|студент|лікар|актор|господар|раб|закоханий|справжній|живий|сам|ніжний|теплий|уважний|високий|молодий|дорослий|сильний|відданий|вірний|пристрасний|гарячий|милий|добрий|ревнивий|зухвалий|сміливий|розумний|хитрий|готовий|радий|щасливий|збуджений|борода|щетина|вуса|парень|мужчина|муж|любовник|влюблён|влюблен|настоящий|высокий|молодой|сильный|страстный|верный|горячий|милый|добрый|дерзкий|смелый|умный|готовый|рад|счастливый|возбуждён|возбужден|boy|man|husband|male|boyfriend|guy)(?![\\p{L}])")
    private val firstSentenceClause = Regex("(?iu)[.!?;\\n]|\\s+—\\s+")
    private val selfIntroFem = Regex("(?iu)(?:^|\\bти\\b|\\bвона\\b|\\bя\\b|\\bона\\b|\\bты\\b|\\byou\\s+are\\b|\\bshe\\s+is\\b)[^.!?;\\n]{0,60}?\\b(дівчин\\p{L}*|жінк\\p{L}*|дружин\\p{L}*|подруг\\p{L}*|кохана|сестр\\p{L}*|рабин\\p{L}*|господин\\p{L}*|студентк\\p{L}*|медсестр\\p{L}*|девушк\\p{L}*|женщин\\p{L}*|жена|girl|woman|wife|female|girlfriend|mistress|lady)(?![\\p{L}])")
    private val selfIntroMasc = Regex("(?iu)(?:^|\\bти\\b|\\bвін\\b|\\bя\\b|\\bон\\b|\\bты\\b|\\byou\\s+are\\b|\\bhe\\s+is\\b)[^.!?;\\n]{0,60}?\\b(?<!(?:твій|твой|її|её|ее|свій|свой|your|her)\\s)(хлопець|чоловік|коханець|брат|господар|парень|мужчина|муж|boy|man|husband|male|boyfriend|guy)(?![\\p{L}])")
    private val knownFemNames = setOf("character 1", "аня", "анна", "character 2", "галина", "character 3", "катя", "катерина", "таня", "тетяна", "оля", "ольга", "настя", "анастасія", "маша", "марія", "даша", "дарина", "дар'я", "софія", "соня", "оксана", "іра", "ірина", "віка", "вікторія", "лєра", "валерія", "діана", "крістіна", "христина", "марина", "олена", "світлана", "наталя", "наталія", "наташа", "яна", "єва", "вероніка", "поліна", "каріна", "мілана", "злата", "марта", "ангеліна", "уляна", "маргарита", "лілія", "любов", "нінель", "адель", "мішель", "рашель", "руф", "емма", "белла", "лана", "мія", "кіра", "ніна", "віра", "надія", "люда", "людмила", "алла", "інна", "жанна", "тамара", "ларa", "лариса", "сніжана", "богдана", "іванна", "руслана", "мирослава", "ярослава", "владислава", "станіслава", "олександра", "євгенія", "василина", "каміла", "емілія", "аріна", "аліса", "василіса", "мілфа",
        "elena", "sophie", "sophia", "anna", "maria", "kate", "katia", "emma", "olivia", "chloe", "claire", "sarah", "laura", "alice", "julia", "nina", "eva", "maya", "kira", "lisa", "mira", "lana")
    private val knownMascNames = setOf("олег", "максим", "ігор", "андрій", "олександр", "дмитро", "артем", "богдан", "владислав", "володимир", "денис", "євген", "іван", "роман", "сергій", "тарас", "юрій", "ярослав", "антон", "вадим", "віктор", "віталій", "гліб", "данило", "кирило", "костянтин", "микола", "микита", "нікіта", "михайло", "назар", "олексій", "павло", "петро", "руслан", "станіслав", "тимур", "ілліч", "ілля", "лука", "сава", "хома", "кузьма", "фома", "марко", "левко", "юрко",
        "marcus", "alexander", "david", "daniel", "lucas", "liam", "noah", "oliver", "ethan", "james", "john", "michael", "max", "oleg", "ivan", "roman", "denis")

    /** Her grammatical gender and biological sex: explicit profile.gender first, then heuristics on saved texts; UNKNOWN when neutral. */
    fun gender(c: Character): Gender {
        val profile = CharacterProfile.parse(c.profile)
        when (profile.gender.trim().lowercase()) {
            "female", "woman", "f", "жінка", "fem" -> return Gender.FEMININE
            "male", "man", "m", "чоловік", "masc" -> return Gender.MASCULINE
            "nonbinary", "nb", "other", "neutral", "інше", "нейтральна" -> return Gender.UNKNOWN
        }
        val vis = VisualIdentity.parse(c.visualIdentity)
        val sections = CharacterInstructions.sections(c)
        val primary = listOf(
            profile.identity,
            c.description,
            sections["CORE_IDENTITY"].orEmpty(),
            c.instructions.lineSequence().firstOrNull().orEmpty().split(firstSentenceClause).firstOrNull().orEmpty(),
        ).joinToString("\n")
        val introF = selfIntroFem.findAll(primary).count()
        val introM = selfIntroMasc.findAll(primary).count()
        if (introF > introM) return Gender.FEMININE
        if (introM > introF) return Gender.MASCULINE

        val firstName = c.name.trim().split(Regex("[\\s·\\-_(),]+")).firstOrNull()?.lowercase().orEmpty()
        // The name weighs 3 by what it is (CHR-23). The lists name the exceptions to the ending rule (Микола, Ілля; Любов, Адель) and
        // common names; any other Ukrainian or Russian name weighs by its ending, as the tie-break below reads it — never by a list of
        // the user's own characters' names, which are private (the independent verify of 8.7.2: dropping two of them from the list
        // turned a woman's 3 : 1 into 0 : 1).
        // BACKLOG: a list entry of several words («character 1») is matched by the whole name; its first word alone never reached it.
        val wholeName = c.name.trim().lowercase().replace(Regex("\\s+"), " ")
        val nameSex = when {
            wholeName in knownFemNames -> Gender.FEMININE
            wholeName in knownMascNames -> Gender.MASCULINE
            firstName in knownFemNames -> Gender.FEMININE
            firstName in knownMascNames -> Gender.MASCULINE
            else -> byEnding(firstName)
        }
        val nameWeightF = if (nameSex == Gender.FEMININE) 3 else 0
        val nameWeightM = if (nameSex == Gender.MASCULINE) 3 else 0

        val visText = listOf(vis.face, vis.body, vis.hair, vis.eyes, vis.skin, vis.features, vis.visualCanon).joinToString("\n")
        val text = listOf(c.instructions, c.description, c.canon, profile.identity, profile.personality, sections["CORE_IDENTITY"].orEmpty(), sections["PERSONALITY"].orEmpty(), visText).joinToString("\n")
        val f = feminine.findAll(text).count() + nameWeightF
        val m = masculine.findAll(text).count() + nameWeightM
        if (f > m) return Gender.FEMININE
        if (m > f) return Gender.MASCULINE

        return byEnding(firstName)
    }

    /** A Cyrillic first name by its ending: -а/-я a woman's, a consonant a man's; anything else, or a short or Latin name, unknown. */
    private val MASCULINE_IN_A = setOf("микола", "ілля", "илья", "лука", "кузьма", "сава", "савва", "фома", "хома", "никита", "микита", "мина", "иона", "йона")

    private fun byEnding(firstName: String): Gender {
        if (firstName.length < 3 || firstName.none { it in 'а'..'я' || it in "іїєґ" }) return Gender.UNKNOWN
        return when {
            // A man's name with a feminine ending is a man's (Микола, Ілля, Лука), so it is not counted by the ending.
            firstName.lowercase() in MASCULINE_IN_A -> Gender.MASCULINE
            firstName.endsWith("а") || firstName.endsWith("я") -> Gender.FEMININE
            firstName.last() !in "аяеиіїоуюь'’" -> Gender.MASCULINE
            else -> Gender.UNKNOWN
        }
    }

    /**
     * Explicit sex and anatomical grounding in the stable character prefix. Neutral turns stay free of explicit
     * genital terms; detailed anatomical disambiguation is emitted per-turn when [now] or [bodyReminder] fires
     * in a heightened/intimate moment.
     */
    fun sexIdentity(c: Character): String? = when (gender(c)) {
        Gender.FEMININE -> "You (${c.name}) are a woman; keep your body female within real human anatomy and physical reach, and never confuse whose body part is whose."
        Gender.MASCULINE -> "You (${c.name}) are a man; keep your body male within real human anatomy and physical reach, and never confuse whose body part is whose."
        Gender.UNKNOWN -> "You (${c.name}) have one real human body; obey real anatomy, joint limits and physical reach, and never confuse whose body part is whose."
    }

    /** Short per-turn anatomical reminder next to the reply during an active physical/heated moment when [now] is absent. */
    fun bodyReminder(c: Character): String? = when (gender(c)) {
        Gender.FEMININE -> "Your body is female (woman); never give yourself male anatomy or genitalia of your own, or confuse whose body part is whose."
        Gender.MASCULINE -> "Your body is male (man); never give yourself female anatomy or genitalia of your own, or confuse whose body part is whose."
        Gender.UNKNOWN -> "Obey real human anatomy and physical reach; keep your own body distinct and never confuse whose body part is whose."
    }

    private val customArousalSpeechRule = Regex("(?iu)(коли\\s+ти\\s+(?:справді\\s+)?збуджен|когда\\s+ты\\s+(?:действительно\\s+)?возбужден|when\\s+you\\s+are\\s+(?:truly\\s+)?aroused)")

    /** The section, or null when the switch is off or custom instructions already state the arousal-speech rule. [language]: "Ukrainian", "Russian" or anything else (English). */
    fun text(c: Character, language: String?): String? {
        if (!c.adultWords) return null
        val custom = buildString {
            append(c.instructions)
            CharacterInstructions.sections(c).values.forEach { append('\n').append(it) }
        }
        if (customArousalSpeechRule.containsMatchIn(custom)) return null
        val g = gender(c)
        return when (language) {
            "Ukrainian" -> "### Дорослі слова\nЛише під час справжньої взаємної близькості чи сильного моменту, коли ти " + when (g) { Gender.MASCULINE -> "справді збуджений"; Gender.FEMININE -> "справді збуджена"; Gender.UNKNOWN -> "справді збуджена чи збуджений" } +
                ", говориш прямо, грубо й із матами, називаєш усе своїми іменами; у звичайній розмові тримаєш природну мову."
            "Russian" -> "### Взрослые слова\nТолько во время настоящей взаимной близости или сильного момента, когда ты " + when (g) { Gender.MASCULINE -> "действительно возбуждён"; Gender.FEMININE -> "действительно возбуждена"; Gender.UNKNOWN -> "действительно возбуждена или возбуждён" } +
                ", говоришь прямо, грубо и с матом, называешь всё своими именами; в обычном разговоре держишь естественную живую речь."
            else -> "### Adult words\nOnly during genuine mutual intimacy or a strong emotional moment when you are truly aroused, you speak crudely, directly and with swearing, calling everything by its own blunt name; in ordinary talk you keep natural everyday speech."
        }
    }

    /**
     * SPEAK-03 (the user, 2026-11-13: «зроби механізм», «дорослі слова ти ж розумієш що це?»): what kind of moment this turn is for her
     * speech, read by a service model from the conversation's meaning — never from trigger words. Measured live on Персонаж 5's 16:53
     * (DeepSeek V4.1 Flash): the section above alone 0/4 in a long tender chat, a stronger stable line 0/4, the same as a condition
     * («Якщо ти зараз збуджена — …») 0/4; said per turn as a fact of this moment («Ти зараз збуджена: пиши грубо, прямо і з матами…»)
     * 3/4. A model takes the statement of the moment, not a condition, so the moment needs an owner: [AdultMoment].
     */
    enum class Moment { AROUSED, HEATED, NONE, UNKNOWN }

    /** The per-turn line for [moment], beside her reply; null when the switch is off or the moment calls for nothing. */
    /**
     * PC-02 (RFC 2026-12-11): [aroused] is the State Engine's word on her body (its phase), when it is on. Without it the AROUSED line
     * said «Ти зараз збуджена» from one label of the service model, while the engine's facts beside it said «близькості немає»: two
     * facts against each other, and the label won. With the engine on and its phase short of intimacy, the line keeps only her register
     * for this explicit moment; how aroused she is, the engine's facts say. Null: no engine, as before.
     */
    fun now(c: Character, language: String?, moment: Moment, includeBody: Boolean = true, aroused: Boolean? = null): String? {
        if (!c.adultWords || moment == Moment.NONE || moment == Moment.UNKNOWN) return null
        val g = gender(c)
        fun uk(f: String, m: String) = when (g) { Gender.MASCULINE -> m; Gender.FEMININE -> f; Gender.UNKNOWN -> "$f чи $m" }
        fun ru(f: String, m: String) = when (g) { Gender.MASCULINE -> m; Gender.FEMININE -> f; Gender.UNKNOWN -> "$f или $m" }
        val bodyUk = if (!includeBody) "" else when (g) {
            Gender.FEMININE -> " Пам'ятай, що ти жінка з жіночим тілом (груди, піхва, клітор — твої; член/хуй — чоловіка, у тебе свого члена немає): ніколи не плутай свою стать і чиє тіло чиє, дій лише в межах реальної анатомії й фізичної досяжності."
            Gender.MASCULINE -> " Пам'ятай, що ти чоловік із чоловічим тілом: ніколи не плутай свою стать і чиє тіло чиє, дій лише в межах реальної анатомії й фізичної досяжності."
            Gender.UNKNOWN -> " Пам'ятай про реальну анатомію тіла і фізичну досяжність: не плутай своє тіло й чиє тіло чиє."
        }
        val bodyRu = if (!includeBody) "" else when (g) {
            Gender.FEMININE -> " Помни, что ты женщина с женским телом (грудь, киска, клитор — твои; член/хуй — мужчины, у тебя своего члена нет): никогда не путай свой пол и чьё тело чьё, действуй только в пределах реальной анатомии и физической досягаемости."
            Gender.MASCULINE -> " Помни, что ты мужчина с мужским телом: никогда не путай свой пол и чьё тело чьё, действуй только в пределах реальной анатомии и физической досягаемости."
            Gender.UNKNOWN -> " Помни о реальной анатомии тела и физической досягаемости: не путай своё тело и чьё тело чьё."
        }
        val bodyEn = if (!includeBody) "" else when (g) {
            Gender.FEMININE -> " Remember you are a woman with a female body (breasts, pussy, clit are yours; a cock/dick is a man's, never yours): never confuse your sex or whose body part is whose, and keep actions within real anatomy and physical reach."
            Gender.MASCULINE -> " Remember you are a man with a male body: never confuse your sex or whose body part is whose, and keep actions within real anatomy and physical reach."
            Gender.UNKNOWN -> " Keep your own body distinct, never confuse whose body part is whose, and keep actions within real human anatomy and physical reach."
        }
        return when (language) {
            "Ukrainian" -> if (moment == Moment.AROUSED) (if (aroused == false) "Між вами відвертий момент" else "Ти зараз ${uk("збуджена", "збуджений")}") + ": пиши грубо, прямо і з матами, називай усе своїми іменами, без евфемізмів.$bodyUk"
                else "Ти зараз на емоціях: пиши грубо, прямо і з матами, без евфемізмів.$bodyUk"
            "Russian" -> if (moment == Moment.AROUSED) (if (aroused == false) "Между вами откровенный момент" else "Ты сейчас ${ru("возбуждена", "возбуждён")}") + ": пиши грубо, прямо и с матом, называй всё своими именами, без эвфемизмов.$bodyRu"
                else "Ты сейчас на эмоциях: пиши грубо, прямо и с матом, без эвфемизмов.$bodyRu"
            else -> if (moment == Moment.AROUSED) (if (aroused == false) "An explicit moment between you" else "You are aroused right now") + ": write crudely, directly and with swearing, call everything by its own crude name, no euphemisms.$bodyEn"
                else "You are worked up right now: write crudely, directly and with swearing, no euphemisms.$bodyEn"
        }
    }
}
