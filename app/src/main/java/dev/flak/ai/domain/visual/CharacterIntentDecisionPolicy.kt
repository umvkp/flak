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
    private val photoCue = Regex("(?iu)(?<![\\p{L}])(фото|фотку|фотка|фоток|селфі|selfie|photo|picture|pic|снімок|знімок|кадр|зображення|image|малюнок|art)(?![\\p{L}])")
    // Video keywords: explicit "зняти відео", "відео", "clip", "movie", "запис" + video context.
    private val videoCue = Regex("(?iu)(?<![\\p{L}])(відео|відеоролик|ролик|кліп|clip|відеозапис|відео-файл|зніми відео|зняти відео|запиши відео|відео-повідомлення|відео-запис|video|movie)(?![\\p{L}])")
    // Voice/audio: "скажи", "озвуч", "голосове", "voice message", "audio reply".
    private val voiceCue = Regex("(?iu)(?<![\\p{L}])(голосове|голосом|озвуч|скажи|виголоси|voice|audio message|voice message|аудіо|аудіо-повідомлення|аудиозапис|мовлення|tts)(?![\\p{L}])")
    private val contextualCue = Regex("(?iu)(?<![\\p{L}])(ще|давай|скинь|скидай|покажи|зроби|спробуй|тепер|інший|інше|такий|таку|намалюй|згенеруй|створи|зроби-бо|роби|same|again|another|show|send|make|try|draw|generate|create)(?![\\p{L}])")
    private val worldCue = Regex("(?iu)(?<![\\p{L}])(біля|поряд|вдома|додому|зараз я в|зараз я у|я в|я у|ми в|ми у|ти в|ти у|at home|inside|outside|near|we are in|i am in)(?![\\p{L}])")

    /**
     * The detected media intent: photo / video / voice / text. Used by the character engine to
     * route the request to the matching model rather than always defaulting to the text model.
     */
    enum class MediaIntent { PHOTO, VIDEO, VOICE, TEXT }

    fun detectMedia(text: String): MediaIntent = when {
        videoCue.containsMatchIn(text) -> MediaIntent.VIDEO
        photoCue.containsMatchIn(text) -> MediaIntent.PHOTO
        voiceCue.containsMatchIn(text) -> MediaIntent.VOICE
        else -> MediaIntent.TEXT
    }

    /** Explicit generation command, not a general mention such as “what is video?”. */
    private val videoRequest = Regex("(?iu)(?<![\\p{L}])(зніми|зняти|зроби|створи|згенеруй|запиши|скинь|надішли|покажи|зніміть|зробіть|сделай|сними|пришли|create|make|generate|record|shoot|send|show)\\s+(?:(?:мені|мне|a|me)\\s+){0,2}(?:коротке\\s+|short\\s+)?(відео|відеоролик|ролик|кліп|видео|video|clip)(?![\\p{L}])")
    private val videoNoun = Regex("(?iu)(?<![\\p{L}])(відео|відеоролик|ролик|кліп|видео|video|clip)(?![\\p{L}])")
    // "відео на 20 секунд" / "20-секундне відео": an explicit length makes the noun a request.
    fun requestsVideoGeneration(text: String): Boolean = text.trim().matches(Regex("(?iu)(відео|video|кліп|clip)[!. ]*")) ||
        videoRequest.containsMatchIn(text) || videoNoun.containsMatchIn(text) && dev.flak.ai.domain.VideoDuration.requested(text) != null

    fun needsModel(base: RoutedIntent, context: RouterContext, text: String, pendingClarification: Boolean,
        unresolvedFailedModification: Boolean, pendingPhotoOffer: Boolean = false): Boolean {
        if (base.intent != ImageIntent.TEXT_RESPONSE || base.reason != "no image request") return true
        if (pendingPhotoOffer || pendingClarification || unresolvedFailedModification || context.pendingCharacterPhoto || context.pendingImageCorrection || context.attachedImages > 0) return true
        if (photoCue.containsMatchIn(text)) return true
        if (contextualCue.containsMatchIn(text) || worldCue.containsMatchIn(text) || TurnConstraints.from(text).hasSceneChange) return true
        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        // After an image, a short fragment can be a pose/crop/wardrobe correction even without
        // image keywords. Keep the semantic route for these ambiguous follow-ups.
        if (context.hasActiveImage && words <= 6 && text.trim().lastOrNull() !in listOf('.', '?', '!') && !greeting.containsMatchIn(text)) return true
        return words <= 3 && !greeting.containsMatchIn(text)
    }
}
