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

    fun render(spec: PhotoShotSpec): String {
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
        val rawHeld = if (holdsSomething(spec.scene.heldObjects)) shown(spec.scene.heldObjects) else ""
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
        val widerSelfie = frontCamera && (
            spec.request.type in setOf("FULL_BODY", "OUTFIT") ||
                WIDER_SELFIE_REQUEST.containsMatchIn("${spec.currentRequest} ${spec.change} ${spec.framing}") ||
                WIDER_SELFIE_COMPOSITION.containsMatchIn(spec.cast?.composition.orEmpty())
            )
        val hasPortraitBriefContent = spec.cast != null && (
            spec.cast.person.isNotBlank() || spec.cast.appearance.isNotBlank() ||
                spec.scene.action.isNotBlank() || spec.scene.clothing.isNotBlank() || spec.scene.posture.isNotBlank()
            )
        val explicitIntimateAsk = BodyFrame.isExplicitIntimateRequest(spec.currentRequest, spec.change, sceneShown.action, sceneShown.posture) ||
            BodyFrame.undressed(sceneShown.clothing, spec.currentRequest, spec.change)
        val effectiveComposition = physicalNormalized.composition.ifBlank {
            when {
                frontCamera && !widerSelfie && !rearShot && spec.cast != null ->
                    "front-camera selfie close in front of her at her eye level, chest-up framing with her face and shoulders clearly in view"
                !frontCamera && !mirror && !rearShot && !environment && spec.request.type == "PORTRAIT" && hasPortraitBriefContent &&
                    !explicitIntimateAsk &&
                    !WIDER_SELFIE_REQUEST.containsMatchIn("${spec.currentRequest} ${spec.change} ${spec.framing}") ->
                    "close-to-medium eye-level portrait a step away from her, chest-up to waist-up framing with her face and expression large and clear in the frame"
                else -> ""
            }
        }
        val tightUpper = !environment && isTightUpperFrame(
            composition = effectiveComposition,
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

        // T2 (the user, 2026-12-03: «фото мають виглядати як живі, природні кадри … якісна камера iPhone»): a photo in the character's
        // own everyday look opens with one caption of a real phone photo — [Shot + Subject], [Light + Context/Background],
        // [Skin & Hair], [Camera look] — and keeps only the lines this frame needs after it. A style the user named, a CUSTOM preset
        // or a character with natural photos off keeps the earlier labelled layout.
        val phone = phoneLook(spec)
        if (phone && spec.compact) {
            val out = buildString {
                appendPhoneCaption(spec, environment, mirror, frontCamera, rearShot, projectedScene)
                val face = spec.referenceLabels.indexOfFirst { it == "IDENTITY_PRIMARY_FACE" || it == "IDENTITY_FACE" }
                if (!environment && face >= 0 && spec.cast?.faceInFrame != false) append("Her face as in image ").append(face + 1).append('.')
                // No face reference yet (her first photo): her look in a few words, so the first frame already is her.
                else if (!environment && face < 0) spec.cast?.appearance?.let { slot(it, 10) }?.takeIf { it.isNotBlank() }?.let { append("Her look: ").append(it).append('.') }
            }.trim()
            return GeneratorEnglish.names(out, spec.name)
        }
        if (phone) {
            val out = buildString {
                appendPhoneCaption(spec, environment, mirror, frontCamera, rearShot, projectedScene)
                appendIdentityDetails(spec, environment, rearShot)
                appendShotAndFramingSection(
                    spec = spec,
                    environment = environment,
                    shownRawScene = shown(spec.request.scene),
                    rawAction = rawAction,
                    sceneShown = projectedScene,
                    requestedDelta = projectedDelta,
                    effectiveComposition = physicalNormalized.composition,
                    phone = true,
                )
                appendCameraAndCastSection(
                    spec = spec,
                    environment = environment,
                    mirror = mirror,
                    frontCamera = frontCamera,
                    widerSelfie = widerSelfie,
                    activeArmPose = activeArmPose,
                    rearShot = rearShot,
                    intimateFrame = intimateFrame,
                    sceneShown = projectedScene,
                    phone = true,
                )
                if (!environment) {
                    append(
                        if (spec.cast?.runningWater == true) PhotoRealismProfile.PHONE_WATER else ""
                    )
                    append(PhotoRealismProfile.PHONE_ANATOMY)
                    if (intimateFrame) append(PhotoRealismProfile.INTIMATE_ANATOMY)
                    append('\n')
                }
                appendConstraintsSection(spec)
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
                effectiveComposition = effectiveComposition,
            )
            appendCameraAndCastSection(
                spec = spec,
                environment = environment,
                mirror = mirror,
                frontCamera = frontCamera,
                widerSelfie = widerSelfie,
                activeArmPose = activeArmPose,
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

    /**
     * One slot's value: its first clause in at most [words] words (the caption stays near 25–40 words). A long value loses its trailing
     * phrases first («a half-empty iced latte and a napkin on the table» → «half-empty iced latte»), then its leading modifiers
     * («slightly steamy home bathroom» → «steamy home bathroom»), so the head noun always stays.
     */
    private fun slot(value: String, words: Int, article: Boolean = false, minHead: Int = 2): String {
        var clause = value.substringBefore(';').substringBefore(" — ").trim().trimEnd('.', ',', ' ').let { if (article) it else it.replace(LEADING_ARTICLE, "") }
        fun parts(t: String) = t.split(Regex("\\s+")).filter { it.isNotBlank() }
        while (parts(clause).size > words) {
            val cut = TRAILING_PHRASE.findAll(clause).lastOrNull()?.range?.first ?: break
            val head = clause.substring(0, cut).trimEnd(',', ' ')
            if (parts(head).size < minHead) break
            clause = head
        }
        val all = parts(clause)
        if (all.size <= words) return clause
        val lead = all.take(1).filter { LEADING_ARTICLE.matches("$it ") }
        return (lead + all.takeLast(words - lead.size)).joinToString(" ")
    }

    private val LEADING_ARTICLE = Regex("(?iu)^(a|an|the)\\s+")
    private val TRAILING_PHRASE = Regex("(?iu),\\s|\\s(with|and|from|by|on|in|at|near|under|over|through|behind|beside|wrapped|tied|pulled|worn)\\s")

    private val ROOM_PHRASE = Regex("(?iu)\\s(in|at)\\s[^,]+$")

    private val PLACE_PREPOSITION = Regex("(?iu)^(in|at|on|by|inside|outside|near|under|behind|beside|in front of)\\b")

    /**
     * [Shot + Subject], [Light + Context/Background], [Skin & Hair], [Camera look]: what a real photo from her phone shows, said as a
     * caption of 25–40 words, the way the user's reference prompts read («iPhone 15 Pro front-camera selfie of Dasha, 23-year-old woman,
     * sitting at wooden table, in a small cafe; soft overcast daylight, half-empty iced latte; …; raw unedited photo»).
     */
    private fun StringBuilder.appendPhoneCaption(
        spec: PhotoShotSpec,
        environment: Boolean,
        mirror: Boolean,
        frontCamera: Boolean,
        rearShot: Boolean,
        scene: VisualScene,
    ) {
        // «a grey fabric sofa in her living room» is said by its room («in her living room»), not «in a grey fabric sofa».
        val room = ROOM_PHRASE.findAll(scene.location.substringBefore(';')).lastOrNull()?.value?.trim()?.takeIf { it.split(' ').size <= 5 }
        val place = (room ?: slot(scene.location, 4, article = true)).let { if (it.isBlank() || PLACE_PREPOSITION.containsMatchIn(it)) it else "in $it" }
        val light = slot(scene.lighting, 4)
        val around = slot(scene.nearbyObjects, if (spec.compact) 3 else 4)
        val cameraLook = "raw unedited photo"
        if (environment) {
            append("Candid iPhone 15 Pro photo")
            spec.request.scene.takeIf { it.isNotBlank() }?.let { append(" of ").append(slot(it, 12)) }
            if (place.isNotBlank()) append(", ").append(place)
            if (light.isNotBlank()) append(", ").append(light)
            if (around.isNotBlank()) append(", ").append(around)
            append("; ").append(cameraLook).append(".\n")
            return
        }
        val name = spec.name.trim().ifBlank { "the character" }
        val person = (spec.cast?.person?.let { personWithoutName(it, spec.name) }.orEmpty().let { withSavedAge(it, spec.age) }).trim().trimEnd('.')
        val shot = when {
            mirror -> "iPhone 15 Pro mirror selfie"
            frontCamera -> "iPhone 15 Pro front-camera selfie"
            spec.cast?.takenBy == "USER" && spec.request.capture != PhotoCapture.CHARACTER_HOLDING_PHONE -> "Candid iPhone 15 Pro photo taken by the user"
            else -> "Candid iPhone 15 Pro photo"
        }
        // [Shot + Subject]
        append(shot).append(" of ").append(name)
        if (person.isNotBlank()) append(", ").append(slot(person, 4))
        if (rearShot && spec.cast?.faceInFrame == false) append(", seen from behind")
        val doing = slot(scene.action.ifBlank { scene.posture }, 5, minHead = 1)
        if (doing.isNotBlank()) append(", ").append(doing)
        if (spec.compact && spec.cast?.faceInFrame != false) slot(spec.expression, 3).takeIf { it.isNotBlank() }?.let { append(", ").append(it) }
        val held = slot(scene.held, 3).removePrefix("holding ").takeIf { it.isNotBlank() && !doing.contains(it, ignoreCase = true) }
        if (held != null) append(", holding ").append(held)
        slot(scene.physical, 4).takeIf { it.isNotBlank() }?.let { append(", ").append(it) }
        if (place.isNotBlank()) append(", ").append(place)
        if (mirror) append(", phone in hand")
        // [Light + Context/Background]
        append("; ").append(light.ifBlank { "the place's own light" })
        if (around.isNotBlank()) append(", ").append(around)
        slot(scene.clothing, 5).takeIf { it.isNotBlank() }?.let { append("; ").append(it) }
        // [Skin & Hair]
        val hasFreckles = CharacterImagePromptCompiler.hasFreckles(spec.identity, spec.cast?.appearance.orEmpty())
        append("; ").append(slot(scene.hair, 4).ifBlank { "stray hairs" })
        append(", one skin tone face to body, visible pores")
        if (hasFreckles) append(", her freckles")
        // [Camera look]
        append("; ").append(cameraLook)
        if (frontCamera && !spec.compact) append(", phone out of frame")
        if (spec.compact) append(if (frontCamera) ", slight wide-angle front camera" else ", natural phone HDR")
        append(".\n")
    }

    /** Who she is beyond the caption: her saved appearance, the face references' part and the live expression. */
    private fun StringBuilder.appendIdentityDetails(spec: PhotoShotSpec, environment: Boolean, rearShot: Boolean) {
        if (environment) return
        val faceReference = spec.referenceLabels.any { it.startsWith("IDENTITY_") } ||
            spec.referenceLabels.any { it.startsWith("USER_REFERENCE:") && it.substringAfter(':').contains("IDENTITY") }
        val rawAppearance = spec.cast?.appearance?.takeIf { it.isNotBlank() } ?: conciseAppearance(spec.identity, if (faceReference) 300 else 600)
        val appearance = if (faceReference && spec.cast?.faceInFrame != false) withoutFaceReferenceTraits(rawAppearance) else rawAppearance
        if (faceReference && spec.cast?.faceInFrame != false && !(rearShot && spec.cast?.faceInFrame == false)) {
            // The face crop's light and tone are its own: copied, they gave a face of another tone than her neck and body.
            append("Same person as the face references (face structure, eyes, age); her skin tone is one even tone with her neck and body in this photo's light.\n")
        }
        if (appearance.isNotBlank()) append("Appearance: ").append(appearance).append(".\n")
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

    private fun StringBuilder.appendIdentitySection(
        spec: PhotoShotSpec,
        environment: Boolean,
        rearShot: Boolean,
    ) {
        if (environment) {
            if (spec.name.isNotBlank()) append("Photo taken by ").append(spec.name.trim()).append(".\n")
            return
        }
        val faceReference = spec.referenceLabels.any { it.startsWith("IDENTITY_") } ||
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
        phone: Boolean = false,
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

        // The phone caption already says the place, what she does, the outfit and the light.
        val summary = if (phone) "" else visualSceneSummary(sceneShown)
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
        rearShot: Boolean,
        intimateFrame: Boolean,
        sceneShown: VisualScene,
        phone: Boolean = false,
    ) {
        if (!phone || spec.request.capture == PhotoCapture.CHARACTER_HOLDING_PHONE || (spec.request.capture == PhotoCapture.PHOTO_OF_CHARACTER && spec.cast?.takenBy.isNullOrBlank()))
        when (spec.request.capture) {
            PhotoCapture.SELFIE -> if (mirror) {
                append("Capture: MIRROR SELFIE — her phone's view of a mirror: her reflection, the phone in one hand held toward the mirror and showing in it, her other hand the only free one; the reflection matches her pose, the light and the room behind her; no separate photographer.\n")
            } else {
                append("Capture: SELFIE — eye-level front-camera selfie, ")
                    .append(if (widerSelfie) "framing matching the requested composition" else "chest-up framing")
                    .append(if (activeArmPose) ", no phone in the shot.\n" else "; relaxed shoulders, no phone in the shot.\n")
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
                } else if (phone) {
                    append("Only ").append(subject).append(" is in the photo, one single continuous person.\n")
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
            (if (widerSelfie) WIDER_SELFIE_VIEW else SELFIE_VIEW).takeIf { frontCamera },
        ).joinToString("; ")
        if (camera.isNotBlank() && !phone) append("Camera: ").append(camera).append(".\n")
        else if (phone && spec.framing.isNotBlank() && !framingRepeatsCapture) append("Camera: ").append(spec.framing.trim()).append(".\n")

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
        "(?iu)\\b(waist[- ]up|(?:three[- ]quarter|3/4)\\s+(?:shot|view|length|body|figure|framing)|full[- ]?(?:body|length)|hips|buttocks|bottom|thighs|knees|legs|feet|from\\s+behind|mirror\\s+selfie)\\b"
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
