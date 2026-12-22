package dev.flak.ai.domain.visual

/**
 * What the user's own words say about the previous character photo: repeat it, keep its pose,
 * or look at the same moment from another angle. The semantic turn decision defaulted every new
 * character frame to [ShotRelation.ANOTHER_FRAME], which drops the previous pixels and blanks the
 * pose, so «зроби так само» and «повтори позу» produced an arbitrary new photo. An explicit
 * command fixes the relation; everything the user did not ask to change stays as it was.
 */
object ShotCommands {
    enum class Kind { SAME, KEEP_POSE, ANGLE }

    private const val F = "(?iu)"
    private const val B = "(?<![\\p{L}])"
    private const val E = "(?![\\p{L}])"

    private val pose = Regex("$F$B(?:повтори|повторити|повтори-но|залиш|залиши|збережи|не змінюй|не міняй|та\\s+ж|ту\\s+ж|та\\s+сама|ту\\s+саму|тій\\s+самій|такій\\s+самій|така\\s+ж|таку\\s+ж|таку\\s+саму|оставь|сохрани|повтори|та\\s+же|ту\\s+же|keep|repeat|same|copy)\\s+(?:\\p{L}+\\s+)?(?:поз[\\p{L}]*|pose|posture)$E")
    private val angle = Regex("$F(${B}інш[\\p{L}]*\\s+ракурс[\\p{L}]*|${B}з\\s+інш(?:ого|ої)\\s+(?:боку|ракурсу|кута|сторони)|${B}під\\s+іншим\\s+кутом|${B}з\\s+другої\\s+сторони|${B}друг[\\p{L}]*\\s+ракурс[\\p{L}]*|${B}с\\s+друг(?:ого|ой)\\s+(?:ракурса|стороны)|${B}(?:another|a different|different|other)\\s+angle|${B}from\\s+(?:the\\s+other\\s+side|another\\s+side|behind|above|below|the\\s+side)$E)")
    private val cameraAngleWord = Regex("$F(?:${B}(?:ракурс[\\p{L}]*|angle)$E|${B}під\\s+іншим\\s+кутом$E|${B}from\\s+(?:behind|above|below|the\\s+side)$E)")
    private val seatingContext = Regex("$F$B(?:сидиш|сиділа|сидить|сідай|сиди|сидела|сидит|стоїш|лежиш|за\\s+кермом|на\\s+пасажирськ[\\p{L}]*|sit|sitting|seated|driver'?s\\s+seat)$E")
    private val same = Regex("$F(${B}так\\s+само$E|${B}так\\s+же$E|${B}таке\\s+саме$E|${B}такий\\s+самий$E|${B}така\\s+сама$E|${B}таку\\s+саму$E|${B}те\\s+саме$E|${B}точно\\s+так[\\p{L}]*|${B}так\\s+же\\s+самое|${B}то\\s+же\\s+самое|${B}такое\\s+же|${B}повтори(?:ти)?$E(?!\\s+(?:\\p{L}+\\s+)?поз)|${B}повтори-но$E|${B}exactly\\s+the\\s+same|${B}the\\s+same\\s+(?:again|shot|photo|picture|one)|${B}same\\s+(?:shot|photo|picture|frame)|${B}do\\s+(?:it|that)\\s+again|${B}repeat\\s+(?:it|that|the\\s+(?:photo|shot|picture))$E)")
    /** Something the user asks to change on top: then the previous photo is the base being changed. */
    private val change = Regex("$F(${B}(?:зміни|змініть|поміняй|заміни|переодягни[\\p{L}]*|перевдягни[\\p{L}]*|зніми|додай|прибери|але|тільки|лише|проте|only|but|change|replace|swap|add|remove|измени|поменяй|замени|но)$E|${B}(?:в|у|in)\\s+(?:інш|друг|другой|другом|another|a\\s+different)[\\p{L}]*)")

    fun of(text: String): Set<Kind> = buildSet {
        if (pose.containsMatchIn(text)) add(Kind.KEEP_POSE)
        if (angle.containsMatchIn(text) && !(seatingContext.containsMatchIn(text) && !cameraAngleWord.containsMatchIn(text))) add(Kind.ANGLE)
        if (same.containsMatchIn(text)) add(Kind.SAME)
    }

    private val cameraWords = Regex("""(?iu)(?<![\p{L}])(?:покажи|скинь|зроби|фото|кадр|будь ласка|давай|тепер|сделай|пришли|пожалуйста|теперь|show|me|please|take|a|photo|it|from|now)(?![\p{L}])""")

    /** Only a camera change. Extra requests for a new expression, prop or outfit must survive. */
    fun angleOnly(text: String): Boolean {
        if (Kind.ANGLE !in of(text)) return false
        val rest = cameraWords.replace(angle.replace(text, " "), " ")
        return rest.all { it.isWhitespace() || it in ",.!?…" }
    }

    private val command = Regex("$F$B(?:зроби|зробиш|повтори|повторити|скинь|давай|сфоткай|сфотографуй|зніми|покажи|сделай|повтори|скинь|make|do|repeat|take|shoot|show|send)$E|$F(фот|знім|кадр|селфі|photo|pic|shot|selfie)")

    /** The words are a command about the photo, not a remark that happens to say «так само». */
    fun commands(text: String): Boolean {
        val kinds = of(text)
        return (Kind.KEEP_POSE in kinds || Kind.ANGLE in kinds || Kind.SAME in kinds && command.containsMatchIn(text)) && wholeTurn(text)
    }

    private val photoVerbFirst = setOf("зроби", "повтори", "повторити", "сфоткай", "сфотографуй", "зніми", "скинь", "залиш", "залиши", "збережи",
        "сделай", "сними", "оставь", "сохрани", "make", "take", "shoot", "repeat", "redo", "keep")
    private val ownNegation = Regex("$F$B(?:не\\s+змінюй|не\\s+міняй|не\\s+меняй)$E")
    private val negated = Regex("$F$B(?:не|ні|нет|not|never|don.t|без)$E")
    private val repeatTalk = Regex("$F${B}повтори(?:ти)?\\s+(?:що|як|те\\s+що|what|how)$E")

    /**
     * RTE-04 (audit 9.5.0): a command is the whole turn — a short phrase, or one that starts with the photo verb — never a question, a
     * negation or a sentence that goes on. «З іншого боку, я розумію…», «Чому знову та сама поза?», «Мені так само подобаються твої
     * фото», «Повтори що ти сказала» were each a paid photo with no decision. They go to the decision now.
     */
    private fun wholeTurn(text: String): Boolean {
        if (text.contains('?') || repeatTalk.containsMatchIn(text)) return false
        if (negated.containsMatchIn(ownNegation.replace(text, " "))) return false
        val words = Regex("[\\p{L}\\p{N}'’]+").findAll(text.lowercase()).map { it.value }.toList()
        return words.size <= 4 || words.firstOrNull() in photoVerbFirst
    }

    /** True when the turn also names a change, so the previous photo is edited rather than repeated. */
    fun changes(text: String): Boolean = change.containsMatchIn(text) || !TurnConstraints.from(text).isEmpty

    /**
     * The relation the user's words fix, or null when they say nothing about the previous photo.
     * Keeping the pose or repeating the shot while naming a change edits the previous photo;
     * another angle keeps the moment and changes only the viewpoint.
     */
    fun relation(text: String): ShotRelation? {
        val kinds = of(text)
        if (kinds.isEmpty()) return null
        return when {
            Kind.ANGLE in kinds -> ShotRelation.ANOTHER_ANGLE
            changes(text) -> ShotRelation.EDIT
            else -> ShotRelation.SAME_SHOT
        }
    }
}
