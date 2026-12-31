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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun <A, B> runPreflightInParallel(
    first: suspend () -> A,
    second: suspend () -> B,
): Pair<A, B> = coroutineScope {
    val a = async(Dispatchers.IO) { first() }
    val b = async(Dispatchers.IO) { second() }
    a.await() to b.await()
}

internal suspend fun <A, B, C> runPreflightInParallel(
    first: suspend () -> A,
    second: suspend () -> B,
    third: suspend () -> C,
): Triple<A, B, C> = coroutineScope {
    val a = async(Dispatchers.IO) { first() }
    val b = async(Dispatchers.IO) { second() }
    val c = async(Dispatchers.IO) { third() }
    Triple(a.await(), b.await(), c.await())
}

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

    /**
     * What is in her hands, for every reader of the photo (IMG-81): [heldObjects] as the brief wrote it, or nothing when it says her
     * hands are free. The raw value stays so that a frame saying «none — her hands are free» still replaces the previous frame's object.
     */
    val held: String get() = heldObjects.takeIf(::holdsSomething).orEmpty()

    val isEmpty
        get() = listOf(location, clothing, hair, accessories, lighting, action, posture, heldObjects, nearbyObjects, time, physical, emotional).all { it.isBlank() }

    /**
     * IMG-117: this scene at another place than [previous]'s keeps none of what [previous] said of its own place in the same words —
     * its light, her action there, the things around her. 12.11 on 8.5.8, «Фото в роздягальні»: the brief moved her to a changing room
     * and the prompt still said «evening daylight from the small high window …, the bare bulb overhead» of the room before, under
     * «Same place, a new moment». A value the brief wrote for the new place stays. The old light is the old light also as the lock
     * restates it, with the time after it («the bare bulb overhead, evening»): the user's «в повний зріст» kept the bulb in the
     * changing room that way.
     */
    fun leftBehind(previous: VisualScene): VisualScene =
        if (!movedFrom(previous)) this
        else copy(
            lighting = lighting.takeUnless { it.equals(previous.lighting, ignoreCase = true) || restatesLight(it, previous) }.orEmpty(),
            action = action.takeUnless { it.equals(previous.action, ignoreCase = true) }.orEmpty(),
            nearbyObjects = nearbyObjects.takeUnless { it.equals(previous.nearbyObjects, ignoreCase = true) }.orEmpty(),
            clothing = if (isPublicPlace(location) && isPrivateIntimateClothing(clothing) &&
                (clothing.equals(previous.clothing, ignoreCase = true) || isPrivateIntimateClothing(previous.clothing))) "" else clothing,
        )

    /** [light] is [previous]'s light with a time after it, as `AttributeLock` says a stored light. */
    private fun restatesLight(light: String, previous: VisualScene): Boolean {
        val old = previous.lighting.trim()
        if (old.isBlank() || !light.startsWith("$old, ", ignoreCase = true)) return false
        val rest = light.substring(old.length + 2).trim()
        return rest.equals(time.trim(), ignoreCase = true) || rest.equals(previous.time.trim(), ignoreCase = true)
    }

    /**
     * Whether this scene is at another place than [previous]'s. «bathroom» and «bathroom after a shower», «in bed» and «on the bed»,
     * «at home» and «her apartment» are one place said twice; «a storage room» and «a changing room» share only «room», a word any
     * place has, and are two (the old place's bulb and «Same place» went into the changing room). Neither saying which place it is
     * («near the window», «inside») is no move; one naming a place where the other only said home or nothing is one, unless both
     * are at home («home, on the couch» and «at home»).
     */
    fun movedFrom(previous: VisualScene): Boolean {
        if (location.isBlank() || previous.location.isBlank() || location.trim().equals(previous.location.trim(), ignoreCase = true)) return false
        val now = placeWords(location)
        val before = placeWords(previous.location)
        return when {
            now.isNotEmpty() && before.isNotEmpty() -> now.none { a -> before.any { b -> samePlaceWord(a, b) } }
            now.isEmpty() && before.isEmpty() -> false
            else -> !(atHome(location) && atHome(previous.location))
        }
    }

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
     * and with it the composition yesterday's photos had there, and «[приватна репліка вилучена]» came as her back, her face or a selfie.
     */
    val composition: String = "",
    /** Whether her face is in this photo: only when the request or the composition shows it; null when not said. */
    val faceInFrame: Boolean? = null,
    /**
     * Who the character is as a visible person («a young adult woman»), as her name, her own lines and the conversation show
     * (5.0.0-rc.9). The image model reads neither Cyrillic names nor the chat: Pixel 10 rc.5 08:37, Character 1 with an empty visual
     * profile and only a face crop as reference, «no top, close-up centred on her chest» came as her head on a man's torso.
     */
    val person: String = "",
    /** Her saved appearance in English, as the brief wrote it from the profile (6.0.0-rc.8): the generator reads no Ukrainian. */
    val appearance: String = "",
    /**
     * IMG-131: water runs onto her from a shower head or a tap in this frame — the brief's answer (`running_water`). False for a bath
     * she lies in, rain, a pool, the sea, after a shower and a dry frame: their prompt keeps 8.6.12's line.
     */
    val runningWater: Boolean = false,
    /** Semantic framing orientation from the scene brief (`portrait`, `landscape`, `square`, or `""`). */
    val orientation: String = "") {
    fun toJson(): JSONObject = JSONObject().put("others", others).put("takenBy", takenBy).put("takenByWho", takenByWho)
        .put("composition", composition).apply { faceInFrame?.let { put("faceInFrame", it) }; if (person.isNotBlank()) put("person", person); if (appearance.isNotBlank()) put("appearance", appearance)
            if (runningWater) put("runningWater", true); if (orientation.isNotBlank()) put("orientation", orientation) }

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
            val water = when { o.has("running_water") -> o.opt("running_water"); o.has("runningWater") -> o.opt("runningWater"); else -> null }
                ?.let { it as? Boolean ?: it.toString().trim().lowercase().takeIf { s -> s == "true" || s == "false" }?.toBoolean() } == true
            val orientation = (o.optString("orientation").ifBlank { o.optString("aspect_ratio") }).trim().lowercase()
                .takeIf { it in setOf("portrait", "landscape", "square") }.orEmpty()
            if (!hasOthers && taken.isBlank() && composition.isBlank() && face == null && person.isBlank() && appearance.isBlank() && !water && orientation.isBlank()) return null
            val who = (o.optString("taken_by_who").ifBlank { o.optString("takenByWho") }).trim()
            return PhotoCast(behindTheCamera(others, taken, who), taken, who, composition, face, person, appearance, water, orientation)
        }

        /**
         * The one who takes the photo is behind the camera, never also in it (the user, 2026-10-17: «той хто знімає, не в кадрі»).
         * 16.10 22:51: «also in the frame: Олег behind her … washing her back» next to «Олег takes this photo» came with him in the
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
     * the offer is a legitimate authorization and may replay it as a user-requested photo. [held]: only her initiative waits for the
     * user (on request only, or her photo unasked): FlaK keeps it on her reply and the user's next turn takes it up (ROUTE-25). A photo
     * held by the chat's limit or interval is not kept: those are the user's spend controls, and a kept photo would pass them. */
    data class NoPhoto(val reason: String, val offerable: Boolean = false, val held: Boolean = false) : PhotoDecision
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
    /**
     * ROUTE-25 (the user, 2026-11-10: «Якщо персонаж сам пропонує надіслати фото або обіцяє його зробити, система повинна розпізнавати
     * цей намір і автоматично запускати генерацію наступним повідомленням без додаткового прохання користувача»): her own photo call
     * that is not made now is kept on her reply as her offer (`photoOffer`, [dev.flak.ai.domain.visual.MediaLedger]); the photo is
     * made with her next reply unless the user declines it. Told she «may offer it», she wrote «тримай» with nothing sent, and the
     * user's «Давай» found no offer (Pixel 10, 8.4.7, 2026-11-10 07:14).
     */
    const val HELD_PHOTO_NOTE = "No photo was taken or sent in this reply. FlaK keeps your photo until the user answers: when your words here " +
        "offer, promise or give it, it is made with your next reply unless they decline it; when your words say nothing of it, it is not made. " +
        "Never say in this reply that it was sent, attached or is on its way right now."
    const val PHOTO_OFFER_META = "photoOffer"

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
        if (policy.requireExplicit || !policy.allowSpontaneous) return PhotoDecision.NoPhoto("character photos only on explicit user request", offerable = true, held = true)
        if (inConversation >= policy.maxPerConversation) return PhotoDecision.NoPhoto("photo limit for this conversation reached", offerable = true)
        val last = recent.firstOrNull()
        if (last != null && now - last.created < policy.minIntervalMinutes * 60_000L) return PhotoDecision.NoPhoto("a photo was sent recently", offerable = true)
        if (request.scene.isBlank() || request.purpose.isBlank()) return PhotoDecision.NoPhoto("no clear reason to show a photo")
        if (recent.take(3).any { similarity(it.scene, request.scene) > 0.85 && it.photoType == request.type }) return PhotoDecision.NoPhoto("no new visual information")
        // Initiative is an offer, not authorization to spend on a photo. The router's
        // accepted offer comes back through userAction, above (IMG-10, user 2026-10-14).
        return PhotoDecision.NoPhoto("waiting for the user's agreement to this photo", offerable = true, held = true)
    }
}

object CharacterImagePromptCompiler {
    const val VERSION = 3

    private val cameras =
        mapOf(
            // A repeated shot sends its camera to the generator («Camera: …»): a selfie's is in front of her at her eye level (IMG-57,
            // IMG-58); «held to the side, three-quarter face» and «slightly above eye level» were someone else's angle and height.
            "SELFIE" to listOf("front phone camera close in front of her face, eye level, face and shoulders filling the frame", "front camera close to her face, eye level, chest-up framing", "front camera close in front of her, eye level, head and shoulders clearly framed"),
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
            "SELFIE" to listOf("close front-camera framing at eye level, face and shoulders near the lens", "close unposed front-camera selfie, face and shoulders filling the frame", "close front-camera shot at eye level, a little off-centre"),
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
    // IMG-117 (the user, 2026-11-12: «груди не натуральні тобто анатомія і фізика поружені»): «slender» beside «full breasts» and nothing
    // of how a real body sits came as a body drawn, not photographed. Proportions and gravity said once; no part named.
    const val ANATOMY = dev.flak.ai.domain.photo.PhotoRealismProfile.ANATOMY

    /**
     * IMG-157 / UI-73: concise single-sentence anatomical geometry constraint emitted ONLY on
     * undressed, bare, or intimate frames — eliminating prompt dilution.
     */
    const val INTIMATE_ANATOMY = dev.flak.ai.domain.photo.PhotoRealismProfile.INTIMATE_ANATOMY

    const val MATERIALS = dev.flak.ai.domain.photo.PhotoRealismProfile.MATERIALS

    const val WATER_MATERIALS = dev.flak.ai.domain.photo.PhotoRealismProfile.WATER_MATERIALS

    internal fun isIntimateFrame(clothing: String, vararg texts: String): Boolean =
        BodyFrame.isExplicitIntimateRequest(clothing, *texts)

    internal fun isFaceCloseUp(composition: String): Boolean =
        BodyFrame.isFaceCloseUp(composition)

    fun body(freckles: Boolean, photographic: Boolean = true, water: Boolean = false, @Suppress("UNUSED_PARAMETER") clear: Boolean = false, intimate: Boolean = false): String =
        dev.flak.ai.domain.photo.PhotoRealismProfile.body(freckles = freckles, photographic = photographic, water = water, intimate = intimate)

    const val NATURAL_SKIN = dev.flak.ai.domain.photo.PhotoRealismProfile.NATURAL_SKIN

    /** Minimal structural defect guard for models declaring `negative_prompt`. */
    fun defaultNegativePrompt(freckles: Boolean, intimate: Boolean, allowExplicitNegatives: Boolean = true): String =
        dev.flak.ai.domain.photo.PhotoRealismProfile.defaultNegativePrompt(freckles = freckles, intimate = intimate, allowExplicitNegatives = allowExplicitNegatives)

    private val FRECKLES = Regex("(?iu)(freckl|веснян|веснуш|ластовин)")
    private val NO_FRECKLES = Regex("(?iu)(?<!\\p{L})(no|without|free of|без|немає|нема)\\s+(\\p{L}+\\s+)?(freckl|веснян|веснуш|ластовин)")

    /** Her saved look or the brief's reading of it gives her freckles; «без веснянок», "no freckles" give none. */
    fun namesFreckles(vararg looks: String): Boolean = looks.any { look -> FRECKLES.containsMatchIn(NO_FRECKLES.replace(look, "")) }

    /** Her saved look says she has no freckles («без веснянок», "no freckles"): the one case her skin is said clear (IMG-143). */
    fun saysNoFreckles(vararg looks: String): Boolean = looks.any { NO_FRECKLES.containsMatchIn(it) }

    fun clearSkin(identity: VisualIdentity, castAppearance: String): Boolean =
        saysNoFreckles(identity.skin, identity.face, identity.features, identity.defaultAppearance, identity.visualCanon, castAppearance)

    /** Whether she has freckles: her saved look's fields or the brief's [castAppearance] name them. One reading for the Skin line and the legend. */
    fun hasFreckles(identity: VisualIdentity, castAppearance: String): Boolean =
        namesFreckles(identity.skin, identity.face, identity.features, identity.defaultAppearance, identity.visualCanon, castAppearance)

    /**
     * IMG-133 (the user, 2026-11-14: «веніс не має контент модерейшн … на сайті веніс все окʼ», then «Так, дозволяю» to fitting the
     * frozen photo prompt into a 1 500-character generator): Venice's own uncensored editor `qwen-edit-uncensored` and `firered-image-edit`
     * take 1 500 characters, and her photo prompt is about 2 000 (Pixel 10, 11:01 and 11:12: FlaK refused it before sending). Only for
     * a prompt that does not fit its generator ([dev.flak.ai.domain.visual.ImagePromptBudget]), FlaK's own fixed wording is said in its
     * fewest words, meaning for meaning; the user's request, the composition and the scene are never touched here. A prompt that fits
     * is sent as before, byte for byte.
     */
    fun compact(prompt: String): String = COMPACT.fold(prompt) { text, (long, short) -> text.replace(long, short) }

    private val COMPACT: List<Pair<String, String>> by lazy {
        listOf(
            " — same person as the face references (face structure, eyes, skin tone, age); the rest of her as Appearance says; fresh live expression, gaze, head angle and light" to
                " — same person as the face references; her body as Appearance says; fresh live expression, gaze, head angle and light",
            " — same person as the face references (face structure, eyes, skin tone, age); fresh live expression, gaze, head angle and light" to
                " — same person as the face references; fresh live expression, gaze, head angle and light",
            "'s face — identity only, not its expression, gaze, head tilt, pose or clothes (clear unblemished even-toned skin)" to "'s face: identity and clear skin only, not expression or clothes",
            "'s face — identity only, not its expression, gaze, head tilt, pose or clothes" to "'s face: identity only, not expression or clothes",
            "'s face from another angle — identity only, not its expression, gaze, pose or clothes (clear unblemished even-toned skin)" to "'s face, another angle: clear skin identity only",
            "'s face from another angle — identity only, not its expression, gaze, pose or clothes" to "'s face, another angle: identity only",
            "'s face — identity only, not its expression, gaze, head tilt, pose or clothes or any freckles" to "'s face: identity only, not expression or clothes",
            "'s face from another angle — identity only, not its expression, gaze, pose or clothes or any freckles" to "'s face, another angle: identity only",
            ", not an identity source and not a colour/skin-tone/processing reference: match this prompt's own lighting and skin instructions, never this photo's tone or polish" to
                "; never its face, tone or skin",
            "Camera height: her eye level or lower, never above her." to "Camera height: her eye level or lower.",
        ) + dev.flak.ai.domain.photo.PhotoRealismProfile.compactReplacements()
    }

    /**
     * The natural photo's style: rc.22's (the user approved it on the device, 2026-10-15; 2026-11-05: «тоді якість фото була на
     * високому рівні і виглядало дуже натурально»), with no word for a phone: a named phone was drawn as a frame round the photo
     * (IMG-72, IMG-74). «A candid photo … no retouching or studio look» (26.10) gave glossy, lamp-lit pictures (IMG-81).
     */
    /*
     * IMG-128 (the user, 2026-11-13: «зроби просто якісне деталізоване природнє фото … шкіра природня анатомія природня де є фізика
     * матеріалів … якщо це душ то вода не може бути мультяшною чи білою»; paid probes allowed). 85 probes on four delivered FlaK prompts,
     * two face references, Seedream 4.5 and 5.0 Pro, only these lines and the size changed: the face's sharpness (Laplacian of the face
     * at 400 px) on 4.5 went 44→82, 8→24, 4→39 (another reference 8→24, 6→12), on 5.0 Pro 42→120 and 32→87 in two scenes, level in
     * two; zoomed crops showed pores, separate strands, clear droplets and no waxy sheen; «natural unevenness of tone» brought freckles
     * and was left out; a 50mm or 85mm lens added nothing. The old line said what to avoid («no plastic skin»): the new ones say what a
     * camera records.
     */
    // IMG-144 (the user's reference photos, 2026-11-15): everyday snapshots, not a photographer's frame — bright where there is daylight,
    // a handheld camera close to her, sharp from her face to the room. «f/5.6 … 35mm» read as a photoshoot. Still no word for a phone
    // (IMG-72, IMG-74: a named phone came as a frame round the photo).
    const val NATURAL_STYLE = dev.flak.ai.domain.photo.PhotoRealismProfile.NATURAL_STYLE

    fun style(preset: String, natural: Boolean = false): String =
        when (preset) {
            // An explicit style request always wins over Natural Photo Mode's own default below.
            "CINEMATIC" -> "cinematic photograph with deliberate lighting and color grading."
            "EDITORIAL" -> "editorial photograph, careful composition, natural skin texture."
            // A style the user named: theirs alone, with no photographic default against it.
            else -> dev.flak.ai.domain.visual.RequestedStyle.words(preset)?.let { "as the user asked: $it." } ?:
                // IMG-72: «real phone snapshot» (8.0.10) read as a snapshot OF a real phone — Seedream framed her inside a phone's
                // screen (Pixel 10, 24.10 21:22 and 23:31). IMG-74: «shot on a phone camera» still drew a phone's frame round her
                // (25.10 17:39, 17:52), so the style names no phone at all (the user's permission, docs/PHOTO_FREEZE.md).
                if (natural)
                    NATURAL_STYLE
                else
                    "a clear, natural photograph with realistic lighting, natural skin texture and believable proportions."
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
                    // Promised only when there is a description: Character 2 (2026-10-18 backup) had none, and «as described below» was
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
                if (scene.held.isNotBlank()) append("Holding: ").append(scene.held).append(". ")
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
                else append("Natural realistic photograph; authentic optical depth and true neutral colours.")
                if (capture != PhotoCapture.ENVIRONMENT) append(" Skin and anatomy: ").append(body(namesFreckles(identity.skin, identity.face, identity.features, fallbackAppearance, customVisual), dev.flak.ai.domain.visual.RequestedStyle.words(preset) == null, clear = saysNoFreckles(identity.skin, identity.face, identity.features, fallbackAppearance, customVisual)))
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
        val identityIds = identity.map { it.id }.toSet()
        val order = compareBy<CharacterReference> { it.priority }.thenBy { it.sortOrder }.thenBy { it.created }
        // Exclude overflow FACE-only identity refs outside IdentitySet caps (keeping BODY/ANATOMY
        // refs gated by BodyFrame.wants, plus OUTFIT/STYLE/mixed refs such as FACE+OUTFIT).
        val extras = selection.references.filterNot {
            it.id !in identityIds && !BodyFrame.isBody(it) && it.tagList.isNotEmpty() && it.tagList.all { tag -> tag.identity }
        }
        // An active non-identity/mixed profile reference must not disappear silently when the photo type changes.
        // Transport capacity is validated by the caller against the selected model.
        return (identity + extras.sortedWith(order)).filter { it.enabled && !it.isDocument }.distinctBy { it.id }
    }

    /** What each reference image is for, in the order they are sent (the model reads this). */
    fun legend(name: String, refs: List<CharacterReference>, identity: IdentitySet, user: Int, userRoles: String, previous: Boolean, previousOutfitOverridden: Boolean = false,
        editBase: Boolean = false, clear: Boolean = false, canvas: Boolean = false, hasFreckles: Boolean = false): String {
        if (refs.isEmpty() && user == 0 && !previous && !editBase) return ""
        val who = name.ifBlank { "the character" }
        val parts = mutableListOf<String>()
        var n = 1
        // An edit sends the photo being changed first: every later image is numbered after it, so
        // «1: face» never names the edit base (the numbers used to be off by one on every edit).
        if (editBase) parts += "${n++}: the photo being changed — keep everything in it that this request does not change"
        // VEN-07: a Venice edit model takes the first image as the base it changes; a new photo's base is an empty canvas.
        else if (canvas) parts += "${n++}: an empty canvas — the new photo is drawn on it, nothing of it is kept"
        refs.forEach { r ->
            parts +=
                "$n: " +
                    when {
                        // IMG-73: an identity reference gives who she is, never what she wears in it.
                        // Keep face reference legend focused on likeness without skin-polish buzzwords.
                        r == identity.primaryFace -> "$who's face — identity only, not its expression, gaze, head tilt, pose or clothes"
                        r in identity.secondaryFaces -> "$who's face from another angle — identity only, not its expression, gaze, pose or clothes"
                        r in identity.body -> "$who's body proportions (identity), not its clothes"
                        r.tagList.toSet() == setOf(ReferenceTag.STYLE) ->
                            "style reference for $who — match colour response, local contrast and texture only. Keep the requested light and scene. Never copy the person, pose or outfit"
                        else -> "${r.tagList.filterNot { it.identity }.joinToString("/") { it.name.lowercase() }.ifBlank { "look" }} reference for $who — use only for ${r.tagList.filterNot { it.identity }.joinToString(", ") { it.name.lowercase() }.ifBlank { "the look" }}; never take the face or copy its pose from it"
                    }
            n++
        }
        if (user > 0) {
            val ignoreBg = !userRoles.contains("setting") && !userRoles.contains("lighting")
            parts += (if (user == 1) "$n" else "$n–${n + user - 1}") +
                ": the user's reference photo — match its $userRoles; not the face unless stated" +
                if (ignoreBg) " (copy ONLY the garment/pose requested; completely ignore its studio, wall or room background and lighting, placing $who in this scene's own location and light)" else ""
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
                    is ParamSpec.Range -> o.put(name, (p.min + (p.max - p.min) * 0.70).let { v -> if (p.integer) Math.round(v).toDouble() else Math.round(v * 100) / 100.0 })
                    is ParamSpec.Choice -> p.values.firstOrNull { it.lowercase() in setOf("high", "strong", "max") }?.let { o.put(name, it) }
                    else -> Unit
                }
            }
        }
        // A fixed character seed repeats pose/wardrobe/composition across "another" requests.
        // Reuse it only when the user actually asks for the same shot.
        if (repeatShot) when (val seed = info.param("seed")) {
            is ParamSpec.Range -> o.put("seed", (Math.floorMod(characterId.hashCode().toLong(), (seed.max - seed.min + 1).toLong().coerceAtLeast(1)) + seed.min.toLong()))
            is ParamSpec.Toggle, is ParamSpec.Free -> o.put("seed", Math.floorMod(characterId.hashCode().toLong(), 2_147_483_647L))
            else -> Unit
        }
        return o
    }

    /** Label sent with a character reference image, e.g. "CHARACTER_REFERENCE:FACE+HAIR". */
    fun label(ref: CharacterReference) = "CHARACTER_REFERENCE:" + ref.tagList.ifEmpty { listOf(ReferenceTag.OTHER) }.joinToString("+") { it.name }

    /**
     * IMG-128/134: the largest resolution [info] draws for what its smallest costs, or null when a larger one costs more or nothing
     * says. Seedream 4.x bills one price per picture (OpenRouter publishes no price per size); a Venice model publishes its price per
     * resolution (`VeniceCatalog`'s `resolutionPrices`) — Qwen Image 3 Edit, Qwen 2.1, MiniMax H3 draw 2K for their 1K price (Pixel 10,
     * 2026-11-14: every Venice photo came at 864×1152 because no size was asked).
     */
    internal fun largestAtTheSmallestPrice(info: ModelInfo, values: List<String>): String? {
        if (info.id.startsWith("bytedance-seed/seedream-4", ignoreCase = true) || info.id.startsWith("seedream-v4", ignoreCase = true)) return values.lastOrNull()
        val prices = info.raw.optJSONObject(dev.flak.ai.network.VeniceCatalog.BLOCK)?.optJSONObject("resolutionPrices") ?: return null
        val priced = values.mapNotNull { v -> prices.optDouble(v).takeIf { !it.isNaN() }?.let { v to it } }
        val lowest = priced.minOfOrNull { it.second } ?: return null
        return priced.lastOrNull { it.second <= lowest + 1e-9 }?.first?.takeIf { it != values.firstOrNull() }
    }

    /**
     * The resolution of the default BALANCED profile: the user's explicit choice for a model, else 2K whenever the model offers 2K
     * (4K on Seedream 4.x where 1K/2K/4K share one price), else [largestAtTheSmallestPrice].
     *
     * IMG-141 (the user, 2026-11-15: «Так, 2K») & IMG-156 (2026-11-22: «якіcть фото має бути класною на всіх генераторах а не лише
     * сідрам»): non-Seedream generators on Venice and OpenRouter (`nano-banana-2*`, `nano-banana-pro*`, `flux-3*`, `qwen-image-3*`,
     * `grok-imagine-*`, `gpt-image-2*`, `krea-*`, `minimax-h3*`, `riverflow-*`, etc.) also fell back to blurry 1K (`864x1152`) when
     * `resolution` was omitted in BALANCED mode; requesting 2K keeps natural skin detail and facial likeness across all generators.
     */
    internal fun defaultResolution(info: ModelInfo, values: List<String>): String? {
        // T2 (2026-12-03): Seedream 4.x at 4K came out over-smoothed and upscaled-looking; 2K keeps the phone-photo grain.
        return values.firstOrNull { it.equals("2K", ignoreCase = true) } ?: largestAtTheSmallestPrice(info, values)
    }

    /** Quality tier for the default BALANCED profile when a generator exposes `quality` tiers (`openai/gpt-image-*`, `gpt-image-2*`, `krea-3*`, `ideogram-v4-5*`, `grok-imagine-image-2*`). */
    internal fun defaultQuality(values: List<String>): String? = listOf("high", "medium").firstOrNull { it in values }

    enum class PhotoOrientation { PORTRAIT, LANDSCAPE, SQUARE }

    private val RATIO_TOKEN_RX = Regex("(?iu)(?<![0-9.])(16:9|9:16|4:3|3:4|3:2|2:3|4:5|5:4|1:1)(?![0-9.])")
    private val PANORAMA_ASK_RX = Regex("(?iu)(?<![\\p{L}])(панорам\\p{L}*|широкоформат\\p{L}*|widescreen|panoram\\w*|cinematic\\s+wide|16:9)(?![\\p{L}])")
    private val SQUARE_ASK_RX = Regex("(?iu)(?<![\\p{L}])(квадратн\\p{L}*|square\\s+(?:frame|format|aspect|photo|image)|1:1)(?![\\p{L}])")
    private val LANDSCAPE_ASK_RX = Regex("(?iu)(?<![\\p{L}])(альбомн\\p{L}*|горизонтальн\\p{L}*|широк\\p{L}*\\s+(?:кадр\\p{L}*|фото\\p{L}*|формат\\p{L}*)|landscape(?:\\s+(?:mode|orientation|format|frame|photo|shot))?|horizontal(?:\\s+(?:frame|format|photo|shot))?|wide\\s+(?:shot|frame|angle)|4:3|3:2)(?![\\p{L}])")
    private val PORTRAIT_ASK_RX = Regex("(?iu)(?<![\\p{L}])(портретн\\p{L}*\\s+(?:формат\\p{L}*|орієнтац\\p{L}*)|вертикальн\\p{L}*|portrait\\s+(?:orientation|format|mode)|vertical(?:\\s+(?:frame|format|photo|shot))?|3:4|2:3|4:5|9:16)(?![\\p{L}])")
    private val HORIZONTAL_RECLINE_RX = Regex("(?iu)(?<![\\p{L}])(lying|reclining|sprawled|stretched\\s+out|on\\s+her\\s+(?:stomach|belly|back|side)|across\\s+the\\s+(?:bed|sofa|couch)|лежить|лежачи|лягла|на\\s+животі|на\\s+спині|на\\s+боці|розтягнувшись)(?![\\p{L}])")
    private val STANDING_POSE_RX = Regex("(?iu)(?<![\\p{L}])(standing|stands|upright|full[- ]length\\s+standing|стоїть|стоячи|в\\s+повний\\s+зріст|на\\s+весь\\s+зріст)(?![\\p{L}])")
    private val LANDSCAPE_SCENE_RX = Regex("(?iu)(?<![\\p{L}])(wide\\s+(?:shot|view|angle|frame|scene|room|interior|Shot)|panoram\\w*|landscape\\s+(?:view|scene)|scenery|horizon|view\\s+(?:from|out|through)\\s+(?:the\\s+)?window|across\\s+the\\s+room|in\\s+her\\s+surroundings|cityscape|room\\s+overview|вид\\s+з\\s+вікна|вигляд\\s+з\\s+вікна|пейзаж\\p{L}*|краєвид\\p{L}*|інтер'єр\\p{L}*|простір\\s+навколо|на\\s+фоні\\s+(?:кімнати|вікна|міста|природи)|широкий\\s+(?:план|кадр)|у\\s+кімнаті\\s+цілком)(?![\\p{L}])")
    private val STANDING_BODY_RX = Regex("(?iu)(?<![\\p{L}])(standing|stands|upright|стоїть|стоячи|стою)(?![\\p{L}])")
    private val WHOLE_LENGTH_RX = Regex("(?iu)(?<![\\p{L}])(full[- ]length|whole\\s+(?:body|figure|length)|head\\s+to\\s+toe|from\\s+head\\s+to\\s+(?:feet|toe)|на\\s+весь\\s+зріст|в\\s+повний\\s+зріст|у\\s+повний\\s+зріст|повний\\s+зріст)(?![\\p{L}])")
    /** What a brief's composition says to frame wide, never what only stands behind her. */
    private val WIDE_COMPOSITION_RX = Regex("(?iu)(?<![\\p{L}])(wide\\s+(?:shot|view|frame|scene|interior)|panoram\\w*|landscape\\s+(?:view|scene|frame)|scenery|cityscape|room\\s+overview)(?![\\p{L}])")
    private val GROUP_ASK_RX = Regex("(?iu)(?<![\\p{L}])(разом\\s+і?з|удвох|вдвох|всі\\s+разом|нас\\s+разом|group\\s+photo|two\\s+people|both\\s+of\\s+us)(?![\\p{L}])")

    private fun parseRatioNumbers(ratio: String): Pair<Double, Double>? {
        val parts = ratio.trim().split(':').mapNotNull { it.trim().toDoubleOrNull() }
        if (parts.size != 2 || parts[0] <= 0.0 || parts[1] <= 0.0) return null
        return parts[0] to parts[1]
    }

    fun orientationOf(aspectRatio: String): PhotoOrientation {
        val (w, h) = parseRatioNumbers(aspectRatio) ?: return PhotoOrientation.PORTRAIT
        return when {
            kotlin.math.abs(w - h) < 0.02 -> PhotoOrientation.SQUARE
            w > h -> PhotoOrientation.LANDSCAPE
            else -> PhotoOrientation.PORTRAIT
        }
    }

    internal fun validAspectRatio(raw: String?): String? {
        val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return RATIO_TOKEN_RX.find(clean)?.groupValues?.getOrNull(1)?.takeIf { parseRatioNumbers(it) != null }
    }

    internal fun explicitAspectInText(text: String): String? {
        if (text.isBlank()) return null
        validAspectRatio(text)?.let { return it }
        return when {
            PANORAMA_ASK_RX.containsMatchIn(text) -> "16:9"
            SQUARE_ASK_RX.containsMatchIn(text) -> "1:1"
            LANDSCAPE_ASK_RX.containsMatchIn(text) -> "4:3"
            PORTRAIT_ASK_RX.containsMatchIn(text) -> "3:4"
            else -> null
        }
    }

    /**
     * Context-aware orientation selection across portrait (`3:4` default), landscape (`4:3` / `16:9`),
     * and square (`1:1`).
     *
     * Priority:
     * 1. Explicit tool parameter or user-requested format (`альбомне`, `16:9`, `квадратне`, `портретне`).
     * 2. Previous shot orientation when continuing the same shot / retrying (`keepsTheShot`).
     * 3. `ENVIRONMENT` frames -> landscape (`4:3`, or `16:9` for panoramas).
     * 4. Portrait-locked compositions (mirror selfies, face close-ups, vertical outfits, standing full-body) -> `3:4`.
     * 5. Group shots, her whole length lying down, a composition framed wide or horizontal, a view the user asks for -> landscape
     *    (`4:3`); lying in a close or medium frame, the brief's hint or a window behind her alone stay portrait (IMG-162).
     * 6. Brief `square` hint for centered symmetric non-selfie shots -> `1:1`.
     * 7. Default -> portrait (`3:4`).
     */
    fun resolveAspectRatio(
        type: String,
        userText: String = "",
        composition: String = "",
        action: String = "",
        posture: String = "",
        location: String = "",
        others: String = "",
        orientationHint: String = "",
        explicitAspect: String? = null,
        previousAspect: String? = null,
        keepsTheShot: Boolean = false,
    ): String {
        validAspectRatio(explicitAspect)?.let { return it }
        explicitAspectInText(userText)?.let { return it }
        if (keepsTheShot) validAspectRatio(previousAspect)?.let { return it }
        val normalizedType = type.trim().uppercase()
        val hint = orientationHint.trim().lowercase()
        val combinedScene = "$userText $composition $posture $action".trim()
        if (normalizedType == "ENVIRONMENT") {
            return if (PANORAMA_ASK_RX.containsMatchIn("$userText $composition $location")) "16:9" else "4:3"
        }
        val groupShot = others.isNotBlank() || GROUP_ASK_RX.containsMatchIn(userText)
        if (groupShot) {
            return if (PANORAMA_ASK_RX.containsMatchIn("$userText $composition")) "16:9" else "4:3"
        }
        val faceCloseUp = isFaceCloseUp(composition)
        if (normalizedType == "MIRROR" || normalizedType == "OUTFIT" || faceCloseUp) {
            return "3:4"
        }
        val standing = STANDING_POSE_RX.containsMatchIn(combinedScene)
        // «на весь зріст», "full-length" say the framing, not that she stands: lying at full length is still lying.
        val reclining = !STANDING_BODY_RX.containsMatchIn(combinedScene) && HORIZONTAL_RECLINE_RX.containsMatchIn(combinedScene)
        // IMG-162 (the user, 2026-11-24: «альбомна — виняткова: лише коли цього вимагає композиція, сюжет або прямий запит»): lying down
        // is landscape only when the frame holds her whole length; the brief's hint and a window or a room behind her are no reason
        // (backup 2026-11-24: a close chest-up portrait and a selfie came 4:3 because she lay on the bed).
        val wholeLengthLying = reclining && (normalizedType == "FULL_BODY" || WHOLE_LENGTH_RX.containsMatchIn("$userText $composition"))
        val composedWide = LANDSCAPE_ASK_RX.containsMatchIn(composition) || WIDE_COMPOSITION_RX.containsMatchIn(composition)
        if (normalizedType == "SELFIE") {
            if (composedWide) return "4:3"
            return "3:4"
        }
        if (normalizedType == "FULL_BODY") {
            if (wholeLengthLying) return "4:3"
            return "3:4"
        }
        if (wholeLengthLying || composedWide || LANDSCAPE_SCENE_RX.containsMatchIn(userText)) {
            return if (PANORAMA_ASK_RX.containsMatchIn("$userText $composition")) "16:9" else "4:3"
        }
        if (hint == "square" || SQUARE_ASK_RX.containsMatchIn(composition)) {
            return "1:1"
        }
        return "3:4"
    }

    internal fun nearestSize(targetAspect: String, values: List<String>): String? {
        if (values.isEmpty()) return null
        val targetOri = orientationOf(targetAspect)
        val parsed = values.mapNotNull { size ->
            val ratio = dev.flak.ai.network.VeniceImages.ratioOfSize(size) ?: return@mapNotNull null
            Triple(size, ratio, orientationOf(ratio))
        }
        if (parsed.isEmpty()) return null
        val sameOrientation = parsed.filter { it.third == targetOri }.ifEmpty { parsed }
        val ratioList = sameOrientation.map { it.second }
        val chosenRatio = dev.flak.ai.network.VeniceImages.nearest(targetAspect, ratioList) ?: ratioList.first()
        return sameOrientation.firstOrNull { it.second == chosenRatio }?.first ?: sameOrientation.first().first
    }

    internal fun preferredRatios(targetAspect: String, type: String): List<String> =
        when (targetAspect) {
            "16:9" -> listOf("16:9", "4:3", "3:2", "5:4")
            "4:3" -> listOf("4:3", "3:2", "16:9", "5:4")
            "3:2" -> listOf("3:2", "4:3", "16:9", "5:4")
            "5:4" -> listOf("5:4", "4:3", "3:2", "16:9")
            "1:1" -> listOf("1:1", "4:5", "5:4", "3:4", "4:3")
            "9:16" -> listOf("9:16", "3:4", "2:3", "4:5")
            "2:3" -> listOf("2:3", "3:4", "4:5", "9:16")
            "4:5" -> listOf("4:5", "3:4", "2:3", "9:16")
            else -> when (type) {
                "SELFIE",
                "PORTRAIT",
                "MIRROR" -> listOf("3:4", "9:16", "2:3", "4:5")
                "FULL_BODY",
                "OUTFIT" -> listOf("3:4", "2:3", "9:16")
                "ENVIRONMENT" -> listOf("4:3", "16:9", "3:2")
                else -> listOf("3:4", "4:3")
            }
        }

    fun parameters(profile: String, type: String, info: ModelInfo): JSONObject = parameters(profile, type, info, aspectRatio = null)

    /**
     * Quality profile → only parameters the image model declares. These are FlaK's own defaults, so
     * [dev.flak.ai.domain.visual.ImageParams] still drops any the route cannot take. Route-level
     * rejections are remembered by [dev.flak.ai.domain.visual.RouteRejections] and retried once in [Tools].
     */
    fun parameters(profile: String, type: String, info: ModelInfo, aspectRatio: String?): JSONObject {
        val o = JSONObject()
        val targetAspect = validAspectRatio(aspectRatio) ?: if (type == "ENVIRONMENT") "4:3" else "3:4"
        val chosenAspect = (info.param("aspect_ratio") as? ParamSpec.Choice)?.values?.let { values ->
            val preferred = preferredRatios(targetAspect, type)
            val picked = preferred.firstOrNull { it in values }
                ?: dev.flak.ai.network.VeniceImages.nearest(targetAspect, values)
            picked?.also { o.put("aspect_ratio", it) }
        }
        if (chosenAspect == null && info.param("aspect_ratio") == null) {
            val sizeValues = (info.param("size") as? ParamSpec.Choice)?.values
            if (!sizeValues.isNullOrEmpty()) {
                nearestSize(targetAspect, sizeValues)?.let { o.put("size", it) }
            } else {
                val widthSpec = info.param("width") as? ParamSpec.Range
                val heightSpec = info.param("height") as? ParamSpec.Range
                if (widthSpec != null && heightSpec != null) {
                    val (w, h) = dev.flak.ai.network.VeniceImages.sides(targetAspect, 8)
                    o.put("width", w.coerceIn(widthSpec.min.toInt(), widthSpec.max.toInt()))
                    o.put("height", h.coerceIn(heightSpec.min.toInt(), heightSpec.max.toInt()))
                }
            }
        }
        (info.param("quality") as? ParamSpec.Choice)?.values?.let { values ->
            val want = when (profile) {
                "FAST" -> listOf("low", "medium")
                "HIGH" -> listOf("high", "medium")
                "MAX" -> listOf("max", "xhigh", "high", "medium")
                "AUTO" -> emptyList()
                else -> listOf("high", "medium")
            }
            want.firstOrNull { it in values }?.let { o.put("quality", it) }
        }
        (info.param("resolution") as? ParamSpec.Choice)?.values?.let { values ->
            val want = when (profile) {
                "FAST" -> values.firstOrNull()
                "HIGH" -> if (info.id.contains("seedream", ignoreCase = true)) {
                    values.firstOrNull { it.equals("2K", ignoreCase = true) } ?: values.lastOrNull()
                } else {
                    values.lastOrNull()
                }
                "MAX" -> values.lastOrNull()
                "AUTO" -> largestAtTheSmallestPrice(info, values)
                else -> defaultResolution(info, values)
            }
            want?.let { o.put("resolution", it) }
        }
        (info.param("steps") as? ParamSpec.Range)?.let { steps ->
            val minSteps = steps.min.toInt().coerceAtLeast(1)
            val maxSteps = steps.max.toInt().coerceAtLeast(minSteps)
            when (profile) {
                "HIGH" -> o.put("steps", maxOf(minSteps, kotlin.math.ceil(maxSteps * 0.8).toInt()).coerceAtMost(maxSteps))
                "MAX" -> o.put("steps", maxSteps)
            }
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
    /** PHOTO-QC-01: what the photo check saw («verdicts», one per frame), whether it was made again and which frame was kept. */
    val check: JSONObject? = null,
    val framingStatus: String = dev.flak.ai.domain.visual.AnatomyConsistency.FRAMING_UNVERIFIED,
    val outOfFrame: List<String> = emptyList(),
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
    /**
     * PHOTO-QC-01: checks a delivered photo («mime|path») beside her face reference («mime|path», null without one) for the request's
     * lines; null when the user chose no check model: nothing is checked and no photo is made twice.
     */
    val check: (suspend (photo: String, face: String?, request: String) -> dev.flak.ai.domain.visual.PhotoVerdict?)? = null,
    /** Resolved target aspect ratio (`3:4`, `4:3`, `16:9`, `1:1`, etc.) carried from Visual into parameters and canvas. */
    val aspectRatio: String? = null,
    /**
     * PHO-07 (audit 9.5.0): the scene brief was asked and gave nothing. Seedream's short caption has no line for the user's words, so the
     * photo then goes in the labelled layout with «Current request»; a paid photo without «як ти годуєш качок» had no ducks.
     */
    val briefFailed: Boolean = false,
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
     * A picture the user attached to her photo goes to the generator as a reference (a sample, someone to be with her, her face): a model
     * that publishes no image input cannot take it, so nothing is sent and the card offers a model that does ([ReferenceNotSupported.ATTACHED]).
     * Her own face no longer needs this (IMG-135: her photo from her saved look).
     */
    suspend fun requireAttachmentRoute(scope: ConversationScope.CharacterChat, attached: Boolean, imageRoute: ModelResolver.ImageResolution? = null) {
        if (!attached) return
        val target = models.requireImage(scope, frozen = imageRoute)
        if (repository.info(target.model).referenceInput() == Support.UNSUPPORTED)
            throw dev.flak.ai.domain.visual.ReferenceNotSupported(target.model.id, compatibleImageModel(target.provider.id), dev.flak.ai.domain.visual.ReferenceNotSupported.ATTACHED)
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
    suspend fun scene(character: Character, conversationId: String, incognito: Boolean = false): VisualScene =
        if (incognito || SceneContinuity.of(character) == SceneContinuity.PER_CHAT) {
            VisualScene.parse(visual.state(conversationId)?.scene ?: "{}")
        } else {
            VisualScene.parse(characters.state(character.id)?.visualScene ?: "{}")
        }

    suspend fun saveScene(character: Character, conversationId: String, scene: VisualScene, incognito: Boolean = false) {
            val now = System.currentTimeMillis()
            val stamped = scene.copy(updated = now)
            if (incognito || SceneContinuity.of(character) == SceneContinuity.PER_CHAT) {
                visual.upsertScene(conversationId, character.id, stamped.toJson().toString())
            } else {
                // One column, one statement: the mood, relationship and positions in the same row
                // belong to extraction and are never rewritten from a copy read before it.
                // A missing row is created empty first, so a row extraction inserts meanwhile is never replaced.
                val json = stamped.toJson().toString()
                if (characters.updateVisualScene(character.id, json, now) == 0) {
                    characters.insertStateIfAbsent(CharacterState(characterId = character.id, updated = now))
                    characters.updateVisualScene(character.id, json, now)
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
        val resolved = PhotoCapture.resolve(if (userAction) latestUserText else "", offered.type, context.update?.held.orEmpty())
        // Whose eyes the photo is taken from is the brief's semantic reading of the request and the scene; the word rules decide
        // only without one. A selfie the user named stays a selfie.
        val capture = when (context.cast?.takenBy) {
            // She takes it herself: a front-camera selfie only when the shot is one. «Зроби фото ззаду» is her own photo of her back
            // (a propped phone, a timer, a mirror) — as an arm's-length selfie it showed her face (Pixel 10, 5.0.0-rc.4, 07:37).
            "SELF" -> if (resolved == PhotoCapture.PHOTO_OF_CHARACTER && offered.type == "SELFIE") PhotoCapture.SELFIE else resolved
            "USER", "OTHER", "UNSEEN" -> if (resolved == PhotoCapture.SELFIE && !(userAction && PhotoCapture.namesSelfie(latestUserText))) PhotoCapture.PHOTO_OF_CHARACTER else resolved
            else -> resolved
        }.let { chosen ->
            // IMG-99 (the user's permission of 2026-11-10, withdrawn with 8.3.3, restored by IMG-117 within the P0 of 2026-11-12): no
            // front camera at arm's length sees her back. Backup 2026-11-10, 14:21 and 14:24: SELFIE with «from behind … her bare bottom
            // in view» went out as «Capture: SELFIE — her front camera's own view» and came as front selfies of her face. A mirror
            // shot shows her back in the reflection and stays one.
            val composition = context.cast?.composition.orEmpty()
            if (chosen == PhotoCapture.SELFIE && offered.type != "MIRROR" && !isMirrorShot(composition) &&
                seenFromBehind(composition, context.update?.posture.orEmpty())) PhotoCapture.PHOTO_OF_CHARACTER else chosen
        }
        val request = offered.copy(type = PhotoCapture.effectiveType(capture, offered.type), capture = capture)
        // A temporary chat leaves no trace in the character's other chats: its photos never count here.
        val otherTemporary = dao.incognitoConversations().map { it.id }.toSet() - scope.conversation.id
        // A deleted chat's photos (detached, PHOTO-OWN-01) only tell her photos apart; the shots of a new one read no chat of theirs.
        val recent = characters.recentPhotos(character.id, 30).filter { it.conversationId !in otherTemporary && it.conversationId != "" }.take(6)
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
                    .put("held", offerable && decision.held)
                    .apply {
                        if (offerable) put("offer", JSONObject().put("photoType", request.type)
                            .put("scene", request.scene).put("outfit", request.outfit.orEmpty()).put("location", request.location.orEmpty()))
                    }
                    // No claim of a photo the model wrote before this call in a character chat is ever shown (TextTurn.provisionalProse;
                    // only sentences that claim nothing show early, LAT-01), so there is nothing to take back: «say so plainly now» made
                    // her apologise for a photo nobody had been promised (CHR-13). A later claim is still caught by the runtime truth check.
                    .put("note", when {
                        offerable && decision.held -> CharacterMediaGuard.HELD_PHOTO_NOTE
                        offerable -> "No photo was actually taken or sent. You may offer this photo in your own words; it is made when the user asks for it or agrees to that offer."
                        else -> "No photo was actually taken or sent."
                    })
                    .toString(),
            )
        }
        val initiatedBy = (decision as PhotoDecision.Generate).initiatedBy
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
                emotional = update.emotional.takeUnless { dev.flak.ai.domain.visual.sameEmotionText(it, carried.emotional) }.orEmpty(),
            ) else update
            scene = scene.apply(frameUpdate).copy(updated = now)
        }
        if (context.wardrobeRelation != WardrobeRelation.KEEP) {
            // IMG-121 (Персонаж 5, 2026-11-13 07:01, «сексуальне фото»): the brief answered CHANGE and wrote «a simple top and everyday
            // trousers», the previous outfit «a simple top and everyday trousers, worn the way they sit on her» in fewer words; only an
            // identical string was taken for the old outfit, and the prompt said it beside «The outfit differs from the previous photo».
            val proposed = scene.clothing.takeUnless { it == context.previousOutfit || dev.flak.ai.domain.visual.SameThing.saidBy(it, context.previousOutfit) }.orEmpty()
            // Nothing invented: 16.10 07:03/07:05 «[приватна репліка вилучена]» got «outfit: a materially different outfit appropriate to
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
            // PHO-01 (audit 9.5.0): a room the user names («як ти готуєш вечерю на кухні») is the place, not her action. The brief's own
            // action («stirring a pot of soup at the stove») gave way to her pose and her spoon: she just stood in the right kitchen.
            // Her pose and props make the action only for a reference photo's scene or pose, or when this frame has no action of its own.
            val lockAction = (lock.sources["scene"] == "reference" || lock.sources["pose"] == "reference" ||
                (fromLock("scene") || fromLock("pose")) && scene.action.isBlank())
            scene =
                scene.copy(
                    clothing = lock.outfit.ifBlank { scene.clothing },
                    location = lock.scene.ifBlank { scene.location },
                    lighting = lock.lighting.ifBlank { scene.lighting },
                    time = if (fromLock("lighting")) "" else scene.time,
                    posture = lock.pose.ifBlank { scene.posture },
                    heldObjects = lock.props.ifBlank { scene.heldObjects },
                    action = if (lockAction) listOf(lock.pose, lock.props.takeIf { it.isNotBlank() }?.let { "with $it" }).filterNotNull().filter { it.isNotBlank() }.joinToString(" ").ifBlank { "a casual moment" } else scene.action,
                )
            if (lockAction) photoRequest = request.copy(scene = scene.action)
        }
        // IMG-117: at another place the previous one's light, action and things around her stay behind; the photo is a new scene there.
        val moved = !context.freshScene && scene.movedFrom(carried)
        if (moved) scene = scene.leftBehind(carried)
        scene = reconcilePrivateClothingAndPublicPlace(scene, latestUserText)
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
        val photoProfile = CharacterProfile.parse(character.profile)
        val chat = scope.conversation
        val current = CharacterMoment.project(character, photoProfile, chat, state, dao.lastContextResetAt(chat.id) ?: 0L,
            now, CharacterMoment.passiveBody(dialogue, now, photoProfile))
        val photoState = current.feelings
        // The inferred expression is transient. Never put it into the stored scene or a later edit.
        val inferredExpression = if (character.naturalPhoto && OutOfRoleText.toldAsPerson(character) && chat.kind != ConversationType.ROOM &&
            !context.edit && context.shotRelation in setOf(ShotRelation.UNSPECIFIED, ShotRelation.ANOTHER_FRAME) &&
            photoRequest.type != "ENVIRONMENT" && context.cast?.faceInFrame != false && scene.emotional.isBlank() &&
            lock?.expression.isNullOrBlank()) {
            current.expression()
        } else ""
        val shotScene = if (inferredExpression.isEmpty()) scene else scene.copy(emotional = inferredExpression)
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
        if (!scope.conversation.incognito && scope.conversation.kind != ConversationType.ROOM) promotedAttachment?.let { promoteIdentityReference(character, it) }
        // Reference support from the model's published metadata (see referenceInput); UNKNOWN still
        // sends the references — a provider that cannot use them fails loudly, never silently.
        val support = info.referenceInput()
        val acceptsRefs = support != Support.UNSUPPORTED
        // Identity comes only from the character's own canonical references — never from generated
        // images: a generated shot is at most a scene hint and is never stored as a reference.
        // A photo with no face found is never sent as her face (the user, 2026-10-19): the face comes only from a picture that has one.
        val profileRefs = characters.references(character.id)
        val (faceCheckResult, made) = runPreflightInParallel(
            first = {
                val enabled = profileRefs.filter { !it.isDocument && it.enabled }
                val bad = enabled.filter { IdentityImage.hasFace(it.path) == false }.map { it.id }.toSet()
                val scores = enabled.associate { it.id to IdentityImage.selectionScore(it.path) }
                bad to scores
            },
            second = {
                val files = SameBytes(dao.generatedImagePathsForCharacter(character.id)) { it }
                profileRefs.filter { !it.isDocument && it.enabled && files.of(it.path) != null }.map { it.id }.toSet()
            },
        )
        val (faceless, faceScores) = faceCheckResult
        // PHO-15 (audit 9.5.0): a reference whose file is gone is left out while another face is there.
        val (selection, skippedMissing) = ReferenceSelection.forChatWithFiles(
            profileRefs,
            dev.flak.ai.data.ChatConfig.of(scope.conversation),
            generated = { it.id in made },
            faceScore = { faceScores[it.id] ?: 0 },
            hasFace = { it.id !in faceless },
        )
        if (skippedMissing > 0) dev.flak.ai.domain.background.JobLog.event("REFERENCE_FILE_MISSING", context.trace?.requestId.orEmpty(), "character=${character.id} skipped=$skippedMissing")
        val identitySet = selection.identity
        // IMG-135 (the user, 2026-11-14: «цим 4 можна дозволити робити без але тоді поставити позначки в списку моделей що вони чи інші не
        // можуть читати референси»): a generator that publishes no image input (Venice's lustify-v8, chroma, krea-2-turbo, wai-Illustrious)
        // makes her photo from her saved look alone (DESCRIPTION_ONLY), and the model list marks it «Без референсів» before it is chosen.
        // Before, FlaK refused her photo on it with nothing sent. Her face is required only from a model that takes it; a model that
        // takes it never gets her photo without it.
        val identityRequired = identitySet.primaryFace != null && request.type != "ENVIRONMENT" && acceptsRefs
        context.trace?.let {
            it.identityRequired = identityRequired
            it.modelSupportsReference = support.name
            it.primaryReferenceId = identitySet.primaryFace?.id.orEmpty()
            it.faceReferenceIds = identitySet.faces.map { f -> f.id }
            it.provider = target.provider.name
            it.model = target.model.id
        }
        val maxRefs = info.maxReferences()
        var refs = if (acceptsRefs) CharacterImagePromptCompiler.pickReferences(request.type, selection) else emptyList()
        // IMG-147: her figure and anatomy references only for a frame that shows them (BodyFrame).
        val frameIsUndressed = BodyFrame.undressed(scene.clothing, scene.posture, scene.action, context.change, context.cast?.composition.orEmpty())
        refs = refs.filter {
            val allowTag = !(frameIsUndressed && it !in identitySet.faces && !BodyFrame.isBody(it) && ReferenceTag.OUTFIT in it.tagList)
            allowTag && (it in identitySet.faces || !BodyFrame.isBody(it) ||
                BodyFrame.wants(it, scene.clothing, scene.posture, scene.action, context.change, composition = context.cast?.composition.orEmpty()))
        }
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
        val veniceCanvasNeeded = dev.flak.ai.network.VeniceImages.isVenice(target.provider.baseUrl) &&
            dev.flak.ai.network.VeniceImages.isEdit(info.raw) &&
            !(previous != null && context.edit) &&
            acceptsRefs &&
            info.param("aspect_ratio") == null &&
            (maxRefs == null || maxRefs >= 2)
        if (maxRefs != null) {
            var room = maxRefs - if (previous != null && context.edit) 1 else 0
            if (room < 1 && previous != null && context.edit && identityRequired) {
                previous = null
                room = maxRefs
            }
            if (refs.size > room.coerceAtLeast(0))
                throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Модель не вміщує всі активні референси персонажа; виберіть сумісну модель або вимкніть зайві референси")
            room -= refs.size
            // Reserve 1 image slot for NEW_PHOTO_CANVAS on Venice multi-edit models without aspect_ratio parameter,
            // so optional scene hints or user attachments do not push the canvas out and force a square face-crop base.
            // PHO-16 (audit 9.5.0): only a slot the user's own photos do not need — two faces, «одягни цю сукню» and a 3-image model
            // failed «Модель не вміщує всі потрібні фото-референси» though all three fit; the canvas then stays out (below).
            if (veniceCanvasNeeded && refs.isNotEmpty() && room > userRefs.size) room -= 1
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
        // VEN-07 (the user, 2026-11-15: «Fix Venice multi-edit layer order to avoid base plane conflicts»): Venice's multi-edit takes the
        // first image as the base it changes and the rest as layers (docs.venice.ai, image/multi-edit). A new photo sent her face crop
        // first, so the model edited a small square of her face — its framing, head tilt and skin came into every frame. A new photo's
        // base is an empty canvas of the photo's own shape; an edit's base stays the photo being changed.
        // Bounded by maxRefs so the canvas + references never exceed Venice's multi-edit image limit (3) or a 1-image model's limit.
        val totalRefsBeforeCanvas = refs.size + userRefs.size + if (previous != null) 1 else 0
        val veniceCanvas = veniceCanvasNeeded && refs.isNotEmpty() &&
            (maxRefs == null || totalRefsBeforeCanvas < maxRefs)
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
                clear = CharacterImagePromptCompiler.clearSkin(identity, context.cast?.appearance.orEmpty()),
                canvas = veniceCanvas,
                hasFreckles = CharacterImagePromptCompiler.hasFreckles(identity, context.cast?.appearance.orEmpty()),
            )
        val requestedCameraStyle = if (Regex("(?iu)(medium[ -]?format|середньоформат)").containsMatchIn(latestUserText)) "medium-format camera as requested" else ""
        val (prompt, chosen) =
            CharacterImagePromptCompiler.compile(
                identity,
                shotScene,
                photoState,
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
        val resolvedAspect = context.aspectRatio?.takeIf { it.isNotBlank() }
            ?: CharacterImagePromptCompiler.resolveAspectRatio(
                type = request.type,
                userText = latestUserText,
                composition = context.cast?.composition.orEmpty(),
                action = scene.action,
                posture = scene.posture,
                location = scene.location,
                others = context.cast?.others.orEmpty(),
                orientationHint = context.cast?.orientation.orEmpty(),
            )
        val sent = buildList {
            if (previous != null && context.edit) add(previous to "PREVIOUS_SHOT_TO_EDIT")
            else if (veniceCanvas) add(referenceStore.canvas(CharacterImagePromptCompiler.parameters(character.photoQuality, request.type, info, resolvedAspect).optString("aspect_ratio").ifBlank { resolvedAspect }) to "NEW_PHOTO_CANVAS")
            refs.forEach {
                val label = if (it == identitySet.primaryFace) "IDENTITY_PRIMARY_FACE" else if (it in identitySet.faces) "IDENTITY_FACE" else if (it in identitySet.body) "IDENTITY_BODY" else CharacterImagePromptCompiler.label(it)
                // A face reference goes as the person only: a screen capture whole sent its interface, text and thumbnails into
                // the photo (Pixel 10, 2026-10-15). The user's file is kept as it is.
                val value = "${it.mime}|${it.path}"
                add((if (label == "IDENTITY_PRIMARY_FACE" || label == "IDENTITY_FACE") referenceStore.identityImage(value, head = info.id.contains("seedream", ignoreCase = true)) else value) to label)
            }
            userRefs.forEach { add(it to "USER_REFERENCE:" + roles.joinToString("+") { r -> r.name }) }
            if (previous != null && !context.edit) add(previous to "PREVIOUS_SHOT_SCENE_ONLY")
        }
        if (identityRequired && sent.none { it.second == "IDENTITY_PRIMARY_FACE" || it.second == "IDENTITY_FACE" })
            throw dev.flak.ai.domain.visual.ReferenceTransportFailed("Канонічний референс обличчя не ввійшов у запит моделі")
        dev.flak.ai.domain.background.JobLog.event("IMAGE_INPUT_READY", context.trace?.requestId.orEmpty(),
            "model=${target.model.id} modality=image references=${sent.size} appearanceInjected=${characterAppearance(character).isNotBlank()} transport=${dev.flak.ai.domain.photo.PhotoGeneratorAdapter.transportLabel(sent.isEmpty(), info.api == dev.flak.ai.domain.ModelApi.CHAT, target.provider.baseUrl)}")
        val sourceGuide = if (context.requiredPrevious) context.sourceAssignments.joinToString(" ", prefix = "\nEdit source assignments: Image 1 is the primary edit base. ") { (image, field) ->
            val index = sent.indexOfFirst { it.first == image } + 1
            "Use $field only from reference image $index; preserve the base for other features."
        } else ""
        val realSent = sent.filter { it.second != "NEW_PHOTO_CANVAS" }
        val resolvedReferenceIds = realSent.map { (value, label) -> refs.firstOrNull { "${it.mime}|${it.path}" == value || IdentityImage.sourceName(value.substringAfter('|')) == java.io.File(it.path).nameWithoutExtension && label.startsWith("IDENTITY") }?.id ?: if (label.startsWith("USER_REFERENCE")) "user_reference" else "previous_shot" }
        context.trace?.let { t ->
            t.referenceIds = resolvedReferenceIds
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
        val seedream = info.id.contains("seedream", ignoreCase = true)
        val providerPrompt = characterPhotoInput(
            name = character.name,
            identity = identity,
            scene = shotScene,
            request = photoRequest,
            // The resolved action authorizes this turn, including short follow-ups such as
            // "from the other side" which the standalone keyword router cannot recognize.
            // Only what the turn asks of her picture: «Я зараз на кухні в червоній сорочці» is the user, not the photo (Speakers).
            currentRequest = dev.flak.ai.domain.visual.Speakers.aboutCharacter(latestUserText, dev.flak.ai.domain.visual.Speakers.Speaker.USER).takeIf { userAction }.orEmpty(),
            referenceLabels = sent.map { it.second },
            freshScene = context.freshScene,
            moved = moved,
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
            expression = shotScene.emotional.ifBlank { lock?.expression.orEmpty() },
            expressionLocked = lock != null && !lock.isEmpty,
            fidelity = context.fidelity,
            sourceGuide = sourceGuide,
            requestSuppliesScene = requestSuppliesScene,
            cast = context.cast,
            age = dev.flak.ai.domain.visual.Signals.savedAge(character),
            presetStyle = presetStyle,
            aspectRatio = resolvedAspect,
            compact = seedream && !context.briefFailed && dev.flak.ai.domain.photo.PhotoExperiment.variant != dev.flak.ai.domain.photo.PhotoExperiment.Variant.LABELLED,
        )
        context.trace?.characterContext = true
        // The request reaches the generator as typed; only the minor guard can stop it (docs/CONTENT_POLICY.md).
        val normalizedPrompt = dev.flak.ai.domain.adult.GenerationPromptNormalizer.normalize(providerPrompt,
            minorPossible = context.signals.minorPossible ||
                dev.flak.ai.domain.visual.Signals.forCharacter(listOf(latestUserText), character).minorPossible,
            userWords = latestUserText)
        if (normalizedPrompt.forbidden) throw dev.flak.ai.domain.adult.AdultGenerationRefused()
        // IMG-118: which lines still carry Cyrillic (only their labels, never the words) — a line a brief wrote in another language.
        if (dev.flak.ai.domain.visual.GeneratorEnglish.cyrillic(normalizedPrompt.text))
            dev.flak.ai.domain.background.JobLog.event("PROMPT_CYRILLIC", context.trace?.requestId.orEmpty(),
                normalizedPrompt.text.lines().filter { dev.flak.ai.domain.visual.GeneratorEnglish.cyrillic(it) }.joinToString("|") { it.substringBefore(':').take(24) })
        val autonomousPrompt = if (initiatedBy == "character" && !seedream) dev.flak.ai.domain.visual.AutonomousPhotoSafety.initial(normalizedPrompt.text, scene.clothing.isNotBlank()) else normalizedPrompt.text
        suspend fun generate(promptOverride: String? = null, traceOverride: dev.flak.ai.domain.visual.ImageTrace? = context.trace) =
            dev.flak.ai.domain.visual.generateAdapted(
                images,
                promptOverride ?: autonomousPrompt,
                sent.map { it.first },
                CharacterImagePromptCompiler.parameters(character.photoQuality, request.type, info, resolvedAspect).also { p ->
                    controls.keys().forEach { k -> p.put(k, controls.get(k)) }
                    if (!seedream && dev.flak.ai.domain.photo.PhotoGeneratorAdapter.shouldSendNegativePrompt(info) && !p.has("negative_prompt")) {
                        val freckles = CharacterImagePromptCompiler.hasFreckles(identity, context.cast?.appearance.orEmpty())
                        val faceCloseUp = CharacterImagePromptCompiler.isFaceCloseUp(context.cast?.composition.orEmpty())
                        val intimate = !faceCloseUp && CharacterImagePromptCompiler.isIntimateFrame(
                            scene.clothing,
                            scene.action,
                            scene.posture,
                            latestUserText,
                            context.change,
                            context.cast?.composition.orEmpty(),
                        )
                        val allowExplicitNegatives = dev.flak.ai.network.VeniceImages.isVenice(target.provider.baseUrl) ||
                            info.id.contains("uncensored", ignoreCase = true) ||
                            info.id.contains("seedream-v5", ignoreCase = true) ||
                            info.id.contains("seedream-5", ignoreCase = true)
                        p.put("negative_prompt", CharacterImagePromptCompiler.defaultNegativePrompt(freckles, intimate, allowExplicitNegatives))
                    }
                },
                sent.map { it.second },
                target.provider to target.model,
                // A proactive Character photo is not a user's consent to a second paid attempt.
                if (userAction) context.adaptation else dev.flak.ai.domain.visual.AdaptationMode.SAFE,
                context.signals,
                lock,
                ephemeral = scope.conversation.incognito,
                trace = traceOverride,
                autonomousPhoto = initiatedBy == "character",
                preset = context.preset,
                presetInPrompt = presetStyle != null,
                modelInfo = info,
                edit = context.edit,
                userRequest = latestUserText,
            )
        var result = generate()
        // PHOTO-QC-01: the photo checked as a photo editor would; a hard defect it names (another face, a wrong number of limbs, something
        // physically impossible) or requested visible body parts cut off by the frame asks for one new frame of the same request, and
        // the better of the two is kept. Never more than one: each frame is paid. A check that gives no verdict (no answer, a refusal) never stops a photo.
        var checked: JSONObject? = null
        var finalVerdict: dev.flak.ai.domain.visual.PhotoVerdict? = null
        context.check?.let { check ->
            val face = sent.firstOrNull { it.second == "IDENTITY_PRIMARY_FACE" || it.second == "IDENTITY_FACE" }?.first
            val faceExpected = face != null && photoRequest.type != "ENVIRONMENT" && context.cast?.faceInFrame != false
            val checkRequest = dev.flak.ai.domain.visual.PhotoCheck.requestOf(result.finalPrompt)
            val firstImage = result.images.firstOrNull() ?: return@let
            var again: dev.flak.ai.domain.visual.AdaptedResult? = null
            try {
                val first = check("${firstImage.mime}|${firstImage.path}", face, checkRequest)
                finalVerdict = first
                val verdicts = JSONArray().apply { first?.let { put(it.toJson()) } }
                val firstFraming = dev.flak.ai.domain.visual.AnatomyConsistency.assessFraming(first)
                checked = JSONObject().put("verdicts", verdicts).put("regenerated", false).put("kept", 1)
                    .put("qualityConfirmed", first?.confirmed(faceExpected) == true)
                    .put("framingStatus", firstFraming.framingStatus)
                    .put("outOfFrame", JSONArray(firstFraming.outOfFrame))
                val qualityDefect = first != null && (first.skin == "plastic" || first.detail == "soft" || (first.scene != null && first.scene <= 4))
                if (first == null || (!first.hardDefect && !firstFraming.shouldOfferWiderFraming && !qualityDefect)) return@let
                dev.flak.ai.domain.background.JobLog.event("PHOTO_CHECK_REGENERATE", context.trace?.requestId.orEmpty(),
                    "limbs=${first.limbs.size} physics=${first.physics.size} anotherFace=${first.anotherFace} outOfFrame=${first.outOfFrame.size} skin=${first.skin} detail=${first.detail} scene=${first.scene}")
                val retryPrompt = if (firstFraming.shouldOfferWiderFraming) {
                    dev.flak.ai.domain.visual.AnatomyConsistency.widerFramingPromptAdjustment(
                        result.finalPrompt.ifBlank { autonomousPrompt },
                        firstFraming.outOfFrame,
                    )
                } else null
                val retryTrace = context.trace?.forkForAttempt(clearReplay = retryPrompt != null)
                again = try { generate(retryPrompt, retryTrace) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                val secondImage = again?.images?.firstOrNull()
                if (secondImage == null) {
                    if (again != null || retryTrace != null) retryTrace?.let { context.trace?.applyRetryAttempt(it, keepRetry = false) }
                    return@let
                }
                val second = check("${secondImage.mime}|${secondImage.path}", face, dev.flak.ai.domain.visual.PhotoCheck.requestOf(again.finalPrompt))
                second?.let { verdicts.put(it.toJson()) }
                // An unverified retry can only displace a severely defective first frame. Record that uncertainty.
                val firstSevere = first.anotherFace || first.weight >= 2
                val keepSecond = if (second == null) firstSevere else dev.flak.ai.domain.visual.PhotoCheck.isBetterOrEqual(second, first)
                retryTrace?.let { context.trace?.applyRetryAttempt(it, keepRetry = keepSecond) }
                val (kept, dropped) = if (keepSecond) again to result else result to again
                dropped.images.forEach { image -> dao.delete(image); java.io.File(image.path).delete() }
                result = kept
                again = null
                finalVerdict = if (keepSecond) second else first
                val finalFraming = dev.flak.ai.domain.visual.AnatomyConsistency.assessFraming(finalVerdict)
                checked = JSONObject().put("verdicts", verdicts).put("regenerated", true).put("kept", if (keepSecond) 2 else 1)
                    .put("qualityConfirmed", finalVerdict?.confirmed(faceExpected) == true)
                    .put("framingStatus", finalFraming.framingStatus)
                    .put("outOfFrame", JSONArray(finalFraming.outOfFrame))
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    again?.images?.forEach { image -> runCatching { dao.delete(image); java.io.File(image.path).delete() } }
                }
                dev.flak.ai.domain.background.JobLog.event("PHOTO_CHECK_PRESERVED_FRAME1", context.trace?.requestId.orEmpty(), "reason=timeout_during_qc")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    again?.images?.forEach { image -> runCatching { dao.delete(image); java.io.File(image.path).delete() } }
                }
                dev.flak.ai.domain.background.JobLog.event("PHOTO_CHECK_ABORTED_QC", context.trace?.requestId.orEmpty(), "reason=cancelled_during_qc")
                throw cancelled
            }
        }
        val framingAssessment = dev.flak.ai.domain.visual.AnatomyConsistency.assessFraming(finalVerdict)
        val generated = result.images
        val localMetrics = generated.firstOrNull()?.let { image ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                dev.flak.ai.domain.photo.FrameDetail.read(image.path)
            }
        }
        val factualPose = scene.posture.ifBlank { chosen["action"].orEmpty() }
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
                    pose = factualPose,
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
        val framingBase = context.cast?.composition?.takeIf { it.isNotBlank() }
            ?: chosen["camera"].orEmpty().ifBlank { request.type.lowercase() }
        val factualFraming = if (framingAssessment.framingStatus == dev.flak.ai.domain.visual.AnatomyConsistency.FRAMING_CROPPED && framingAssessment.outOfFrame.isNotEmpty()) {
            "$framingBase (cropped: ${framingAssessment.outOfFrame.joinToString(", ")} out of frame)"
        } else framingBase
        val note =
            "The photo is attached to your message; refer to it naturally, do not describe it as an image file." +
                // A model with no image input (IMG-135): her photo from her saved look, never claimed as her exact face.
                (if (identityDroppedByModel) " Note: the current image model cannot use ${character.name}'s reference photo, only a text description, so the result may not match ${character.name}'s actual face — say so plainly if the user asks or expects the same face, do not claim it is guaranteed." else "") +
                (if (framingAssessment.framingStatus == dev.flak.ai.domain.visual.AnatomyConsistency.FRAMING_CROPPED && framingAssessment.outOfFrame.isNotEmpty())
                    " Note: ${framingAssessment.outOfFrame.joinToString(", ")} ${if (framingAssessment.outOfFrame.size == 1) "is" else "are"} cropped or out of frame in the delivered photo; do not claim it is visible." else "")
        return PhotoOutcome(
            generated.map { "${it.mime}|${it.path}" },
            JSONObject()
                .put("status", "sent")
                .put("count", generated.size)
                .put("shown", "${request.type.lowercase()}: ${request.scene}")
                .put("outfit", scene.clothing)
                .put("place", scene.location)
                .put("pose", factualPose)
                .put("framing", factualFraming)
                .put("framingStatus", framingAssessment.framingStatus)
                .put("outOfFrame", JSONArray(framingAssessment.outOfFrame))
                .put("note", note)
                .toString(),
            imageIds = generated.map { it.id },
            check = checked,
            framingStatus = framingAssessment.framingStatus,
            outOfFrame = framingAssessment.outOfFrame,
            prompt = result.finalPrompt,
            referenceIds = resolvedReferenceIds,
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
                    .apply { localMetrics?.let { put("localFrameMetrics", it) } }
                    .put("references", JSONArray(identityRefs.map { it.id }))
                    .put("referenceNames", JSONArray(identityRefs.map { it.name.ifBlank { it.id } }))
                    .put("referenceCount", realSent.size)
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
 * Each saved field with its name (IMG-63, frozen pipeline with the user's permission): Character 1's «зелені.; природна.; струнка;
 * пишні груди.» left the brief to guess which was her eyes, and the generator got the bare words when the brief wrote no look.
 */
internal fun conciseAppearance(identity: VisualIdentity, limit: Int): String =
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
    fun cut(value: String) = wholePhrase(value.trim().replace(';', ','), SCENE_VALUE_LIMIT)
    // The scene brief often writes the same words for action and pose: said once, as the pose.
    val action = cut(scene.action).takeUnless { it.equals(cut(scene.posture), ignoreCase = true) }.orEmpty()
    // IMG-132: one arm «folded» across her chest is said as laid there — folded is how both arms are drawn (13.11 23:12: «one arm raised
    // to her hair and the other arm folded across her chest» came with a third hand holding the folded arm).
    fun arms(value: String) = dev.flak.ai.domain.visual.PoseWords.oneArmLaid(value)
    return listOf("place" to cut(scene.location), "action" to arms(action), "outfit" to cut(scene.clothing),
        "pose" to arms(cut(scene.posture)), "props" to arms(cut(scene.held)),
        "physical" to cut(scene.physical), "light" to cut(scene.lighting))
        .filter { it.second.isNotBlank() }.joinToString("; ") { (key, value) -> "$key: $value" }
}

/**
 * held_objects that hold nothing (IMG-81): the brief is asked for an empty value when her hands are free and writes «none — her
 * hands are free, one resting on the table» beside a pose that already says that hand («one hand resting on the table near the
 * phone», Character 1 03.11 11:18) — her hands said twice, and the third hand came back. Read through [VisualScene.held]: nothing in
 * her hands is no object for the summary, the lock or the legacy packet. «empty wine glass», «nothing but the towel» are objects.
 */
private val HOLDS_NOTHING = Regex("(?iu)^\\s*\\(?\\s*(" +
    // «none», «(none)», «nothing», «empty», «n/a» — alone or before a dash or punctuation («none — her hands are free, …»)
    "(none|nothing|empty|n/a)\\s*\\)?\\s*($|[—–,;.:-])" +
    // «nothing in her hands», «empty-handed»
    "|nothing in (her |his |their |both )?hands\\b|empty[- ]handed\\b" +
    // «her hands are free», «both hands empty»; one hand free only when that is all the value says («her hand is free, the other
    // holds a mug» holds the mug)
    "|(her |his |their |both )*hands (are )?(free|empty)\\b|(her |his |their )?hand (is )?(free|empty)\\s*\\.?\\s*$)")

/** held_objects that name something in her hands; a value that opens by saying nothing is held names nothing ([HOLDS_NOTHING]). */
internal fun holdsSomething(heldObjects: String): Boolean = heldObjects.isNotBlank() && !HOLDS_NOTHING.containsMatchIn(heldObjects)

/**
 * Words of a place that say which place it is: never a word every place has («room», «home»), a preposition, its size, light or
 * time. A short word is one only when it names a place («bed», «car», «gym»).
 */
private val NOT_WHICH_PLACE = setOf("room", "area", "place", "space", "spot", "corner", "house", "home", "apartment", "flat",
    "building", "floor", "wall", "window", "door", "mirror", "bench", "inside", "outside", "indoor", "outdoor",
    "near", "next", "front", "behind", "with", "after", "before", "from", "into", "onto", "their", "under", "over", "above", "below",
    "beside", "between", "across", "along", "around", "through", "toward", "against", "within", "small", "large", "little", "cozy",
    "cosy", "bright", "dark", "dimly", "warm", "morning", "evening", "night", "daytime", "late", "early", "plain", "everyday",
    "visible", "background", "table", "chair", "desk", "wooden", "light", "lighting", "lamp", "ceiling", "soft", "natural",
    "scene", "setting", "modern", "clean", "simple", "typical", "ordinary", "casual", "quiet", "empty", "white", "grey", "gray",
    "black", "beige", "brown", "blue", "green", "red", "pink", "tile", "tiled", "glass", "metal", "concrete", "brick", "shelf",
    "shelves", "curtain", "blanket", "pillow", "cushion", "sheet", "sheets", "clothing", "clothes", "person", "woman", "girl",
    "people", "nearby", "there", "here", "some", "few", "many", "several", "other", "another", "showing", "seen", "looking",
    "standing", "sitting", "lying", "path", "side", "edge", "part", "view", "shot", "frame", "photo", "daylight", "shadow",
    "shadows", "glow", "streetlight", "streetlights", "dim", "sunlight", "afternoon", "air", "steam", "steamy")
private val SHORT_PLACES = setOf("bed", "car", "bar", "gym", "pub", "spa", "sea", "bus", "van", "cab", "tub", "den", "inn", "zoo", "lab")
private val HOME_WORDS = setOf("home", "house", "apartment", "flat")

private fun placeWords(location: String): Set<String> =
    Regex("\\p{L}+").findAll(location.lowercase()).map { word ->
        when (val s = singular(word.value)) {
            "couch" -> "sofa"
            "café" -> "cafe"
            else -> s
        }
    }.filter { (it.length >= 4 || it in SHORT_PLACES) && it !in NOT_WHICH_PLACE }.toSet()

private val PRIVATE_INTIMATE_CLOTHING_RX = Regex(
    "(?iu)(?<![\\p{L}])(?:lingerie|panties|thong|briefs|bra|bralette|negligee|nightgown|babydoll|underwear|undressed|naked|" + NUDE_WORD + "|nothing\\s+on|no\\s+clothing|трусик\\p{L}*|стрінг\\p{L}*|білизн\\p{L}*|ліфчик\\p{L}*|бюстгальт\\p{L}*|без\\s+одяг\\p{L}*|гол[ао](?![\\p{L}]))(?![\\p{L}])"
)
private val SWIMWEAR_RX = Regex("(?iu)(?<![\\p{L}])(?:bikini|swimsuit|swimwear|купальник\\p{L}*)(?![\\p{L}])")
private val PUBLIC_PLACE_RX = Regex(
    "(?iu)(?<![\\p{L}])(?:street|park|cafe|café|coffee\\s*shop|restaurant|mall|store|shop|supermarket|cashier|checkout|office|workplace|bus|minibus|train|metro|subway|station|airport|city|alley|sidewalk|square|walkway|outdoors|outside|вулиц\\p{L}*|парк\\p{L}*|кав.?ярн\\p{L}*|кафе|ресторан\\p{L}*|магазин\\p{L}*|касі|офіс\\p{L}*|робот\\p{L}*|автобус\\p{L}*|метро|вокзал\\p{L}*)(?![\\p{L}])"
)
private val FITTING_OR_PRIVATE_PLACE_RX = Regex("(?iu)\\b(?:changing|fitting|locker|restroom|bathroom)\\b|роздягальн\\p{L}*|примірочн\\p{L}*")

internal fun isPrivateIntimateClothing(clothing: String): Boolean =
    clothing.isNotBlank() && !SWIMWEAR_RX.containsMatchIn(clothing) && PRIVATE_INTIMATE_CLOTHING_RX.containsMatchIn(clothing)

private val HOME_PLACE_RX = Regex(
    "(?iu)(?<![\\p{L}])(?:bedroom|living\\s*room|kitchen|home|apartment|flat|bed|sofa|couch|спальн\\p{L}*|вітальн\\p{L}*|кухн\\p{L}*|вдома|дома|квартир\\p{L}*|ліжк\\p{L}*|диван\\p{L}*)(?![\\p{L}])"
)

/**
 * PHO-02 (audit 9.5.0): her room at home is no public place for what is seen from it — «bedroom, city lights outside the window», which the
 * brief itself asks for in the evening, changed her lingerie into outerwear. A public word counts only before her home place and not as
 * its adjective («a cafe near her home» is public, «city apartment» and «bedroom, city lights outside» are home).
 */
internal fun isPublicPlace(location: String): Boolean {
    if (location.isBlank() || FITTING_OR_PRIVATE_PLACE_RX.containsMatchIn(location)) return false
    val public = PUBLIC_PLACE_RX.find(location) ?: return false
    val home = HOME_PLACE_RX.find(location) ?: return true
    return public.range.first < home.range.first && !Regex("^\\s+\\S*\\s*$").matches(location.substring(public.range.last + 1, home.range.first))
}

internal fun reconcilePrivateClothingAndPublicPlace(scene: VisualScene, userText: String): VisualScene {
    if (!isPrivateIntimateClothing(scene.clothing) || !isPublicPlace(scene.location)) return scene
    val userAskedPrivate = PRIVATE_INTIMATE_CLOTHING_RX.containsMatchIn(userText)
    val userAskedPublic = isPublicPlace(userText)
    if (userAskedPrivate && userAskedPublic) return scene
    return if (userAskedPrivate) {
        scene.copy(location = "her bedroom at home", nearbyObjects = "", lighting = "")
    } else {
        scene.copy(clothing = "casual everyday outerwear suitable for the place")
    }
}

private fun atHome(location: String): Boolean = Regex("\\p{L}+").findAll(location.lowercase()).any { singular(it.value) in HOME_WORDS }

private fun singular(word: String): String = if (word.length > 4 && word.endsWith("s") && !word.endsWith("ss")) word.dropLast(1) else word

/** One place word inside the other: «bed» and «bedroom», «bath» and «bathroom», «bath» and «bathtub». */
private fun samePlaceWord(a: String, b: String): Boolean {
    if (a == b) return true
    val (short, long) = if (a.length <= b.length) a to b else b to a
    return long.startsWith(short) && long.removePrefix(short) in setOf("room", "tub", "side")
}

internal const val SCENE_VALUE_LIMIT = 220

/** At most [limit] characters, cut at a word: «shot from t» lost «from the side» (Pixel 10 rc.9). */
internal fun wholeWords(text: String, limit: Int): String =
    if (text.length <= limit) text else text.take(limit).substringBeforeLast(' ').trimEnd(',', ';', ' ')

/** A word that cannot end a phrase: «…a mirror on the opposite wall, and a» (IMG-91, again in IMG-117). */
private const val FUNCTION_WORDS = "and|or|but|a|an|the|of|with|to|in|on|at|by|from|for|into|onto|over|under|behind|across|through|around|" +
    "against|along|beside|between|toward|towards|above|below|near|her|his|its|their|is|are|as|than|that|which|while"
private val DANGLING = Regex("(?iu)(?:[,;]?\\s+(?:$FUNCTION_WORDS))+\\s*$")
private val STARTS_A_PHRASE = Regex("(?iu)(?:$FUNCTION_WORDS|\\p{L}+ing)")

/** «…of her bare» or «…a warm»: a determiner and one word at a cut whose phrase goes on with no comma is a phrase cut in half. */
private val HALF_PHRASE = Regex("(?iu)\\s+(?:a|an|the|her|his|its|their|this|that|one)\\s+\\p{L}+$")

/**
 * At most [limit] characters, cut at a word as before (folder 1's photos, rc.22 … 8.3.3), with no article, preposition or conjunction
 * left hanging (IMG-91; IMG-117 brings it back after the 8.3.3 restore). 12.11 on 8.5.8: «place: in a changing room, …, a mirror on
 * the;» and «light: …, the bare bulb overhead …, the.» went to the generator. Never cut at the last comma instead: «a short white
 * towel …, leaving the upper curve of her bare bottom visible» lost what the frame shows.
 */
internal fun wholePhrase(text: String, limit: Int): String {
    if (text.length <= limit) return text
    // A cut that falls between two words keeps the last of them whole.
    val head = text.take(limit)
    val cut = (if (text[limit].isWhitespace()) head else head.substringBeforeLast(' ')).trimEnd(',', ';', ' ')
    // The phrase goes on past the cut when the next word is no new phrase («…her bare | bottom»; «…her hair | over her shoulder» ends).
    val next = Regex("\\p{L}+").find(text.substring(cut.length).trimStart())?.takeIf { it.range.first == 0 }?.value
    val goesOn = next != null && !STARTS_A_PHRASE.matches(next)
    return (if (goesOn) cut.replace(HALF_PHRASE, "") else cut).replace(DANGLING, "").trimEnd(',', ';', ' ', '—', '-')
}


/** The exact, small text packet sent with the selected image references. */
/** A composition that is a shot of her reflection (never a background mirror at the edge or behind her). */
private val MIRROR_SHOT = Regex(
    "(?iu)(?:" +
        "\\bmirror\\s+(?:selfie|shot|photo|pic|picture|reflection)\\b" +
        "|\\b(?:in|into|through)\\s+(?:the|a|her)?\\s*mirror\\b" +
        "|\\b(?:reflected|reflection)\\s+in\\s+(?:the|a|her)?\\s*mirror\\b" +
        "|\\bfacing\\s+(?:the|a|her)?\\s*mirror\\b" +
        "|(?:селф[іи]|фото|знімок|світлин\\p{L}*|кадр|відображен\\p{L}*|отражен\\p{L}*)\\s+(?:в|у)\\s+дзеркал\\p{L}*" +
        "|(?:в|у)\\s+дзеркал[іе]" +
        "|дзеркальн\\p{L}*\\s+(?:селф[іи]|фото|знімок)" +
        "|зеркальн\\p{L}*\\s+(?:селфи|фото|снимок)" +
        ")"
)

internal fun isMirrorShot(composition: String): Boolean = MIRROR_SHOT.containsMatchIn(composition)

/**
 * A frame that shows her from behind (IMG-99, the user's permission, 2026-11-10: «Так, дозволяю»; restored by IMG-117): no front camera at arm's length
 * sees her back. Backup 2026-11-10, 14:21 and 14:24: the brief answered SELFIE with «from behind and a little to the side so her bare
 * bottom … in view» and the pose «turned away from the camera, her back to it»; the prompt added «Capture: SELFIE — her front camera's
 * own view» and «never a view of her … from behind», and both photos came as front selfies of her face (the user: «а де попка?»). The
 * brief is told so already (IMG-83); its answer is checked here, as her whole figure is (IMG-87). Light that comes from behind her is
 * no view of her.
 */
private val REAR_VIEW = Regex(
    "(?iu)\\b(?:from (?:the side and )?|(?:from\\s+)?slightly\\s+)behind\\b(?!\\s+(?:the|a|an|his|its|their)\\b)(?!\\s+her\\s+(?:ear|hair|hand|fingers|glasses|curtain|door|book|phone|cup|mug)\\b)|" +
        "\\bfrom the back\\b(?!\\s+(?:seat|row|of|door|room|yard|garden|window|porch|table|corner)\\b)|" +
        "\\bcamera\\s+(?:is\\s+)?(?:slightly\\s+)?behind\\s+her\\b|\\bturned\\s+her\\s+back\\b|" +
        "\\b(?:her|with the) back (?:(?:fully )?turned )?to(?:ward)? (?:the camera|the lens|the phone|the viewer)\\b|\\bturned away from the (?:camera|lens)\\b|" +
        "\\brear view\\b|\\bthree[- ]?quarters?\\s+rear\\b|\\b3/4\\s+rear\\b")
/** «her back to it» is a view only when «it» is the camera: the clause names it before («facing the phone on the shelf, her back to it»
 *  is no such clause; «the camera on a tripod, her back to it» is). A headboard, a door or a mirror her back is to is no view of her. */
private val BACK_TO_IT = Regex("(?iu)\\b(?:camera|lens|phone)\\b[^,;.]{0,60}?,?\\s*(?:her|with the) back (?:turned )?to(?:ward)? it\\b")
/** What stands right before «from behind» when it is no view of her: light, or someone holding her. A view verb between them makes it a view. */
private val NOT_A_VIEW_BEFORE = Regex("(?iu)\\b(?:light|lit|sun\\w*|glow\\w*|lamp\\w*|backlit|shining|daylight|hug\\w*|hold\\w*|embrac\\w*|around her)\\b(?:\\s+(?!(?:seen|shot|photographed|taken|viewed|framed|she|is)\\b)[\\w'-]+){0,3}\\s*$")
internal fun seenFromBehind(vararg values: String): Boolean = values.any { value ->
    BACK_TO_IT.containsMatchIn(value) || REAR_VIEW.findAll(value).any { match ->
        val needsViewCheck = match.value.startsWith("from", ignoreCase = true) || match.value.contains("slightly behind", ignoreCase = true)
        !needsViewCheck || !NOT_A_VIEW_BEFORE.containsMatchIn(value.substring(0, match.range.first))
    }
}

/** The phone a value names: in a front-camera selfie it is the camera, said by the Capture line only (IMG-57). */
private val PHONE = Regex("(?iu)\\b(phone|smartphone|cellphone)s?\\b|\\bholding (?:the |a )?camera\\b|\\bcamera[- ]holding\\b|\\bselfie arm\\b")

/** Stale phone-in-hand claims from an earlier mirror/selfie when the shot is now taken by a timer or external camera. */
private val HELD_PHONE = Regex(
    "(?iu)\\b(?:holding|raising|lifts?|lifting)\\s+(?:the\\s+|a\\s+|her\\s+|his\\s+|their\\s+)?(?:phone|smartphone|cellphone|camera)\\b" +
        "|\\b(?:phone|smartphone|cellphone)\\s+(?:in\\s+(?:one|her|his|their)\\s+(?:left\\s+|right\\s+)?hand|held|raised)\\b" +
        "|\\bholding\\s+(?:the\\s+|a\\s+)?camera\\b|\\bcamera[- ]holding\\b|\\bselfie\\s+arm\\b"
)

/**
 * The arm that holds a front-camera selfie's phone, said by the Capture line only (IMG-82). Backup 2026-11-06, Character 1 05.11 22:28: the
 * pose said «arm extended in front of her» and the composition «front-camera selfie at arm's length» beside the Capture line's «from
 * arm's length» — Seedream drew both her arms reaching to the lens and her other hand on her shoulder: a third hand.
 */
private val CAMERA_ARM = Regex("(?iu)\\b(arms?\\s+(?:\\w+\\s+){0,2}?(?:extended|outstretched|stretched out|held out|reaching)|(?:extended|outstretched) arms?|arm'?s'?[- ]length|reaching (?:out )?(?:toward|towards|to|for) the (?:camera|lens))\\b")

/**
 * [text] without its clauses that name the phone or the arm that holds it. Backup 2026-10-22 05:08, Character 1: the brief put her
 * selfie's phone in her pose («phone raised at arm's length a little above eye level») and her hands («phone in one hand»), and the
 * generator drew her taking a selfie, seen from the side, or a second phone in her free hand.
 */
internal fun withoutThePhone(text: String): String =
    Regex("[^,;]+[,;]?").findAll(text).map { it.value }.filterNot { PHONE.containsMatchIn(it) || CAMERA_ARM.containsMatchIn(it) }
        .joinToString("").trim().trimEnd(',', ';').trim()

internal fun withoutHeldPhone(text: String): String =
    Regex("[^,;]+[,;]?").findAll(text).map { it.value }.filterNot { HELD_PHONE.containsMatchIn(it) }
        .joinToString("").trim().trimEnd(',', ';').trim()

/** A clause that names one of her hands or arms. */
private val A_HAND = Regex("(?iu)\\b(hand|hands|palm|palms|arm|arms|forearm|forearms|elbow|elbows|wrist|wrists)\\b")
/** A clause that names a second hand/arm or both: in a front-camera selfie the phone's hand is the other one. */
private val MORE_HANDS = Regex("(?iu)\\b((?:other|second|another|both|two)\\s+(?:hands?|arms?|forearms?|elbows?|wrists?)|hands|palms|arms|forearms|elbows|wrists)\\b")
private val OTHER_HAND_ONLY = Regex("(?iu)\\bother\\s+(?:hand|arm|forearm|elbow|wrist)\\b")
private val TRAILING_OTHER_HAND = Regex("(?iu)(?:[,;]|\\s+(?:and|while))\\s*\\bthe\\s+other\\s+(?:(?:hand|arm|forearm|elbow|wrist)\\b|(?:on|at|in|by|near|against|behind|across|over|under|resting|holding|touching|raised|lifted|tucked|down|relaxed)\\b)[^,;.]*")

/**
 * A front-camera selfie's scene gives her one free hand, in the order the summary says them — action, pose, props (IMG-82): the
 * Capture line says the phone and its hand. Character 1 05.11 23:01: the action «one hand raised toward her face» and the props «the
 * other hand raised near her face» — both hands raised and none for the phone. The first clause that names a hand stays; a later
 * one goes, and so does any clause that names both hands. A clause without a hand («white fluid wet on her fingers») stays.
 */
internal fun oneFreeHand(values: List<String>): List<String> {
    var said = false
    return values.map { value ->
        Regex("[^,;]+[,;]?").findAll(value).mapNotNull { m ->
            val clause = m.value
            when {
                !A_HAND.containsMatchIn(clause) -> clause
                said || MORE_HANDS.containsMatchIn(clause) && !OTHER_HAND_ONLY.containsMatchIn(clause) -> null
                else -> {
                    said = true
                    val otherMatch = TRAILING_OTHER_HAND.find(clause)
                    if (otherMatch != null && A_HAND.containsMatchIn(clause.substring(0, otherMatch.range.first))) {
                        TRAILING_OTHER_HAND.replace(clause, "").trimEnd()
                    } else clause
                }
            }
        }.joinToString("").trim().trimEnd(',', ';').trim()
    }
}

/**
 * The front camera's view of a selfie that is not a mirror shot, and what it never is (IMG-57). IMG-118 (the user's «даю», 2026-11-12):
 * level with her eyes and with no wide angle — 11:52 and 11:53 came as an ultra-wide selfie from above, her face large and stretched.
 */
internal const val SELFIE_VIEW = "front camera at eye level in front of her, natural lens perspective; gaze and head tilt follow her live expression; never from above, the side, behind or a distance"
internal const val WIDER_SELFIE_VIEW = "front camera at eye level in front of her, framing matching the requested composition with natural lens perspective; gaze and head tilt follow her live expression; never from above, the side, behind or a distance"

internal val WIDER_SELFIE_REQUEST = Regex(
    "(?iu)(?<![\\p{L}])(" +
        "waist[- ]up|three[- ]quarter|3/4|full[- ]?body|full[- ]?length|thighs|knees|hips|vulva|pussy|vagina|crotch|genitals|bottom|butt|buttocks|" +
        "(?:spread|parted|open)\\s+legs|" +
        "по\\s+пояс|в\\s+повний\\s+зріст|на\\s+весь\\s+зріст|три\\s+чверті|до\\s+стегон|до\\s+колін|" +
        "поп(?:а|у|и|і|ою|е)|попк(?:а|у|и|і|ою|ой)|попочк\\p{L}*|попц(?:і|ю)|сідниц\\p{L}*|пізд\\p{L}*|пизд\\p{L}*|вагін\\p{L}*|вульв\\p{L}*|клітор\\p{L}*|розсун\\p{L}*|позстав\\p{L}*" +
        ")(?![\\p{L}])"
)
internal val WIDER_SELFIE_COMPOSITION = Regex("(?iu)\\b((?:three[- ]quarter|3/4)\\s+(?:shot|view|length|body|figure|framing|portrait)|full[- ]?body|full[- ]?length|from\\s+(?:the\\s+|her\\s+)?(?:waist|hips)\\s+down|thighs|knees)\\b")
internal val ACTIVE_ARM_POSE = Regex("(?iu)\\b(hands?|arms?|forearms?|elbows?|wrists?|fingers?|palms?|raised|lifting|holding|touching|resting\\s+on|leaning|propping|hug|hugging|covering|рука|руки|рукою|руками|трима\\p{L}*|підня\\p{L}*|торка\\p{L}*)\\b")

/** A composition that puts the camera above or below her: the height is the request's own (IMG-58). */
internal val CAMERA_ABOVE_OR_BELOW = Regex("(?iu)(above|overhead|from below|below her|low[- ]angle|high[- ]angle|top[- ]down|bird'?s[- ]eye|worm'?s[- ]eye|looking (?:down|up) at|floor[- ]level|ground[- ]level|from the floor|зверху|згори|знизу|з висок|з висоти|сверху|снизу)")

private val FACIAL_FEATURE_VALUE = Regex(
    "(?iu)(?<![\\p{L}])(freckl\\p{L}*|mole\\p{L}*|beauty\\s+mark|dimple\\p{L}*|lip\\p{L}*|cheek\\p{L}*|nose|nostril|eyebrow\\p{L}*|brow\\p{L}*|eyelash\\p{L}*|lash\\p{L}*|chin|forehead|jaw\\p{L}*|eye\\p{L}*|facial|face|" +
        "веснянк\\p{L}*|родимк\\p{L}*|ямочк\\p{L}*|губ\\p{L}*|щок\\p{L}*|щік\\p{L}*|ніс|нос\\p{L}*|бров\\p{L}*|вії|вій|підборід\\p{L}*|лоб\\p{L}*|облич\\p{L}*)(?![\\p{L}])"
)

/**
 * IMG-156 / 9.3.22: when a face reference image is sent and her face is in the frame, her hair, face, eyes, skin, and facial
 * features come from the face reference (`Subject`), never from `Appearance:` text — while keeping explicit `body` and non-facial `features`.
 */
internal fun withoutFaceReferenceTraits(appearance: String): String {
    val labeled = appearance.replace(Regex("(?iu),\\s*(?=(?:face|eyes|skin|body|features|hair|волос\\p{L}*|облич\\p{L}*|оч\\p{L}*|шкір\\p{L}*|особливост\\p{L}*)\\s*:)"), "; ")
    val filtered = labeled.split(';').map(String::trim).filter(String::isNotBlank).mapNotNull { part ->
        when {
            Regex("(?iu)^(?:hair|face|eyes|skin|волос\\p{L}*|облич\\p{L}*|оч\\p{L}*|шкір\\p{L}*)\\s*:").containsMatchIn(part) -> null
            Regex("(?iu)^(?:features|особливост\\p{L}*)\\s*:").containsMatchIn(part) &&
                FACIAL_FEATURE_VALUE.containsMatchIn(part.substringAfter(':')) -> null
            else -> part
        }
    }
    return filtered.joinToString("; ")
}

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
    /** IMG-117: the scene is at another place than the previous photo's ([VisualScene.movedFrom]): no «same place» is said. */
    moved: Boolean = false,
    /** IMG-138: her adult age as the user saved it ([dev.flak.ai.domain.visual.Signals.savedAge]), said in the Subject line. */
    age: Int? = null,
    /** Context-aware aspect ratio (`3:4`, `4:3`, `16:9`, `1:1`, etc.) to align horizontal composition cues when landscape. */
    aspectRatio: String? = null,
    /** T2: the image model is Seedream — the compact 4-slot caption ([dev.flak.ai.domain.photo.PhotoShotSpec.compact]). */
    compact: Boolean = false,
): String = dev.flak.ai.domain.photo.PhotoPromptAssembler.render(
    dev.flak.ai.domain.photo.PhotoShotSpec(
        name = name,
        identity = identity,
        scene = scene,
        request = request,
        currentRequest = currentRequest,
        referenceLabels = referenceLabels,
        freshScene = freshScene,
        moved = moved,
        shotRelation = shotRelation,
        wardrobeRelation = wardrobeRelation,
        style = style,
        natural = natural,
        avoid = avoid,
        legend = legend,
        change = change,
        framing = framing,
        expression = expression,
        expressionLocked = expressionLocked,
        fidelity = fidelity,
        sourceGuide = sourceGuide,
        requestSuppliesScene = requestSuppliesScene,
        cast = cast,
        presetStyle = presetStyle,
        age = age,
        aspectRatio = aspectRatio,
        compact = compact,
    )
)

/**
 * IMG-138 (the user, 2026-11-15: «дозволяю», after Venice drew the character younger than her face reference; IMG-90 of 8.4.1, withdrawn with the
 * 8.3.3 restore): the brief's «a young adult woman» names an age group, and with her saved age the generator is told the age itself —
 * «a 21-year-old woman». A person the brief did not name a gender for keeps its words, with the age after them. No saved age: as it is.
 */
internal fun withSavedAge(person: String, age: Int?): String {
    if (age == null) return person
    val p = person.trim().trimEnd('.')
    val noun = Regex("(?i)\\b(woman|man|girl|boy|guy|lady|female|male)\\b").find(p)?.value?.lowercase()?.let {
        when (it) { "girl", "lady", "female" -> "woman"; "boy", "guy", "male" -> "man"; else -> it } }
    return when {
        noun != null -> "a $age-year-old $noun"
        p.isBlank() -> "$age years old"
        else -> "$p, $age years old"
    }
}

/** The brief's «who she is» ([PhotoCast.person]) without her name at its start, in her letters or in Latin ones (IMG-118). */
internal fun personWithoutName(person: String, name: String): String {
    val forms = listOf(name.trim(), dev.flak.ai.domain.visual.GeneratorEnglish.latin(name.trim())).filter { it.isNotBlank() }.distinct()
    if (forms.isEmpty()) return person.trim()
    val lead = Regex("(?iu)^\\s*(?:" + forms.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}])[\\s,;:—–-]*")
    return person.replace(lead, "").trim()
}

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
    // Z3-04 (audit 9.5.0, the owner 2026-12-10: «так»): the references come chosen by the photo's own rules (faces first, a real face
    // before FlaK's generated one, body references only for a frame that shows her figure) and keep that order: the first is the one a
    // first-frame model takes. Sorting PRIMARY first again put a generated or faceless PRIMARY there.
    val refs = allReferences.filter { !it.isDocument && it.enabled }.distinctBy { it.id }
        .filter { !BodyFrame.isBody(it) || BodyFrame.wants(it, scene.clothing, request, scene.action, scene.posture) }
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
        // VIDEO-03 (the user, 2026-10-31: «дівчина говоре те що я написав просто тобто сам промт»): a model that makes sound read
        // «Current request: …» as her line and spoke the user's words. The request is said as what the video shows, and what she
        // says is only what it asks her to say.
        append("Scene asked for (what the video shows, not words to be spoken): ").append(request.trim()).append("\n")
        append("Speech: she says only what this description asks her to say; she never reads the description aloud.\n")
        val requestedSetting = Regex("(?iu)\\b(?:in\\s+(?:a|the)?\\s*)?(bed|bedroom|shower|bath|bathroom|kitchen|car|office|cafe|beach|toilet|ліжк\\p{L}*|спальн\\p{L}*|душ\\p{L}*|ванн\\p{L}*|кухн\\p{L}*|машин\\p{L}*|офіс\\p{L}*|пляж\\p{L}*|туалет\\p{L}*)\\b")
            .find(request)?.groupValues?.getOrNull(1)?.lowercase()
        val samePlace = requestedSetting == null || scene.location.lowercase().contains(requestedSetting.take(4))
        val summary = if (samePlace) visualSceneSummary(scene) else ""
        if (summary.isNotBlank()) append("Visual context: ").append(summary)
            .append(". Latest request overrides these defaults.\n")
        if (style.isNotBlank()) append("Style: ").append(style).append("\n")
        if (transported.isNotEmpty()) {
            if (transport == "FIRST_FRAME" && currentReferences.isEmpty()) {
                append("Use the provided reference image strictly for the person's facial identity; compose the requested scene, pose, and clothing naturally without duplicating clothing layers or distorting anatomy.\n")
            } else {
                append("Keep the character's identity consistent with the provided reference image(s).\n")
            }
        }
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
