package dev.flak.ai.domain.character

/**
 * Scene fields reach the image generator as plain, concrete words. A planner (the model's tool
 * call or a scene brief) sometimes fills a field with a machine token instead of a scene:
 * `unknown_activity_in_shower`, `unspecified`, `n/a`, `relaxing_activity`. Sent as is, such a token
 * is no instruction for the generator, and next to a private place it reads as an ambiguous,
 * implied scene that providers refuse (device case a46793a8bb0734f1-WAW: "place: shower",
 * "action: unknown_activity_in_shower", blocked by Seedream).
 *
 * Every field is therefore resolved before the prompt is built:
 * - a readable machine token ("reading_book") becomes words ("reading book");
 * - an undefined value is replaced by what the conversation actually says (the user's request, the
 *   character's own latest words, the stored scene), and only when nothing says anything, by an
 *   ordinary everyday action that fits the place;
 * - a private place (shower, bath, bed, sauna) is kept only when the conversation really talks
 *   about it. A compliment such as «гаряча» is not a reason to put the character in a shower.
 */
object ScenePlaceholders {
    private val undefined = Regex("(?i)^(unknown|unspecified|undefined|unclear|tbd|todo|n/?a|none|null|nil|placeholder|generic|default|other|any|something|some_?thing|\\?+|-+)$")
    private val undefinedPart = Regex("(?i)(^|_)(unknown|unspecified|undefined|unclear|placeholder|generic|tbd|todo)(_|$)")
    private val machineToken = Regex("^[A-Za-z0-9]+(_[A-Za-z0-9]+)+$")
    /**
     * «Nothing was said» in the words a helper writes in the conversation's language (SCN-06: the scene extraction answered
     * «не вказано» for her place and clothes, and it was stored as a place). The whole value only: «не вдома» is a place, and «ніхто»/«nobody» says she is alone.
     */
    private val unsaid = Regex("(?iu)^(не\\s+(вказано|зазначено|вказан[аоі]|відомо|указано|указан[аоы]|известно|сказано|згадано|упомянуто)|невідом[оаий]|неизвестн[оаый]|not\\s+(stated|specified|mentioned|given|said)|[—–]+)$")

    /** The value says nothing concrete. */
    fun isUndefined(value: String): Boolean {
        val v = value.trim().trimEnd('.', ' ')
        if (v.isBlank()) return false
        if (undefined.matches(v) || unsaid.matches(v)) return true
        return machineToken.matches(v) && undefinedPart.containsMatchIn(v)
    }

    /** A machine token that does name something ("reading_book") reads as words; everything else is unchanged. */
    fun humanize(value: String): String {
        val v = value.trim()
        return if (machineToken.matches(v) && !isUndefined(v)) v.replace('_', ' ').lowercase() else v
    }

    /**
     * The washing places, whole words only (the review of 2026-11-15): «душ» inside «подушка», «душно», «душевно», «душа», «ванн» inside
     * «Іванна» and «bath» inside «bathrobe» named no shower or bath. «душі» stays a shower: in a place it is «в душі».
     */
    internal val SHOWER = Regex("(?iu)(?<!\\p{L})(?:showers?|showering|душ|душу|душі|душе|душем|душова|душової|душовій|душову|душовою|душевій|душевая|душевой)(?!\\p{L})")
    internal val BATHROOM = Regex("(?iu)(?<!\\p{L})(?:bathrooms?|ванн\\p{L}*)(?!\\p{L})")
    internal val BATH = Regex("(?iu)(?<!\\p{L})(?:bathtubs?|baths?)(?!\\p{L})")
    internal val SAUNA = Regex("(?iu)(?<!\\p{L})(?:saunas?|саун\\p{L}*|бан[яіюеї])(?!\\p{L})")

    /** Private places: kept only when the conversation itself puts the character there. */
    private val privatePlaces = listOf(
        SHOWER, Regex("${BATHROOM.pattern}|${BATH.pattern.removePrefix("(?iu)")}"), Regex("(?iu)\\bbed\\b|bedroom|ліжк|спальн|кроват|постел"),
        SAUNA, Regex("(?iu)jacuzzi|hot ?tub|джакузі|джакузи"),
    )

    /** Whether [place] is private and the conversation does not mention it. */
    fun ungroundedPrivatePlace(place: String, conversation: String): Boolean {
        val kind = privatePlaces.firstOrNull { it.containsMatchIn(place) } ?: return false
        return !kind.containsMatchIn(conversation)
    }

    /**
     * An everyday action that fits [place]; neutral and fully clothed unless the place itself says otherwise. Only where and how
     * she is, never a thing in her hands (SCN-05, the user, 2026-10-22: «ЗНОВУ ПО ТРИ РУКИ НА ФОТО І ЗНОВУ ЗГАДКИ ПРО КАВУ
     * ПОСТІЙНІ»): «making coffee at the counter», «with a cup of tea», «with a cup in hand», «with a book», «with a water bottle»
     * gave her a prop nobody had named. It took a hand the brief had given to something else, and FlaK's note on the delivered
     * photo told her what it showed, so the coffee went on in her words.
     */
    fun everydayAction(place: String): String {
        // Where she is, never what covers her (IMG-87; the user, 2026-11-11: «в душі фото робе в халаті під самим душем а раніше
        // нормально природньо робила», «нехай контекст розуміє»): IMG-89's «wrapped in a large opaque towel» is gone, the brief owns it.
        // «after a shower», «після душу» is the time, not the place.
        val p = place.lowercase().replace(Regex("(after|post)\\s+(a\\s+|the\\s+|her\\s+)?shower|після\\s+душу"), "")
        return when {
            // Where she is, never whether water runs onto her: that is the brief's answer (`running_water`, IMG-131), and a «bathroom»
            // read as «bath» put her under a running shower (the independent verify of 8.6.13).
            SHOWER.containsMatchIn(p) -> "standing in the shower"
            // «ванна», «у ванній» is the bathroom as often as the tub: said as the room.
            BATHROOM.containsMatchIn(p) -> "standing in the bathroom"
            BATH.containsMatchIn(p) -> "lying in the bath"
            SAUNA.containsMatchIn(p) -> "resting on the wooden bench, relaxed after the heat"
            // Z3-07 (audit 9.5.0): each place starts a word — «carpet» was a car, «вокзал» a gym hall, «seat» the sea.
            Regex("(?iu)(?<![\\p{L}])(?:bed|ліжк|спальн|кроват)").containsMatchIn(p) -> "sitting cross-legged on the bed, relaxed in comfortable home clothes"
            Regex("(?iu)(?<![\\p{L}])(?:kitchen|кухн)").containsMatchIn(p) -> "standing at the kitchen counter"
            Regex("(?iu)(?<![\\p{L}])(?:caf|кав|coffee|рестор|restaurant|bar(?![\\p{L}])|бар(?:і|у|а|ом)?(?![\\p{L}]))").containsMatchIn(p) -> "sitting at a table by the window"
            Regex("(?iu)(?<![\\p{L}])(?:beach|пляж|sea(?:side|shore)?(?![\\p{L}])|мор(?:е|я|і|ем|ськ\\p{L}*)(?![\\p{L}]))").containsMatchIn(p) -> "walking barefoot along the shoreline"
            Regex("(?iu)(?<![\\p{L}])(?:gym|спортзал|зал(?:і|у)?(?![\\p{L}])|fitness)").containsMatchIn(p) -> "resting between sets"
            Regex("(?iu)(?<![\\p{L}])(?:office|офіс|work(?:place)?(?![\\p{L}])|робот)").containsMatchIn(p) -> "sitting at the desk"
            Regex("(?iu)(?<![\\p{L}])(?:park|парк|street|вулиц|city|місто|город)").containsMatchIn(p) -> "walking along the path, looking back towards the camera"
            Regex("(?iu)(?<![\\p{L}])(?:cars?(?![\\p{L}])|авто(?![\\p{L}])|автомобіл|машин)").containsMatchIn(p) -> "sitting in the passenger seat, looking at the camera"
            Regex("(?iu)(?<![\\p{L}])(?:living|вітальн|гостин|sofa|couch|диван|home|дома|вдома)").containsMatchIn(p) -> "curled up on the sofa"
            else -> "a relaxed natural moment, looking at the camera with a light smile"
        }
    }

    /**
     * What the character itself last said it is doing at [place] — the most specific context there
     * is — when that sentence is short and not explicit; otherwise empty.
     */
    fun ownWords(place: String, characterLines: List<String>): String {
        if (place.isBlank()) return ""
        // A private place is matched in any language («душ» for "shower"); others by word stems.
        val kind = privatePlaces.firstOrNull { it.containsMatchIn(place) }
        val stems = Regex("[\\p{L}]{3,}").findAll(place.lowercase()).map { it.value.take(4) }.toList()
        fun mentions(sentence: String) = kind?.containsMatchIn(sentence) ?: stems.any { sentence.lowercase().contains(it) }
        if (kind == null && stems.isEmpty()) return ""
        return characterLines.asReversed().asSequence()
            .flatMap { it.split(Regex("(?<=[.!?…])\\s+")).asSequence() }
            .map { it.trim().trim('*', '_', '"', '«', '»') }
            .firstOrNull { sentence ->
                sentence.length in 12..160 && mentions(sentence) && !dev.flak.ai.domain.visual.Signals.of(sentence).minorPossible
            }.orEmpty()
    }

    /**
     * Resolves one scene for the generator. [requested] is the action the request states (the
     * tool's scene_intent); [conversation] is the recent dialogue (user and character turns).
     * Concrete values pass unchanged: this never rewrites what the user or the character said.
     */
    fun resolve(scene: VisualScene, requested: String, conversation: String, characterLines: List<String> = emptyList(), freshScene: Boolean = false, carriedPlace: String = ""): Pair<VisualScene, String> {
        fun clean(v: String) = if (isUndefined(v)) "" else humanize(v)
        // The character's own lines are part of the conversation a place can be grounded in.
        val dialogue = (characterLines + conversation).joinToString("\n")
        var location = clean(scene.location)
        // The place of the previous photo a continuing scene carries is grounded by that photo: the bed she lay down on
        // eight messages ago was dropped from «вдягни білу сорочку» and the frame lost its place (Pixel 10, 2026-10-14).
        val carried = location.isNotBlank() && location.equals(clean(carriedPlace), ignoreCase = true)
        if (location.isNotBlank() && !carried && ungroundedPrivatePlace(location, dialogue)) location = ""
        // Only an undefined planner value, or a private place with no action at all, needs an action
        // filled in. A continuing shot that simply states none keeps none: continuity speaks for it.
        // An undefined value is often already dropped upstream (stored scenes never keep one), so a
        // NEW frame with a known place and no action gets one too; a continuing shot does not.
        val needsAction = isUndefined(requested) || isUndefined(scene.action) ||
            (location.isNotBlank() && !carried && (freshScene || privatePlaces.any { it.containsMatchIn(location) }))
        val action = clean(requested).ifBlank { clean(scene.action) }
            // An action that only exists to put the character somewhere private goes with that place.
            .let { if (it.isNotBlank() && location.isBlank() && ungroundedPrivatePlace(it, dialogue)) "" else it }
            .ifBlank { if (needsAction) ownWords(location, characterLines) else "" }
            .ifBlank { if (needsAction) everydayAction(location) else "" }
        val resolved = scene.copy(
            location = location,
            action = action,
            clothing = clean(scene.clothing),
            posture = clean(scene.posture),
            heldObjects = clean(scene.heldObjects),
            nearbyObjects = clean(scene.nearbyObjects),
            lighting = clean(scene.lighting),
            time = clean(scene.time),
            emotional = clean(scene.emotional),
            physical = clean(scene.physical),
            accessories = clean(scene.accessories),
            hair = clean(scene.hair),
        )
        return resolved to action
    }
}
