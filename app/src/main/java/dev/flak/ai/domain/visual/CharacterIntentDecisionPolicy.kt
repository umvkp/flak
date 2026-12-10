package dev.flak.ai.domain.visual

/**
 * Keeps ordinary Character prose off the paid image-action classifier. A contextual media turn,
 * short acceptance, pending operation or explicit physical-world update still gets the semantic
 * decision. This is a performance gate, never permission to execute an image action.
 */
object CharacterIntentDecisionPolicy {
    private val greeting = Regex("(?iu)^\\s*(привіт|вітаю|добр(ий|ого|а|ої)|hello|hi|hey)(?=$|[^\\p{L}])")
    // Photo/image keywords are always treated as image requests — without them users have to say
    // "зроби" + noun together, which breaks casual requests like "фото", "селфі", "фотку".
    // ROUTE-16 (Pixel 10, 7.0.4, 17:40, Character 1): «Я хочу фоточку твоєї волосатої(…» — the router saw a photo («фот»), this list
    // knew only «фото/фотку/фотка/фоток», and the turn was final talk with no decision. Every form of the photo nouns.
    internal const val PHOTO_NOUN_STEMS = "фото\\p{L}*|фотк\\p{L}*|фоточ\\p{L}*|фотограф\\p{L}*|світлин\\p{L}*|селфі|селфи|selfie\\p{L}*|photo\\p{L}*|picture\\p{L}*|pics?|снімок|знім(?:ок|ка|ку|ки|ків|ками|ках|ком)|знімк\\p{L}*|сн[іи]м(?:ок|ка|ку|ки|ков|ками|ках|ком)|кадр|зображен\\p{L}*|изображен\\p{L}*|картин\\p{L}*|image\\p{L}*|малюнок|art"
    private val photoCue = Regex("(?iu)(?<![\\p{L}])($PHOTO_NOUN_STEMS)(?![\\p{L}])")
    // Video keywords: explicit "зняти відео", "відео", "clip", "movie", "запис" + video context.
    private val videoCue = Regex("(?iu)(?<![\\p{L}])(відео|відеоролик|ролик|кліп|clip|відеозапис|відео-файл|зніми відео|зняти відео|запиши відео|відео-повідомлення|відео-запис|video|movie|видео|видеоролик|запиши видео|сними видео)(?![\\p{L}])") // RTE-07: Russian «видео» too
    // Voice/audio: "скажи", "озвуч", "голосове", "voice message", "audio reply".
    private val voiceCue = Regex("(?iu)(?<![\\p{L}])(голосове|голосом|озвуч|скажи|виголоси|voice|audio message|voice message|аудіо|аудіо-повідомлення|аудиозапис|мовлення|tts)(?![\\p{L}])")
    // A request to see or receive something: it can open a media request with no earlier photo. Asked as a question too
    // («Скинеш?», «покажеш?» after «Я купила сукню й приміряю»): with no picture word the turn never reached the decision,
    // which reads what it would show from the character's latest line (`current_state_quote`). The decision says whether
    // it is a photo at all («скинеш рецепт?» is not); the router itself never starts one on these words.
    // RTE-07 (audit 9.5.0): «Кинь щось гаряче», «Надішли щось гарне», «пришли что-нибудь красивое» reach the decision too.
    private val visualRequestCue = Regex("(?iu)(?<![\\p{L}])(скинь|скидай|кинь|надішли|пришли|пришліть|скиньте|покажи|намалюй|згенеруй|створи|show|send|draw|generate|create|побач\\p{L}*|подивит\\p{L}*|глян\\p{L}*|виглядаєш|покажись|see|look|" +
        "скинеш|скинете|покажеш|покажете|покажешся|надішлеш|надішлете|пришлеш|кинеш|сфоткаєш\\p{L}*|сфотографуєш\\p{L}*|скинешь|покажешь|пришлёшь|пришлешь|отправишь|" +
        // ROUTE-16: «Показуй» after her «хочеш побачити?» and «Ну дивись тоді 👇» with no photo (18:10) went to words.
        "показуй|показуйся|показуйте|показывай|" +
        // ROUTE-20 (the user, 2026-10-27): «Давно ти мені нічого не надсилала» asks for her picture in other words; the decision reads it.
        "надсила\\p{L}*|надіслала|скидала|скидаєш|присила\\p{L}*|прислала|присылала|присылаешь|отправляла)(?![\\p{L}])")
    // A continuation ("ще", "давай", "тепер", "інший", "again", "try"): it can only continue or
    // correct a photo that is among the recent turns. Without one, «що тепер?» or «давай поговоримо»
    // is conversation and buys no paid decision.
    // ROUTE-16: «Кохана ну пісю ж ни видно.» right after her photo (17:43) is the photo corrected; it went to words.
    private val afterPhotoCue = Regex("(?iu)(?<![\\p{L}])(бачит\\p{L}*|бачу|подивит\\p{L}*|видн\\p{L}*|видеть|увидеть|посмотреть|не видать|see|look at|" +
        "вдягни\\p{L}*|одягни\\p{L}*|надінь\\p{L}*|переодягни\\p{L}*|зніми|роздягни\\p{L}*|надень\\p{L}*|оденься|переоденься|сними|разденься|put on|take off|wear)(?![\\p{L}])")
    // ROUTE-27: a complaint that her photo does not show what was asked. 2026-11-10 14:25, after two photos that came as front selfies
    // for «хочу попу бачити»: «Кохана а де попка?» and «Ти вдруге не показала» went to words, and she argued that she had shown it
    // twice. A short «де X?» / «X де?» of a thing (never «де ти?») and a show verb denied («не показала») are the decision's to read while her
    // photo is among its lines; without one they are talk.
    // A thing her photo shows or not (iteration 3, the verify: «Де працюєш?», «А де сестра?», «Ну де ключі?» each bought a paid decision).
    // Each word with its own endings, never an open prefix (iteration 4, the verify: «Де фотограф?», «Де губернатор…», «Де лицей…»,
    // «Де кадри з відпустки?» bought a paid decision on «фот», «губ», «лиц», «кадр»).
    private const val SHOWN = "(?:поп(?:а|и|і|у|ою|о|к[аиіуо]|кою|очк[аиіуо]|оньк[аиіуо])|сідниц\\p{L}{0,3}|задниц\\p{L}{0,3}|жоп(?:а|и|і|у|ою|к[аиіуо])|" +
        "груд(?:и|ь|ей|ям|ях|ьми|к[аиіу]|очк[аиіу])?|цицьк\\p{L}{0,3}|сиськ\\p{L}{0,3}|ніжк\\p{L}{0,3}|ножк\\p{L}{0,3}|ног(?:а|и|у|ою|ами|ах|ам)|ніг|" +
        "спин(?:а|и|і|у|ою|к[аиіу])|живіт|живот(?:а|ик\\p{L}{0,2})|пупок|пупк\\p{L}{0,2}|плеч(?:е|і|а|ей|има|ик\\p{L}{0,2})|обличч(?:я|ям|і)|лиц(?:е|я|ем|і|а|ом|о)|" +
        "личк(?:о|а|у|ом)|губ(?:и|а|у|ами|ах|к[аиі]|ок)?|волосс(?:я|ям)|волос(?:ы|ся)?|стегн(?:о|а|ами|ах)|колін(?:о|а|ця|ці|ка)?|колен(?:и|ки|ка)|пісю\\p{L}{0,4}|пізд\\p{L}{0,4}|пизд\\p{L}{0,4}|вагін\\p{L}{0,4}|піхв\\p{L}{0,4}|вульв\\p{L}{0,4}|клітор\\p{L}{0,4}|кицьк\\p{L}{0,3}|" +
        "трус(?:и|ів|ах|ики|иків|ы|иков|ики)|ліфчик\\p{L}{0,2}|бюстгальт\\p{L}{0,4}|білизн\\p{L}{0,3}|купальник\\p{L}{0,2}|сукн\\p{L}{0,3}|плать\\p{L}{0,3}|плаття|" +
        "сорочк\\p{L}{0,3}|футболк\\p{L}{0,3}|панчох\\p{L}{0,3}|чулк\\p{L}{0,3}|тату|татуюв\\p{L}{0,4}|пірсинг\\p{L}{0,2}|" +
        "фот(?:о|ка|ки|ку|ці|ок|кою|очк\\p{L}{0,3}|ографі\\p{L}{0,3})|селфі|ракурс\\p{L}{0,2}|кадр(?:у|ом)?|дзеркал\\p{L}{0,3})(?!\\p{L})"
    private const val WHOSE = "(?:(?:твоя|твої|твій|твоє|моя|мої|мій|та|ті|той|те|твоё|твои|твой|мои|мой)\\s+)?"
    // Any word may come before «де» (an address: «Кохана де попка?»), and an address or an emoji after it («А де попка, зай?», «Де попка 😏»).
    private val photoComplaint = Regex("(?iu)(?:(?<![\\p{L}-])(?:де|где)(?:\\s+(?:ж|же))?\\s+$WHOSE$SHOWN(?:[\\s,]+\\p{L}+){0,2}[^\\p{L}\\n]*(?:\\n|$)|" +
        "(?:^|[.,!?…)\\n]\\s*|(?<![\\p{L}-])(?:а|ну|і|и|то|так)\\s+)$WHOSE$SHOWN\\s+(?:де|где)\\s*\\?|" +
        "(?<![\\p{L}])where(?:'s| is| are)\\s+(?:the|my|your|her)\\s+(?:\\p{L}+\\s+)?(?:bottom|butt|ass|bum|breasts?|boobs?|chest|legs?|back|face|dress|panties|bra|lingerie|tattoo|piercing|photo|picture|selfie|angle|shot)(?![\\p{L}])[^.!?\\n]{0,20}\\?|" +
        // A show verb denied of her photo: «не показала», «не показуєш»; a man's form only after «ти» (a character can be a man), never of a
        // third person (iteration 4, the verify: «Він не показав мені дорогу»).
        "(?<![\\p{L}])(?<!(?:він|вона|вони|она|он|они)\\s)(?<!(?:він|вона|вони|она|он|они)\\s\\p{L}{1,12}\\s)(?:не|ни)\\s+(?:показала|показали|показано|показуєш|показываешь)(?![\\p{L}])|" +
        "(?<![\\p{L}])(?:ти|ты)\\s+(?:ж\\s+|же\\s+|так\\s+)?(?:не|ни)\\s+(?:показав|показал)(?![\\p{L}])|(?<![\\p{L}])(?:did(?:n't| not) show|not shown)(?![\\p{L}]))")
    private fun aboutHerPhoto(text: String) = afterPhotoCue.containsMatchIn(text) || photoComplaint.containsMatchIn(text)
    private val continuationCue = Regex("(?iu)(?<![\\p{L}])(ще|давай|зроби|спробуй|тепер|інший|інше|такий|таку|зроби-бо|роби|повтори|знову|same|again|another|make|try|repeat)(?![\\p{L}])")
    // A physical place the user establishes. The decision's world_update also feeds the text context
    // (SHARED_WORLD), so it stays available without an image route. A state idiom («ти в порядку?»,
    // «я в шоці», "I am in love") is not a place, nor is «ти в чому?» (what she wears: Pixel 10, 2026-10-12,
    // a 3.9 s paid decision before the reply).
    private val worldCue = Regex("(?iu)(?<![\\p{L}])(біля|поряд|поруч|рядом|коло\\s+(?:тебе|неї|мене)|разом\\s+(?:з|із|с)|ми\\s+разом|мы\\s+вместе|знаходжус\\p{L}*|нахожус\\p{L}*|(?:я|ми|мы)\\s+(?:вже\\s+|уже\\s+|тут\\s+)?(?:прийш\\p{L}+|приїх\\p{L}+|зайш\\p{L}+|підійш\\p{L}+|дістал\\p{L}+|приш[её]л\\p{L}*|приехал\\p{L}*|заш[её]л\\p{L}*|подош[её]л\\p{L}*|добрал\\p{L}*|тут|здесь)|вдома|додому|зараз я в|зараз я у|я в|я у|ми в|ми у|ти в|ти у|at home|inside|outside|near|we are in|i am in|(?:right\\s+)?(?:beside|next\\s+to|with)\\s+you|(?:i(?:'m| am)\\s+|we(?:'re| are)\\s+)(?:here|together|arrived)|(?:just\\s+)?(?:arrived|came over))(?![\\p{L}])(?![^\\p{L}]*(порядку|нормі|курсі|шоці|захваті|настрої|гуморі|розпачі|відчаї|депресії|печалі|сумі|любові|чому|порядке|норме|шоке|восторге|настроении|чём|чем|love|trouble|charge|doubt|the mood|a mood|a hurry)(?![\\p{L}]))")

    /**
     * The detected media intent: photo / video / voice / text. Used by the character engine to
     * route the request to the matching model rather than always defaulting to the text model.
     */
    enum class MediaIntent { PHOTO, VIDEO, VOICE, TEXT }

    /** The text itself asks about a photo or a video (not merely a consent word). */
    fun namesMedia(text: String): Boolean = photoCue.containsMatchIn(text) || videoCue.containsMatchIn(text)
    fun namesVideo(text: String): Boolean = videoCue.containsMatchIn(text)
    fun namesPhoto(text: String): Boolean = photoCue.containsMatchIn(text)

    private val offerCue = Regex("(?iu)(?<![\\p{L}])(хочеш|хочете|скину|скинути|покажу|показати|надішлю|надіслати|пришлю|сфоткаюсь|сфоткаю|зніму|можу|хочешь|скину|покажу|пришлю|want|shall i|should i|can send|could send)(?![\\p{L}])")

    private val photoPromiseCue = Regex(
        "(?iu)(?<![\\p{L}])(?:" +
            "(?:зараз|сейчас|хвилинк\\p{L}*|секунд\\p{L}*|момент)(?:\\s+(?:тобі|тебе|вам|для\\s+тебе))?\\s+(?:зроблю|сделаю)(?=\\s*(?:$|[^\\p{L}\\p{N}\\s])|\\s+(?:тобі|для\\s+тебе|щось\\s+(?:гарн|гаряч|особлив|пікант|цікав|класн|свіж|нов)|кое-что|что-то\\s+(?:красив|горяч|интересн)|фото|фотк|селфі|кадр|знім|відео))|" +
            "(?:зроблю|сделаю)(?:\\s+(?:тобі|тебе|вам|для\\s+тебе))?\\s+(?:щось\\s+(?:гарн|гаряч|особлив|пікант|цікав|класн|свіж)|кое-что\\s+(?:красив|горяч)|кадр\\p{L}*|знім\\p{L}*)|" +
            "(?:зробити|робити|сделать)\\s+(?:тобі\\s+|для\\s+тебе\\s+)?фото" +
            ")(?![\\p{L}])"
    )

    /**
     * The character's line offers a photo or a video («Хочеш, скину фото в цій сукні?»), not merely names one («Фото щойно
     * надсилала — давай трохи згодом?)»): only then a bare consent may be the user's request for it (ROUTE-01).
     */
    fun offersMedia(text: String): Boolean =
        ((namesMedia(text) || takesAPhoto.containsMatchIn(text)) && (offerCue.containsMatchIn(text) || asksAboutMediaNow(text))) ||
            (photoPromiseCue.containsMatchIn(text) && !laterOrInPerson.containsMatchIn(text))

    /**
     * Her line speaks of a photo or a video (ROUTE-25): a photo word, taking a photo, how to frame one, or a send of hers that names
     * nothing else («тримай», «Скину щось між клієнтками, обіцяю»). It only says the user's next turn is read by the decision, which
     * tells an offer, a gift or a promise from a mention; no list of offer verbs decides it. A send that names its object («Скину тобі
     * рецепт», «Тримай кулачки», «Держи в курсе») is no photo and asks nothing.
     */
    fun speaksOfMedia(text: String): Boolean = namesMedia(text) || takesAPhoto.containsMatchIn(text) || framing.containsMatchIn(text) ||
        sendsNothingNamed.containsMatchIn(text) || photoPromiseCue.containsMatchIn(text)

    /**
     * Her reply around her own photo call FlaK held tells the user of it (ROUTE-25) in the same words as any other line: «Лови, яка я
     * зараз 😌», «Тримай 😘». «Тримай кулачки за мене!» or «Тримай мене за руку» beside a held call told the user of no photo.
     */
    fun tellsOfHerPhoto(text: String): Boolean = speaksOfMedia(text)

    private const val SEND_VERBS = "(?:скину|скидаю|надішлю|надсилаю|пришлю|відправлю|відправляю|сфоткаюсь|сфоткаюся|сфоткаю|отправлю|тримай|лови|держи|ось\\s*,?\\s*дивись|вот\\s*,?\\s*смотри|send you|i'll send|sending you|here you go)"

    /**
     * A send of hers with nothing named after it: her words end the clause there, or name only «щось»/«дещо» (2026-11-10 07:09–07:14:
     * «згадала про своє вранішнє фото... тримай, поки кава…», «Скину щось між клієнтками, обіцяю»).
     */
    private val sendsNothingNamed = Regex("(?iu)(?<![\\p{L}])$SEND_VERBS(?![\\p{L}])(?:\\s+(?:тобі|тебе|вам|you))?" +
        "(?=\\s*(?:$|[^\\p{L}\\p{N}\\s])|\\s+(?:щось|дещо|ще одну|ще одне|кое-что|что-то|ещё|еще|something|another)(?![\\p{L}]))")

    // Her asking how to frame the photo she is about to take is speaking of it: 2026-11-09 23:34, «зроблю як ти скажеш. Тільки скажи
    // прямо, який ракурс» → «Задній. Голу попку» never reached the decision (no photo word in either line), and she refused (ROUTE-26).
    private val framing = Regex("(?iu)(?<![\\p{L}])ракурс\\p{L}*")

    /**
     * ROUTE-20: her «Хочеш, сфотографуюся?» names no photo noun («с» before «фото»), so «Давай» after it was talk with no offer read.
     * Only her offer reads these verbs: the user's «Сфоткай мене» names no picture of her (ROUTE-07).
     */
    private val takesAPhoto = Regex("(?iu)(?<![\\p{L}])(сфотограф\\p{L}*|сфотк\\p{L}*|сфоткаю\\p{L}*|сфотографирую\\p{L}*)(?![\\p{L}])")

    private val sentenceEnd = Regex("(?<=[.!?…\\n])")

    /**
     * ROUTE-18 (Pixel 10, 8.0.8, 2026-10-24 08:11, Character 1: «То що, ловити тобі фото?» → «Так» → «Тримай 😌» with no photo; it
     * came only after «Показуй»): her question that names the photo or the video now is an offer, whatever its verb — the verb
     * list knew «скину», «покажу», «хочеш», not «ловити», and the consent went to words. A question about it later or in person
     * («Фото щойно надсилала — давай трохи згодом?») is none. It only lets the consent reach the decision, which reads the offer.
     */
    private fun asksAboutMediaNow(text: String): Boolean = text.split(sentenceEnd).any { s ->
        '?' in s && namesMedia(s) && !laterOrInPerson.containsMatchIn(s)
    }

    private val showVerb = Regex("(?iu)(?<![\\p{L}])(покажу|показати|покажусь|показатися|подивишся|подивитись|подивитися|глянеш|глянути|побачиш|побачити|показать|посмотришь|увидишь|show you)(?![\\p{L}])")

    /**
     * The character's line offers, in a question, to show the user something without naming a photo («Хочеш, покажу саме цей
     * момент? ❤️», Character 2 2026-10-19 17:43; «Хочеш, покажу, як я зараз лежу? 😏»). In a chat she shows only in a picture or in
     * words; which one she means is the decision's to read (IMG-53). «Зробимо чай?» shows nothing and stays words (ROUTE-02).
     */
    fun offersToShow(text: String): Boolean = !namesMedia(text) && '?' in text && offerCue.containsMatchIn(text) && showVerb.containsMatchIn(text) &&
        !laterOrInPerson.containsMatchIn(text)

    /**
     * Showing later or in person is no picture now: «Якщо хочеш знати, що я купила — ввечері покажу, домовились?» (Character 2,
     * 2026-10-18) and «Добре» after it are words, and buy no decision.
     */
    private val laterOrInPerson = Regex("(?iu)(?<![\\p{L}])(ввечері|увечері|вечором|завтра|потім|згодом|пізніше|колись|при зустрічі|як приїдеш|коли приїдеш|як прийдеш|коли прийдеш|вживу|наживо|в житті|вечером|позже|при встрече|tonight|later|tomorrow|in person)(?![\\p{L}])")

    /** Terms of endearment and fillers: an address, never a request or a consent of its own. */
    val endearments = setOf("зай", "зая", "зайка", "зайчик", "сонце", "сонечко", "кохана", "коханий", "люба", "любий", "мила", "милий", "мась", "ну", "і", "а")

    /** Acknowledgements, consents and terms of endearment that carry no request of their own. */
    private val acknowledgement = setOf(
        "так", "ага", "угу", "ок", "окей", "ok", "okay", "давай", "давайте", "добре", "гаразд", "звісно", "авжеж", "згода",
        "скидай", "скинь", "надсилай", "надішли", "кидай", "го", "yes", "yeah", "yep", "sure", "da", "да", "хорошо", "ладно",
    ) + endearments

    /**
     * A bare follow-up: a reply made only of acknowledgements, consents or endearments ("так",
     * "давай", "ок", "добре", "зай", "скидай"). It names no media and asks for nothing new, so on
     * its own it can only CONFIRM a media request the user explicitly made immediately before and
     * that is still awaiting confirmation; the Character's own words or offers never make it one.
     */
    fun isBareFollowUp(text: String): Boolean {
        val words = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()
        return words.isNotEmpty() && words.size <= 4 && words.all { it in acknowledgement }
    }

    fun detectMedia(text: String): MediaIntent = when {
        videoCue.containsMatchIn(text) -> MediaIntent.VIDEO
        photoCue.containsMatchIn(text) -> MediaIntent.PHOTO
        voiceCue.containsMatchIn(text) -> MediaIntent.VOICE
        else -> MediaIntent.TEXT
    }

    /** Explicit generation command, not a general mention such as “what is video?”. */
    private val videoRequest = Regex("(?iu)(?<![\\p{L}])(зніми|зняти|зроби|створи|згенеруй|запиши|скинь|надішли|покажи|зніміть|зробіть|сделай|сними|пришли|create|make|generate|record|shoot|send|show)\\s+(?:(?:мені|мне|a|me)\\s+){0,2}(?:коротке\\s+|short\\s+)?(відео|відеоролик|ролик|кліп|видео|video|clip)(?![\\p{L}])")
    private val videoNoun = Regex("(?iu)(?<![\\p{L}])(відео|відеоролик|ролик|кліп|видео|video|clip)(?![\\p{L}])")
    /** Words about a video, not a video: advice, a script, a question, somebody else's clip (RTE-08). */
    private val videoTalk = Regex("(?iu)^\\s*(?:напиши|порадь|розкажи|поясни|придумай|підкажи|як|чому|чим|де|який|яка|яке|які|напиши|посоветуй|расскажи|объясни|придумай|как|почему|где|write|suggest|explain|tell|how|why|what|where|which)(?![\\p{L}])" +
        "|(?<![\\p{L}])(?:сценарі\\p{L}*|сценари\\p{L}*|музик\\p{L}*|музык\\p{L}*|назв\\p{L}*|опис\\p{L}*|script|music|title|caption|description)\\s+(?:для|до|к|for|to)(?![\\p{L}])" +
        "|(?<![\\p{L}])(?:скинь|надішли|покажи|пришли|send|show)\\s+(?:(?:мені|мне|a|me)\\s+){0,2}(?:відео|видео|ролик|кліп|video|clip)\\s+(?:про|about|з|from|на\\s+youtube|on\\s+youtube)(?![\\p{L}])")
    private val videoWanted = Regex("(?iu)^\\s*(?:\\d|(?:[\\p{L}'’]+[\\s,]+){0,3}?(?:відео|відеоролик|ролик|кліп|видео|video|clip|зніми|зняти|зроби|створи|згенеруй|запиши|сделай|сними|хочу|треба|потрібн\\p{L}*|нужн\\p{L}*|create|make|generate|record|shoot|want|need)(?![\\p{L}]))")
    // "відео на 20 секунд" / "20-секундне відео": an explicit length makes the noun a request.
    fun requestsVideoGeneration(text: String): Boolean = text.trim().matches(Regex("(?iu)(відео|video|кліп|clip)[!. ]*")) ||
        !videoTalk.containsMatchIn(text) && (videoRequest.containsMatchIn(text) ||
            videoNoun.containsMatchIn(text) && videoWanted.containsMatchIn(text) && dev.flak.ai.domain.VideoDuration.requested(text) != null)

    /**
     * Text routes the router reached by reading the turn as talk. They buy the paid decision only with a cue of their own
     * below: «Як минув день?», «Що ти зробиш?» — every question that opened with a question word — bought one before
     * the reply (4.2.0-rc.17, `CharacterIntentDecisionPolicyTest`), seconds of latency on ordinary talk.
     */
    private val TALK_REASONS = setOf("no image request", "question about the topic", "asks for text", "how-to / definition question", MultimodalIntentRouter.NOT_A_PICTURE)

    fun needsModel(base: RoutedIntent, context: RouterContext, text: String, pendingClarification: Boolean,
        unresolvedFailedModification: Boolean, pendingPhotoOffer: Boolean = false, undeliveredOpen: Boolean = false): Boolean {
        if (context.attachedDocuments > 0 && context.attachedImages == 0 && !context.forceImage &&
            base.intent == ImageIntent.TEXT_RESPONSE && !namesMedia(text)) return false
        if (base.intent != ImageIntent.TEXT_RESPONSE || base.reason !in TALK_REASONS) return true
        // Coffee, an idea, advice, a mockup or «уяви…» role-play: the router already read it as talk, with no photo near or far.
        if (base.reason == MultimodalIntentRouter.NOT_A_PICTURE) return false
        // [undeliveredOpen]: an undelivered photo is still the chat's open item (MediaLedger: the user's next turns may take it up).
        // Only the turn right after it reached the decision: «Ще разок зай» and «Зай візьми у футболці і … рукою прикрий» a few lines
        // later went to words (ROUTE-17, Pixel 10, 7.0.4, 17:40–17:41).
        if (pendingPhotoOffer || pendingClarification || unresolvedFailedModification || undeliveredOpen || context.pendingCharacterPhoto ||
            context.pendingImageCorrection || context.lastImageFailed || context.attachedImages > 0) return true
        // Words about her previous photo («Повтори», «зроби так само») are the decision's to read (IMG-31).
        if (photoCue.containsMatchIn(text) || ShotCommands.commands(text)) return true
        if (videoCue.containsMatchIn(text)) return true
        if (visualRequestCue.containsMatchIn(text) || worldCue.containsMatchIn(text) || TurnConstraints.from(text).hasSceneChange) return true
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        // Right after an image, a short fragment can be a pose/crop/wardrobe correction even without
        // image keywords. Keep the semantic route for these ambiguous follow-ups. Once the character has
        // answered in words since the photo, the fragment answers that latest line, not the photo
        // («Увімкни в мене камеру», «А зараз?», «Ти маєш доступ до камери» bought a paid decision for up to
        // 16 messages after one photo, and the decision read the photo into them). The character's model
        // reads it with the whole conversation and has the photo tool (semantic audit, 2026-10-12).
        // ROUTE-19: while her photo is the chat's active one, wanting to see her or her clothes on or off is about a photo even after
        // a line of words: «Я хочу бачити тебе всю. У весь ріст.» after her answer about the last photo went to words, and she
        // described a photo that never came (Pixel 10, 2026-10-25 18:18). Later or in person stays talk.
        // ROUTE-20: only while that photo is among the lines the decision reads — it cannot relate «бачити» to a photo it does not
        // see, and «Нехай бачить вона доросла вже» (her sister, fifty lines after the photo) became a photo.
        if (!context.lastTurnWasImage)
            return context.hasActiveImage && context.activeImageIsCharacter && context.photoInExchange && aboutHerPhoto(text) && !laterOrInPerson.containsMatchIn(text)
        // Right after her photo, wanting to see more of her or asking her to put something on or take it off is about the
        // next photo: «[приватна репліка вилучена]» and «Зай попи немає я хочу бачити
        // попу» went to words without a decision, she wrote «Ну добре, тримай» and no photo came (Pixel 10, 2026-10-14).
        // The decision says whether it is a photo; without a photo just before these words stay talk.
        if (aboutHerPhoto(text)) return true
        if (continuationCue.containsMatchIn(text)) return true
        if (words <= 6 && text.trim().lastOrNull() !in listOf('.', '?', '!') && !greeting.containsMatchIn(text)) return true
        return words <= 3 && !greeting.containsMatchIn(text)
    }
}
