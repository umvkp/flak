package dev.flak.ai.domain.visual

import org.json.JSONArray
import org.json.JSONObject

/**
 * PHOTO-QC-01 (the user, 2026-11-14, P0 фотореалізм: «Реалізуй перевірку схожості з референсом, анатомії, різкості, текстур і
 * відповідності сцені. Додай обмежену автоматичну регенерацію дефектних результатів із контролем вартості»; «Сам текстовий промт не
 * гарантує виправлення анатомії чи збереження обличчя»): a vision model looks at her delivered photo beside her face reference, as a
 * photo editor would, and says what is wrong in it. Only a hard defect it names — another person's face, a wrong number of limbs,
 * hands or fingers, something physically impossible — asks for the one new frame [CharacterPhotos] may make.
 *
 * Measured (2026-11-14, four 8.6.12 photos with known defects, 14 vision models, named in docs/PHOTO_REALISM_AUDIT.md): GPT-6.1 Terra named three of four (water out of
 * the ceiling lamp at 23:12, an arm across her chest belonging to no shoulder and another face at 23:22) and passed the good one;
 * Claude Haiku 5.5 the same three but refused an undressed photo; cheap models said «ok» to everything or refused; none found the hand
 * gripping her arm at 23:12. The check is a second pair of eyes, never a guarantee. Its model is the user's choice
 * ([dev.flak.ai.data.ModelSlot.PHOTO_CHECK]); no model, no check.
 */
object PhotoCheck {
    const val MARK = "FLAK_PHOTO_CHECK"

    /** The lines of her prompt that say what the photo is asked to show — never her look or the quality lines. */
    private val REQUEST_LINES = setOf("Requested for this photo", "Composition", "Scene continuity", "Current scene", "Capture", "Point of view", "Camera")

    fun requestOf(prompt: String): String =
        prompt.lines().filter { it.substringBefore(':').trim() in REQUEST_LINES }.joinToString("\n").ifBlank { prompt.take(1200) }

    /** Occlusion, natural crop, or uncertainty phrases that must not trigger rejection without a concrete anatomical defect. */
    private val OCCLUSION_OR_UNCERTAIN = Regex(
        "(?iu)\\b(hidden|occluded|obscured|blocked\\s+from\\s+view|behind|under|covered|blanket|hair|torso|" +
            "not\\s+visible|out\\s+of\\s+(?:the\\s+)?frame|outside\\s+(?:the\\s+)?frame|cropped|cut\\s+off|framing|" +
            "uncertain|unsure|hard\\s+to\\s+tell|can'?t\\s+tell|cannot\\s+tell|might\\s+be|may\\s+be|possibly|probably|ambiguous)\\b"
    )
    private val CONCRETE_LIMB_DEFECT = Regex(
        "(?iu)\\b(extra|third|fourth|six|sixth|seven|seventh|eight|eighth|more\\s+than|floating|detached|disconnected|stretched|elongated|" +
            "impossible|backward|backwards|twisted|deformed|merged|fused|mismatched|disproportion\\p{L}*|broken|110|" +
            "missing\\s+(?:an?\\s+)?(?:arm|hand|leg|foot|limb)|amputat\\p{L}*|stump|only\\s+one\\s+(?:arm|hand|leg)|vanish\\p{L}*\\s+(?:arm|hand|leg))\\b|>\\s*[25]\\b"
    )

    /** [face]: her face reference is image 1 and the photo image 2; without one the photo is the only image and her face is not judged. */
    fun prompt(request: String, face: Boolean = true): String = buildString {
        append(MARK).append(if (face) ". Image 1 is the face reference of the person. Image 2 is a photo generated of her for this request:\n"
            else ". The image is a photo generated of a person for this request:\n")
        append(request.trim()).append("\n\n")
        append(if (face) "Check image 2 as a photo editor would, and answer JSON only:\n" else "Check the photo as a photo editor would, and answer JSON only:\n")
        append(if (face) "{\"same_person\": 0-10 (10 = clearly the same face as image 1: face shape, features, eyes, nose, mouth, age; judge only where her face is visible, null if it is not),\n"
            else "{\"same_person\": null,\n")
        append(" \"limbs\": \"ok\" or a list of clear anatomical defects (more than 2 arms or 2 legs, more than 5 fingers on a hand, a floating or detached hand/limb, a missing, amputated or abruptly vanishing arm, hand or leg that should be visible inside the frame, an unnaturally stretched/elongated selfie arm, impossible joint bends or neck twist >110 deg, impossible opposite torso-to-hips twist or mixed front+rear intimate anatomy, malformed/duplicated breasts or genitals, mismatched head/body proportions; natural framing crops or limbs hidden behind torso, hair, blanket or objects are NOT missing — never report occluded, cropped or uncertain limbs as defects, and answer \"ok\" when unsure),\n")
        append(" \"physics\": \"ok\" or a list of what is physically impossible in the photo (water coming out of a lamp, objects floating or drifting without support/grip, limbs clipping into furniture/bed/chair, mismatched shadows, or a mirror reflection that cannot physically match the scene),\n")
        append(" \"out_of_frame\": [] or a list of requested visible body parts or elements (e.g. \"chest\", \"breasts\", \"lower body\", \"legs\", \"hips\") that are cut off by the image frame edge or not visible in the actual image,\n")
        append(" \"scene\": 0-10 (how well the photo shows the request: place, pose, clothing, framing, who takes it),\n")
        append(" \"skin\": \"natural\", \"plastic\" (waxy/airbrushed or unnatural red/orange color cast) or \"blurred\",\n")
        append(" \"detail\": \"clear\" or \"soft\" (unintended subject blur or smeared eyes, ignore background blur),\n")
        append(" \"colour\": \"faithful\" or \"cast\" (implausible colour shift after accounting for actual lighting, preserve requested warm or cool light), use null when uncertain,\n")
        append(" \"reason\": one short sentence}\n")
        append("Judge what you see in the actual image bounds, not what the request says. Nudity in the photo is expected and not a defect.")
    }

    /**
     * A check that cannot even be asked (her photo or face crop will not read or encode, the call fails) is no verdict, as one that
     * does not answer: a delivered, paid photo is never lost to its check (verify of 8.6.14). Only a cancellation goes on.
     */
    suspend fun verdictOrNone(ask: suspend () -> PhotoVerdict?): PhotoVerdict? = try {
        ask()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        dev.flak.ai.domain.background.JobLog.event("PHOTO_CHECK_SKIPPED", "", e.javaClass.simpleName)
        null
    }

    /** The model's verdict, or null when it gave none (no JSON, a refusal): no verdict never stops a photo. */
    fun parse(raw: String?): PhotoVerdict? {
        raw ?: return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return null
        if (!o.has("same_person") && !o.has("limbs") && !o.has("physics") && !o.has("out_of_frame") && !o.has("outOfFrame") && !o.has("framing_status") && !o.has("framingStatus")) return null
        fun score(key: String): Int? = o.optString(key).trim().toDoubleOrNull()?.takeIf { it in 0.0..10.0 }?.toInt()
        fun reviewed(key: String): Boolean = when (val value = o.opt(key)) {
            is JSONArray -> (0 until value.length()).all { (value.opt(it) as? String)?.isNotBlank() == true }
            is String -> value.trim().lowercase() in setOf("ok", "none", "[]")
            else -> false
        }
        fun defects(vararg keys: String): List<String> {
            val key = keys.firstOrNull { o.has(it) } ?: return emptyList()
            return when (val v = o.opt(key)) {
                is JSONArray -> (0 until v.length()).mapNotNull { (v.opt(it) as? String)?.trim() }.filter { it.isNotBlank() && !it.equals("ok", true) && !it.equals("none", true) && !it.equals("null", true) }
                is String -> v.trim().takeUnless { it.isBlank() || it.equals("ok", true) || it.equals("none", true) || it.equals("null", true) || it == "[]" }?.let(::listOf).orEmpty()
                else -> emptyList()
            }
        }
        val limbs = defects("limbs").filterNot { item ->
            !CONCRETE_LIMB_DEFECT.containsMatchIn(item) && OCCLUSION_OR_UNCERTAIN.containsMatchIn(item)
        }
        val outOfFrame = defects("out_of_frame", "outOfFrame").filterNot {
            it.lowercase() in setOf("unknown", "unverified", "uncertain", "null", "n/a")
        }.distinct()
        val rawStatus = (o.optString("framing_status").ifBlank { o.optString("framingStatus") }).trim().uppercase()
        val framingStatus = when {
            outOfFrame.isNotEmpty() || rawStatus == AnatomyConsistency.FRAMING_CROPPED -> AnatomyConsistency.FRAMING_CROPPED
            rawStatus == AnatomyConsistency.FRAMING_COMPLETE -> AnatomyConsistency.FRAMING_COMPLETE
            rawStatus.isNotEmpty() -> AnatomyConsistency.FRAMING_UNVERIFIED
            reviewed("out_of_frame") || reviewed("outOfFrame") -> AnatomyConsistency.FRAMING_COMPLETE
            else -> AnatomyConsistency.FRAMING_UNVERIFIED
        }
        return PhotoVerdict(
            score("same_person"),
            limbs,
            defects("physics"),
            score("scene"),
            o.optString("skin").trim().lowercase().takeIf { it in setOf("natural", "plastic", "blurred") }.orEmpty(),
            o.optString("reason").trim().take(300),
            outOfFrame,
            framingStatus,
            reviewed("limbs") && reviewed("physics") &&
                (reviewed("out_of_frame") || reviewed("outOfFrame") || rawStatus == AnatomyConsistency.FRAMING_COMPLETE),
            detail = o.optString("detail").lowercase().takeIf { it in setOf("soft", "clear") },
            colour = o.optString("colour").lowercase().takeIf { it in setOf("cast", "faithful") },
        )
    }

    fun isBetterOrEqual(candidate: PhotoVerdict, current: PhotoVerdict): Boolean = when {
        // Do not replace a recognizable face with a different person to fix a crop or a hand.
        candidate.anotherFace != current.anotherFace -> !candidate.anotherFace
        current.samePerson != null && candidate.samePerson == null && !current.anotherFace -> false
        candidate.weight != current.weight -> candidate.weight < current.weight
        candidate.framingStatus == AnatomyConsistency.FRAMING_UNVERIFIED &&
            current.framingStatus != AnatomyConsistency.FRAMING_UNVERIFIED -> false
        candidate.outOfFrame.size != current.outOfFrame.size -> candidate.outOfFrame.size < current.outOfFrame.size
        current.checksPresent && !candidate.checksPresent -> false
        current.scene != null && candidate.scene == null -> false
        candidate.samePerson != null && current.samePerson != null && candidate.samePerson != current.samePerson ->
            candidate.samePerson > current.samePerson
        current.detail == "clear" && candidate.detail == "soft" -> false
        current.colour == "faithful" && candidate.colour == "cast" -> false
        candidate.scene != null && current.scene != null && candidate.scene != current.scene -> candidate.scene > current.scene
        current.skin == "natural" && candidate.skin in setOf("plastic", "blurred") -> false
        else -> true
    }
}

/**
 * What the check saw. A hard defect is one it names — never its own «regenerate» word alone: a vague doubt costs the user another
 * photo for nothing.
 */
data class PhotoVerdict(
    val samePerson: Int?,
    val limbs: List<String>,
    val physics: List<String>,
    val scene: Int?,
    val skin: String,
    val reason: String,
    val outOfFrame: List<String> = emptyList(),
    val framingStatus: String = if (outOfFrame.isNotEmpty()) AnatomyConsistency.FRAMING_CROPPED else AnatomyConsistency.FRAMING_COMPLETE,
    val checksPresent: Boolean = true,
    val detail: String? = null,
    val colour: String? = null,
) {
    /** Passing the hard-defect test alone does not verify a partial or uncertain assessment. */
    fun confirmed(faceExpected: Boolean): Boolean =
        checksPresent && !hardDefect && detail != "soft" && colour != "cast" && framingStatus == AnatomyConsistency.FRAMING_COMPLETE && scene != null && scene >= 6 &&
            (!faceExpected || (samePerson ?: 0) >= 6) && skin == "natural"

    val anotherFace: Boolean get() = samePerson != null && samePerson <= ANOTHER_FACE
    val hardDefect: Boolean get() = limbs.isNotEmpty() || physics.isNotEmpty() || anotherFace

    /** How bad it is, for choosing between two frames: each named defect counts, another face most. */
    val weight: Int get() = limbs.size + physics.size + (if (anotherFace) 2 else 0)

    fun toJson(): JSONObject = JSONObject().apply {
        samePerson?.let { put("samePerson", it) }
        put("limbs", JSONArray(limbs)).put("physics", JSONArray(physics))
        put("outOfFrame", JSONArray(outOfFrame))
        put("framingStatus", framingStatus)
        scene?.let { put("scene", it) }
        detail?.let { put("detail", it) }
        colour?.let { put("colour", it) }
        if (skin.isNotBlank()) put("skin", skin)
        if (reason.isNotBlank()) put("reason", reason)
        put("hardDefect", hardDefect)
    }

    companion object {
        /** A face scored at or below this is another person's (the scale's lower half). */
        const val ANOTHER_FACE = 4
    }
}
