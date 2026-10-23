package dev.flak.ai.domain.character

import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.visual.maxReferences
import dev.flak.ai.domain.visual.referenceInput
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject

/** Persistent appearance; reference images outrank text. Stored in [Character.visualIdentity]. */
data class VisualIdentity(
    val face: String = "",
    val body: String = "",
    val hair: String = "",
    val eyes: String = "",
    val skin: String = "",
    val features: String = "",
    val defaultAppearance: String = "",
    val visualCanon: String = "",
    val preferredStyle: String = "RAW_PHONE",
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("face", face)
            .put("body", body)
            .put("hair", hair)
            .put("eyes", eyes)
            .put("skin", skin)
            .put("features", features)
            .put("defaultAppearance", defaultAppearance)
            .put("visualCanon", visualCanon)
            .put("preferredStyle", preferredStyle)

    companion object {
        fun parse(raw: String): VisualIdentity {
            val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            return VisualIdentity(
                o.optString("face"),
                o.optString("body"),
                o.optString("hair"),
                o.optString("eyes"),
                o.optString("skin"),
                o.optString("features"),
                o.optString("defaultAppearance"),
                o.optString("visualCanon"),
                o.optString("preferredStyle", "RAW_PHONE"),
            )
        }
    }
}

/**
 * CharacterSceneState: where the character is and what they are doing / wearing right now.
 * Temporary, never canon; changes only with a cause (conversation events or an explicit request).
 */
data class VisualScene(
    val location: String = "",
    val clothing: String = "",
    val hair: String = "",
    val accessories: String = "",
    val lighting: String = "",
    /** Current activity ("drinking cappuccino by the window"). */
    val action: String = "",
    val updated: Long = 0,
    val posture: String = "",
    val heldObjects: String = "",
    val nearbyObjects: String = "",
    val time: String = "",
    val physical: String = "",
    val emotional: String = "",
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("location", location)
            .put("clothing", clothing)
            .put("hair", hair)
            .put("accessories", accessories)
            .put("lighting", lighting)
            .put("action", action)
            .put("updated", updated)
            .put("posture", posture)
            .put("heldObjects", heldObjects)
            .put("nearbyObjects", nearbyObjects)
            .put("time", time)
            .put("physical", physical)
            .put("emotional", emotional)

    val isEmpty
        get() = listOf(location, clothing, hair, accessories, lighting, action, posture, heldObjects, nearbyObjects, time, physical, emotional).all { it.isBlank() }

    /** Applies only the fields [update] states; everything else is preserved. */
    fun apply(update: VisualScene): VisualScene =
        copy(
            location = update.location.ifBlank { location },
            clothing = update.clothing.ifBlank { clothing },
            hair = update.hair.ifBlank { hair },
            accessories = update.accessories.ifBlank { accessories },
            lighting = update.lighting.ifBlank { lighting },
            action = update.action.ifBlank { action },
            posture = update.posture.ifBlank { posture },
            heldObjects = update.heldObjects.ifBlank { heldObjects },
            nearbyObjects = update.nearbyObjects.ifBlank { nearbyObjects },
            time = update.time.ifBlank { time },
            physical = update.physical.ifBlank { physical },
            emotional = update.emotional.ifBlank { emotional },
        )

    /**
     * Continuity rule: within a short time the same scene keeps outfit, hair and place unless the
     * new photo explicitly states a change; after a long gap the scene resets to defaults.
     */
    fun next(outfit: String?, place: String?, action: String?, now: Long, identity: VisualIdentity): VisualScene {
        val stale = updated == 0L || now - updated > 12 * 3_600_000L
        val base = if (stale) VisualScene(hair = identity.hair) else this
        return base.copy(
            clothing = outfit?.takeIf { it.isNotBlank() } ?: base.clothing,
            location = place?.takeIf { it.isNotBlank() } ?: base.location,
            action = action?.takeIf { it.isNotBlank() } ?: base.action,
            hair = base.hair.ifBlank { identity.hair },
            updated = now,
        )
    }

    companion object {
        fun parse(raw: String): VisualScene = from(runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject()))

        fun from(o: JSONObject): VisualScene {
            // An undefined planner token ("unknown_activity_in_shower") is no scene: it is never stored or carried.
            fun s(vararg keys: String) = keys.firstNotNullOfOrNull { k -> o.optString(k).trim().takeIf { it.isNotBlank() && it != "null" && !ScenePlaceholders.isUndefined(it) } }.orEmpty()
            return VisualScene(
                s("location"),
                s("clothing", "outfit"),
                s("hair"),
                s("accessories"),
                s("lighting"),
                s("action", "activity"),
                o.optLong("updated"),
                s("posture"),
                s("heldObjects", "held_objects"),
                s("nearbyObjects", "nearby_objects"),
                s("time", "timeContext"),
                s("physical", "physicalState"),
                s("emotional", "emotionalState"),
            )
        }
    }
}

data class PhotoRequest(
    val type: String,
    val purpose: String,
    val scene: String,
    val outfit: String?,
    val location: String?,
    val userRequested: Boolean,
    val capture: PhotoCapture = if (type == "SELFIE") PhotoCapture.SELFIE else if (type == "ENVIRONMENT") PhotoCapture.ENVIRONMENT else PhotoCapture.PHOTO_OF_CHARACTER,
) {
    companion object {
        fun from(arguments: String): PhotoRequest {
            val a = runCatching { JSONObject(arguments.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            return PhotoRequest(
                a.optString("photo_type", "PORTRAIT").uppercase().ifBlank { "PORTRAIT" },
                a.optString("purpose"),
                a.optString("scene_intent"),
                a.optString("outfit").takeIf { it.isNotBlank() },
                a.optString("location").takeIf { it.isNotBlank() },
                a.optBoolean("user_requested"),
            )
        }
    }
}

/**
 * Who is in the photo besides the character and from whose eyes it is taken, as the scene brief read them from the request
 * and the conversation (docs/CHARACTER_ENGINE.md § 4.9). [others]: everyone else in the frame with what they do, "" when she is
 * alone. [takenBy]: SELF (she takes it: a selfie or a mirror), USER (the user takes it — behind the camera, not in the frame),
 * OTHER (someone else present), UNSEEN (an unseen photographer). Pixel 10, 2026-10-15 06:17: «making breakfast at the stove»
 * with nobody named came back as a man at the stove and her in front.
 */
data class PhotoCast(val others: String, val takenBy: String, val takenByWho: String = "",
    /**
     * Where the camera is and what the picture is centred on, in the request's own terms: angle, framing and focus («from behind
     * and slightly below, centred on her bare buttocks»). Its own field since 5.0.0-rc.5: rc.4 kept the camera out of the pose
     * and with it the composition yesterday's photos had there, and «покажи всю попу» came as her back, her face or a selfie.
     */
    val composition: String = "",
    /** Whether her face is in this photo: only when the request or the composition shows it; null when not said. */
    val faceInFrame: Boolean? = null,
    /**
     * Who the character is as a visible person («a young adult woman»), as her name, her own lines and the conversation show
     * (5.0.0-rc.9). The image model reads neither Cyrillic names nor the chat: Pixel 10 rc.5 08:37, Ksyusha with an empty visual
     * profile and only a face crop as reference, «no top, close-up centred on her chest» came as her head on a man's torso.
     */
    val person: String = "",
    /** Her saved appearance in English, as the brief wrote it from the profile (6.0.0-rc.8): the generator reads no Ukrainian. */
    val appearance: String = "") {
    fun toJson(): JSONObject = JSONObject().put("others", others).put("takenBy", takenBy).put("takenByWho", takenByWho)
        .put("composition", composition).apply { faceInFrame?.let { put("faceInFrame", it) }; if (person.isNotBlank()) put("person", person); if (appearance.isNotBlank()) put("appearance", appearance) }

    companion object {
        private val CAMERAS = setOf("SELF", "USER", "OTHER", "UNSEEN")

        /** The brief's answer (or a stored cast); null when it says nothing about who is in the photo. */
        fun from(o: JSONObject?): PhotoCast? {
            o ?: return null
            val hasOthers = o.has("others_in_frame") || o.has("others")
            val others = (o.optString("others_in_frame").ifBlank { o.optString("others") }).trim().takeUnless { it.equals("null", true) || it.equals("none", true) }.orEmpty()
            val taken = (o.optString("taken_by").ifBlank { o.optString("takenBy") }).trim().uppercase().takeIf { it in CAMERAS }.orEmpty()
            val composition = o.optString("composition").trim().takeUnless { it.equals("null", true) }.orEmpty()
            val face = when { o.has("face_in_frame") -> o.opt("face_in_frame"); o.has("faceInFrame") -> o.opt("faceInFrame"); else -> null }
                ?.let { it as? Boolean ?: it.toString().trim().lowercase().takeIf { s -> s == "true" || s == "false" }?.toBoolean() }
            val person = o.optString("person").trim().takeUnless { it.equals("null", true) }.orEmpty().take(120)
            val appearance = o.optString("appearance").trim().takeUnless { it.equals("null", true) }.orEmpty().take(600)
            if (!hasOthers && taken.isBlank() && composition.isBlank() && face == null && person.isBlank() && appearance.isBlank()) return null
            val who = (o.optString("taken_by_who").ifBlank { o.optString("takenByWho") }).trim()
            return PhotoCast(behindTheCamera(others, taken, who), taken, who, composition, face, person, appearance)
        }

        /**
         * The one who takes the photo is behind the camera, never also in it (the user, 2026-10-17: «той хто знімає, не в кадрі»).
         * 16.10 22:51: «also in the frame: Макс behind her … washing her back» next to «Макс takes this photo» came with him in the
         * shower behind the glass and a hand holding the phone to her back. What [others] says of anyone else stays.
         */
        internal fun behindTheCamera(others: String, takenBy: String, who: String): String {
            val taker = who.trim().takeIf { takenBy == "OTHER" && it.length >= 2 } ?: return others
            return others.split(';').filterNot { it.contains(taker, ignoreCase = true) }.joinToString(";").trim().trim(';', ',', '.').trim()
        }
    }
}

/** Capture geometry is independent of whether a phone happens to be visible in the scene. */
enum class PhotoCapture {
    SELFIE, PHOTO_OF_CHARACTER, CHARACTER_HOLDING_PHONE, ENVIRONMENT;

    companion object {
        private val selfie = Regex("(?iu)(селфі|селфи|selfie|self[ -]?portrait)")
        private val photo = Regex("(?iu)(фото|знімок|світлин|photo|picture|portrait|портрет|покажи себе|show me yourself)")
        private val phone = Regex("(?iu)(телефон|смартфон|phone|smartphone)")
        private val holding = Regex("(?iu)(трима[єютин]|у руках|в руці|з телефоном|holding|in (her|his|their) hand|with a phone)")

        fun resolve(userText: String, providerType: String, heldObjects: String = ""): PhotoCapture = when {
            selfie.containsMatchIn(userText) -> SELFIE
            providerType == "ENVIRONMENT" -> ENVIRONMENT
            photo.containsMatchIn(userText) && phone.containsMatchIn(userText) && (holding.containsMatchIn(userText) || heldObjects.contains("phone", true)) -> CHARACTER_HOLDING_PHONE
            photo.containsMatchIn(userText) -> PHOTO_OF_CHARACTER
            providerType == "SELFIE" -> SELFIE
            else -> PHOTO_OF_CHARACTER
        }

        fun namesSelfie(userText: String): Boolean = selfie.containsMatchIn(userText)

        fun effectiveType(capture: PhotoCapture, providerType: String): String = when (capture) {
            // IMG-60: a mirror selfie is a selfie of type MIRROR (characterPhotoInput); «SELFIE» for it was her front camera.
            SELFIE -> if (providerType == "MIRROR") "MIRROR" else "SELFIE"
            CHARACTER_HOLDING_PHONE -> "PORTRAIT"
            PHOTO_OF_CHARACTER -> if (providerType == "SELFIE") "PORTRAIT" else providerType
            ENVIRONMENT -> "ENVIRONMENT"
        }
    }
}

sealed interface PhotoDecision {
    data class Generate(val request: PhotoRequest, val initiatedBy: String) : PhotoDecision

    /** [offerable] marks soft policy gates (limit/interval/explicitness): the Character's proposed
     * photo is concrete, only its spontaneous execution was held back — the user's confirmation of
     * the offer is a legitimate authorization and may replay it as a user-requested photo. */
    data class NoPhoto(val reason: String, val offerable: Boolean = false) : PhotoDecision
}

/** Cost/spam controls — not content rules. */
data class PhotoPolicy(
    val minIntervalMinutes: Int,
    val maxPerConversation: Int,
    val allowSpontaneous: Boolean,
    val requireExplicit: Boolean,
    val allowSelfies: Boolean = true,
    val allowFullBody: Boolean = true,
    val allowEnvironment: Boolean = true,
    val allowOutfit: Boolean = true,
) {
    companion object {
        fun of(character: Character): PhotoPolicy {
            val cfg = runCatching { JSONObject(character.photoConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val base =
                when (PhotoAutonomy.of(character.photoAutonomy)) {
                    PhotoAutonomy.OFF -> PhotoPolicy(0, 50, allowSpontaneous = false, requireExplicit = true)
                    PhotoAutonomy.RARE -> PhotoPolicy(180, 2, true, false)
                    PhotoAutonomy.NATURAL -> PhotoPolicy(30, 5, true, false)
                    PhotoAutonomy.FREQUENT -> PhotoPolicy(5, 12, true, false)
                    PhotoAutonomy.CUSTOM -> PhotoPolicy(30, 5, true, false)
                }
            if (PhotoAutonomy.of(character.photoAutonomy) != PhotoAutonomy.CUSTOM) return base
            return PhotoPolicy(
                cfg.optInt("minimumPhotoInterval", base.minIntervalMinutes),
                cfg.optInt("maximumPhotosPerConversation", base.maxPerConversation),
                cfg.optBoolean("allowSpontaneousPhotos", true) && cfg.optBoolean("allowCharacterInitiatedPhotos", true),
                cfg.optBoolean("requireExplicitUserRequest", false),
                cfg.optBoolean("allowSelfies", true),
                cfg.optBoolean("allowFullBodyPhotos", true),
                cfg.optBoolean("allowEnvironmentPhotos", true),
                cfg.optBoolean("allowOutfitPhotos", true),
            )
        }
    }
}

/**
 * The hard gate before any Character media pipeline the model itself asks for. With the profile on
 * «Лише на прохання» the character never starts a photo or a video on its own: a model tool call
 * runs only when the user's own turn asked for an image (including accepting the character's
 * offer). A video the character starts itself also needs its own «Власна ініціатива» switch, and is
 * never allowed on «Лише на прохання». A user's own video request takes the direct video path and
 * is not a model tool call.
 */
object CharacterMediaGuard {
    fun onRequestOnly(character: Character): Boolean = PhotoPolicy.of(character).let { it.requireExplicit || !it.allowSpontaneous }

    fun isMediaTool(name: String) = name == dev.flak.ai.domain.ToolRegistry.CHARACTER_IMAGE_TOOL || name == "generate_image" || name == dev.flak.ai.domain.ToolRegistry.CHARACTER_VIDEO_TOOL

    /** [userAskedForImage]: the turn decision routed the user's latest message as an image request. */
    fun allows(character: Character, toolName: String, userAskedForImage: Boolean): Boolean =
        when {
            toolName == dev.flak.ai.domain.ToolRegistry.CHARACTER_VIDEO_TOOL -> !onRequestOnly(character) && CharacterVideoSettings.of(character).autonomous
            isMediaTool(toolName) -> userAskedForImage || !onRequestOnly(character)
            else -> true
        }
}

object PhotoDecisionEngine {
    fun decide(character: Character, request: PhotoRequest, latestUserText: String, recent: List<CharacterPhoto>, inConversation: Int, now: Long = System.currentTimeMillis(), userAction: Boolean = false): PhotoDecision {
        val policy = PhotoPolicy.of(character)
        // The multimodal router or explicit UI action sets userAction. Merely mentioning a photo
        // in the user's text does not turn a Character-initiated offer into a manual request.
        val userAsked = userAction
        val typeAllowed =
            when (request.type) {
                "SELFIE",
                "PORTRAIT",
                "MIRROR" -> policy.allowSelfies
                "FULL_BODY" -> policy.allowFullBody
                "ENVIRONMENT" -> policy.allowEnvironment
                "OUTFIT" -> policy.allowOutfit
                else -> true
            }
        if (!typeAllowed) return PhotoDecision.NoPhoto("photo type ${request.type} disabled in character settings")
        if (userAsked) return PhotoDecision.Generate(request, "user")
        if (policy.requireExplicit || !policy.allowSpontaneous) return PhotoDecision.NoPhoto("character photos only on explicit user request", offerable = true)
        if (inConversation >= policy.maxPerConversation) return PhotoDecision.NoPhoto("photo limit for this conversation reached", offerable = true)
        val last = recent.firstOrNull()
        if (last != null && now - last.created < policy.minIntervalMinutes * 60_000L) return PhotoDecision.NoPhoto("a photo was sent recently", offerable = true)
        if (request.scene.isBlank() || request.purpose.isBlank()) return PhotoDecision.NoPhoto("no clear reason to show a photo")
        if (recent.take(3).any { similarity(it.scene, request.scene) > 0.85 && it.photoType == request.type }) return PhotoDecision.NoPhoto("no new visual information")
        // Initiative is an offer, not authorization to spend on a photo. The router's
        // accepted offer comes back through userAction, above (IMG-10, user 2026-10-14).
        return PhotoDecision.NoPhoto("waiting for the user's agreement to this photo", offerable = true)
    }
}

object CharacterImagePromptCompiler {
    const val VERSION = 3

    private val cameras =
        mapOf(
            // A repeated shot sends its camera to the generator («Camera: …»): a selfie's is in front of her at her eye level (IMG-57,
            // IMG-58); «held to the side, three-quarter face» and «slightly above eye level» were someone else's angle and height.
            "SELFIE" to listOf("front phone camera at arm's length in front of her face, eye level", "front camera at arm's length, eye level, face and shoulders filling the frame", "front camera at arm's length, eye level, a little more of the place behind her"),
            "PORTRAIT" to listOf("rear phone camera, head and shoulders, eye level", "rear camera, waist-up, slight side angle", "rear camera from a short distance, off-center framing"),
            "FULL_BODY" to listOf("rear phone camera from about three meters, full figure, eye level", "rear camera from slightly below, full figure with surroundings", "rear camera, full figure, subject off-center"),
            "MIRROR" to listOf("phone held in front of a mirror, phone visible in the reflection", "mirror shot from the hip, phone partly covering the face", "mirror shot at an angle, room visible"),
            "CANDID" to listOf("taken by someone else from a few meters, subject not posing", "over-the-shoulder view, subject engaged with the activity", "wide candid shot, subject part of the scene"),
            "ENVIRONMENT" to listOf("rear phone camera, the place is the subject, character may be absent or small in frame", "wide shot of the surroundings at eye level", "detail shot of an object in the scene"),
            "OUTFIT" to listOf("mirror or rear camera, outfit clearly visible, natural stance", "rear camera, three-quarter body, outfit in focus", "full figure from a short distance"),
            "ACTIVITY" to listOf("rear phone camera, mid-action, hands busy with the task", "candid angle from the side while doing the activity", "close shot of hands and face during the activity"),
        )

    /**
     * Natural Photo Mode's own camera phrasing for the types that otherwise read as a composed
     * portrait (SELFIE/PORTRAIT/FULL_BODY/OUTFIT) — the phone is wherever the subject would actually
     * be holding it for whatever they are already doing, not a deliberately chosen flattering angle
     * ("chest height, slight low angle", "off-center framing" read as photography decisions, not a
     * cause). CANDID/ENVIRONMENT/MIRROR/ACTIVITY are already an incidental capture, so they are
     * shared with the default mode unchanged.
     */
    private val naturalCameras =
        mapOf(
            "SELFIE" to listOf("front camera at arm's length, ordinary unposed framing", "front camera at arm's length, not carefully composed", "front camera at arm's length, a little off-centre"),
            "PORTRAIT" to listOf("phone held up at whatever distance felt natural, unremarkable framing", "quick phone shot, not carefully composed", "ordinary phone framing, nothing centred on purpose"),
            "FULL_BODY" to listOf("phone held back to fit them in, ordinary framing", "quick full-length phone shot, not carefully composed", "phone at whatever distance fit the room"),
            "OUTFIT" to listOf("phone held up to show the outfit, ordinary framing", "quick phone shot of the outfit, not carefully composed"),
        )

    /** Least recently used camera variant for this type, so consecutive photos differ. */
    fun camera(type: String, recent: List<CharacterPhoto>, natural: Boolean = false): String {
        val options = (if (natural) naturalCameras[type] else null) ?: cameras[type] ?: cameras.getValue("PORTRAIT")
        val used = recent.filter { it.photoType == type }.take(3).map { it.camera }
        return options.firstOrNull { it !in used } ?: options[recent.size % options.size]
    }

    fun gaze(type: String, state: StateSnapshot, recent: List<CharacterPhoto>, natural: Boolean = false): String {
        val direct = recent.take(3).count { it.gaze.startsWith("looking into") }
        return when {
            type in setOf("CANDID", "ENVIRONMENT", "ACTIVITY") -> "not looking at the camera, attention on what they are doing"
            state.irritation > 0.5 -> "gaze partly away from the camera"
            state.mood.contains("thought") || state.mood.contains("задум") -> "looking slightly off-camera, thoughtful"
            direct >= 2 -> "glancing to the side rather than into the lens"
            type == "MIRROR" -> "looking at the phone screen in the reflection"
            // Natural Photo Mode's own default: no unrequested reason to assume a posed, into-the-lens
            // look — the previous unconditional "looking into the camera naturally" made every default
            // photo read as a posed selfie even for an ordinary "show me where you are" request.
            natural -> "gaze goes with whatever they're doing, not deliberately posed for the camera"
            else -> "looking into the camera naturally"
        }
    }

    fun bodyLanguage(state: StateSnapshot): String =
        when {
            state.energy < 0.35 -> "relaxed, slightly tired posture, shoulders loose, not posing"
            state.irritation > 0.5 -> "firmer posture, restrained expression, no forced smile"
            state.enthusiasm > 0.7 -> "animated posture, expressive face"
            else -> "natural, unposed body language"
        }

    /**
     * Said for every photo of a person, whatever the preset or the style (the user, 2026-10-19: «прибери дефект з лишніми частинами
     * тіла»): it stood only in the default style, and a CINEMATIC, EDITORIAL or user-named style went without it.
     */
    const val ANATOMY = "every person in the photo has one head, two arms, two hands with five fingers each and two legs, each limb joined to its own body; no extra, floating, merged or cut-off limbs, hands or fingers."

    fun style(preset: String, natural: Boolean = false): String =
        when (preset) {
            // An explicit style request always wins over Natural Photo Mode's own default below.
            "CINEMATIC" -> "cinematic photograph with deliberate lighting and color grading."
            "EDITORIAL" -> "editorial photograph, careful composition, natural skin texture."
            // A style the user named: theirs alone, with no photographic default against it.
            else -> dev.flak.ai.domain.visual.RequestedStyle.words(preset)?.let { "as the user asked: $it." } ?:
                if (natural)
                    "RAW-like phone snapshot of a real moment, not a photoshoot: the place's own light, no extra polish; " +
                        "skin, hair and fabric as a phone records them at this distance, no beauty smoothing, plastic skin or studio look."
                else
                    "RAW-like smartphone photo, minimal processing: natural exposure and white balance, real phone perspective, normal sharpness, realistic skin with natural texture, " +
                        "realistic hair and fabric, believable weight and contact points, logical shadows. No beauty filter, no plastic or waxy skin, no HDR look, no CGI look, no artificial bokeh, no posed model look."
        }

    /**
     * Action first, then the pose that follows from it; only what this particular photo needs.
     * Never uses the chat system prompt.
     */
    fun compile(
        identity: VisualIdentity,
        scene: VisualScene,
        state: StateSnapshot,
        request: PhotoRequest,
        recent: List<CharacterPhoto>,
        customVisual: String,
        name: String = "",
        hasReferences: Boolean = false,
        fallbackAppearance: String = "",
        styleOverride: String? = null,
        change: String = "",
        continuingShot: Boolean = false,
        shotRelation: ShotRelation = ShotRelation.UNSPECIFIED,
        wardrobeRelation: WardrobeRelation = WardrobeRelation.KEEP,
        lock: dev.flak.ai.domain.visual.AttributeLock? = null,
        fidelity: dev.flak.ai.domain.visual.FidelityMode = dev.flak.ai.domain.visual.FidelityMode.BALANCED,
        legend: String = "",
        /**
         * Natural Photo Mode (per-character setting, default ON): changes only the camera/gaze/style
         * DEFAULTS this compiler picks on its own when nothing else specifies them — never identity,
         * scene, continuity or an explicit user/lock request, all of which already win over it below.
         */
        natural: Boolean = false,
        requestedCameraStyle: String = "",
    ): Pair<String, Map<String, String>> {
        // A framing the user or the reference asked for replaces the rotating camera variants.
        val capture = request.capture
        val camera = lock?.framing?.takeIf { it.isNotBlank() }?.let { "phone photo, $it" }
            ?: if (shotRelation == ShotRelation.SAME_SHOT) recent.firstOrNull()?.camera?.takeIf { it.isNotBlank() } ?: camera(request.type, recent, natural)
            else camera(request.type, recent, natural)
        val gaze = if (shotRelation == ShotRelation.SAME_SHOT) recent.firstOrNull()?.gaze?.takeIf { it.isNotBlank() } ?: gaze(request.type, state, recent, natural)
            else gaze(request.type, state, recent, natural)
        // DEVICE FAIL ("Перероби" showed generic "Action: going about their day" in the inspector):
        // when NEITHER this request NOR the stored scene says what is happening (a bare first photo
        // with no scene of its own, immediately followed by a bare rework with nothing new to add
        // either), this used to fall back to a hardcoded, fabricated "going about their day" even
        // while continuing from a real previous photo — contradicting the very next line below
        // ("same moment and place... keep everything unless stated otherwise") with an invented,
        // unrelated specific claim instead of just letting that continuity (and the actual reference
        // image bytes) speak for itself. The fallback still applies to a genuinely FRESH photo with
        // no information anywhere (nothing to continue from), where the compiler must say something.
        val action = request.scene.ifBlank { scene.action }
        val preset = styleOverride ?: identity.preferredStyle
        // Priority: identity → visual canon → requested scene → continuity → state → action/pose → camera → style.
        // Photo style never names a person, so it can never replace the subject.
        val prompt =
            buildString {
                val person = listOf(identity.face, identity.eyes, identity.skin, identity.body, identity.hair, identity.features).filter { it.isNotBlank() }.joinToString("; ")
                val appearance = listOf(person, if (continuingShot) identity.defaultAppearance else identityOnlyLines(identity.defaultAppearance), fallbackAppearance)
                    .map(String::trim).filter(String::isNotBlank).distinct().joinToString("; ")
                if (request.type != "ENVIRONMENT") {
                    append("Subject: ")
                    append(name.ifBlank { "the character" })
                    append(" — one specific person, always the same individual")
                    if (hasReferences)
                        append("; her face exactly as in the face reference images: same face shape, features, eye colour, skin tone and apparent age; the reference images give only her face, her body, figure and proportions are as Appearance says. Her expression, gaze, head angle and facial lighting are this photo's, not the references'. Outfit, hairstyle, pose, lighting, background and camera angle may change. Do not replace them with a different or generic person")
                    // Promised only when there is a description: Yulia (2026-10-18 backup) had none, and «as described below» was
                    // followed by nothing (the user's permission, docs/PHOTO_FREEZE.md).
                    else if (appearance.isNotBlank()) append("; keep the same face in every photo, as described below")
                    append(". ")
                    // A face reference augments the user's written appearance; it never suppresses
                    // it. Previously a blank structured identity plus references yielded only a name.
                    if (appearance.isNotBlank()) append("Appearance: ").append(appearance).append(". ")
                } else if (name.isNotBlank()) append("Photo taken by ").append(name).append(". ")
                if (legend.isNotBlank()) append(legend).append(' ')
                val canon = if (continuingShot) identity.visualCanon else identityOnlyLines(identity.visualCanon)
                if (request.type != "ENVIRONMENT" && canon.isNotBlank()) append("Fixed visual traits: ").append(canon).append(". ")
                if (change.isNotBlank()) append("Requested for this photo: ").append(change).append(". ")
                if (continuingShot) { append("Scene continuity: "); when (shotRelation) {
                    ShotRelation.ANOTHER_FRAME -> append("Another natural moment in the current scene: preserve the person's identity, relevant place and persistent objects, while allowing the pose, expression, gaze, hands, framing and camera angle to vary naturally. ")
                    ShotRelation.SAME_SHOT -> append("Repeat the previous photographic moment and preserve the shot properties explicitly requested by the user. ")
                    ShotRelation.ANOTHER_ANGLE -> append("The same moment seen from another camera angle: keep the pose, outfit, place, light and objects; only the viewpoint changes. ")
                    else -> append("Same moment and place as the previous photo in this chat; keep the outfit, hair, room and objects unless stated otherwise. ")
                } }
                if (scene.location.isNotBlank()) append("Place: ").append(scene.location).append(". ")
                if (action.isNotBlank()) append("Action: ").append(action).append(". ")
                if (scene.heldObjects.isNotBlank()) append("Holding: ").append(scene.heldObjects).append(". ")
                if (scene.nearbyObjects.isNotBlank()) append("Nearby: ").append(scene.nearbyObjects).append(". ")
                if (request.type != "ENVIRONMENT") {
                    if (scene.posture.isNotBlank()) append("Posture: ").append(scene.posture).append(". ")
                    // A pose from the reference/request wins; the character's mood may only colour the expression.
                    if (!lock?.pose.isNullOrBlank()) append("Pose: ").append(lock!!.pose).append("; keep the requested orientation and body emphasis with physically plausible support. ")
                    else append("Pose follows from the action: weight and support where the body rests, arms and hands doing something specific, ").append(if (lock != null && !lock.isEmpty) "natural, unposed body language" else bodyLanguage(state)).append(". ")
                    val expression = scene.emotional.ifBlank { lock?.expression.orEmpty() }
                    if (expression.isNotBlank()) append("Expression: ").append(expression).append(if (lock != null && !lock.isEmpty) " (expression only; it does not change the outfit, place or light)" else "").append(". ")
                    append("Gaze: ").append(gaze).append(". ")
                }
                val hair = scene.hair.ifBlank { identity.hair }
                if (hair.isNotBlank() && request.type != "ENVIRONMENT") append("Hair: ").append(hair).append(". ")
                val clothing = scene.clothing
                if (clothing.isNotBlank() && request.type != "ENVIRONMENT") append("Clothing: ").append(clothing).append(". ")
                if (wardrobeRelation == WardrobeRelation.FLEXIBLE && request.type != "ENVIRONMENT") append("Wardrobe may vary naturally for this new frame; do not copy the previous outfit merely for identity continuity. ")
                if (wardrobeRelation == WardrobeRelation.CHANGE && request.type != "ENVIRONMENT") append("The outfit must visibly differ from the previous photo; keep the latest requested wardrobe direction and do not add coverage by default. ")
                if (request.type != "ENVIRONMENT" && scene.accessories.isNotBlank()) append("Accessories: ").append(scene.accessories).append(". ")
                append("Capture: ").append(capture.name).append(". ")
                append("Camera: ").append(if (requestedCameraStyle.isNotBlank()) requestedCameraStyle else camera).append(". ")
                when (capture) {
                    PhotoCapture.SELFIE -> append("The subject takes this image with the front camera: plausible arm's-length perspective, hand and arm placement consistent with holding the capture phone; no separate photographer or external view of a person merely holding a phone. ")
                    PhotoCapture.CHARACTER_HOLDING_PHONE -> append("A separate camera photographs the character holding a phone as a scene object; this is not a selfie or a front-camera image. ")
                    PhotoCapture.PHOTO_OF_CHARACTER -> append("The camera photographs the character from outside the scene; do not turn this into a selfie or add a phone unless requested. ")
                    PhotoCapture.ENVIRONMENT -> Unit
                }
                if (scene.lighting.isNotBlank()) append("Light: ").append(scene.lighting).append(". ") else append("Light: whatever light the place naturally has. ")
                if (scene.time.isNotBlank()) append("Time: ").append(scene.time).append(". ")
                if (customVisual.isNotBlank()) append(customVisual.trim()).append(" ")
                if (requestedCameraStyle.isBlank()) append(style(preset, natural))
                else append("Natural realistic photograph; keep authentic texture and plausible optics without plastic skin or artificial sharpening.")
                if (capture != PhotoCapture.ENVIRONMENT) append(" Anatomy: ").append(ANATOMY)
                if (lock != null && lock.avoid.isNotEmpty()) append(" Do not show: ").append(lock.avoid.joinToString(", ")).append('.')
                when (fidelity) {
                    dev.flak.ai.domain.visual.FidelityMode.STRICT -> append(" Follow this description and the reference images literally: keep the stated clothing, place, light, props and framing; add nothing that was not asked for.")
                    dev.flak.ai.domain.visual.FidelityMode.CREATIVE -> append(" Details that are not stated may be interpreted freely.")
                    else -> Unit
                }
            }
        return prompt to mapOf("camera" to camera, "gaze" to gaze, "action" to action, "style" to preset)
    }

    /** Photo type implied by the user's words (used when no model chose one). */
    fun typeFor(text: String): String {
        val t = text.lowercase()
        return when {
            Regex("(дзеркал|mirror)").containsMatchIn(t) -> "MIRROR"
            Regex("(на (весь|повний) зріст|в повний зріст|full.?body|повністю)").containsMatchIn(t) -> "FULL_BODY"
            Regex("(образ|аутфіт|outfit|вбрання)").containsMatchIn(t) -> "OUTFIT"
            Regex("(де ти|що навколо|місце|краєвид|вид з|where you are|the view|surroundings)").containsMatchIn(t) -> "ENVIRONMENT"
            Regex("(портрет|portrait)").containsMatchIn(t) -> "PORTRAIT"
            Regex("(збоку|зі сторони|хтось сфотографував|candid)").containsMatchIn(t) -> "CANDID"
            Regex("(селфі|селфи|selfie)").containsMatchIn(t) -> "SELFIE"
            Regex("(фото|знімок|світлин|photo|picture|покажи себе)").containsMatchIn(t) -> "PORTRAIT"
            else -> "PORTRAIT"
        }
    }

    /**
     * References of this character only, identity first: the canonical face references (primary,
     * then secondary) are in EVERY request, body/proportion references for full-body shots; then the
     * chat's own selection, or — by default — every enabled image in the character profile.
     * Identity stays first; no profile reference is silently dropped by a local photo-type heuristic.
     */
    fun pickReferences(type: String, selection: ReferenceSelection): List<CharacterReference> {
        val id = selection.identity
        val identity = id.faces + id.body
        val order = compareBy<CharacterReference> { it.priority }.thenBy { it.sortOrder }.thenBy { it.created }
        val extras = selection.references
        // An active profile reference must not disappear silently when the photo type changes.
        // Transport capacity is validated by the caller against the selected model.
        return (identity + extras.sortedWith(order)).filter { it.enabled && !it.isDocument }.distinctBy { it.id }
    }

    /** What each reference image is for, in the order they are sent (the model reads this). */
    fun legend(name: String, refs: List<CharacterReference>, identity: IdentitySet, user: Int, userRoles: String, previous: Boolean, previousOutfitOverridden: Boolean = false,
        editBase: Boolean = false): String {
        if (refs.isEmpty() && user == 0 && !previous && !editBase) return ""
        val who = name.ifBlank { "the character" }
        val parts = mutableListOf<String>()
        var n = 1
        // An edit sends the photo being changed first: every later image is numbered after it, so
        // «1: face» never names the edit base (the numbers used to be off by one on every edit).
        if (editBase) parts += "${n++}: the photo being changed — keep everything in it that this request does not change"
        refs.forEach { r ->
            parts +=
                "$n: " +
                    when {
                        r == identity.primaryFace -> "$who's face — the identity to keep exactly"
                        r in identity.secondaryFaces -> "$who's face from another angle — same identity"
                        r in identity.body -> "$who's body proportions (identity)"
                        else -> "${r.tagList.filterNot { it.identity }.joinToString("/") { it.name.lowercase() }.ifBlank { "look" }} reference for $who — use only for ${r.tagList.filterNot { it.identity }.joinToString(", ") { it.name.lowercase() }.ifBlank { "the look" }}; never take the face from it"
                    }
            n++
        }
        if (user > 0) {
            parts += (if (user == 1) "$n" else "$n–${n + user - 1}") + ": the user's reference photo — match its $userRoles; not the face unless stated"
            n += user
        }
        // DEVICE FAIL (dev.17): a "scene continuity only" previous shot is still a full photo, and a
        // model tends to also imitate its color grading/skin rendering unless told not to — so a
        // photo that had already drifted warm kept reinforcing itself every following "ще одне".
        // Identity references above already say "never take the face from it"; this one needs the
        // equivalent disclaimer for tone, not just identity, so Natural Photo's own text wins.
        if (previous) parts += "$n: the previous photo in this chat — scene continuity only" +
            // When the latest request names the outfit, the reference must not offer the old one.
            (if (previousOutfitOverridden) " (place, pose only — its clothing is outdated, use the Clothing stated in this prompt)" else " (outfit, place, pose)") +
            ", not an identity source and not a colour/skin-tone/processing reference: match this prompt's own lighting and skin instructions, never this photo's tone or polish"
        return "Reference images, in order: " + parts.joinToString("; ") + "."
    }

    /** How identity is carried in this request (shown in details and the debug log). */
    fun identityMode(faces: Int, controls: JSONObject, acceptsRefs: Boolean): String =
        when {
            !acceptsRefs || faces == 0 -> "DESCRIPTION_ONLY"
            controls.length() > 0 -> "FACE_REFERENCES_WITH_CONTROLS"
            else -> "FACE_REFERENCES"
        }

    /**
     * Identity/consistency controls the image model itself declares (never invented): high input
     * fidelity, identity/face/reference strength and a stable per-character seed.
     */
    fun identityControls(info: ModelInfo, characterId: String, hasFaceReferences: Boolean, repeatShot: Boolean = false): JSONObject {
        val o = JSONObject()
        if (hasFaceReferences) {
            (info.param("input_fidelity") as? ParamSpec.Choice)?.values?.firstOrNull { it.equals("high", true) }?.let { o.put("input_fidelity", it) }
            for (name in listOf("identity_strength", "face_strength", "character_strength", "subject_strength")) {
                when (val p = info.param(name)) {
                    is ParamSpec.Range -> o.put(name, (p.min + (p.max - p.min) * 0.85).let { v -> if (p.integer) Math.round(v).toDouble() else Math.round(v * 100) / 100.0 })
                    is ParamSpec.Choice -> p.values.firstOrNull { it.lowercase() in setOf("high", "strong", "max") }?.let { o.put(name, it) }
                    else -> Unit
                }
            }
        }
        // A fixed character seed repeats pose/wardrobe/composition across "another" requests.
        // Reuse it only when the user actually asks for the same shot.
        if (repeatShot) when (val seed = info.param("seed")) {
            is ParamSpec.Range -> o.put("seed", (Math.floorMod(characterId.hashCode().toLong(), (seed.max - seed.min + 1).toLong().coerceAtLeast(1)) + seed.min.toLong()))
            is ParamSpec.Free -> o.put("seed", Math.floorMod(characterId.hashCode().toLong(), 2_147_483_647L))
            else -> Unit
        }
        return o
    }

    /** Label sent with a character reference image, e.g. "CHARACTER_REFERENCE:FACE+HAIR". */
    fun label(ref: CharacterReference) = "CHARACTER_REFERENCE:" + ref.tagList.ifEmpty { listOf(ReferenceTag.OTHER) }.joinToString("+") { it.name }

    /**
     * Quality profile → only parameters the image model declares. These are FlaK's own defaults, so
     * [dev.flak.ai.domain.visual.ImageParams] still drops any the route cannot take. The default
     * profile (BALANCED) sends NO quality/resolution at all: the provider's own default is always
     * valid, while a "middle" value picked from the model-level list (e.g. "2K" out of ["1K","2K"])
     * is not guaranteed on every provider route — that is how resolution="2K" reached a route that
     * refused it. Only a profile the user chose (FAST / HIGH / MAX) asks for a specific value.
     */
    fun parameters(profile: String, type: String, info: ModelInfo): JSONObject {
        val o = JSONObject()
        (info.param("aspect_ratio") as? ParamSpec.Choice)?.values?.let { values ->
            val preferred =
                when (type) {
                    "SELFIE",
                    "PORTRAIT",
                    "MIRROR" -> listOf("3:4", "9:16", "2:3", "4:5")
                    "FULL_BODY",
                    "OUTFIT" -> listOf("9:16", "2:3", "3:4")
                    "ENVIRONMENT" -> listOf("4:3", "16:9", "3:2")
                    else -> listOf("3:4", "4:3")
                }
            preferred.firstOrNull { it in values }?.let { o.put("aspect_ratio", it) }
        }
        (info.param("quality") as? ParamSpec.Choice)?.values?.let { values ->
            val want = when (profile) { "FAST" -> listOf("low"); "HIGH" -> listOf("high"); "MAX" -> listOf("max", "xhigh", "high"); else -> emptyList() }
            want.firstOrNull { it in values }?.let { o.put("quality", it) }
        }
        (info.param("resolution") as? ParamSpec.Choice)?.values?.let { values ->
            val want = when (profile) { "FAST" -> values.firstOrNull(); "HIGH", "MAX" -> values.lastOrNull(); else -> null }
            want?.let { o.put("resolution", it) }
        }
        return o
    }
}

data class PhotoOutcome(
    val images: List<String>,
    val result: String,
    val imageIds: List<String> = emptyList(),
    val prompt: String = "",
    val referenceIds: List<String> = emptyList(),
    val scene: VisualScene? = null,
    val provider: String = "",
    val model: String = "",
    val style: String = "",
    val adaptation: dev.flak.ai.domain.visual.Adaptation? = null,
    val userReferencesSent: Int = 0,
    /** How many references of each kind were sent ("FACE" → 2, "USER_REFERENCE" → 1). */
    val referenceTags: Map<String, Int> = emptyMap(),
    /** Identity mode, the identity references used and the controls applied (details / debug). */
    val identity: JSONObject? = null,
    /** The character has no face reference yet: photos may not show the same person. */
    val noFaceReference: Boolean = false,
)

/** Where a character's scene lives: per conversation (default) or shared across the character's chats. */
enum class SceneContinuity {
    PER_CHAT,
    SHARED;

    companion object {
        fun of(character: Character) =
            if (runCatching { JSONObject(character.photoConfig.ifBlank { "{}" }).optString("continuity") }.getOrNull() == "SHARED") SHARED else PER_CHAT
    }
}

/** Extra inputs from the multimodal pipeline (resolved scene, requested style, previous shot). */
data class PhotoContext(
    val update: VisualScene? = null,
    val baseScene: VisualScene? = null,
    val turnConstraints: dev.flak.ai.domain.visual.TurnConstraints? = null,
    val style: String? = null,
    val change: String = "",
    /** "mime|path" of this chat's previous character photo — scene continuity only, never identity. */
    val previousShot: String? = null,
    val edit: Boolean = false,
    /** Attributes locked by the latest request and the user's reference photo (highest priority). */
    val lock: dev.flak.ai.domain.visual.AttributeLock? = null,
    /** Photos the user attached to this request ("mime|path") and what they are used for. */
    val userReferences: List<String> = emptyList(),
    /** Only an attachment from this user turn can be promoted into a durable face reference. */
    val promotableReferences: List<String> = emptyList(),
    /** Explicit historical base and field sources may never be silently dropped by model limits. */
    val requiredPrevious: Boolean = false,
    val sourceAssignments: List<Pair<String, String>> = emptyList(),
    val referenceRoles: List<dev.flak.ai.domain.visual.ReferenceRole> = emptyList(),
    val fidelity: dev.flak.ai.domain.visual.FidelityMode = dev.flak.ai.domain.visual.FidelityMode.BALANCED,
    val adaptation: dev.flak.ai.domain.visual.AdaptationMode = dev.flak.ai.domain.visual.AdaptationMode.SAFE,
    val preset: dev.flak.ai.domain.visual.ImagePresetState = dev.flak.ai.domain.visual.ImagePresetState.SYSTEM,
    val signals: dev.flak.ai.domain.visual.Signals = dev.flak.ai.domain.visual.Signals(adultStated = false, minorPossible = false, explicitContent = false),
    /**
     * NEW SCENE (default for a request that does not ask to continue): the stored scene of this chat
     * is NOT carried into the photo — only identity is. CONTINUE SCENE sets this to false.
     */
    val freshScene: Boolean = false,
    val shotRelation: ShotRelation = ShotRelation.UNSPECIFIED,
    val wardrobeRelation: WardrobeRelation = WardrobeRelation.KEEP,
    val previousOutfit: String = "",
    /** Diagnostics / replay snapshot of this request. */
    val trace: dev.flak.ai.domain.visual.ImageTrace? = null,
    /** Who is in the photo and whose eyes it is taken from, as the scene brief read them; null: not known. */
    val cast: PhotoCast? = null,
)

/** Executes the character image action end-to-end with identity lock, continuity and metadata. */
@Singleton
class CharacterPhotos
@Inject
constructor(
    private val characters: CharacterDao,
    private val images: ImageService,
    private val models: ModelResolver,
    private val repository: ModelRepository,
    private val visual: VisualDao,
    private val referenceStore: CharacterReferenceStore,
    private val dao: dev.flak.ai.data.LumaDao,
) {
    /**
     * The user attached a photo and stated, in words, that it is [character]'s identity ("це ти" /
     * "this is you" / "same face" — [ReferenceModes] already parses this into [ReferenceRole.IDENTITY]
     * for the current request). That explicit intent is what turns an ephemeral, message-scoped
     * attachment into a durable [CharacterReference] the character keeps for every future photo —
     * without it, an attached photo is used only for the one generation it was sent with, which is
     * why identity was not preserved across turns. Never runs for a photo the user did not mark this
     * way, and never for a generated photo (only chat attachments reach this).
     */
    suspend fun promoteIdentityReference(character: Character, attachment: String) {
        val path = attachment.substringAfter('|')
        val mime = attachment.substringBefore('|')
        val file = java.io.File(path)
        if (!file.exists()) return
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        // Retrying the same turn (or the app re-processing the same attachment) must not pile up
        // duplicate references: skip if an identical image is already stored for this character.
        // Sizes are compared first, so only a same-size file is ever read back.
        val existing = characters.references(character.id).filter { !it.isDocument }
        if (existing.any { r -> runCatching { java.io.File(r.path).let { f -> f.length() == bytes.size.toLong() && f.readBytes().contentEquals(bytes) } }.getOrDefault(false) }) return
        runCatching { referenceStore.add(character.id, file.name.ifBlank { "reference" }, bytes, mime, tags = listOf(ReferenceTag.FACE)) }
            .onSuccess { saved -> dev.flak.ai.domain.visual.ImageDebug.line("IDENTITY REFERENCE PROMOTED", "user attachment ${saved.id} saved as ${character.name}'s face reference (role=${saved.role})") }
            .onFailure { dev.flak.ai.domain.visual.ImageDebug.line("IDENTITY REFERENCE PROMOTION FAILED", it.message.orEmpty()) }
    }
    /**
     * Identity routing: a photo of a character that has a canonical FACE/PRIMARY reference needs an
     * image model that accepts reference images. If the resolved model cannot, nothing is generated
     * ([ReferenceNotSupported]) — generating anyway would show a different person. There is no
     * automatic image-model selection in FlaK (the image model is an explicit chain: chat →
     * character → project → app), so the user picks a compatible model via "Змінити модель".
     */
    suspend fun requireReferenceRoute(scope: ConversationScope.CharacterChat, type: String, imageRoute: ModelResolver.ImageResolution? = null) {
        if (type == "ENVIRONMENT") return
        val target = models.requireImage(scope, frozen = imageRoute)
        val info = repository.info(target.model)
        if (info.referenceInput() != Support.UNSUPPORTED) return
        if (IdentitySet.of(characters.references(scope.character.id)).primaryFace != null) throw dev.flak.ai.domain.visual.ReferenceNotSupported(target.model.id, compatibleImageModel(target.provider.id))
    }

    /**
     * An image model from the catalog that takes reference images, offered on the failure card as
     * one explicit tap ("Використати …"). Never used silently: the image model stays the user's
     * explicit choice. Published support wins over unknown; the current provider wins over others.
     */
    suspend fun compatibleImageModel(providerId: String): CatalogEntry? =
        repository.catalog.first()
            .filter { it.entity.image && it.info.referenceInput() != dev.flak.ai.domain.Support.UNSUPPORTED }
            .sortedWith(compareBy<CatalogEntry>({ it.info.referenceInput() != dev.flak.ai.domain.Support.SUPPORTED }, { it.entity.providerId != providerId }, { -it.entity.lastUsed }))
            .firstOrNull()

    /** Current scene for this chat according to the character's continuity setting. */
    suspend fun scene(character: Character, conversationId: String): VisualScene =
        when (SceneContinuity.of(character)) {
            SceneContinuity.PER_CHAT -> VisualScene.parse(visual.state(conversationId)?.scene ?: "{}")
            SceneContinuity.SHARED -> VisualScene.parse(characters.state(character.id)?.visualScene ?: "{}")
        }

    suspend fun saveScene(character: Character, conversationId: String, scene: VisualScene) {
        when (SceneContinuity.of(character)) {
            SceneContinuity.PER_CHAT -> {
                val state = visual.state(conversationId) ?: VisualState(conversationId = conversationId, characterId = character.id)
                visual.save(state.copy(characterId = character.id, scene = scene.toJson().toString(), updated = System.currentTimeMillis()))
            }
            SceneContinuity.SHARED -> {
                // One column, one statement: the mood, relationship and positions in the same row
                // belong to extraction and are never rewritten from a copy read before it.
                // A missing row is created empty first, so a row extraction inserts meanwhile is never replaced.
                val now = System.currentTimeMillis()
                val json = scene.toJson().toString()
                if (characters.updateVisualScene(character.id, json, now) == 0) {
                    characters.insertStateIfAbsent(CharacterState(characterId = character.id, updated = now))
                    characters.updateVisualScene(character.id, json, now)
                }
            }
        }
    }

    suspend fun handle(scope: ConversationScope.CharacterChat, call: ToolCall, latestUserText: String, userAction: Boolean = false, context: PhotoContext = PhotoContext(), imageRoute: ModelResolver.ImageResolution? = null): PhotoOutcome {
        val character = characters.character(scope.character.id) ?: error("Character missing")
        val offered = PhotoRequest.from(call.arguments)
        // Section 2: capture geometry follows the user's own words only when the user asked for
        // this photo. An autonomous photo (the character's own tool call during ordinary text)
        // must not have its capture flipped by an incidental "селфі"/"фото" in the conversation —
        // the tool's own photo_type is the character's choice there.
        val resolved = PhotoCapture.resolve(if (userAction) latestUserText else "", offered.type, context.update?.heldObjects.orEmpty())
        // Whose eyes the photo is taken from is the brief's semantic reading of the request and the scene; the word rules decide
        // only without one. A selfie the user named stays a selfie.
        val capture = when (context.cast?.takenBy) {
            // She takes it herself: a front-camera selfie only when the shot is one. «Зроби фото ззаду» is her own photo of her back
            // (a propped phone, a timer, a mirror) — as an arm's-length selfie it showed her face (Pixel 10, 5.0.0-rc.4, 07:37).
            "SELF" -> if (resolved == PhotoCapture.PHOTO_OF_CHARACTER && offered.type == "SELFIE") PhotoCapture.SELFIE else resolved
            "USER", "OTHER", "UNSEEN" -> if (resolved == PhotoCapture.SELFIE && !(userAction && PhotoCapture.namesSelfie(latestUserText))) PhotoCapture.PHOTO_OF_CHARACTER else resolved
            else -> resolved
        }
        val request = offered.copy(type = PhotoCapture.effectiveType(capture, offered.type), capture = capture)
        // A temporary chat leaves no trace in the character's other chats: its photos never count here.
        val otherTemporary = dao.incognitoConversations().map { it.id }.toSet() - scope.conversation.id
        val recent = characters.recentPhotos(character.id, 30).filter { it.conversationId !in otherTemporary }.take(6)
        val decision = PhotoDecisionEngine.decide(character, request, latestUserText, recent, characters.photoCount(character.id, scope.conversation.id), userAction = userAction)
        if (decision is PhotoDecision.NoPhoto) {
            // A concrete, policy-held offer is stored so the user's next confirmation can execute
            // it as their own request; a hard gate (disabled type) or a scene-less call is not an
            // offer anybody could accept.
            val offerable = decision.offerable && !userAction &&
                listOf(request.scene, request.outfit.orEmpty(), request.location.orEmpty()).any { it.isNotBlank() }
            return PhotoOutcome(
                emptyList(),
                JSONObject()
                    .put("status", "not_sent")
                    .put("reason", decision.reason)
                    .put("offerable", offerable)
                    .apply {
                        if (offerable) put("offer", JSONObject().put("photoType", request.type)
                            .put("scene", request.scene).put("outfit", request.outfit.orEmpty()).put("location", request.location.orEmpty()))
                    }
                    // No claim of a photo the model wrote before this call in a character chat is ever shown (TextTurn.provisionalProse;
                    // only sentences that claim nothing show early, LAT-01), so there is nothing to take back: «say so plainly now» made
                    // her apologise for a photo nobody had been promised (CHR-13). A later claim is still caught by the runtime truth check.
                    .put("note", if (offerable)
                        "No photo was actually taken or sent. You may offer this photo in your own words; it is made when the user asks for it or agrees to that offer."
                    else "No photo was actually taken or sent.")
                    .toString(),
            )
        }
        val initiatedBy = (decision as PhotoDecision.Generate).initiatedBy
        // A Character's own impulse cannot authorize an explicit scene. Keep manual image
        // requests separate: this guard applies only when the Character initiated the photo.
        if (initiatedBy == "character" && dev.flak.ai.domain.visual.Signals.of(request.scene, request.outfit.orEmpty()).explicitContent)
            return PhotoOutcome(emptyList(), JSONObject().put("status", "not_sent")
                .put("reason", "autonomous photo stayed in text because its proposed scene was too explicit").toString())
        val target = models.requireImage(scope, edit = context.edit, frozen = imageRoute)
        val info = repository.info(target.model)
        val state = characters.state(character.id)
        val identity = VisualIdentity.parse(character.visualIdentity)
        val now = System.currentTimeMillis()
        // NEW SCENE: identity only — the stored scene (outfit, place, activity of earlier photos) is not carried.
        val carried = if (context.freshScene) VisualScene() else context.baseScene ?: scene(character, scope.conversation.id)
        // Her pose and what is in her hands are of the moment: another frame inherits neither (Visual.kt, the same rule).
        val frameBase = if (context.shotRelation == ShotRelation.ANOTHER_FRAME) carried.copy(posture = "", emotional = "", heldObjects = "") else carried
        var scene = frameBase.next(request.outfit, request.location, request.scene, now, identity)
        context.update?.let { update ->
            val frameUpdate = if (context.shotRelation == ShotRelation.ANOTHER_FRAME) update.copy(
                posture = update.posture.takeUnless { it == carried.posture }.orEmpty(),
                emotional = update.emotional.takeUnless { it == carried.emotional }.orEmpty(),
            ) else update
            scene = scene.apply(frameUpdate).copy(updated = now)
        }
        if (context.wardrobeRelation != WardrobeRelation.KEEP) {
            val proposed = scene.clothing.takeUnless { it == context.previousOutfit }.orEmpty()
            // Nothing invented: 16.10 07:03/07:05 «покажи груди без одягу» got «outfit: a materially different outfit appropriate to
            // the requested scene and mood» next to «her chest bare» (the brief left clothing empty, FlaK filled it). The change of
            // outfit is said by its own line below; the clothing is only what the brief read (the user, 2026-10-16).
            scene = scene.copy(clothing = proposed)
        }
        context.turnConstraints?.let { scene = it.scene(scene).copy(updated = now) }
        // The latest request and the user's reference photo win over the stored/conversation scene.
        val lock = context.lock?.takeIf { !it.isEmpty }
        var photoRequest = request
        if (lock != null) {
            val fromLock = { key: String -> lock.sources[key] == "user" || lock.sources[key] == "reference" }
            scene =
                scene.copy(
                    clothing = lock.outfit.ifBlank { scene.clothing },
                    location = lock.scene.ifBlank { scene.location },
                    lighting = lock.lighting.ifBlank { scene.lighting },
                    time = if (fromLock("lighting")) "" else scene.time,
                    posture = lock.pose.ifBlank { scene.posture },
                    heldObjects = lock.props.ifBlank { scene.heldObjects },
                    action = if (fromLock("scene") || fromLock("pose")) listOf(lock.pose, lock.props.takeIf { it.isNotBlank() }?.let { "with $it" }).filterNotNull().filter { it.isNotBlank() }.joinToString(" ").ifBlank { "a casual moment" } else scene.action,
                )
            if (fromLock("scene") || fromLock("pose")) photoRequest = request.copy(scene = scene.action)
        }
        // No undefined field ever reaches the generator: it becomes the conversation's own action,
        // or an everyday one that fits the place; a private place nobody talked about is dropped.
        val dialogue = dao.recentHistory(scope.conversation.id, 8).filter { it.role == "user" || it.role == "assistant" }
        val (resolvedScene, resolvedAction) = ScenePlaceholders.resolve(scene, photoRequest.scene,
            (dialogue.map { it.text } + latestUserText).joinToString("\n"),
            dialogue.filter { it.role == "assistant" }.map { dev.flak.ai.domain.HiddenBlocks.visible(it.text) },
            freshScene = context.freshScene, carriedPlace = if (context.freshScene) "" else carried.location)
        if (resolvedScene != scene || resolvedAction != photoRequest.scene)
            dev.flak.ai.domain.background.JobLog.event("PHOTO_SCENE_RESOLVED", context.trace?.requestId.orEmpty(),
                "place=${scene.location.take(60)}->${resolvedScene.location.take(60)} action=${photoRequest.scene.take(60)}->${resolvedAction.take(80)}")
        scene = resolvedScene
        photoRequest = photoRequest.copy(scene = resolvedAction)
        val custom = CharacterInstructions.sections(character).let { s ->
            if (context.freshScene) identityOnlyLines(s["VISUAL_IDENTITY"].orEmpty())
            else listOfNotNull(s["VISUAL_IDENTITY"], s["IMAGE_STYLE"], s["IMAGE_RULES"], s["PHOTO_BEHAVIOR"]).filter { it.isNotBlank() }.joinToString(" ")
        }
        // "Це ти" / "this is you" / "same face" — an explicit statement in the user's own words, not
        // the default role fallback (which would also mark an unrelated attached photo as identity
        // for this one turn): only that explicit statement promotes an attachment to a durable
        // reference. A photo attached for some other reason never silently becomes the character's face.
        val promotedAttachment = context.promotableReferences.firstOrNull()?.takeIf { dev.flak.ai.domain.visual.ReferenceModes.explicitIdentity(latestUserText) }
        if (!scope.conversation.incognito) promotedAttachment?.let { promoteIdentityReference(character, it) }
        // Reference support from the model's published metadata (see referenceInput); UNKNOWN still
        // sends the references — a provider that cannot use them fails loudly, never silently.
        val support = info.referenceInput()
        val acceptsRefs = support != Support.UNSUPPORTED
        // Identity comes only from the character's own canonical references — never from generated
        // images: a generated shot is at most a scene hint and is never stored as a reference.
        // A photo with no face found is never sent as her face (the user, 2026-10-19): the face comes only from a picture that has one.
        val profileRefs = characters.references(character.id)
        val faceless = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            profileRefs.filter { !it.isDocument && it.enabled && IdentityImage.hasFace(it.path) == false }.map { it.id }.toSet()
        }
        val selection = ReferenceSelection.forChat(profileRefs, dev.flak.ai.data.ChatConfig.of(scope.conversation), hasFace = { it.id !in faceless })
        val identitySet = selection.identity
        val identityRequired = identitySet.primaryFace != null && request.type != "ENVIRONMENT"
        context.trace?.let {
            it.identityRequired = identityRequired
            it.modelSupportsReference = support.name
            it.primaryReferenceId = identitySet.primaryFace?.id.orEmpty()
            it.faceReferenceIds = identitySet.faces.map { f -> f.id }
            it.provider = target.provider.name
            it.model = target.model.id
        }
        // Never "reference dropped → text-to-image → a different person presented as the character".
        if (identityRequired && !acceptsRefs) throw dev.flak.ai.domain.visual.ReferenceNotSupported(target.model.id, compatibleImageModel(target.provider.id))
        val maxRefs = info.maxReferences()
        var refs = if (acceptsRefs) CharacterImagePromptCompiler.pickReferences(request.type, selection) else emptyList()
        // The attachment just promoted above (if any) is now sent as an identity reference in [refs]
        // instead — sending it again here would duplicate the same image in the request.
        val missingUserRefs = context.userReferences.filter { it != promotedAttachment && !java.io.File(it.substringAfter('|')).isFile }
        if (missingUserRefs.isNotEmpty()) throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Обране фото-референс відсутнє на пристрої")
        val requiredUserRefs = context.userReferences.filter { it != promotedAttachment }
        if (requiredUserRefs.size > 3) throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Запит містить більше референсів, ніж FlaK може передати за один раз")
        var userRefs =
            if (acceptsRefs)
                requiredUserRefs
            else emptyList()
        // The user's own reference sets the scene now; the previous shot would pull the old one back.
        var previous = context.previousShot?.takeIf { acceptsRefs && (context.edit || userRefs.isEmpty()) && java.io.File(it.substringAfter('|')).exists() }
        // Within the model's declared reference limit, identity first (primary face, other faces,
        // body), then the user's photos, then the previous shot — never the other way round.
        if (maxRefs != null) {
            var room = maxRefs - if (previous != null && context.edit) 1 else 0
            if (room < 1 && previous != null && context.edit && identityRequired) {
                previous = null
                room = maxRefs
            }
            if (refs.size > room.coerceAtLeast(0))
                throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Модель не вміщує всі активні референси персонажа; виберіть сумісну модель або вимкніть зайві референси")
            room -= refs.size
            userRefs = userRefs.take(room.coerceAtLeast(0))
            room -= userRefs.size
            if (previous != null && !context.edit && room < 1) previous = null
        }
        if (context.requiredPrevious && previous == null)
            // Section 3/4 taxonomy: the explicitly selected base exists but cannot be transported
            // to this model — a reference-transport failure, never "зображення не знайдено".
            throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Обране базове фото не можна передати цій моделі")
        if (userRefs.size != requiredUserRefs.size)
            throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Модель не вміщує всі потрібні фото-референси; виберіть сумісну модель або менше референсів")
        if (context.sourceAssignments.any { (image, _) -> image != previous && image !in userRefs })
            throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Деякі обрані допоміжні фото не вміщуються в референси цієї моделі")
        val identityRefs = refs.filter { it in identitySet.faces || it in identitySet.body }
        val roles = context.referenceRoles
        // What the CURRENT instruction itself supplies (lock extraction or this turn's scene brief)
        // outranks the stored scene: the previous outfit/place/pose must not be asserted alongside it.
        val outfitSuppliedByRequest = lock?.outfit?.isNotBlank() == true || context.update?.clothing?.isNotBlank() == true
        val requestSuppliesScene = outfitSuppliedByRequest ||
            lock?.scene?.isNotBlank() == true || lock?.pose?.isNotBlank() == true ||
            context.update?.location?.isNotBlank() == true || context.update?.posture?.isNotBlank() == true
        // Every image is labelled by what it is for: the face comes only from the identity references.
        val legend =
            CharacterImagePromptCompiler.legend(
                character.name,
                refs,
                identitySet,
                userRefs.size,
                roles.filter { it != dev.flak.ai.domain.visual.ReferenceRole.IDENTITY }.joinToString(", ") { it.label }.ifBlank { "look" } + if (dev.flak.ai.domain.visual.ReferenceRole.IDENTITY in roles) ", and the person in it" else "",
                previous = previous != null && !context.edit,
                previousOutfitOverridden = outfitSuppliedByRequest,
                editBase = previous != null && context.edit,
            )
        val requestedCameraStyle = if (Regex("(?iu)(medium[ -]?format|середньоформат)").containsMatchIn(latestUserText)) "medium-format camera as requested" else ""
        val (prompt, chosen) =
            CharacterImagePromptCompiler.compile(
                identity,
                scene,
                state.snapshot(),
                photoRequest,
                recent,
                custom,
                name = character.name,
                hasReferences = identityRefs.any { it in identitySet.faces } || (userRefs.isNotEmpty() && dev.flak.ai.domain.visual.ReferenceRole.IDENTITY in roles),
                fallbackAppearance = appearanceLines(character),
                styleOverride = context.style,
                change = context.change,
                continuingShot = !context.freshScene,
                shotRelation = context.shotRelation,
                wardrobeRelation = context.wardrobeRelation,
                lock = lock,
                fidelity = context.fidelity,
                legend = legend,
                natural = character.naturalPhoto,
                requestedCameraStyle = requestedCameraStyle,
            )
        // Edit: the previous shot is the image being changed, so it goes first. Otherwise it is a
        // trailing scene hint after the identity references.
        // Identity/consistency controls the model declares; with no way to condition on the face, the
        // canonical description is all there is and nothing claims the identity is guaranteed.
        val controls = if (acceptsRefs) CharacterImagePromptCompiler.identityControls(info, character.id, identityRefs.any { it in identitySet.faces }, repeatShot = context.shotRelation == ShotRelation.SAME_SHOT) else JSONObject()
        val identityMode = CharacterImagePromptCompiler.identityMode(identityRefs.count { it in identitySet.faces }, controls, acceptsRefs)
        if (!scope.conversation.incognito) {
            dev.flak.ai.domain.visual.ImageDebug.line("CHARACTER ID", character.id)
            dev.flak.ai.domain.visual.ImageDebug.line("IDENTITY REFERENCES USED", identityRefs.joinToString { "${it.id}:${it.tagList.joinToString("+") { t -> t.name }}" }.ifBlank { "none" })
            dev.flak.ai.domain.visual.ImageDebug.line("PROVIDER", target.provider.name)
            dev.flak.ai.domain.visual.ImageDebug.line("MODEL", target.model.id)
            dev.flak.ai.domain.visual.ImageDebug.line("IDENTITY MODE", identityMode + (if (identitySet.assumed) " (untagged photo used as face)" else ""))
        }
        val sent = buildList {
            if (previous != null && context.edit) add(previous to "PREVIOUS_SHOT_TO_EDIT")
            refs.forEach {
                val label = if (it == identitySet.primaryFace) "IDENTITY_PRIMARY_FACE" else if (it in identitySet.faces) "IDENTITY_FACE" else if (it in identitySet.body) "IDENTITY_BODY" else CharacterImagePromptCompiler.label(it)
                // A face reference goes as the person only: a screen capture whole sent its interface, text and thumbnails into
                // the photo (Pixel 10, 2026-10-15). The user's file is kept as it is.
                val value = "${it.mime}|${it.path}"
                add((if (label == "IDENTITY_PRIMARY_FACE" || label == "IDENTITY_FACE") referenceStore.identityImage(value) else value) to label)
            }
            userRefs.forEach { add(it to "USER_REFERENCE:" + roles.joinToString("+") { r -> r.name }) }
            if (previous != null && !context.edit) add(previous to "PREVIOUS_SHOT_SCENE_ONLY")
        }
        if (identityRequired && sent.none { it.second == "IDENTITY_PRIMARY_FACE" || it.second == "IDENTITY_FACE" })
            throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Канонічний референс обличчя не ввійшов у запит моделі")
        dev.flak.ai.domain.background.JobLog.event("IMAGE_INPUT_READY", context.trace?.requestId.orEmpty(),
            "model=${target.model.id} modality=image references=${sent.size} appearanceInjected=${characterAppearance(character).isNotBlank()} transport=${when { sent.isEmpty() -> "none"; info.api == dev.flak.ai.domain.ModelApi.CHAT -> "image_url"; target.provider.baseUrl.contains("openrouter.ai") -> "input_references"; else -> "multipart" }}")
        val sourceGuide = if (context.requiredPrevious) context.sourceAssignments.joinToString(" ", prefix = "\nEdit source assignments: Image 1 is the primary edit base. ") { (image, field) ->
            val index = sent.indexOfFirst { it.first == image } + 1
            "Use $field only from reference image $index; preserve the base for other features."
        } else ""
        context.trace?.let { t ->
            t.referenceIds = sent.map { (value, label) -> refs.firstOrNull { "${it.mime}|${it.path}" == value || IdentityImage.sourceName(value.substringAfter('|')) == java.io.File(it.path).nameWithoutExtension && label.startsWith("IDENTITY") }?.id ?: if (label.startsWith("USER_REFERENCE")) "user_reference" else "previous_shot" }
            t.identityContext =
                listOf(
                    "name: ${character.name}",
                    "identity references: " + identityRefs.joinToString { "${it.id}${if (it == identitySet.primaryFace) " (PRIMARY FACE)" else if (it in identitySet.faces) " (FACE)" else " (BODY)"}" }.ifBlank { "none" },
                    listOf(identity.face, identity.eyes, identity.skin, identity.body, identity.features, identity.hair).filter { it.isNotBlank() }.joinToString("; ").ifBlank { "no text description" },
                ).joinToString("\n")
            t.sceneContext = scene.toJson().apply { remove("updated") }.toString()
            t.negativePrompt = lock?.avoid?.joinToString(", ").orEmpty()
        }
        // The structured scene is authoritative. Include the current turn's literal wording only
        // when that turn independently asks for an image; an incidental discussion of a photo
        // must never be smuggled into the provider prompt as a new scene instruction.
        // The compiler above still resolves the visual scene and the metadata saved with the shot.
        // Do not send its verbose working draft to a third-party image provider: visualCanon may
        // contain an entire JSON design sheet, and custom Character instructions can contain
        // private conversation context. The provider needs only this turn, the references and a
        // small, explicitly visual continuity packet.
        // IMG-56 (the user, 2026-10-21: «у чаті персонажа вибраний пресет (CUSTOM) замінює рядок «Стиль фото» персонажа, а
        // «Невимушений момент» діє й тоді, коли бриф пише Composition. AUTO лишається як зараз.»). A style the request names in words
        // (context.style) still wins over the selected preset.
        val presetStyle = if (context.style == null && context.preset.mode == dev.flak.ai.domain.visual.PresetMode.CUSTOM)
            dev.flak.ai.domain.visual.ImagePresetCompiler.styleLine(context.preset.presets, selfie = photoRequest.capture == PhotoCapture.SELFIE) else null
        val providerPrompt = characterPhotoInput(
            name = character.name,
            identity = identity,
            scene = scene,
            request = photoRequest,
            // The resolved action authorizes this turn, including short follow-ups such as
            // "from the other side" which the standalone keyword router cannot recognize.
            // Only what the turn asks of her picture: «Я зараз на кухні в червоній сорочці» is the user, not the photo (Speakers).
            currentRequest = dev.flak.ai.domain.visual.Speakers.aboutCharacter(latestUserText, dev.flak.ai.domain.visual.Speakers.Speaker.USER).takeIf { userAction }.orEmpty(),
            referenceLabels = sent.map { it.second },
            freshScene = context.freshScene,
            shotRelation = context.shotRelation,
            wardrobeRelation = context.wardrobeRelation,
            style = context.style ?: identity.preferredStyle,
            natural = character.naturalPhoto,
            avoid = lock?.avoid.orEmpty(),
            legend = legend,
            change = context.change,
            framing = requestedCameraStyle.ifBlank {
                lock?.framing?.takeIf { it.isNotBlank() }?.let { "phone photo, $it" }
                    ?: if (context.shotRelation == ShotRelation.SAME_SHOT) recent.firstOrNull()?.camera.orEmpty() else ""
            },
            expression = scene.emotional.ifBlank { lock?.expression.orEmpty() },
            expressionLocked = lock != null && !lock.isEmpty,
            fidelity = context.fidelity,
            sourceGuide = sourceGuide,
            requestSuppliesScene = requestSuppliesScene,
            cast = context.cast,
            presetStyle = presetStyle,
        )
        // The request reaches the generator as typed; only the minor guard can stop it (docs/CONTENT_POLICY.md).
        val normalizedPrompt = dev.flak.ai.domain.adult.GenerationPromptNormalizer.normalize(providerPrompt,
            minorPossible = context.signals.minorPossible ||
                dev.flak.ai.domain.visual.Signals.forCharacter(listOf(latestUserText), character).minorPossible)
        if (normalizedPrompt.forbidden) throw dev.flak.ai.domain.adult.AdultGenerationRefused()
        val autonomousPrompt = if (initiatedBy == "character") dev.flak.ai.domain.visual.AutonomousPhotoSafety.initial(normalizedPrompt.text, scene.clothing.isNotBlank()) else normalizedPrompt.text
        val result =
            dev.flak.ai.domain.visual.generateAdapted(
                images,
                autonomousPrompt,
                sent.map { it.first },
                CharacterImagePromptCompiler.parameters(character.photoQuality, request.type, info).also { p -> controls.keys().forEach { k -> p.put(k, controls.get(k)) } },
                sent.map { it.second },
                target.provider to target.model,
                // A proactive Character photo is not a user's consent to a second paid attempt.
                if (userAction) context.adaptation else dev.flak.ai.domain.visual.AdaptationMode.SAFE,
                context.signals,
                lock,
                ephemeral = scope.conversation.incognito,
                trace = context.trace,
                autonomousPhoto = initiatedBy == "character",
                preset = context.preset,
                presetInPrompt = presetStyle != null,
                modelInfo = info,
                edit = context.edit,
                userRequest = latestUserText,
            )
        val generated = result.images
        generated.forEach { g ->
            characters.save(
                CharacterPhoto(
                    imageId = g.id,
                    characterId = character.id,
                    conversationId = scope.conversation.id,
                    photoType = request.type,
                    scene = request.scene,
                    outfit = scene.clothing,
                    location = scene.location,
                    pose = chosen["action"].orEmpty(),
                    camera = chosen["camera"].orEmpty(),
                    gaze = chosen["gaze"].orEmpty(),
                    purpose = request.purpose,
                    initiatedBy = initiatedBy,
                    promptVersion = CharacterImagePromptCompiler.VERSION,
                    referenceIds = JSONArray(refs.map { it.id }).toString(),
                    instructionVersion = character.instructionVersion,
                )
            )
        }
        // Scene is committed by VisualEngine together with this turn's successful snapshot. A
        // cancellation during provider decode must not change the Character's shared reality.
        // The character HAS a face reference, but this image model cannot take a reference image at
        // all (acceptsRefs is false): identity falls back to a text description only, silently, from
        // the user's point of view, unless the model is told to say so. Never phrased as a guarantee.
        val identityDroppedByModel = !acceptsRefs && identitySet.primaryFace != null
        val note =
            "The photo is attached to your message; refer to it naturally, do not describe it as an image file." +
                // Only possible for a photo without the character (ENVIRONMENT); a photo OF the
                // character with an unsupported model never gets here (ReferenceNotSupported).
                if (identityDroppedByModel) " Note: the current image model cannot use ${character.name}'s reference photo, only a text description, so the result may not match ${character.name}'s actual face — say so plainly if the user asks or expects the same face, do not claim it is guaranteed." else ""
        return PhotoOutcome(
            generated.map { "${it.mime}|${it.path}" },
            JSONObject().put("status", "sent").put("count", generated.size).put("shown", "${request.type.lowercase()}: ${request.scene}").put("note", note).toString(),
            imageIds = generated.map { it.id },
            prompt = result.finalPrompt,
            referenceIds = sent.map { (value, label) -> refs.firstOrNull { "${it.mime}|${it.path}" == value }?.id ?: if (label.startsWith("USER_REFERENCE")) "user_reference" else "previous_shot" },
            scene = scene,
            provider = target.provider.name,
            model = target.model.id,
            style = chosen["style"].orEmpty(),
            adaptation = result.adaptation,
            userReferencesSent = userRefs.size,
            // Every image sent, the previous photo included (edit base or scene), not only the profile references.
            referenceTags = ReferenceSelection.tagCounts(refs) + (if (userRefs.isNotEmpty()) mapOf("USER_REFERENCE" to userRefs.size) else emptyMap()) +
                (if (sent.any { it.second.startsWith("PREVIOUS_SHOT") }) mapOf("PREVIOUS_IMAGE" to 1) else emptyMap()),
            identity =
                JSONObject()
                    .put("characterId", character.id)
                    .put("mode", identityMode)
                    .put("references", JSONArray(identityRefs.map { it.id }))
                    .put("referenceNames", JSONArray(identityRefs.map { it.name.ifBlank { it.id } }))
                    .put("referenceCount", sent.size)
                    .put("controls", controls)
                    .put("assumed", identitySet.assumed)
                    .put("guaranteed", false)
                    .put("droppedByModel", identityDroppedByModel),
            // True whenever this photo could not be identity-anchored: no reference exists yet, or one
            // exists but this image model cannot accept it (see "droppedByModel" above for which).
            noFaceReference = identitySet.primaryFace == null || identityDroppedByModel,
        )
    }
}

private val photoDiscussion = Regex("(?iu)(розбер[іие]м[оі]ся|розбер[іие]ться|поговор[іи]мо|обговор[іи]мо|аналіз|чому|поясни|що не так|discuss|analy[sz]e|why did)")
private val explicitPhotoAction = Regex("(?iu)(зроби|створи|згенеруй|намалюй|зміни|відредагуй|перероби|make|create|generate|draw|edit|change)")

internal fun isExplicitImageRequestText(text: String, edit: Boolean = false): Boolean =
    text.isNotBlank() && (!photoDiscussion.containsMatchIn(text) || explicitPhotoAction.containsMatchIn(text)) &&
    dev.flak.ai.domain.visual.MultimodalIntentRouter.route(
        text,
        dev.flak.ai.domain.visual.RouterContext(
            type = dev.flak.ai.data.ConversationType.CHARACTER,
            hasActiveImage = edit,
            activeImageIsCharacter = edit,
        ),
    ).intent.isImage

/** User-authored appearance from legacy fields, even when native image references are present. */
fun appearanceLines(character: Character): String {
    val cue = Regex("(?iu)(волос|очі|очима|зріст|обличч|шкір|блондин|брюнет|рудa|руда|веснян|статур|фігур|hair|eyes|tall|short|face|skin|blonde|brunette|freckles|build|appearance|зовніш|виглядає|looks)")
    val profileIdentity = CharacterProfile.parse(character.profile).identity
    return identityOnlyLines(listOf(character.canon, character.description, profileIdentity).filter(String::isNotBlank).joinToString(". "))
        .split(". ").filter { cue.containsMatchIn(it) }.distinct().joinToString(". ")
}

/** Only visual fields are shared with a media provider; never the character biography or chat. */
fun characterAppearance(character: Character): String {
    val identity = VisualIdentity.parse(character.visualIdentity)
    return conciseAppearance(identity, 900)
}

/**
 * Each saved field with its name (IMG-63, frozen pipeline with the user's permission): Ksyusha's «зелені.; природна.; струнка;
 * пишні груди.» left the brief to guess which was her eyes, and the generator got the bare words when the brief wrote no look.
 */
private fun conciseAppearance(identity: VisualIdentity, limit: Int): String =
    listOf("face" to identity.face, "eyes" to identity.eyes, "skin" to identity.skin, "body" to identity.body,
        "features" to identity.features, "hair" to identity.hair)
        .map { (name, value) -> value.trim().trimEnd('.', ' ').let { if (it.isBlank()) it else "$name: $it" } }
        .plus(listOf(identityOnlyLines(identity.defaultAppearance), identityOnlyLines(identity.visualCanon)))
        .map(String::trim).filter(String::isNotBlank).distinct()
        .flatMap { it.split(';') }.map(String::trim).filter(String::isNotBlank)
        .fold(mutableListOf<String>()) { kept, part ->
            val room = limit - kept.joinToString("; ").length - if (kept.isEmpty()) 0 else 2
            if (room > 0) kept.add(part.take(room))
            kept
        }.joinToString("; ")

/** Allowlisted visual fields only, never the serialized state or its non-visual metadata. */
internal fun visualSceneSummary(scene: VisualScene): String {
    fun cut(value: String) = wholeWords(value.trim(), SCENE_VALUE_LIMIT)
    // The scene brief often writes the same words for action and pose: said once, as the pose.
    val action = cut(scene.action).takeUnless { it.equals(cut(scene.posture), ignoreCase = true) }.orEmpty()
    return listOf("place" to cut(scene.location), "action" to action, "outfit" to cut(scene.clothing),
        "pose" to cut(scene.posture), "props" to cut(scene.heldObjects), "light" to cut(scene.lighting))
        .filter { it.second.isNotBlank() }.joinToString("; ") { (key, value) -> "$key: $value" }
}

private const val SCENE_VALUE_LIMIT = 140

/** At most [limit] characters, cut at a word: «shot from t» lost «from the side» (Pixel 10 rc.9). */
internal fun wholeWords(text: String, limit: Int): String =
    if (text.length <= limit) text else text.take(limit).substringBeforeLast(' ').trimEnd(',', ';', ' ')


/** The exact, small text packet sent with the selected image references. */
/** A composition that is a shot of her reflection. */
private val MIRROR_SHOT = Regex("(?iu)(mirror|дзеркал|зеркал)")

/** The phone a value names: in a front-camera selfie it is the camera, said by the Capture line only (IMG-57). */
private val PHONE = Regex("(?iu)\\b(phone|smartphone|cellphone)s?\\b")

/**
 * [text] without its clauses that name the phone. Backup 2026-10-22 05:08, Ksyusha: the brief put her selfie's phone in her pose
 * («phone raised at arm's length a little above eye level») and her hands («phone in one hand»), and the generator drew her taking
 * a selfie, seen from the side, or a second phone in her free hand.
 */
internal fun withoutThePhone(text: String): String =
    Regex("[^,;]+[,;]?").findAll(text).map { it.value }.filterNot { PHONE.containsMatchIn(it) }
        .joinToString("").trim().trimEnd(',', ';').trim()

/** The front camera's view of a selfie that is not a mirror shot, and what it never is (IMG-57). */
private const val SELFIE_VIEW = "the front camera in front of her face: her face and upper body toward the lens in a close or medium shot, looking into it or at the screen; never a view of her from the side, from behind or from a distance holding a phone"

/** A composition that puts the camera above or below her: the height is the request's own (IMG-58). */
private val CAMERA_ABOVE_OR_BELOW = Regex("(?iu)(above|overhead|from below|below her|low[- ]angle|high[- ]angle|top[- ]down|bird'?s[- ]eye|worm'?s[- ]eye|looking (?:down|up) at|floor[- ]level|ground[- ]level|from the floor|зверху|згори|знизу|з висок|з висоти|сверху|снизу)")

internal fun characterPhotoInput(
    name: String,
    identity: VisualIdentity,
    scene: VisualScene,
    request: PhotoRequest,
    currentRequest: String,
    referenceLabels: List<String>,
    freshScene: Boolean,
    shotRelation: ShotRelation,
    wardrobeRelation: WardrobeRelation = WardrobeRelation.KEEP,
    style: String,
    natural: Boolean,
    avoid: List<String>,
    legend: String = "",
    change: String = "",
    framing: String = "",
    expression: String = "",
    expressionLocked: Boolean = false,
    fidelity: dev.flak.ai.domain.visual.FidelityMode = dev.flak.ai.domain.visual.FidelityMode.BALANCED,
    sourceGuide: String = "",
    requestSuppliesScene: Boolean = false,
    cast: PhotoCast? = null,
    /** IMG-56: the chat's selected presets' style line, said in place of hers ([ImagePresetCompiler.styleLine]). */
    presetStyle: String? = null,
): String = buildString {
    val environment = request.type == "ENVIRONMENT"
    val mirror = request.type == "MIRROR" || MIRROR_SHOT.containsMatchIn(cast?.composition.orEmpty())
    // IMG-57: a selfie that is not a mirror shot is her front camera's own view. The phone that takes it is said once, by the
    // Capture line; in her pose, her hands or the change it was a phone the generator drew, and someone else's view of her.
    val frontCamera = request.capture == PhotoCapture.SELFIE && !mirror
    fun shown(value: String) = if (frontCamera) withoutThePhone(value) else value
    if (environment) {
        if (name.isNotBlank()) append("Photo taken by ").append(name.trim()).append(".\n")
    } else {
        // The face comes only from the identity references; the full device-proven identity lock
        // stays in the compact packet — it is the similarity guarantee between frames.
        val faceReference = referenceLabels.any { it.startsWith("IDENTITY_") } ||
            referenceLabels.any { it.startsWith("USER_REFERENCE:") && it.substringAfter(':').contains("IDENTITY") }
        // Identity is said once here; the reference legend below only says which image is the face.
        append("Subject: ").append(name.trim().ifBlank { "the character" })
        cast?.person?.takeIf { it.isNotBlank() }?.let { append(", ").append(it.trim().trimEnd('.')) }
        // A native face reference carries the detailed identity. Without one, use only a bounded
        // description from the dedicated visual profile; do not export Character canon/profile/chat.
        // Her saved look in English when the brief gave it, else as typed (the user, 2026-10-19: «опис йде генератору англійською»).
        val conciseAppearance = cast?.appearance?.takeIf { it.isNotBlank() } ?: conciseAppearance(identity, if (faceReference) 300 else 900)
        // The reference gives the face only; her body is the profile's (the user, 2026-10-19: «з референсів брати лише обличчя, фігура
        // й тіло — з мого опису в профілі»): «same … build» copied a slim reference selfie over «великі груди».
        // The reference gives who she is, never how she looks at this moment (the user, 2026-10-20: «з референсів бери лише
        // ідентичність …, а вираз, погляд, поворот голови й світло на обличчі — з моменту цього фото»): «the face may not [change]»
        // brought the reference's closed-lip half smile and head tilt into the photos of 03:16 and 03:24 (IMG-52).
        if (faceReference)
            append(" — her face exactly as in the face reference images: same face shape, features, eye colour, skin tone and apparent age; the reference images give only her face")
                .append(if (conciseAppearance.isNotBlank()) ", her body, figure and proportions are as Appearance below says" else "")
                .append("; her expression, gaze, head angle and facial lighting are this photo's, not the references'")
                .append("; outfit, hair, pose, light, background and camera angle may change")
        // «As described below» only when something is (the user's permission, 2026-10-18, docs/PHOTO_FREEZE.md).
        else if (conciseAppearance.isNotBlank()) append(" — the same person and face in every photo, as described below")
        append(".\n")
        if (conciseAppearance.isNotBlank()) append("Appearance: ").append(conciseAppearance).append(".\n")
    }
    val sceneShown = if (frontCamera) scene.copy(action = shown(scene.action), posture = shown(scene.posture), heldObjects = shown(scene.heldObjects)) else scene
    if (currentRequest.isNotBlank()) append("Current request: ").append(currentRequest.trim()).append('\n')
    // Said once: the brief's activity is both the visual request and the scene's action (7.0.9 backup: 21:28 had it twice).
    else if (shown(request.scene).isNotBlank() && !shown(request.scene).trim().equals(sceneShown.action.trim(), ignoreCase = true))
        append("Current visual request: ").append(shown(request.scene).trim()).append('\n')
    // Per-image roles: the model must know which reference is the face and which is only a look.
    if (legend.isNotBlank()) append(legend.trim()).append('\n')
    else if (referenceLabels.isNotEmpty()) {
        append("References: ")
        append(referenceLabels.mapIndexed { index, label ->
            "${index + 1}=" + when {
                label == "IDENTITY_BODY" -> "character body proportions"
                label.startsWith("IDENTITY_") -> "character identity"
                label == "PREVIOUS_SHOT_TO_EDIT" -> "primary edit base"
                label.startsWith("PREVIOUS_SHOT") -> "previous scene only, not face or skin tone"
                else -> "requested visual reference (${label.substringAfter(':', "look").lowercase()})"
            }
        }.joinToString(", ")).append(".\n")
    }
    if (shown(change).isNotBlank()) append("Requested for this photo: ").append(shown(change).trim()).append('\n')
    // The shot the request asks for: where the camera is and what the picture is centred on (PhotoCast.composition).
    cast?.composition?.takeIf { it.isNotBlank() && !environment }?.let {
        append("Composition: ").append(it.trim().take(400)).append(". This is what the photo shows and from where; it outranks the defaults below.\n")
    }
    val summary = visualSceneSummary(sceneShown)
    if (summary.isNotBlank()) append(if (freshScene) "Current scene: " else "Scene continuity: ")
        .append(summary).append(". Latest request overrides these defaults.\n")
    if (!freshScene) when (shotRelation) {
        ShotRelation.SAME_SHOT -> append("Repeat the previous photographic moment: the same pose, outfit, place, light and framing as the previous photo in this chat; change only what the current request asks.\n")
        ShotRelation.ANOTHER_ANGLE -> append("The same moment as the previous photo, seen from another camera angle: keep the pose, outfit, place, light and objects; only the viewpoint and framing change.\n")
        // Her identity is the Subject line's; the composition outranks the defaults on its own line.
        ShotRelation.ANOTHER_FRAME -> append("Another natural moment in the current scene: keep the place and the objects in it; ")
            .append(if (cast?.composition.isNullOrBlank()) "the pose, expression, gaze, hands, framing and camera angle may vary naturally.\n"
                else "follow the composition above.\n")
        else -> append(
            // Transient scene state (outfit, pose, place) never outranks the latest request: when
            // the current instruction names one, the previous photo's version must not be sent.
            if (requestSuppliesScene) "Same moment as the previous photo in this chat; the clothing, place and pose stated in the latest request override the previous photo's.\n"
            else "Same moment and place as the previous photo in this chat; keep the outfit, hair, room and objects unless stated otherwise.\n"
        )
    }
    if (!environment) when (wardrobeRelation) {
        WardrobeRelation.FLEXIBLE -> append("Wardrobe may vary naturally for this new frame; do not copy the previous outfit merely for identity continuity.\n")
        WardrobeRelation.CHANGE -> append("The outfit must visibly differ from the previous photo; keep the latest requested wardrobe direction and do not add coverage by default.\n")
        else -> Unit
    }
    when (request.capture) {
        // A mirror selfie is her reflection, not the front camera at arm's length: Pixel 10 rc.24 23:41 sent «full-length mirror
        // selfie» in the composition next to «front camera at arm's-length» (the user's permission, docs/PHOTO_FREEZE.md).
        // One hand is the phone's, the other her only free one (the user, 2026-10-19: «селфі а не 3 руки»). IMG-57 (the user,
        // 2026-10-22: «результат виглядав як фотографія, зроблена самою фронтальною камерою телефона … телефон і рука зазвичай не
        // видні в кадрі … Залиш окрему логіку для селфі в дзеркалі»): «one hand holding the phone» was a phone the generator drew,
        // and her seen from the side taking a selfie (21:28–21:32). The picture is the camera's own view; a mirror shows the phone.
        PhotoCapture.SELFIE -> if (mirror)
            append("Capture: MIRROR SELFIE — her phone's view of a mirror: her reflection, the phone in one hand held toward the mirror and showing in it, her other hand the only free one; the reflection matches her pose, the light and the room behind her; no separate photographer.\n")
            else append("Capture: SELFIE — her front camera's own view from arm's length at her eye level; the phone and its hand are out of the picture, her other hand the only free one.\n")
        PhotoCapture.CHARACTER_HOLDING_PHONE -> append("Capture: CHARACTER_HOLDING_PHONE — a separate camera shows the character holding a phone; not a selfie.\n")
        // One owner of how the photo is taken: when the brief read who takes it, «Point of view» below says it. Both together told
        // the generator «no phone» and «she takes it with the phone set up», and Yulia's photo came with a phone on a stand in it.
        PhotoCapture.PHOTO_OF_CHARACTER -> if (cast?.takenBy.isNullOrBlank()) append("Capture: PHOTO_OF_CHARACTER — taken from outside the scene; not a selfie, no phone unless requested.\n")
        PhotoCapture.ENVIRONMENT -> Unit
    }
    // Who is in the frame and who does what in it, as the brief read the scene (PhotoCast): the action and pose above are hers,
    // and only the people it names are with her. Said only when the brief said it: no fixed rule on how many people a photo has.
    if (cast != null && !environment) {
        val subject = name.trim().ifBlank { "the character" }
        append("Who is in the photo: ").append(subject).append(" — the action, pose and objects above are ").append(subject).append("'s own")
        if (cast.others.isBlank()) append("; no one else is in the frame") else append("; also in the frame: ").append(cast.others.trim().take(300))
        append(".\n")
        when (cast.takenBy) {
            "USER" -> append("Point of view: the user takes this photo of ").append(subject).append("; the user is behind the camera, not in the frame.\n")
            "OTHER" -> append("Point of view: ").append(cast.takenByWho.ifBlank { "someone else present" }).append(" takes this photo; they are behind the camera, not in the frame.\n")
            "UNSEEN" -> append("Point of view: an unseen photographer; nobody in the frame holds the camera.\n")
            // A selfie's own Capture line says whose camera it is.
            "SELF" -> if (request.capture != PhotoCapture.SELFIE) append("Point of view: ").append(subject)
                .append(" takes this photo herself with the phone propped up or on a timer outside the frame (in a mirror shot it shows only in the mirror); not held at arm's length, and no phone or stand in the picture.\n")
        }
    }
    // IMG-58 (the user, 2026-10-22: «фото ксюші вигляд мають наче я фоткаю її з висока»; at 21:42 «я прямо стою не зверху»): of seven
    // photos the user took in the yard four came from above — «at chest height» (whose chest?) and «chin slightly lifted toward the
    // camera». Someone else's camera is at her height unless the request or its composition puts it above or below her.
    if (!environment && request.capture != PhotoCapture.SELFIE && !CAMERA_ABOVE_OR_BELOW.containsMatchIn(cast?.composition.orEmpty() + " " + currentRequest))
        append("Camera height: at her eye level or lower, never looking down at her.\n")
    // "phone photo, selfie" under a SELFIE capture says nothing the capture line did not.
    val framingRepeatsCapture = request.capture == PhotoCapture.SELFIE &&
        framing.lowercase().replace("phone photo", "").replace(",", "").trim() in setOf("", "selfie")
    // IMG-57: what her front camera sees, said in full where the generator takes it; a generator with a short prompt limit keeps
    // the Capture line and may leave this out (ImagePromptBudget: «Camera» is useful, not required).
    val camera = listOfNotNull(framing.trim().takeIf { it.isNotBlank() && !framingRepeatsCapture },
        SELFIE_VIEW.takeIf { frontCamera }).joinToString("; ")
    if (camera.isNotBlank()) append("Camera: ").append(camera).append(".\n")
    // Her face is in the photo only when the request or its composition shows it: an expression line asked for a face, and a
    // request for her back came with her face turned to the camera (the user, 2026-10-15: «це не обов'язково, якщо я цього не прошу»).
    if (!environment && cast?.faceInFrame == false) append("Her face is not in this photo unless the composition shows it.\n")
    if (!environment && cast?.faceInFrame != false) {
        val shown = expression.trim()
        if (shown.isNotBlank()) append("Expression: ").append(shown)
            .append(if (expressionLocked) " (expression only; it does not change the outfit, place or light)" else "").append('\n')
    }
    append("Style: ").append(presetStyle?.let { "$it." } ?: CharacterImagePromptCompiler.style(style, natural)).append('\n')
    if (!environment) append("Anatomy: ").append(CharacterImagePromptCompiler.ANATOMY).append('\n')
    if (avoid.isNotEmpty()) append("Do not show: ").append(avoid.take(8).joinToString(", ")).append(".\n")
    when (fidelity) {
        dev.flak.ai.domain.visual.FidelityMode.STRICT -> append("Follow this description and the reference images literally: keep the stated clothing, place, light, props and framing; add nothing that was not asked for.\n")
        dev.flak.ai.domain.visual.FidelityMode.CREATIVE -> append("Details that are not stated may be interpreted freely.\n")
        else -> Unit
    }
    if (sourceGuide.isNotBlank()) append(sourceGuide.trim()).append('\n')
}.trim()

data class CharacterVideoInput(val prompt: String, val references: List<CharacterReference>, val transport: String,
    val appearanceInjected: Boolean, val currentReferences: List<String> = emptyList())

internal fun videoReferenceTransport(info: ModelInfo, count: Int): String = when {
    count == 0 -> "TEXT"
    info.param("input_references") != null || info.raw.optBoolean("supported_input_references") -> "INPUT_REFERENCES"
    info.raw.optJSONArray("supported_frame_images")?.let { values ->
        (0 until values.length()).any { values.optString(it) == "first_frame" }
    } == true -> "FIRST_FRAME"
    info.capabilities.vision -> "INPUT_REFERENCES"
    else -> "TEXT"
}

/** Build video input from this character only; never infer looks from the name or another chat. */
fun characterVideoInput(character: Character, request: String, allReferences: List<CharacterReference>, info: ModelInfo,
    scene: VisualScene = VisualScene(), currentReferences: List<String> = emptyList()): CharacterVideoInput {
    val appearance = characterAppearance(character)
    val style = VisualIdentity.parse(character.visualIdentity).preferredStyle
    val refs = allReferences.filter { !it.isDocument && it.enabled }
        .sortedWith(compareBy<CharacterReference> { if (it.role == "PRIMARY") 0 else 1 }.thenBy { it.sortOrder }.thenBy { it.created })
    val transport = videoReferenceTransport(info, refs.size + currentReferences.size)
    if (currentReferences.isNotEmpty() && transport == "TEXT")
        throw IllegalStateException("Ця відеомодель не підтримує потрібні фото-референси")
    if (refs.isNotEmpty() && transport == "TEXT" && appearance.isBlank())
        throw IllegalStateException("Ця відеомодель не підтримує референси, а опис зовнішності персонажа порожній")
    // Every OpenRouter video model takes at most a first frame. The character's own references are
    // ordered PRIMARY first, so that one becomes the frame; only an image attached to this request
    // that would compete with the character's references is a real loss and is refused.
    if (transport == "FIRST_FRAME" && currentReferences.isNotEmpty() && refs.size + currentReferences.size > 1)
        throw IllegalStateException("Ця відеомодель підтримує лише один кадр, але персонаж має кілька активних референсів")
    val transported = when (transport) {
        "INPUT_REFERENCES" -> refs
        "FIRST_FRAME" -> refs.take(1)
        else -> emptyList()
    }
    val prompt = buildString {
        append("Subject: ").append(character.name).append(".\n")
        if (appearance.isNotBlank()) append("Appearance: ").append(appearance).append(".\n")
        append("Current request: ").append(request.trim()).append("\n")
        val summary = visualSceneSummary(scene)
        if (summary.isNotBlank()) append("Visual context: ").append(summary)
            .append(". Latest request overrides these defaults.\n")
        if (style.isNotBlank()) append("Style: ").append(style).append("\n")
        if (transported.isNotEmpty()) append("Keep the character's identity consistent with the provided reference image(s).\n")
        if (currentReferences.isNotEmpty()) append("The last ").append(currentReferences.size)
            .append(" reference image(s) are the current request's scene/frame, not a replacement character identity.\n")
    }.trim()
    return CharacterVideoInput(prompt, transported, transport, appearance.isNotBlank(), currentReferences)
}

/** Freeform legacy descriptions may mix stable facial traits with an old outfit or location. */
private fun identityOnlyLines(raw: String): String {
    // Some imported visual profiles store a complete design document as JSON. Splitting that
    // JSON on punctuation leaked scene, outfit, camera and even unrelated metadata into the
    // image prompt. Read its own short identity anchor, or only stable visual sections.
    if (raw.trimStart().startsWith('{')) {
        val root = runCatching { JSONObject(raw) }.getOrNull()
        if (root != null) {
            val visual = root.optJSONObject("character_design") ?: root
            val anchor = visual.optJSONObject("prompt_anchor")?.optString("short_identity_description").orEmpty().trim()
            if (anchor.isNotBlank()) return anchor.take(700)
            val traits = mutableListOf<String>()
            fun collect(value: Any?) {
                when (value) {
                    is JSONObject -> value.keys().forEach { key ->
                        if (key !in setOf("avoid", "retouching", "preserve", "identity_priority", "preserve_face_across_generations"))
                            collect(value.opt(key))
                    }
                    is String -> value.trim().takeIf { it.isNotBlank() }?.let { traits += it }
                }
            }
            listOf("identity", "face", "skin", "hair", "body").forEach { collect(visual.opt(it)) }
            return traits.distinct().joinToString("; ").take(900)
        }
    }
    val identity = Regex("(?iu)(волос|очі|очима|зріст|обличч|шкір|блондин|брюнет|рудa|руда|веснян|статур|фігур|hair|eyes|height|face|skin|blonde|brunette|freckles|build|appearance)")
    val scene = Regex("(?iu)(білизн|бралет|трус|прозор|одяг|сукн|ліжк|вікн|телефон|поз[аи]|освітлен|lingerie|bralette|panties|sheer|transparent|outfit|wearing|clothing|bed|window|phone|pose|lighting|camera|f/?8|medium.format)")
    return raw.split('\n', '.', ';', ',').map(String::trim).filter { it.isNotBlank() && identity.containsMatchIn(it) && !scene.containsMatchIn(it) }.distinct().joinToString(". ")
}

/** No image model is resolved for this conversation (character → project → app). */
class NoImageModel : IllegalStateException("Модель генерації зображень недоступна. Оберіть модель зображень.")
