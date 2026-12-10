package dev.flak.ai.domain.context

import org.json.JSONObject

/**
 * Explicitly user-established physical world facts for one Character conversation: where each of them is and whose place it
 * is. The owner was never kept: «Ти вдома. Ти моя дівчина. Ми живемо вже разом.» became `characterLocation = "дома"`, and the
 * photo brief made it «own apartment» — hers — while the scene was at his (Pixel 10, 2026-10-14, IMG-09). The owner comes
 * only from the user's words; unsaid, it stays unknown.
 */
data class CharacterWorld(
    val userLocation: String = "",
    val characterLocation: String = "",
    val sharedLocation: String = "",
    val sourceMessageId: String = "",
    val sourceQuote: String = "",
    val updated: Long = 0,
    /** Whose place each location is: USER, CHARACTER, SHARED (both live there), OTHER, or "" when the user did not say. */
    val userPlaceOwner: String = "",
    val characterPlaceOwner: String = "",
    val sharedPlaceOwner: String = "",
    /**
     * The scene now (CTX-05, the user, 2026-10-16: one state of «now», read by the chat and the photo): what the character wears,
     * what she is doing, who else is there — from the last line, the user's or hers, that set them. Replaced, never accumulated:
     * a new place clears what belonged to the old one.
     */
    val characterClothing: String = "",
    val characterActivity: String = "",
    val present: String = "",
    /** Whose line set the scene last: USER or CHARACTER; and which message. */
    val sceneSource: String = "",
    val sceneMessageId: String = "",
    /** Only on a reading ([afterPause]), never stored: the hours of the pause this world is from before. */
    val pausedHours: Int = 0,
    /**
     * When the character's place was set (CTX-20); 0 in a world stored before 8.4.9. [updated] is the newest line that set anything,
     * and a later line that set only her clothes or her action made an old place look new: 2026-11-10, «з роздягальні» of 12:35
     * stayed her place after her photos at home (12:44, 14:21, 14:24) because «куртка ще на мені … я в душ» of 14:25 moved
     * [updated], and the 14:26 photo was «in the changing room before her shower».
     */
    val characterLocationAt: Long = 0,
    /** When [characterClothing] was explicitly set; never bumped when keeping stale clothing on a non-clothing update. */
    val characterClothingAt: Long = 0,
) {
    val isEmpty: Boolean get() = userLocation.isBlank() && characterLocation.isBlank() && sharedLocation.isBlank() &&
        characterClothing.isBlank() && characterActivity.isBlank() && present.isBlank()

    fun toJson(): String = JSONObject()
        .put("userLocation", userLocation)
        .put("characterLocation", characterLocation)
        .put("sharedLocation", sharedLocation)
        .put("sourceMessageId", sourceMessageId)
        .put("sourceQuote", sourceQuote)
        .put("updated", updated)
        .apply {
            if (userPlaceOwner.isNotBlank()) put("userPlaceOwner", userPlaceOwner)
            if (characterPlaceOwner.isNotBlank()) put("characterPlaceOwner", characterPlaceOwner)
            if (sharedPlaceOwner.isNotBlank()) put("sharedPlaceOwner", sharedPlaceOwner)
            if (characterClothing.isNotBlank()) put("characterClothing", characterClothing)
            if (characterActivity.isNotBlank()) put("characterActivity", characterActivity)
            if (present.isNotBlank()) put("present", present)
            if (sceneSource.isNotBlank()) put("sceneSource", sceneSource)
            if (sceneMessageId.isNotBlank()) put("sceneMessageId", sceneMessageId)
            if (characterLocationAt > 0) put("characterLocationAt", characterLocationAt)
            if (characterClothingAt > 0) put("characterClothingAt", characterClothingAt)
        }
        .toString()

    /** The facts in plain words for a model, with whose place each one is when the user said it. */
    /**
     * The world as it stands next to her photo delivered at [photoAt]: a scene the conversation set before that photo is older
     * than it, so its place, clothing, activity and company are not current (IMG-39). What the user said about places and whose
     * they are stays. One owner for every reader of «now» next to a photo — the scene brief and the turn decision (rc.43
     * backup: the decision was told the 11:03 «лежить, поки Олег маже крем» as the world after her 13:49 shower photo).
     */
    fun since(photoAt: Long): CharacterWorld {
        if (photoAt <= 0L) return this
        val base = when {
            // The place both were said to be in is a «now» of hers too: older than the photo, it goes with hers (independent verify of 8.4.9).
            updated in 1 until photoAt -> copy(
                characterLocation = "",
                characterClothing = "",
                characterActivity = "",
                present = "",
                sceneSource = "",
                sceneMessageId = "",
                characterLocationAt = 0,
                characterClothingAt = 0,
                sharedLocation = "",
            )
            // CTX-20: the place alone is older than the photo — the photo's own scene says where she is; what a later line set stays.
            characterLocationAt in 1 until photoAt -> copy(
                characterLocation = "",
                characterLocationAt = 0,
                // The place both were said to be in is hers too.
                sharedLocation = if (sharedLocation.equals(characterLocation, ignoreCase = true)) "" else sharedLocation,
            )
            else -> this
        }
        return if (base.characterClothing.isNotBlank() && photoAt > base.characterClothingAt) {
            base.copy(characterClothing = "", characterClothingAt = 0L)
        } else {
            base
        }
    }

    /**
     * The world after a pause in this chat (CTX-10, the memory model of the character audit, 2026-10-17): when [HISTORY_GAP_MS] or
     * more passed since [lastMessageAt] and the scene was set before it, what she wore and did and who was there are not now —
     * the places stay, said as before the pause. One rule for every reader of «now»: the chat, the turn decision and the photo
     * brief. Before, a scene focus («догляд за попою і плани на посуд») travelled for 24 hours whatever the pause.
     */
    fun afterPause(lastMessageAt: Long, now: Long): CharacterWorld =
        if (isEmpty || lastMessageAt <= 0 || now - lastMessageAt < dev.flak.ai.domain.character.HISTORY_GAP_MS || updated > lastMessageAt) this
        else copy(characterClothing = "", characterClothingAt = 0L, characterActivity = "", present = "", pausedHours = ((now - lastMessageAt) / 3_600_000L).toInt())

    /**
     * The world after the user cleared the chat's context at [clearedAt] (CTX-14): a scene set before it is the old conversation's,
     * and the chat starts like a new one — as the scene focus did before `CharacterWorld` replaced it. Character 1, Pixel 10, 7.0.4:
     * cleared at 17:59 while the afternoon's scene had Oleh at work; at 18:08 she said «ти на роботі залипаєш» and then called the
     * scene they had just played «свої фантазії».
     */
    fun sinceClear(clearedAt: Long): CharacterWorld = if (clearedAt > 0 && updated < clearedAt) CharacterWorld() else this

    /** «Now» after the last clear, next to her photo delivered at [photoAt] and after a pause since [lastMessageAt]. */
    fun now(photoAt: Long, lastMessageAt: Long, now: Long, clearedAt: Long = 0): CharacterWorld = sinceClear(clearedAt).since(photoAt).afterPause(lastMessageAt, now)

    /**
     * The world after the latest pause of this chat, from [pauseStart] to [pauseEnd] (the line that ended it), for the text chat. A scene
     * written before that line is from before the pause — also one the extraction wrote a minute after the evening's last line, which
     * [afterPause] took for newer than the pause, and on every line after the first of the morning, where [afterPause] saw no pause at
     * all (KON-01; the owner, 2026-12-09: «йду спати» in the evening, «привіт» in the morning, and she said good night).
     */
    // A scene of no known time (updated 0: stored by a version before the scene kept its time) is older than any pause or clear: an
    // existing chat kept «she is asleep» of a night long gone after the update (the owner, 9.5.1, 2026-12-10, «привіт» at 16:20).
    fun afterLatestPause(pauseStart: Long, pauseEnd: Long): CharacterWorld =
        if (isEmpty || pauseStart <= 0 || pauseEnd - pauseStart < dev.flak.ai.domain.character.HISTORY_GAP_MS || updated >= pauseEnd) this
        else copy(characterClothing = "", characterClothingAt = 0L, characterActivity = "", present = "", pausedHours = ((pauseEnd - pauseStart) / 3_600_000L).toInt())

    /** Text-chat «now»: preserves location, clothing and activity across delivered photos until a pause or transition changes them. */
    fun forChat(pauseStart: Long, pauseEnd: Long, clearedAt: Long = 0): CharacterWorld = sinceClear(clearedAt).afterLatestPause(pauseStart, pauseEnd)

    /** Immediately updates world location when an explicit non-hypothetical movement transition appears in chat text. */
    fun applyTransitionFromText(text: String, messageId: String, speaker: String, at: Long): CharacterWorld {
        if (text.isBlank() || at < updated) return this
        if (CONDITIONAL_TRANSITION_RX.containsMatchIn(text)) return this
        val allowSpeaker = speaker == "CHARACTER" || (speaker == "USER" && SECOND_PERSON_TRANSITION_RX.containsMatchIn(text))
        if (!allowSpeaker) return this
        // KON-03: only a statement about HER moving moves her — «Ти вже вдома?», «Мама пішла в магазин», «Пішов на роботу. Люблю
        // тебе» moved her before. Her line: a sentence that is no question, where nobody but «я» comes before the verb. The user's: a
        // statement with «ти» before the verb. The rest is the extraction's to read.
        val moves = ownMoves(text, speaker)
        val target = when {
            speaker == "USER" -> moves ?: extractUserLocationCorrection(text)
            else -> moves
        } ?: return this
        if (target.equals(characterLocation, ignoreCase = true)) return this
        return applyScene(JSONObject().put("location", target), messageId, speaker, at)
    }

    /** Both are in the same place right now, as this world says it ([describe]'s «together in person»). */
    fun together(characterName: String): Boolean = pausedHours == 0 && (sharedLocation.isNotBlank() || mentionsUserInPresent(present) ||
        (characterLocation.isBlank() && isCoPresenceText(userLocation, "", characterName)))

    fun describe(characterName: String): String {
        val who = characterName.ifBlank { "the Character" }
        fun place(location: String, owner: String) =
            if (location.isBlank()) "unknown" else location + ownerWords(owner, characterName).let { if (it.isBlank()) "" else " — $it" }
        val together = together(characterName)
        return "user location=${place(userLocation, userPlaceOwner)}; character location=${place(characterLocation, characterPlaceOwner)}; " +
            "shared location=${place(sharedLocation, sharedPlaceOwner)}" +
            (if (characterClothing.isNotBlank()) "; $who wears=$characterClothing" else "") +
            (if (characterActivity.isNotBlank()) "; $who is doing=$characterActivity" else "") +
            (if (present.isNotBlank()) "; also there=$present" else "") +
            (if (together) "; both $who and the user are together in person right now — do not ask the user to come over or act as if they are apart" else "") +
            (if (sceneSource.isNotBlank()) "; last set by ${if (sceneSource == "USER") "the user" else who}" else "") +
            (if (pausedHours > 0) "; set before a pause of about $pausedHours hours: where they were then, not what is happening now" else "")
    }

    /** An interpretation is accepted only when its evidence is literally present in THIS user turn. */
    fun applyUserDelta(delta: JSONObject?, userText: String, messageId: String, now: Long = System.currentTimeMillis(), characterName: String = ""): CharacterWorld {
        delta ?: return this
        val quote = delta.optString("source_quote").trim()
        val location = known(delta.optString("location")).take(160)
        val subject = delta.optString("subject")
        if (quote.isBlank() || location.isBlank() || !userText.contains(quote, ignoreCase = true) || subject !in setOf("USER", "CHARACTER", "BOTH")) return this
        val owner = delta.optString("owner").uppercase().takeIf { it in OWNERS }.orEmpty()
        val coPresence = isCoPresenceText(location, quote, characterName)
        return when {
            subject == "USER" && !coPresence -> copy(
                userLocation = location, userPlaceOwner = owner, sharedLocation = "", sharedPlaceOwner = "",
                present = withoutUserInPresent(present), sourceMessageId = messageId, sourceQuote = quote, updated = now,
            )
            subject == "CHARACTER" -> movedTo(location).copy(characterLocation = location, characterPlaceOwner = owner, sharedLocation = "", sharedPlaceOwner = "", sourceMessageId = messageId, sourceQuote = quote,
                sceneSource = "USER", sceneMessageId = messageId, updated = now, characterLocationAt = now)
            else -> {
                val target = if (coPresence && characterLocation.isNotBlank() && isCoPresenceOnlyPlace(location, characterName)) characterLocation else location
                val resolvedOwner = if (target == characterLocation && owner.isBlank()) characterPlaceOwner else owner
                val keptPresent = if (target.equals(characterLocation, ignoreCase = true)) present else ""
                movedTo(target).copy(
                    userLocation = target, characterLocation = target, sharedLocation = target,
                    userPlaceOwner = resolvedOwner, characterPlaceOwner = resolvedOwner, sharedPlaceOwner = resolvedOwner,
                    present = withUserInPresent(keptPresent),
                    sourceMessageId = messageId, sourceQuote = quote,
                    sceneSource = "USER", sceneMessageId = messageId, updated = now,
                    characterLocationAt = if (target == characterLocation && characterLocationAt > 0) characterLocationAt else now,
                )
            }
        }
    }

    /** Another place for the character: what she wore and did, and who was there, belonged to the old one. */
    private fun movedTo(location: String) =
        if (location.equals(characterLocation, ignoreCase = true)) this else copy(characterClothing = "", characterClothingAt = 0L, characterActivity = "", present = "")

    /**
     * The scene the exchange left them in (CTX-05), from the extraction's reading of the latest lines of either speaker. A new place
     * replaces the character's place and clears the clothing, action and company of the old one unless the same lines set them; an
     * unchanged place keeps what is not said again. Its owner stays only while the place is the same (whose place it is comes
     * from the user's words alone, applyUserDelta).
     */
    fun applyScene(scene: JSONObject?, sourceMessageId: String, speaker: String, at: Long): CharacterWorld {
        scene ?: return this
        fun v(k: String) = known(scene.optString(k)).take(160)
        val location = v("location"); val clothing = v("clothing"); val activity = v("activity"); val company = v("present")
        // KON-02: the user went away. An empty «present» means «not said» and kept him there, so «я пішов на роботу» left
        // «together in person right now — do not act as if you are apart» in every request after it.
        val userLeft = scene.optBoolean("user_left") && !mentionsUserInPresent(company)
        if (location.isBlank() && clothing.isBlank() && activity.isBlank() && company.isBlank() && !userLeft) return this
        if (at < updated) return this
        if (userLeft) return applyScene(JSONObject(scene.toString()).apply { remove("user_left") }, sourceMessageId, speaker, at)
            .copy(userLocation = "", sharedLocation = "", sharedPlaceOwner = "",
                present = (company.ifBlank { present }).split(',', ';').map(String::trim).filterNot { it.isBlank() || mentionsUserInPresent(it) }.joinToString(", "),
                sceneSource = speaker, sceneMessageId = sourceMessageId, updated = at)
        val moved = location.isNotBlank() && !location.equals(characterLocation, ignoreCase = true)
        val nextCharacterLocation = location.ifBlank { characterLocation }
        val userHere = mentionsUserInPresent(company)
        val nextSharedLocation = when {
            userHere && nextCharacterLocation.isNotBlank() -> nextCharacterLocation
            moved -> ""
            else -> sharedLocation
        }
        val nextUserLocation = when {
            userHere && nextCharacterLocation.isNotBlank() -> nextCharacterLocation
            else -> userLocation
        }
        return copy(
            userLocation = nextUserLocation,
            characterLocation = nextCharacterLocation,
            characterPlaceOwner = if (moved) "" else characterPlaceOwner,
            sharedLocation = nextSharedLocation,
            sharedPlaceOwner = if (moved && !userHere) "" else if (userHere && nextCharacterLocation.isNotBlank()) characterPlaceOwner.ifBlank { sharedPlaceOwner } else sharedPlaceOwner,
            characterClothing = clothing.ifBlank { if (moved) "" else characterClothing },
            characterClothingAt = when {
                clothing.isNotBlank() -> at
                moved -> 0L
                else -> characterClothingAt
            },
            characterActivity = activity.ifBlank { if (moved) "" else characterActivity },
            present = company.ifBlank { if (moved) "" else present },
            sceneSource = speaker, sceneMessageId = sourceMessageId, updated = at,
            characterLocationAt = if (location.isNotBlank()) at else characterLocationAt,
        )
    }

    companion object {
        val OWNERS = setOf("USER", "CHARACTER", "SHARED", "OTHER")
        val TRANSITION_CUE = Regex(
            "(?iu)(?<![\\p{L}])(" +
                "прийш(?:ла|ов)|приїх(?:ала|ав)|піш(?:ла|ов)|вийш(?:ла|ов)|зайш(?:ла|ов)|поверн(?:улася|улась|увся)|поїх(?:ала|ав)|" +
                "приш(?:ла|ёл)|приех(?:ала|ал)|уш(?:ла|ёл)|выш(?:ла|ел)|заш(?:ла|ёл)|вернул(?:ась|ся)|поех(?:ала|ал)|" +
                "вже\\s+(?:вдома|дома|на\\s+місці|в\\s+салоні|в\\s+офісі|на\\s+кухні|на\\s+роботі)|" +
                "(?:got|arrived|came|went|walked)\\s+(?:home|back\\s+home|into|to|out\\s+to)" +
                ")(?![\\p{L}])",
        )
        private val HOME_ARRIVAL_RX = Regex(
            "(?iu)(?<![\\p{L}])(" +
                "(?:прийш(?:ла|ов)|приїх(?:ала|ав)|поверн(?:улася|улась|увся)|приш(?:ла|ёл)|приех(?:ала|ал)|вернул(?:ась|ся)|вже|уже)\\s+(?:додому|вдома|дома|домой)|" +
                "(?:додому|вдома|дома|домой)\\s+(?:прийш(?:ла|ов)|приїх(?:ала|ав)|поверн(?:улася|улась|увся)|приш(?:ла|ёл)|приех(?:ала|ал)|вернул(?:ась|ся))|" +
                "(?:got|arrived|came|back)\\s+home" +
                ")(?![\\p{L}])",
        )
        private val MOVE_TO_RX = Regex(
            "(?iu)(?<![\\p{L}])(?:прийш(?:ла|ов)|приїх(?:ала|ав)|піш(?:ла|ов)|вийш(?:ла|ов)|зайш(?:ла|ов)|поверн(?:улася|улась|увся)|поїх(?:ала|ав)|" +
                "приш(?:ла|ёл)|приех(?:ала|ал)|уш(?:ла|ёл)|выш(?:ла|ел)|заш(?:ла|ёл)|вернул(?:ась|ся)|поех(?:ала|ал))" +
                "\\s+((?:в|у|на|до)\\s+[\\p{L}\\p{N}'’ʼ-]+(?:\\s+[\\p{L}\\p{N}'’ʼ-]+){0,2})" +
                "(?=$|[.,!?;:\\n]|\\s+(?:і|й|та|а|але|бо|щоб|де|коли|поки|потім|скида\\p{L}*|розд\\p{L}*|бере\\p{L}*|брат\\p{L}*|and|but|to)\\b)",
        )
        private val EVASIVE_PHOTO_EXCUSE_RX = Regex(
            "(?iu)(?:" +
                "зараз\\s+(?:я\\s+)?не\\s+(?:вдома|дома)|" +
                "(?:коли|як)\\s+(?:прийду|повернус\\p{L}*|буду)\\s+(?:додому|вдома|дома)|" +
                "(?:не\\s+можу|не\\s+виходить)\\s+(?:зараз\\s+)?(?:зробити|скинути|надіслати)\\s+фото|" +
                "(?:переодяг|перевдяг|переоден)\\p{L}*[^.!?\\n]{0,45}(?:перед\\s+тим,\\s*як|перш\\s+ніж|а\\s+потім|спершу|спочатку)|" +
                "(?:трохи\\s+згодом|пізніше|коли\\s+повернусь)[^.!?\\n]{0,30}(?:скину|зроблю|надішлю|покажу)" +
                ")",
        )

        /** True when a character text reply invents an away-from-home/changing excuse to stall a photo request. */
        fun isEvasivePhotoExcuse(replyText: String): Boolean {
            if (replyText.isBlank() || HOME_ARRIVAL_RX.containsMatchIn(replyText)) return false
            return EVASIVE_PHOTO_EXCUSE_RX.containsMatchIn(replyText)
        }
        private val CONDITIONAL_TRANSITION_RX = Regex(
            "(?iu)(?<![\\p{L}])(якщо|если|хочу|планую|планирую|мабуть|наверное|збираюся|собираюсь|потім\\s+п[іо]|пізніше|не\\s+(?:піш|прийш|вийш|приїх)|завтра|if\\b|want\\s+to|going\\s+to)(?![\\p{L}])",
        )
        private val SECOND_PERSON_TRANSITION_RX = Regex("(?iu)(?<![\\p{L}])(ти|ты|тебе|тебя|you)(?![\\p{L}])")
        private val USER_LOCATION_QUESTION_RX = Regex(
            "(?iu)(?:^|\\n|[,!.]\\s*)(?:чи|а\\s+чи|хіба|невже|разве|неужели|де|где|коли|когда|чому|почему|як|как|are\\s+you|were\\s+you|where|why|how)(?![\\p{L}])"
        )
        private val USER_LOCATION_HEDGE_OR_OTHER_DAY_RX = Regex(
            "(?iu)(?<![\\p{L}])(може|можливо|может|напевно|вчора|вчера|завтра|будеш|будешь|maybe|perhaps|probably|will\\s+be|yesterday|tomorrow)(?![\\p{L}])"
        )
        private val USER_LOCATION_PAST_VERB_RX = Regex(
            "(?iu)(?<![\\p{L}])(був|була|был|была|was|were)(?![\\p{L}])"
        )
        private val USER_LOCATION_REMINDER_ANCHOR_RX = Regex(
            "(?iu)(?<![\\p{L}])(вже|уже|он|вон|щойно|только\\s+что|фото\\p{L}*|фотк\\p{L}*)(?![\\p{L}])"
        )
        private val USER_HOME_CORRECTION_RX = Regex(
            "(?iu)(?<![\\p{L}])(?:(?:ти|ты)(?:\\s+(?:ж|же|зараз|тепер|сейчас|вже|уже|ще|ещё|еще|все\\s+ще|був|була|был|была)){0,4}\\s+(?:вдома|дома)(?:\\s+(?:був|була|был|была))?|" +
                "you\\s*(?:are|'re)\\s+(?:currently\\s+|still\\s+|right\\s+now\\s+)?(?:at\\s+)?home)(?![\\p{L}])"
        )
        private val USER_PLACE_CORRECTION_RX = Regex(
            "(?iu)(?<![\\p{L}])(?:ти|ты)(?:\\s+(?:ж|же|зараз|тепер|сейчас|вже|уже|ще|ещё|еще|все\\s+ще|був|була|был|была)){0,4}\\s+" +
                "((?:в|у|на)\\s+[\\p{L}'’ʼ-]+(?:\\s+(?!(?:і|й|та|а|але|бо|он|вон|тому|де|коли|був|була|был|была|фото\\p{L}*|роби\\p{L}*|скида\\p{L}*|фотк\\p{L}*|спи\\p{L}*|леж\\p{L}*|сид\\p{L}*|сто[їи]\\p{L}*|стоя\\p{L}*|standing|and|but|so|since|taking|making)(?![\\p{L}]))[\\p{L}'’ʼ-]+)?)" +
                "(?=$|[.,!?;:\\n]|\\s+(?:і|й|та|а|але|бо|он|вон|тому|де|коли|був|була|был|была|фото\\p{L}*|роби\\p{L}*|скида\\p{L}*|фотк\\p{L}*|спи\\p{L}*|леж\\p{L}*|сид\\p{L}*|сто[їи]\\p{L}*|стоя\\p{L}*|standing|and|but|so|since|taking|making)(?![\\p{L}]))"
        )
        private val USER_PLACE_CORRECTION_EN_RX = Regex(
            "(?iu)(?<![\\p{L}])you\\s*(?:are|'re)\\s+(?:currently\\s+|still\\s+)?" +
                "((?:in|at|on)\\s+(?:the\\s+|your\\s+|my\\s+|her\\s+)?[a-z][a-z'’-]{2,}(?:\\s+(?!(?:and|but|so|because|right|when|taking|making)(?![\\p{L}]))[a-z'’-]{2,})?)" +
                "(?=$|[.,!?;:\\n]|\\s+(?:and|but|so|because|right\\s+now|when|taking|making)(?![\\p{L}]))"
        )
        private val NON_PLACE_CORRECTION_WORDS = setOf(
            "порядку", "нормі", "норме", "шоці", "шоке", "темі", "теме", "розумі", "уме",
            "собі", "себе", "тренді", "тренде", "курсі", "курсе", "зв'язку", "связи",
            "справі", "деле", "ролі", "роли", "настрої", "настроении", "образі", "образе",
            "right", "luck", "trouble", "mind", "time", "point",
        )

        /** Words that may stand before her verb without being someone else who moves. */
        private val OWN_MOVE_LEAD = setOf("я", "ми", "мы", "i", "we", "вже", "уже", "ось", "от", "ну", "ой", "ах", "ох", "так", "нарешті", "наконец",
            "щойно", "тільки", "только", "що", "что", "і", "й", "и", "а", "та", "все", "всё", "зараз", "сейчас", "тепер", "теперь", "потім", "потом",
            "just", "finally", "already", "now", "then", "so", "and", "ok", "окей", "ага", "ну", "вот", "оце", "ще", "еще", "ещё", "сама", "сам")
        private val YOU = setOf("ти", "ты", "you")

        /** Where she moved, from a sentence of [text] that says she did ([applyTransitionFromText]); null when none does. */
        private fun ownMoves(text: String, speaker: String): String? {
            for (sentence in Regex("[^.!?…\\n]+[.!?…]*").findAll(text).map { it.value }) {
                if (sentence.contains('?')) continue
                val at = (HOME_ARRIVAL_RX.find(sentence) ?: MOVE_TO_RX.find(sentence))?.range?.first ?: continue
                val lead = Regex("[\\p{L}'’ʼ]+").findAll(sentence.substring(0, at).substringAfterLast(',').lowercase()).map { it.value }.toList()
                val own = if (speaker == "USER") lead.any { it in YOU } && lead.all { it in YOU || it in OWN_MOVE_LEAD || it in setOf("ж", "же") }
                    else lead.isEmpty() || "я" in lead || "i" in lead || "ми" in lead || "мы" in lead || lead.all { it in OWN_MOVE_LEAD }
                if (own) extractTransitionLocation(sentence)?.let { return it }
            }
            return null
        }

        private fun extractTransitionLocation(text: String): String? {
            if (HOME_ARRIVAL_RX.containsMatchIn(text)) return "вдома"
            val match = MOVE_TO_RX.find(text) ?: return null
            val raw = match.groupValues[1].trim().replace(Regex("\\s+"), " ")
            return raw.takeIf { it.length >= 3 }
        }

        private fun extractUserLocationCorrection(text: String): String? {
            if (text.contains('?') || USER_LOCATION_QUESTION_RX.containsMatchIn(text) || USER_LOCATION_HEDGE_OR_OTHER_DAY_RX.containsMatchIn(text)) {
                return null
            }
            if (USER_LOCATION_PAST_VERB_RX.containsMatchIn(text) && !USER_LOCATION_REMINDER_ANCHOR_RX.containsMatchIn(text)) {
                return null
            }
            if (USER_HOME_CORRECTION_RX.containsMatchIn(text)) return "вдома"
            val match = USER_PLACE_CORRECTION_RX.find(text) ?: USER_PLACE_CORRECTION_EN_RX.find(text) ?: return null
            val raw = match.groupValues[1].trim().replace(Regex("\\s+"), " ")
            val tokens = raw.lowercase().split(' ')
            if (raw.length < 4 || tokens.any { it in NON_PLACE_CORRECTION_WORDS }) return null
            return raw
        }

        private val USER_PRESENT_RX = Regex("(?iu)(?<![\\p{L}])(the\\s+user|user|користувач\\p{L}*|пользователь\\p{L}*|together|разом|вместе|both|обоє|обидва|поруч|поряд|рядом)(?![\\p{L}])")
        private val CO_PRESENCE_RX = Regex("(?iu)(?<![\\p{L}])(поруч|поряд|рядом|коло\\s+(?:тебе|неї|нього|мене)|біля\\s+(?:тебе|неї|нього|мене)|разом|вместе|next\\s+to\\s+(?:you|her|him)|beside\\s+(?:you|her|him)|right\\s+by\\s+(?:you|her|him)|with\\s+(?:you|her|him))(?![\\p{L}])")

        internal fun mentionsUserInPresent(present: String): Boolean = USER_PRESENT_RX.containsMatchIn(present)

        internal fun isCoPresenceText(location: String, quote: String, characterName: String = ""): Boolean {
            if (CO_PRESENCE_RX.containsMatchIn(location) || CO_PRESENCE_RX.containsMatchIn(quote)) return true
            val stems = characterName.trim().split(Regex("\\s+")).mapNotNull { w ->
                val clean = w.lowercase().replace(Regex("[^\\p{L}]"), "")
                clean.take(minOf(4, clean.length)).takeIf { it.length >= 3 }
            }
            if (stems.isEmpty()) return false
            val target = "$location $quote"
            return stems.any { stem -> Regex("(?iu)(?<![\\p{L}])(?:біля|коло|поруч\\s+(?:з|із)|поряд\\s+(?:з|із)|рядом\\s+с|у|next\\s+to|beside|with)\\s+${Regex.escape(stem)}\\p{L}*").containsMatchIn(target) }
        }

        private fun isCoPresenceOnlyPlace(location: String, characterName: String): Boolean =
            CO_PRESENCE_RX.containsMatchIn(location) || isCoPresenceText(location, "", characterName)

        private fun withUserInPresent(current: String): String = when {
            current.isBlank() -> "the user"
            mentionsUserInPresent(current) -> current
            else -> "$current, the user"
        }

        private fun withoutUserInPresent(current: String): String {
            if (current.isBlank()) return ""
            return current.split(',').map { it.trim() }.filter { it.isNotBlank() && !mentionsUserInPresent(it) }.joinToString(", ")
        }

        fun ownerWords(owner: String, characterName: String): String = when (owner) {
            "USER" -> "the user's place"
            "CHARACTER" -> "${characterName.ifBlank { "the Character" }}'s own place"
            "SHARED" -> "a home the user and ${characterName.ifBlank { "the Character" }} share"
            "OTHER" -> "someone else's place"
            else -> ""
        }

        /**
         * A scene value, or "" when it only says nothing was said (SCN-06): the extraction wrote «не вказано» for her place and
         * clothes, and as a new place it cleared «дома» and who was there. Read the same way from a scene stored before.
         */
        private fun known(value: String): String = value.trim().let { if (dev.flak.ai.domain.character.ScenePlaceholders.isUndefined(it)) "" else it }

        fun parse(raw: String?): CharacterWorld {
            val o = runCatching { JSONObject(raw?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            fun s(k: String) = known(o.optString(k))
            return CharacterWorld(s("userLocation"), s("characterLocation"), s("sharedLocation"), o.optString("sourceMessageId"),
                o.optString("sourceQuote"), o.optLong("updated"), o.optString("userPlaceOwner"), o.optString("characterPlaceOwner"), o.optString("sharedPlaceOwner"),
                s("characterClothing"), s("characterActivity"), s("present"), o.optString("sceneSource"), o.optString("sceneMessageId"),
                characterLocationAt = o.optLong("characterLocationAt"), characterClothingAt = o.optLong("characterClothingAt"))
        }
    }
}
