package dev.flak.ai.domain.photo

import dev.flak.ai.domain.character.ACTIVE_ARM_POSE
import dev.flak.ai.domain.character.BodyFrame
import dev.flak.ai.domain.character.CAMERA_ABOVE_OR_BELOW
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.SCENE_VALUE_LIMIT
import dev.flak.ai.domain.character.SELFIE_VIEW
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.WIDER_SELFIE_COMPOSITION
import dev.flak.ai.domain.character.WIDER_SELFIE_REQUEST
import dev.flak.ai.domain.character.WIDER_SELFIE_VIEW
import dev.flak.ai.domain.character.conciseAppearance
import dev.flak.ai.domain.character.holdsSomething
import dev.flak.ai.domain.character.isMirrorShot
import dev.flak.ai.domain.character.oneFreeHand
import dev.flak.ai.domain.character.personWithoutName
import dev.flak.ai.domain.character.seenFromBehind
import dev.flak.ai.domain.character.visualSceneSummary
import dev.flak.ai.domain.character.wholePhrase
import dev.flak.ai.domain.character.withSavedAge
import dev.flak.ai.domain.character.withoutFaceReferenceTraits
import dev.flak.ai.domain.character.withoutHeldPhone
import dev.flak.ai.domain.character.withoutThePhone
import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.domain.visual.FidelityMode
import dev.flak.ai.domain.visual.GeneratorEnglish
import dev.flak.ai.domain.visual.PhysicalSceneInput
import dev.flak.ai.domain.visual.PhysicalWorldConsistency
import dev.flak.ai.domain.visual.RequestedStyle
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation

/**
 * Renders a [PhotoShotSpec] into 5 orthogonal sections (Identity & References, Shot & Framing,
 * Camera & Cast, Realism & Physics, and Constraints) while ensuring non-overlapping skin/style cues.
 */
object PhotoPromptAssembler {
    internal const val DEFAULT_CANDID_EXPRESSION_FALLBACK =
        "candid unposed expression for this moment, natural gaze and relaxed mouth"

    // Legacy profiles may repeat a rendered colour grade in the scene even when a face photo
    // supplies the complexion. Limit cleanup to synthetic skin modifiers, never the lighting field.
    private val complexionRequest = Regex("""(?iu)(skin tone|complexion|fair[- ]warm|smooth skin|skin smoothing|beauty filter|шкір|засмаг|загар|кож[аиу]|ретуш)""")
    private val complexionGrade = Regex("""(?i)\b(?:(?:uniform|natural|smooth|perfectly|flawless|airbrushed|evenly toned|fair[- ]warm)\s+)+(?=skin\b)""")
    private val warmGrade = Regex("""(?i)\bfair-warm\s+(?=cheeks?|forehead|arms?|hands?|shoulders?|legs?|neck|face|thighs?|belly)""")

    private fun preferReferenceTone(input: PhotoShotSpec): PhotoShotSpec {
        if (PhotoExperiment.variant == PhotoExperiment.Variant.ORIGINAL ||
            input.request.type == "ENVIRONMENT" || input.referenceLabels.none { it == "IDENTITY_PRIMARY_FACE" || it == "IDENTITY_FACE" } ||
            complexionRequest.containsMatchIn(input.currentRequest)) return input
        fun clean(text: String) = warmGrade.replace(complexionGrade.replace(text) { match ->
            if (match.value.equals("natural ", true)) match.value else ""
        }, "")
        val scene = input.scene
        return input.copy(
            // Labelled layouts can fall back to these fields when the planner omitted appearance.
            identity = input.identity.copy(defaultAppearance = clean(input.identity.defaultAppearance),
                visualCanon = clean(input.identity.visualCanon), skin = clean(input.identity.skin)),
            scene = scene.copy(action = clean(scene.action), posture = clean(scene.posture), physical = clean(scene.physical)),
            cast = input.cast?.let { it.copy(appearance = clean(it.appearance), person = clean(it.person)) },
        )
    }

    private val faceCrop = Regex("""(?iu)(?<![\p{L}])(?:обличчя\s+(?:крупним планом|з\s*близька)|крупний план обличчя|селфі\s+(?:з\s*близька|крупним планом)|з\s*близька\s+селфі|face close[- ]?up|close[- ]?up selfie)(?![\p{L}])""")
    private val selfieWord = Regex("""(?iu)(?<![\p{L}])(?:селфі|селфи|selfie)(?![\p{L}])""")
    private val selfieAbove = Regex("""(?iu)(?<![\p{L}])(?:згори|зверху|сверху|from above|high angle)(?![\p{L}])""")
    private val selfieBelow = Regex("""(?iu)(?<![\p{L}])(?:знизу|снизу|from below|low angle)(?![\p{L}])""")
    private const val SELFIE_PERSPECTIVE = "close arm's-length front-camera perspective, camera held outside the frame"
    private const val SELFIE_PERSPECTIVE_LABELLED = "close arm's-length front-camera selfie, camera and gripping hand completely outside the frame, natural handheld perspective"
    private val negativeCrop = Regex("""(?iu)(?<![\p{L}])(?:не|без|no|not|avoid|without)\s+(?:(?:хочу|треба|роби|так|дуже)\s+)?(?:селфі|обличчя|крупн\p{L}*|з\s*близька|close|face|head|shoulders)(?![\p{L}])""")

    fun render(briefSpec: PhotoShotSpec): String {
        // A face-down pose seen from behind keeps her head within a real neck's reach (NeckReach, the owner 2026-12-17).
        val spec = preferReferenceTone(NeckReach.apply(briefSpec))
        val environment = spec.request.type == "ENVIRONMENT"
        val mirror = spec.request.type == "MIRROR" || isMirrorShot(spec.cast?.composition.orEmpty())
        val frontCamera = spec.request.capture == PhotoCapture.SELFIE && !mirror
        val phoneOutOfFrame = (spec.request.capture == PhotoCapture.SELFIE || spec.request.capture == PhotoCapture.PHOTO_OF_CHARACTER) && !mirror

        fun shown(value: String): String = when {
            frontCamera -> withoutThePhone(value)
            phoneOutOfFrame -> withoutHeldPhone(value)
            else -> value
        }

        val rearShot = !environment && seenFromBehind(spec.cast?.composition.orEmpty(), spec.scene.posture, spec.change)
        val rawAction = shown(spec.scene.action)
        val rawPosture = shown(spec.scene.posture)
        val phoneAsked = Regex("(?iu)\\b(телефон|смартфон|phone|smartphone)\\b").containsMatchIn(spec.currentRequest)
        val rawHeld = if (holdsSomething(spec.scene.heldObjects)) {
            if (phoneOutOfFrame && !phoneAsked) withoutThePhone(spec.scene.heldObjects)
            else shown(spec.scene.heldObjects)
        } else ""
        val rawPhysical = shown(spec.scene.physical)
        val freeHandFiltered = if (frontCamera) oneFreeHand(listOf(rawAction, rawPosture, rawHeld, rawPhysical)) else listOf(rawAction, rawPosture, rawHeld, rawPhysical)

        val anatomyNormalized = AnatomyConsistency.normalize(
            AnatomyConsistency.SceneAnatomyInput(
                capture = spec.request.capture,
                mirror = mirror,
                requested = shown(spec.change),
                composition = shown(spec.cast?.composition.orEmpty()),
                action = freeHandFiltered[0],
                posture = freeHandFiltered[1],
                heldObjects = freeHandFiltered[2],
            )
        )
        val physicalNormalized = PhysicalWorldConsistency.normalize(
            PhysicalSceneInput(
                capture = spec.request.capture,
                mirror = mirror,
                place = shown(spec.scene.location),
                requested = anatomyNormalized.requested,
                composition = anatomyNormalized.composition,
                action = anatomyNormalized.action,
                posture = anatomyNormalized.posture,
                heldObjects = anatomyNormalized.heldObjects,
                nearbyObjects = shown(spec.scene.nearbyObjects),
            )
        )
        val sceneShown = if (environment) spec.scene else spec.scene.copy(
            action = physicalNormalized.action,
            posture = physicalNormalized.posture,
            heldObjects = physicalNormalized.heldObjects,
            nearbyObjects = physicalNormalized.nearbyObjects,
            physical = freeHandFiltered[3],
        )
        val requestsLowerGarment = WIDER_LOWER_GARMENT_ASK.containsMatchIn("${spec.currentRequest} ${spec.change}")
        val widerSelfie = frontCamera && (
            spec.request.type in setOf("FULL_BODY", "OUTFIT") ||
                requestsLowerGarment ||
                WIDER_SELFIE_REQUEST.containsMatchIn("${spec.currentRequest} ${spec.change} ${spec.framing}") ||
                WIDER_SELFIE_COMPOSITION.containsMatchIn(spec.cast?.composition.orEmpty())
            )
        val hasPortraitBriefContent = spec.cast != null && (
            spec.cast.person.isNotBlank() || spec.cast.appearance.isNotBlank() ||
                spec.scene.action.isNotBlank() || spec.scene.clothing.isNotBlank() || spec.scene.posture.isNotBlank()
            )
        val explicitIntimateAsk = BodyFrame.isExplicitIntimateRequest(spec.currentRequest, spec.change, sceneShown.action, sceneShown.posture) ||
            BodyFrame.undressed(sceneShown.clothing, spec.currentRequest, spec.change)
        val directSelfie = frontCamera && !environment && !rearShot && !widerSelfie && !explicitIntimateAsk &&
            spec.cast?.faceInFrame != false && spec.cast?.others.isNullOrBlank() &&
            selfieWord.containsMatchIn(spec.currentRequest) && PhotoExperiment.variant != PhotoExperiment.Variant.ORIGINAL
        val angle = when {
            !directSelfie || Regex("""(?iu)(?<![\p{L}])(?:не|not)\s+(?:згори|зверху|знизу|from)(?![\p{L}])""").containsMatchIn(spec.currentRequest) -> ""
            selfieAbove.containsMatchIn(spec.currentRequest) -> "slightly from above"
            selfieBelow.containsMatchIn(spec.currentRequest) -> "slightly from below"
            else -> ""
        }
        val closeRequested = !negativeCrop.containsMatchIn(spec.currentRequest) &&
            (faceCrop.containsMatchIn(spec.currentRequest) || BodyFrame.isFaceCloseUp(spec.currentRequest))
        val effectiveComposition = physicalNormalized.composition.ifBlank {
            when {
                directSelfie && closeRequested -> "close-up of the face and neck, hairline to collarbones, front-camera selfie close at arm's length"
                directSelfie && (spec.compact || angle.isNotBlank()) -> "close arm's-length front-camera selfie, face and upper shoulders close to the lens"
                frontCamera && !widerSelfie && !rearShot && spec.cast != null ->
                    "front-camera selfie close in front of her at her eye level, chest-up framing with her face and shoulders clearly in view"
                !frontCamera && !mirror && !rearShot && !environment && spec.request.type == "PORTRAIT" && hasPortraitBriefContent &&
                    !explicitIntimateAsk && !requestsLowerGarment &&
                    !WIDER_SELFIE_REQUEST.containsMatchIn("${spec.currentRequest} ${spec.change} ${spec.framing}") ->
                    "close-to-medium eye-level portrait a step away from her, chest-up to waist-up framing with her face and expression large and clear in the frame"
                requestsLowerGarment && !mirror && !environment ->
                    "three-quarter framing showing her full requested outfit clearly"
                else -> ""
            }
        }
        val crop = if (directSelfie && closeRequested && !BodyFrame.isFaceCloseUp(effectiveComposition) &&
            physicalNormalized.composition.isNotBlank()) {
            "close-up of the face, " + effectiveComposition.replace(Regex("""(?i)\b(?:chest|waist)[- ]up(?: framing)?\b"""), "tight crop")
        } else effectiveComposition
        val selfieComposition = if (angle.isBlank()) crop else {
            val base = crop.replace(Regex("""(?i)\b(?:(?:at (?:her )?)?eye[- ]level|(?:slightly )?from (?:above|below))\b"""), angle)
            if (base.contains(angle, true)) base else "$base, $angle"
        }
        val tightUpper = !environment && !requestsLowerGarment && isTightUpperFrame(
            composition = selfieComposition,
            capture = spec.request.capture,
            widerSelfie = widerSelfie,
            rearShot = rearShot,
            type = spec.request.type,
        )
        val projectedScene = if (!tightUpper) sceneShown else sceneShown.copy(
            clothing = upperFrameClothing(sceneShown.clothing),
            posture = upperFrameLowerPose(sceneShown.posture),
            physical = upperFrameLowerPose(sceneShown.physical),
        )
        val projectedDelta = if (!tightUpper) anatomyNormalized.requested else upperFrameClothing(anatomyNormalized.requested)
        val activeArmPose = frontCamera && ACTIVE_ARM_POSE.containsMatchIn(
            Regex("(?iu)\\b(?:arm'?s'?[- ]length|phone\\s+in\\s+(?:one\\s+)?hand|holding\\s+(?:the\\s+|a\\s+)?phone)\\b")
                .replace("${projectedScene.action} ${projectedScene.posture} ${projectedScene.held} ${shown(spec.change)} ${spec.cast?.composition.orEmpty()}", "")
        )

        val intimateFrame = !environment &&
            !CharacterImagePromptCompiler.isFaceCloseUp(effectiveComposition) &&
            CharacterImagePromptCompiler.isIntimateFrame(
                projectedScene.clothing,
                projectedScene.action,
                projectedScene.posture,
                spec.currentRequest,
                spec.change,
                effectiveComposition,
            )

        // T2 (2026-12-03): Seedream reads a short caption best — the 4-slot caption and one reference line (25–40 words), nothing
        // negative; every other generator keeps the labelled layout below.
        // An edit keeps the labelled layout: its reference legend and the user's words say what changes on which image.
        val edit = spec.referenceLabels.any { it == "PREVIOUS_SHOT_TO_EDIT" } || spec.sourceGuide.isNotBlank()
        val styleRefs = spec.referenceLabels.indices.filter { spec.referenceLabels[it] == "CHARACTER_REFERENCE:STYLE" }
        val compactRefs = spec.referenceLabels.all { it.startsWith("IDENTITY_") || it == "NEW_PHOTO_CANVAS" || it == "CHARACTER_REFERENCE:STYLE" }
        if (spec.compact && phoneLook(spec) && !edit && compactRefs) {
            val face = spec.referenceLabels.indexOf("IDENTITY_PRIMARY_FACE").takeIf { it >= 0 }
                ?: spec.referenceLabels.indexOf("IDENTITY_FACE")
            val bound = !environment && face >= 0 && spec.cast?.faceInFrame != false
            val cleanedDelta = cleanVisualDelta(projectedDelta)
            val out = buildString {
                // The user, 2026-12-03: «на фото зовсім інша дівчина, а не з референсу» — the face reference is said first and its words
                // win; her face, eyes and hair colour from the saved look never compete with it.
                if (bound) {
                    val binding = if (face == 0) REFERENCE_BINDING
                    else "The same person as in reference image ${face + 1}: their face, features, hair colour, proportions and skin tone; fresh unposed expression, natural gaze, mouth and light belong to this moment."
                    append(binding).append(' ')
                    val extra = spec.referenceLabels.indices.filter { it != face && spec.referenceLabels[it] == "IDENTITY_FACE" }
                    if (!rearShot && extra.isNotEmpty()) append("Other views in images ${extra.joinToString { (it + 1).toString() }} belong to this same person. Preserve facial geometry and distinctive features from image ${face + 1}. ")
                } else if (!environment && face >= 0 && spec.cast?.faceInFrame == false) {
                    val bodyBinding = when {
                        rearShot && face == 0 -> REFERENCE_BINDING_BODY_ONLY
                        rearShot -> "The same person as in reference image ${face + 1}: their hair colour, skin tone and natural build; seen from behind with their face turned away."
                        face == 0 -> "The same person as in the reference photo: matching their skin tone, hair colour and natural build; their face is outside this crop."
                        else -> "The same person as in reference image ${face + 1}: matching their skin tone, hair colour and natural build; their face is outside this crop."
                    }
                    append(bodyBinding).append(' ')
                }
                if (!environment && styleRefs.isNotEmpty()) {
                    append("Use reference ${styleRefs.joinToString { (it + 1).toString() }} for colour response, contrast and texture only. Keep the current subject, scene and light. ")
                }
                val portrait = !environment && !mirror && !rearShot && !explicitIntimateAsk && !intimateFrame &&
                    !widerSelfie && !requestsLowerGarment && spec.cast?.faceInFrame != false &&
                    spec.request.type in setOf("SELFIE", "PORTRAIT") && PhotoExperiment.variant != PhotoExperiment.Variant.ORIGINAL
                val composition = physicalNormalized.composition
                val closeFace = portrait && (BodyFrame.isFaceCloseUp(selfieComposition) ||
                    (composition.isBlank() && !WIDER_SELFIE_REQUEST.containsMatchIn(spec.currentRequest) && closeRequested))
                appendSeedreamCaption(spec, environment, mirror, frontCamera, rearShot, projectedScene, bound, closeFace)
                if (!environment) {
                    // What this frame was asked to show reaches Seedream whole: the framing and the requested change (SceneRestoreTest).
                    // A selfie seen from behind is shot on a self-timer: the brief's «front-camera selfie from behind» says it in those words.
                    val notFrontCamera = !frontCamera || rearShot || spec.cast?.takenBy == "SELF" && spec.request.capture != PhotoCapture.SELFIE
                    val rawFraming = if (directSelfie) selfieComposition else physicalNormalized.composition.ifBlank {
                        when {
                            closeFace -> "close-up of the face, filling the frame from hairline to chin"
                            requestsLowerGarment || rearShot -> effectiveComposition
                            else -> ""
                        }
                    }
                    val explicitFraming = rawFraming.let { if (notFrontCamera) it.replace(Regex("(?iu)front[- ]camera\\s+selfie"), "photo on a self-timer") else it }.trim()
                    if (explicitFraming.isNotBlank()) append("Framing: ").append(cap(explicitFraming, 45)).append(".\n")
                    if (directSelfie) append(SELFIE_PERSPECTIVE).append(".\n")
                    if (!spec.freshScene && cleanedDelta.isNotBlank()) {
                        append("Asked for: ").append(cap(cleanedDelta, 35)).append(".\n")
                    }
                    // «зроби інакше» / "do it differently": the same moment, a new frame — said positively, so it is never the same shot.
                    if (!spec.freshScene && !spec.moved && spec.shotRelation == ShotRelation.ANOTHER_FRAME && explicitFraming.isBlank())
                        append("A new frame of the same moment: another camera angle, a different pose and framing.\n")
                    // Its own line: recentPhotoExpressions reads it back so the next photo gets another face (PhotoExpressionTest).
                    if (spec.cast?.faceInFrame != false) cap(spec.expression, 20).takeIf { it.isNotBlank() }?.let { append("Expression: ").append(it).append(".\n") }
                    // No face reference yet (her first photo): her look, so the first frame already is her.
                    if (face < 0) spec.cast?.appearance?.takeIf { it.isNotBlank() }?.let { append("Her look: ").append(cap(it, 14)).append('.') }
                }
            }.trim()
            return GeneratorEnglish.names(out, spec.name)
        }
        val out = buildString {
            appendIdentitySection(spec, environment, rearShot)
            appendShotAndFramingSection(
                spec = spec,
                environment = environment,
                shownRawScene = shown(spec.request.scene),
                rawAction = rawAction,
                sceneShown = projectedScene,
                requestedDelta = projectedDelta,
                effectiveComposition = selfieComposition,
            )
            appendCameraAndCastSection(
                spec = spec,
                environment = environment,
                mirror = mirror,
                frontCamera = frontCamera,
                widerSelfie = widerSelfie,
                activeArmPose = activeArmPose,
                directSelfie = directSelfie,
                selfieAngle = angle,
                rearShot = rearShot,
                intimateFrame = intimateFrame,
                sceneShown = projectedScene,
            )
            appendRealismAndPhysicsSection(
                spec = spec,
                environment = environment,
                intimateFrame = intimateFrame,
            )
            appendConstraintsSection(spec)
        }.trim()

        return GeneratorEnglish.names(out, spec.name)
    }

    /** The phone look: the character's everyday photos (natural on, no style the user named, no CUSTOM preset). */
    internal fun phoneLook(spec: PhotoShotSpec): Boolean =
        spec.natural && spec.presetStyle == null && RequestedStyle.words(spec.style) == null && spec.style !in setOf("CINEMATIC", "EDITORIAL")

    private val HANGING_WORD = Regex(
        "(?iu)\\s+(the|a|an|of|and|with|to|in|on|at|her|his|their|its|from|by|is|are|was|were|coming|falling|illuminating|lighting|showing|casting|streaming|filtering|spilling|resting|leaning|sitting|standing|lying|wearing|holding|splayed|few|under|for|other|another|soft|slight|slightly|very|just|more|most|some|several|small|large|dark|warm|light|real|natural|one|two|both|each|this|that|these|those|still|already|nearly|almost|about|around|toward|towards|into|onto|over|between|through|across|along|behind|beside|against|such|likely|while|as|when|where|which|who|but|or)$"
    )
    private val UNDRESSED = Regex("(?iu)^(none|nothing|bare)\\b|\\b(naked|" + dev.flak.ai.domain.character.NUDE_WORD + "|undressed|topless|no\\s+clothes|nothing\\s+on)\\b")
    private val BRIEF_META_NOTE = Regex(
        "(?iu)\\b(?:user\\s+requests?(?:\\s+a\\s+(?:general|new)\\s+photo)?|in\\s+the\\s+process\\s+of\\s+being\\s+changed\\s+into|likely\\s+in\\s+motion|as\\s+requested)\\b[,;:\\s-]*"
    )

    internal fun cleanBriefText(raw: String): String =
        raw.replace(BRIEF_META_NOTE, " ")
            .replace(Regex("\\s*,\\s*,+"), ",")
            .replace(Regex("\\s{2,}"), " ")
            .trim(' ', ',', ';')

    internal fun cleanVisualDelta(raw: String): String {
        val cleaned = cleanBriefText(raw)
        if (cleaned.isBlank()) return ""
        if (Regex("(?iu)^(?:same|new|another|general)?\\s*(?:photo|frame|picture|shot|moment)\\.?$").matches(cleaned)) return ""
        return cleaned
    }

    /** [text] in at most [words] words, whole when it fits; prefers ending on a comma clause cleanly and never ends on a hanging word. */
    internal fun cap(text: String, words: Int): String {
        val all = text.replace(';', ',').trim().trimEnd('.', ',', ' ').split(Regex("\\s+")).filter { it.isNotBlank() }
        if (all.size <= words) return all.joinToString(" ")
        val taken = all.take(words)
        val lastComma = taken.indexOfLast { it.endsWith(",") && it.length > 1 }
        var cut = if (lastComma >= (words * 3) / 5) {
            taken.take(lastComma + 1).joinToString(" ").trimEnd(',', ' ')
        } else {
            taken.joinToString(" ").trimEnd(',', ' ')
        }
        // «parked cars and wet» — a cut inside an «and» pair keeps only its first part. PHO-11 (audit 9.5.0): only when the pair starts
        // late in the limit; «standing at the stove and stirring a pot of borscht with a wooden spoon while …» was cut to «standing at
        // the stove», her action gone.
        Regex("(?iu)\\s+and\\s+[^,]*$").find(cut)?.let { m ->
            if (m.range.first > 0 && cut.substring(0, m.range.first).split(Regex("\\s+")).size >= (words * 3) / 5) cut = cut.substring(0, m.range.first)
        }
        while (HANGING_WORD.containsMatchIn(cut)) cut = cut.replace(HANGING_WORD, "").trimEnd(',', ' ')
        return cut
    }

    /**
     * T2 (2026-12-03): Seedream's caption in four slots — [Shot + Subject: who, what she does, what she wears, her face],
     * [Light + Context/Background], [Skin & Hair], [Camera look]. What is hers and what was asked goes whole; only the background is
     * kept short. Nothing negative: the generator draws the words it reads.
     */
    /** Seedream's first words when the face reference travels: the reference decides who they are. */
    internal const val REFERENCE_BINDING = "The same person as in the reference photo: their face, features, hair colour, proportions and skin tone; fresh unposed expression, natural gaze, mouth and light belong to this moment."

    /** Seedream's reference binding for rear shots where the face is turned away so Image 1 is never orphaned. */
    internal const val REFERENCE_BINDING_BODY_ONLY =
        "The same person as in the reference photo: their hair colour, skin tone and natural build; seen from behind with their face turned away."

    /** Natural unretouched Seedream skin text: real fine pores and organic tone variation without beauty-retouch gloss or oily sheen. */
    internal const val SEEDREAM_SKIN = "natural unretouched freckle-free skin, fine natural pores, slight natural tone variation, subtle peach fuzz, individual eyebrow and hair strands, " +
        "natural skin tone across face, neck, and body, natural human anatomy and proportions"

    /** [SEEDREAM_SKIN] for a character whose saved look has freckles (PHO-03, RR-02). */
    internal const val SEEDREAM_SKIN_FRECKLED = "natural unretouched skin with her natural freckles, fine natural pores, slight natural tone variation, subtle peach fuzz, individual eyebrow and hair strands, " +
        "natural skin tone across face, neck, and body, natural human anatomy and proportions"

    /** Alternate unretouched skin standard kept for [PhotoExperiment.Variant.CORE] A/B evaluation only. */
    internal const val CORE_SKIN = "authentic unretouched skin true to the person's age, real fine pores, faint tonal variation, a slight natural sheen on nose and cheeks, " +
        "subtle under-eye creases, subtle peach fuzz, individual eyebrow and hair strands, natural human anatomy and proportions"

    /** [CORE_SKIN] for a character whose saved look has freckles. */
    internal const val CORE_SKIN_FRECKLED = "authentic unretouched skin true to the person's age with the person's own natural freckles, real fine pores, faint tonal variation, " +
        "a slight natural sheen on nose and cheeks, subtle under-eye creases, subtle peach fuzz, individual eyebrow and hair strands, natural human anatomy and proportions"

    /** December 12 blind-vote baseline kept for [PhotoExperiment.Variant.ORIGINAL] A/B evaluation. */
    internal const val ORIGINAL_SKIN = "clean healthy freckle-free skin, fine natural pores, subtle peach fuzz, individual eyebrow and hair strands, " +
        "even skin tone across face, neck, and body, natural human anatomy and proportions"

    /** [ORIGINAL_SKIN] for a character whose saved look has freckles. */
    internal const val ORIGINAL_SKIN_FRECKLED = "clean healthy skin with her natural freckles, fine natural pores, subtle peach fuzz, individual eyebrow and hair strands, " +
        "even skin tone across face, neck, and body, natural human anatomy and proportions"

    /** A phone's honest light and optics: one light over the subject and the room, the background sharp, real sensor noise and grain. */
    internal const val SEEDREAM_CAMERA = "only the scene's own existing light with uneven real shadows, casual off-center handheld framing, " +
        "26mm smartphone wide lens, everyday background in focus, honest auto-exposure, phone sensor noise, subtle iPhone JPEG grain"

    /** Close-up phone portrait optics: natural close-focus on the eyes without studio bokeh or duplicate hair tokens. */
    internal const val FACE_CAMERA = "only the scene's own existing light with uneven real shadows, casual handheld framing, " +
        "26mm smartphone wide lens, natural close-focus on the eyes, honest auto-exposure, phone sensor noise, subtle iPhone JPEG grain"

    internal const val ORIGINAL_CAMERA = "only the scene's own existing light with uneven real shadows, casual framing, " +
        "26mm smartphone wide lens, everyday background in focus, honest auto-exposure, phone sensor noise, subtle iPhone JPEG grain"

    private val HAIR_COLOUR = Regex("(?iu)\\b(?:(?:dark|light|ash|golden|honey|platinum|strawberry|dirty|deep|jet)[- ]?)?(?:blonde?|brunette|brown|black|red|auburn|ginger|chestnut|copper|grey|gray|silver|fair)(?:-haired)?\\b\\s*")
    private val WITH_TRAITS = Regex("(?iu)\\s+with\\s+.*$")
    private val INDOOR_OR_ENCLOSED_PLACE = Regex("(?iu)\\b(room|kitchen|bedroom|bathroom|hallway|apartment|flat|house|home|car|cafe|restaurant|bar|office|gym|studio|shower|bath|tub|bed|park|street|courtyard|garden|balcony|hall|lobby|elevator|shop|store)\\b")

    private val CALENDAR_DATE = Regex("""(?iu)\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b|\b(?:mon|tue(?:s)?|wed|thu(?:rs)?|fri|sat|sun)[.,]|\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep(?:t)?|oct|nov|dec)[a-z]*\b|\b20\d{2}\b""")

    private fun StringBuilder.appendSeedreamCaption(spec: PhotoShotSpec, environment: Boolean, mirror: Boolean, frontCamera: Boolean, rearShot: Boolean, scene: VisualScene,
        bound: Boolean = false, closeFace: Boolean = false) {
        // «a grey fabric sofa in her living room» is a thing in a room: «on/at …», never «in a sofa»; «a living room» is «in a living room».
        val place = cap(scene.location, 14).let {
            val head = it.split(Regex("(?iu),|\\s+(?:in|at|on|by|with|near)\\s+"), limit = 2).first()
            when {
                it.isBlank() || PLACE_PREPOSITION.containsMatchIn(it) -> it
                INDOOR_OR_ENCLOSED_PLACE.containsMatchIn(head) -> "in $it"
                Regex("(?iu)^(a|an|the)\\s").containsMatchIn(it) -> "at $it"
                else -> "in $it"
            }
        }
        val light = cap(scene.lighting, 12)
        val time = if (CALENDAR_DATE.containsMatchIn(scene.time)) "" else cap(scene.time, 4).takeIf {
            it.isNotBlank() && !it.equals("not applicable", ignoreCase = true) &&
                !it.equals("none", ignoreCase = true) && !light.contains(it, ignoreCase = true)
        }.orEmpty()
        val around = cap(scene.nearbyObjects, 10).takeUnless { it.equals("none", ignoreCase = true) }.orEmpty()
        val background = listOf(place, time, light, around).filter { it.isNotBlank() }.joinToString(", ")
        if (environment) {
            append("Candid iPhone photo")
            spec.request.scene.takeIf { it.isNotBlank() }?.let { append(" of ").append(cap(it, 14)) }
            if (background.isNotBlank()) append(", ").append(background)
            append("; unedited iPhone main-camera photo, the place's own light.\n")
            return
        }
        val selfTimer = !mirror && (rearShot && spec.request.capture == PhotoCapture.SELFIE ||
            spec.cast?.takenBy == "SELF" && spec.request.capture != PhotoCapture.SELFIE)
        val shot = when {
            mirror -> "Candid iPhone mirror selfie"
            rearShot && selfTimer -> "Candid iPhone rear-view photo on a self-timer"
            rearShot -> "Candid iPhone rear-view photo"
            selfTimer -> "Candid iPhone photo on a self-timer"
            frontCamera -> "Candid iPhone front-camera selfie"
            else -> "Candid iPhone photo"
        }
        val person = (spec.cast?.person?.let { personWithoutName(it, spec.name) }.orEmpty().let { withSavedAge(it, spec.age) }).trim().trimEnd('.')
        val subject = buildList {
            // With her face reference, «a young woman with long dark hair» keeps only who she is; the reference shows her.
            val who = if (bound) person.replace(WITH_TRAITS, "").replace(HAIR_COLOUR, "").trim().trimEnd(',') else person
            if (who.isNotBlank()) add(cap(who, 6))
            val action = cap(cleanBriefText(scene.action), 16)
            val poseFiller = Regex("(?iu)\\b(?:(?:natural|relaxed)\\s+)+(?:posture|stance)\\b")
            fun dropPoseFiller(text: String): String = text.split(Regex("\\s*,\\s*"))
                .map { it.trim() }
                .filterNot { it.isBlank() || poseFiller.matches(it) }
                .joinToString(", ")
            val leadVerb = Regex("(?iu)^(standing|sitting|lying)\\b")
            val rawPosture = dropPoseFiller(
                cleanBriefText(scene.posture)
                    .replace(Regex("(?iu)\\s+(?:with|holding)\\s+none\\b.*$"), "")
                    .trim()
            )
            val actionLead = leadVerb.find(action)?.value?.lowercase()
            val dedupedPosture = if (actionLead != null && leadVerb.find(rawPosture)?.value?.lowercase() == actionLead) {
                rawPosture.replace(Regex("(?iu)^$actionLead\\s*,\\s*"), "").trim()
            } else rawPosture
            val posture = cap(dedupedPosture, 30)
            val alreadyRearInPose = Regex("(?iu)\\b(?:seen from behind|from behind|back to the camera|back turned)\\b")
                .containsMatchIn("$action $posture")
            if (rearShot && !alreadyRearInPose) add("seen from behind")
            if (action.isNotBlank()) add(action)
            posture
                .takeIf { it.isNotBlank() && !action.contains(it, ignoreCase = true) }
                ?.let { add(it) }
            cap(scene.held, 6)
                .replace(Regex("(?iu)^(?:holding|held)\\s+"), "")
                .trim()
                .takeIf {
                    it.isNotBlank() &&
                        !Regex("(?iu)^(none|nothing|n/a|not applicable|empty)$").containsMatchIn(it) &&
                        !Regex("(?iu)^(up|in|out|at|near|to|toward|towards|front|above|below|by)\\b").containsMatchIn(it) &&
                        none { a -> a.contains(it, ignoreCase = true) }
                }
                ?.let { add("holding $it") }
            cap(dropPoseFiller(scene.physical), 10)
                .takeIf { it.isNotBlank() && !Regex("(?iu)\\b(skin\\s+texture|skin\\s+tone|visible\\s+pores|freckle)").containsMatchIn(it) }
                ?.let { add(it) }
            cap(cleanBriefText(scene.clothing), 30).takeIf { it.isNotBlank() }?.let {
                if (UNDRESSED.containsMatchIn(it)) add(it)
                else add("wearing $it, lived-in fabric with natural folds at bends")
            }
            if (spec.cast?.faceInFrame != false) {
                val liveExpr = cap(cleanBriefText(spec.expression), 12)
                val negative = Regex("(?i)\\b(no|not|never|without|avoid|don't)\\b")
                if (liveExpr.isNotBlank() && !negative.containsMatchIn(liveExpr) &&
                    none { a -> a.contains(liveExpr, ignoreCase = true) }
                ) {
                    add(liveExpr)
                }
            }
        }
        append(shot).append(" of ").append(spec.name.trim().ifBlank { "the character" })
        if (subject.isNotEmpty()) append(", ").append(subject.joinToString(", "))
        // PHO-06 (audit 9.5.0): someone the user asked to be in the frame is named in Seedream's caption too; only the labelled layout said
        // them, and «Сфоткай нас разом з подругою» came as a wide frame of her alone.
        val others = spec.cast?.others?.trim().orEmpty()
        if (others.isNotBlank()) append(", together with ").append(cap(others, 14))
        // Live check 2026-12-03: a mirror selfie with her reference came as two of her side by side; one person and her reflection.
        if (mirror) append(if (others.isBlank()) ", phone in hand, she is alone, only her own reflection in the mirror" else ", phone in hand")
        append("; ").append(background.ifBlank { "the place's own light" })
        val hair = cap(scene.hair, 10).let { if (bound) it.replace(HAIR_COLOUR, "").replace(Regex("\\s+"), " ").trim().trimStart(',', ' ') else it }
        append("; ").append(hair.takeIf { Regex("(?iu)\\b(hair|bun|ponytail|braid|strands|curls|clip)\\b").containsMatchIn(it) } ?: "loose flyaway hair strands")
        // The user, 2026-12-03: clean healthy skin; a character whose saved look has freckles or another tone keeps them.
        // Her tone comes from the reference (or her look); freckles only when her saved look has them.
        val freckles = CharacterImagePromptCompiler.hasFreckles(spec.identity, spec.cast?.appearance.orEmpty())
        append(", ").append(when {
            PhotoExperiment.variant == PhotoExperiment.Variant.ORIGINAL -> if (freckles) ORIGINAL_SKIN_FRECKLED else ORIGINAL_SKIN
            PhotoExperiment.variant == PhotoExperiment.Variant.CORE -> if (freckles) CORE_SKIN_FRECKLED else CORE_SKIN
            freckles -> SEEDREAM_SKIN_FRECKLED
            else -> SEEDREAM_SKIN
        })
        append("; ").append(if (frontCamera && !selfTimer) "unedited iPhone front-camera shot at arm's length, phone just outside the frame" else "unedited iPhone main-camera photo")
        // A phone's optics keep the room in focus: a heavy DSLR-style blur made her look pasted in.
        append(", ").append(when {
            closeFace -> FACE_CAMERA
            PhotoExperiment.variant == PhotoExperiment.Variant.ORIGINAL -> ORIGINAL_CAMERA
            else -> SEEDREAM_CAMERA
        }).append(".\n")
    }

    private val PLACE_PREPOSITION = Regex("(?iu)^(in|at|on|by|inside|outside|indoors|outdoors|against|over|through|near|under|behind|beside|in front of)\\b")

    private fun StringBuilder.appendIdentitySection(
        spec: PhotoShotSpec,
        environment: Boolean,
        rearShot: Boolean,
    ) {
        if (environment) {
            if (spec.name.isNotBlank()) append("Photo taken by ").append(spec.name.trim()).append(".\n")
            return
        }
        val faceReference = spec.referenceLabels.any { it == "IDENTITY_PRIMARY_FACE" || it == "IDENTITY_FACE" } ||
            spec.referenceLabels.any { it.startsWith("USER_REFERENCE:") && it.substringAfter(':').contains("IDENTITY") }
        append("Subject: ").append(spec.name.trim().ifBlank { "the character" })
        (spec.cast?.person?.let { personWithoutName(it, spec.name) }.orEmpty().let { withSavedAge(it, spec.age) })
            .takeIf { it.isNotBlank() }?.let { append(", ").append(it.trim().trimEnd('.')) }

        val rawAppearance = spec.cast?.appearance?.takeIf { it.isNotBlank() } ?: conciseAppearance(spec.identity, if (faceReference) 300 else 900)
        val conciseAppearance = if (faceReference && spec.cast?.faceInFrame != false) {
            withoutFaceReferenceTraits(rawAppearance)
        } else {
            rawAppearance
        }

        if (rearShot && spec.cast?.faceInFrame == false) {
            append(" — seen from behind, facing away from the camera")
            if (conciseAppearance.isNotBlank()) append("; her body and proportions as Appearance says")
        } else if (spec.cast?.faceInFrame == false) {
            if (conciseAppearance.isNotBlank()) append(" — her body and proportions as Appearance says; framing, orientation and light are this photo's")
            else append(" — framing, orientation and light are this photo's")
        } else if (faceReference) {
            append(" — same person as the face references (face structure, eyes, skin tone, age)")
                .append(if (conciseAppearance.isNotBlank()) "; the rest of her as Appearance says" else "")
                .append("; fresh live expression, gaze, head angle and light")
        } else if (conciseAppearance.isNotBlank()) {
            append(" — the same person and face in every photo, as described below")
        }
        append(".\n")
        if (conciseAppearance.isNotBlank()) append("Appearance: ").append(conciseAppearance).append(".\n")
        if (spec.cast?.faceInFrame != false) {
            val shown = spec.expression.trim()
            val capped = if (shown.isNotBlank()) wholePhrase(shown, SCENE_VALUE_LIMIT).trimEnd('.', ' ') else ""
            if (capped.isNotBlank()) {
                append("Expression: ").append(capped)
                    .append(if (spec.expressionLocked) " (expression only; it does not change the outfit, place or light)" else "")
                    .append(".\n")
            } else if (faceReference) {
                append("Expression: ").append(DEFAULT_CANDID_EXPRESSION_FALLBACK).append(".\n")
            }
        }
    }

    private fun StringBuilder.appendShotAndFramingSection(
        spec: PhotoShotSpec,
        environment: Boolean,
        shownRawScene: String,
        rawAction: String,
        sceneShown: VisualScene,
        requestedDelta: String,
        effectiveComposition: String,
    ) {
        val briefSaysIt = (effectiveComposition.isNotBlank() && !environment) || requestedDelta.isNotBlank()
        val requestWords = spec.currentRequest.takeUnless { briefSaysIt && GeneratorEnglish.cyrillic(it) }.orEmpty()
        if (requestWords.isNotBlank()) {
            append("Current request: ").append(requestWords.trim()).append('\n')
        } else if (
            shownRawScene.isNotBlank() &&
            !shownRawScene.trim().equals(rawAction.trim(), ignoreCase = true) &&
            !shownRawScene.trim().equals(sceneShown.action.trim(), ignoreCase = true)
        ) {
            append("Current visual request: ").append(shownRawScene.trim()).append('\n')
        }

        if (spec.legend.isNotBlank()) {
            append(spec.legend.trim()).append('\n')
        } else if (spec.referenceLabels.isNotEmpty()) {
            append("References: ")
            append(
                spec.referenceLabels.mapIndexed { index, label ->
                    "${index + 1}=" + when {
                        label == "IDENTITY_BODY" -> "character body proportions"
                        label.startsWith("IDENTITY_") -> "character identity"
                        label == "PREVIOUS_SHOT_TO_EDIT" -> "primary edit base"
                        label.startsWith("PREVIOUS_SHOT") -> "previous scene only, not face or skin tone"
                        label.startsWith("USER_REFERENCE:") && !label.contains("SCENE") && !label.contains("LIGHTING") ->
                            "clothing/pose reference only (${label.substringAfter(':', "look").lowercase()} — copy ONLY the garment/pose, ignore its background, wall and lighting)"
                        else -> "requested visual reference (${label.substringAfter(':', "look").lowercase()})"
                    }
                }.joinToString(", ")
            ).append(".\n")
        }

        if (requestedDelta.isNotBlank()) append("Requested for this photo: ").append(requestedDelta.trim()).append('\n')
        effectiveComposition.takeIf { it.isNotBlank() && !environment }?.let {
            append("Composition: ").append(it.trim().take(400)).append(" (this framing comes first).\n")
        }
        if (!environment && spec.aspectRatio != null && CharacterImagePromptCompiler.orientationOf(spec.aspectRatio) == CharacterImagePromptCompiler.PhotoOrientation.LANDSCAPE) {
            append("Horizontal composition: wide landscape frame keeping the camera close enough to her that her face and foreground pose fill the shot naturally within the wider surroundings, never a distant small figure.\n")
        }

        val summary = visualSceneSummary(sceneShown)
        if (summary.isNotBlank()) {
            append(if (spec.freshScene || spec.moved) "Current scene: " else "Scene continuity: ")
                .append(summary).append(".\n")
        }

        if (!spec.freshScene && !spec.moved) {
            val outfitChanged = spec.wardrobeRelation == WardrobeRelation.CHANGE || spec.legend.contains("its clothing is outdated")
            when (spec.shotRelation) {
                ShotRelation.SAME_SHOT ->
                    if (outfitChanged) append("Repeat the previous photographic moment (same place, light and framing), using the Clothing and changes stated in this prompt.\n")
                    else append("Repeat the previous photographic moment: the same pose, outfit, place, light and framing as the previous photo in this chat; change only what the current request asks.\n")
                ShotRelation.ANOTHER_ANGLE ->
                    if (outfitChanged) append("The same moment as the previous photo, seen from another camera angle: keep the place and light, using the Clothing and pose stated in this prompt; the viewpoint and framing change.\n")
                    else append("The same moment as the previous photo, seen from another camera angle: keep the pose, outfit, place, light and objects; only the viewpoint and framing change.\n")
                ShotRelation.ANOTHER_FRAME ->
                    append(
                        if (spec.cast?.composition.isNullOrBlank()) "Same place, a new moment: pose, expression and framing may change.\n"
                        else "Same place, a new moment.\n"
                    )
                else -> append(
                    if (spec.requestSuppliesScene) "Same moment as the previous photo in this chat; the clothing, place and pose stated in the latest request override the previous photo's.\n"
                    else "Same moment and place as the previous photo in this chat; keep the outfit, hair, room and objects unless stated otherwise.\n"
                )
            }
        }
        if (!environment) {
            when (spec.wardrobeRelation) {
                WardrobeRelation.FLEXIBLE -> append("The outfit may differ from the previous photo.\n")
                WardrobeRelation.CHANGE -> append("The outfit differs from the previous photo, as asked.\n")
                else -> Unit
            }
        }
    }

    private fun StringBuilder.appendCameraAndCastSection(
        spec: PhotoShotSpec,
        environment: Boolean,
        mirror: Boolean,
        frontCamera: Boolean,
        widerSelfie: Boolean,
        activeArmPose: Boolean,
        directSelfie: Boolean,
        selfieAngle: String,
        rearShot: Boolean,
        intimateFrame: Boolean,
        sceneShown: VisualScene,
    ) {
        when (spec.request.capture) {
            PhotoCapture.SELFIE -> if (mirror) {
                append("Capture: MIRROR SELFIE — her phone's view of a mirror: her reflection, the phone in one hand held toward the mirror and showing in it, her other hand the only free one; the reflection matches her pose, the light and the room behind her; no separate photographer.\n")
            } else {
                append("Capture: SELFIE — ").append(selfieAngle.ifBlank { "eye-level" }).append(" front-camera selfie, ")
                    .append(when {
                        widerSelfie -> "framing matching the requested composition"
                        directSelfie && faceCrop.containsMatchIn(spec.currentRequest) -> "framing as requested"
                        else -> "chest-up framing"
                    })
                    .append(if (activeArmPose) ", no phone in the shot.\n" else "; relaxed shoulders, no phone in the shot.\n")
                if (directSelfie) append("Perspective: ").append(SELFIE_PERSPECTIVE_LABELLED).append(".\n")
            }
            PhotoCapture.CHARACTER_HOLDING_PHONE ->
                append("Capture: CHARACTER_HOLDING_PHONE — a separate camera shows the character holding a phone; not a selfie.\n")
            PhotoCapture.PHOTO_OF_CHARACTER ->
                if (spec.cast?.takenBy.isNullOrBlank()) append("Capture: PHOTO_OF_CHARACTER — taken from outside the scene; not a selfie, no phone unless requested.\n")
            PhotoCapture.ENVIRONMENT -> Unit
        }

        if (spec.cast != null && !environment) {
            val subject = spec.name.trim().ifBlank { "the character" }
            if (spec.cast.others.isBlank()) {
                val partialOtherLimb = PARTIAL_OTHER_LIMB.containsMatchIn(
                    "${sceneShown.action} ${sceneShown.posture} ${sceneShown.physical} ${spec.change}"
                )
                if (partialOtherLimb) {
                    append(subject).append(" is the sole subject in focus (only the partial limb where her hand rests may appear at the edge of the frame); one single continuous person for ")
                        .append(subject).append(", no second figure in the background and no detached limbs.\n")
                } else {
                    append("Only ").append(subject).append(" is in the photo. One single continuous person, no second figure in the background and no detached limbs.\n")
                }
            }
            else append("In the photo: ").append(subject).append(" (the action and pose above are hers) and ").append(spec.cast.others.trim().take(300)).append(".\n")
            when (spec.cast.takenBy) {
                "USER" -> append("Point of view: the user takes it, behind the camera.\n")
                "OTHER" -> append("Point of view: ").append(spec.cast.takenByWho.ifBlank { "someone else present" }).append(" takes it, behind the camera.\n")
                "UNSEEN" -> append("Point of view: an unseen photographer; nobody in the frame holds a camera.\n")
                "SELF" -> if (spec.request.capture != PhotoCapture.SELFIE) {
                    append("Point of view: ").append(subject)
                        .append(" takes it herself on a timer, the phone out of the picture (in a mirror shot only in the mirror).\n")
                }
            }
        }

        if (!environment && spec.request.capture != PhotoCapture.SELFIE && !CAMERA_ABOVE_OR_BELOW.containsMatchIn(spec.cast?.composition.orEmpty() + " " + spec.currentRequest)) {
            append("Camera height: her eye level or lower, never above her.\n")
        }

        val framingRepeatsCapture = spec.framing.lowercase().replace("phone photo", "").replace(",", "").trim() in setOf("", "selfie")
        val camera = listOfNotNull(
            spec.framing.trim().takeIf { it.isNotBlank() && !framingRepeatsCapture },
            (if (widerSelfie) WIDER_SELFIE_VIEW else SELFIE_VIEW).takeIf { frontCamera && selfieAngle.isBlank() },
        ).joinToString("; ")
        if (camera.isNotBlank()) append("Camera: ").append(camera).append(".\n")

        if (rearShot && !intimateFrame && sceneShown.clothing.isNotBlank() && !BodyFrame.isUnclothedClothing(sceneShown.clothing)) {
            append("Rear-view clothing orientation: show the back side of her outfit naturally as seen from behind (back straps, seams, rear pockets, back of the fabric), never front-side details on her back.\n")
        }
        if (!environment && spec.cast?.faceInFrame == false) append("Her face is not in this photo unless the composition shows it.\n")
    }

    private fun StringBuilder.appendRealismAndPhysicsSection(
        spec: PhotoShotSpec,
        environment: Boolean,
        intimateFrame: Boolean,
    ) {
        val styleLine = spec.presetStyle?.let { "$it." } ?: CharacterImagePromptCompiler.style(spec.style, spec.natural)
        append("Style: ").append(styleLine).append('\n')
        if (!environment) {
            val hasFreckles = CharacterImagePromptCompiler.hasFreckles(spec.identity, spec.cast?.appearance.orEmpty())
            val skinAndAnatomy = if (spec.presetStyle != null) {
                PhotoRealismProfile.bodyForPreset(
                    presetStyle = spec.presetStyle,
                    freckles = hasFreckles,
                    water = spec.cast?.runningWater == true,
                    intimate = intimateFrame,
                )
            } else {
                PhotoRealismProfile.body(
                    freckles = hasFreckles,
                    photographic = RequestedStyle.words(spec.style) == null,
                    water = spec.cast?.runningWater == true,
                    intimate = intimateFrame,
                )
            }
            append("Skin and anatomy: ").append(skinAndAnatomy).append('\n')
        }
    }

    private fun StringBuilder.appendConstraintsSection(spec: PhotoShotSpec) {
        if (spec.avoid.isNotEmpty()) append("Do not show: ").append(spec.avoid.take(8).joinToString(", ")).append(".\n")
        when (spec.fidelity) {
            FidelityMode.STRICT ->
                append("Follow this description and the reference images literally: keep the stated clothing, place, light, props and framing; add nothing that was not asked for.\n")
            FidelityMode.CREATIVE ->
                append("Details that are not stated may be interpreted freely.\n")
            else -> Unit
        }
        if (spec.sourceGuide.isNotBlank()) append(spec.sourceGuide.trim()).append('\n')
    }

    private val WIDER_OR_LOWER_FRAMING = Regex(
        "(?iu)\\b(stomach[- ]up|belly[- ]up|midriff|waist[- ]up|(?:three[- ]quarter|3/4)\\s+(?:shot|view|length|body|figure|framing)|full[- ]?(?:body|length)|hips|buttocks|bottom|thighs|knees|legs|feet|from\\s+behind|mirror\\s+selfie)\\b"
    )
    private val TIGHT_UPPER_FRAMING = Regex(
        "(?iu)\\b(chest[- ]up|shoulders[- ]up|head\\s+and\\s+shoulders|face\\s+and\\s+shoulders|close[- ]up\\s+(?:selfie|portrait))\\b"
    )
    private val PARTIAL_OTHER_LIMB = Regex(
        "(?iu)\\b(?:driver'?s|user'?s|partner'?s|his)\\s+(?:knee|thigh|leg|hand|arm|shoulder|lap)\\b"
    )
    private val LOWER_GARMENT = Regex(
        "(?iu)\\b(mini[- ]?skirts?|skirts?|tights|stockings|pantyhose|leggings|trousers|pants|jeans|shorts|bare\\s+legs?|bare\\s+thighs?|bare\\s+feet|ankle\\s+boots?|boots?|shoes?|sneakers?|heels?|sandals?|socks?|barefoot|underwear|panties)\\b"
    )
    private val WIDER_LOWER_GARMENT_ASK = Regex(
        "(?iu)(?<![\\p{L}])(трусик\\p{L}*|шорт\\p{L}*|джинс\\p{L}*|спідниц\\p{L}*|юбк\\p{L}*|стрінг\\p{L}*|легінс\\p{L}*|лосін\\p{L}*|білизн\\p{L}*|поп(?:а|у|и|і|ою|е)|попк(?:а|у|и|і|ою|ой)|попочк\\p{L}*|попц(?:і|ю)|сідниц\\p{L}*|зад(?:ок|ку|ка|ом|у|і|а)?|задн\\p{L}*|задниц\\p{L}*|panties|thong|shorts|jeans|skirt|underwear|lingerie|leggings|butt\\w*|bottom|rear|behind)(?![\\p{L}])"
    )
    private val UPPER_GARMENT = Regex(
        "(?iu)\\b(tops?|t-?shirts?|shirts?|blouses?|sweaters?|jumpers?|cardigans?|hoodies?|sweatshirts?|jackets?|coats?|blazers?|trench(?:\\s+coat)?|vests?|camisoles?|tank\\s+tops?|crop[- ]?tops?|turtlenecks?|bodices?|collars?|scarfs?|scarves|bras?|bralettes?|aprons?|robes?|dress(?:es)?|gowns?|nightgowns?|pajamas|lingerie|bodysuits?|swimsuits?|bikinis?|towels?|undressed|naked)\\b"
    )
    private val LOWER_POSE = Regex(
        "(?iu)(?:\\bweight\\s+(?:shifted\\s+)?(?:on|onto)\\s+(?:one|her|the|either)\\s+leg\\b|\\bstanding\\s+with\\s+(?:her\\s+)?feet\\b|\\b(?:the\\s+)?other\\s+(?:(?:leg|foot)\\s+)?(?:slightly\\s+)?(?:forward|bent|back)\\b|\\b(?:feet|legs|knees|ankles|thighs|calves|heels|toes)\\b)"
    )

    internal fun isTightUpperFrame(
        composition: String,
        capture: PhotoCapture,
        widerSelfie: Boolean,
        rearShot: Boolean,
        type: String,
    ): Boolean {
        if (rearShot || widerSelfie || type in setOf("FULL_BODY", "OUTFIT", "ENVIRONMENT", "MIRROR")) return false
        if (capture == PhotoCapture.SELFIE) return !WIDER_OR_LOWER_FRAMING.containsMatchIn(composition)
        if (WIDER_OR_LOWER_FRAMING.containsMatchIn(composition)) return false
        return CharacterImagePromptCompiler.isFaceCloseUp(composition) || TIGHT_UPPER_FRAMING.containsMatchIn(composition)
    }

    internal fun upperFrameClothing(clothing: String): String {
        if (clothing.isBlank()) return clothing
        val parts = clothing.split(Regex("\\s*[,;]\\s*"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val kept = mutableListOf<String>()
        var droppedAny = false
        for (part in parts) {
            val clean = part.replace(Regex("(?iu)^and\\s+"), "").trim()
            if (LOWER_GARMENT.containsMatchIn(clean) && !UPPER_GARMENT.containsMatchIn(clean)) {
                droppedAny = true
                continue
            }
            if (LOWER_GARMENT.containsMatchIn(clean) && Regex("(?iu)\\s+and\\s+").containsMatchIn(clean)) {
                val sub = clean.split(Regex("(?iu)\\s+and\\s+")).filterNot { s ->
                    val words = s.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
                    words <= 6 && LOWER_GARMENT.containsMatchIn(s) && !UPPER_GARMENT.containsMatchIn(s)
                }
                if (sub.isEmpty()) {
                    droppedAny = true
                    continue
                }
                val rebuilt = sub.joinToString(" and ").trim()
                if (rebuilt != clean) droppedAny = true
                kept += if (!droppedAny && part.startsWith("and ", ignoreCase = true)) "and $rebuilt" else rebuilt
                continue
            }
            kept += if (droppedAny) clean else part
        }
        return kept.joinToString(", ").trim().ifBlank { clothing }
    }

    internal fun upperFrameLowerPose(text: String): String {
        if (text.isBlank()) return text
        val kept = text.split(Regex("\\s*[,;]\\s*"))
            .map { it.trim() }
            .filter { it.isNotBlank() && !LOWER_POSE.containsMatchIn(it) }
        return kept.joinToString(", ").trim()
    }
}
