package dev.flak.ai.domain.photo

import dev.flak.ai.domain.visual.ImagePreset

/**
 * Single source of truth for natural photographic realism, skin micro-texture, materials,
 * anatomical geometry, presets, and minimal negative guards.
 *
 * Replaces layered negative ("no plastic", "no beauty smoothing") and gloss ("clear even-toned",
 * "gentle natural sheen", "high-quality optics") phrasing with proven positive physical
 * descriptors that hold authentic pores, neutral skin tones, and natural depth across DiT,
 * Seedream, FLUX, and Qwen editors without negation blindness or prompt dilution.
 */
object PhotoRealismProfile {
    const val ANATOMY =
        "correct human anatomy and hands; natural female body proportions, believable weight, real surface contact and gravity shaping her body, clothes and hair."

    const val INTIMATE_ANATOMY =
        " Natural adult female proportions and accurate visible intimate anatomy matching the single camera viewpoint and framing."

    const val MATERIALS = "hair in separate strands with light flyaways; fabric with its weave, seams and creases; "

    const val WATER_MATERIALS =
        "hair in separate strands; fabric with its weave, seams and creases; water, wherever there is any, comes only from its real source, a shower head or a tap, and falls from it onto what is under it; where it reaches her it is clear and transparent: wet skin glistening with a thin film, streams running down it and droplets beading, wet hair heavy, darker and clinging; "

    const val NATURAL_SKIN =
        "real human skin with visible pores, fine vellus hair and natural skin texture, matte where dry; "

    private const val FRECKLED_SKIN =
        "real human skin with visible pores, fine vellus hair, natural skin texture and her own freckles, matte where dry; "

    const val NATURAL_STYLE =
        "RAW-like unedited real photograph of a live moment, sharp optical focus and crisp micro-contrast on her eyes, eyelashes and fine surface detail, crisp background detail without artificial blur or haze; natural perspective in the place's own light with clean exposure, bright where there is daylight; true neutral colours and the place's real white balance."

    fun skinFor(freckles: Boolean, materials: String = MATERIALS, photographic: Boolean = true): String = when {
        !photographic -> if (freckles) ANATOMY else "natural human skin; $ANATOMY"
        freckles -> "$FRECKLED_SKIN$materials$ANATOMY"
        else -> "$NATURAL_SKIN$materials$ANATOMY"
    }

    fun body(
        freckles: Boolean,
        photographic: Boolean = true,
        water: Boolean = false,
        intimate: Boolean = false,
    ): String {
        val materials = if (water) WATER_MATERIALS else MATERIALS
        val base = skinFor(freckles = freckles, materials = materials, photographic = photographic)
        return if (intimate) base + INTIMATE_ANATOMY else base
    }

    /**
     * Renders `Skin and anatomy:` when a CUSTOM preset [presetStyle] already stated visible pores /
     * matte skin / hair strands / fabric weave inside `Style:`, avoiding duplicate tokens while keeping
     * vellus hair, freckles, water physics, anatomy, and intimate anatomy intact.
     */
    fun bodyForPreset(
        presetStyle: String,
        freckles: Boolean,
        water: Boolean = false,
        intimate: Boolean = false,
    ): String {
        val hasPores = presetStyle.contains("visible pores", ignoreCase = true)
        val hasMatte = presetStyle.contains("matte where dry", ignoreCase = true)
        if (!hasPores && !hasMatte) {
            return body(freckles = freckles, photographic = true, water = water, intimate = intimate)
        }
        val skinPrefix = if (freckles) {
            "fine vellus hair, natural skin texture and her own freckles; "
        } else {
            "fine vellus hair and natural skin texture; "
        }
        val hasHair = presetStyle.contains("hair strands", ignoreCase = true)
        val hasFabric = presetStyle.contains("fabric weave", ignoreCase = true)
        val materials = if (water) {
            WATER_MATERIALS
        } else {
            listOfNotNull(
                "hair in separate strands with light flyaways".takeIf { !hasHair },
                "fabric with its weave, seams and creases".takeIf { !hasFabric },
            ).joinToString("; ").let { if (it.isEmpty()) "" else "$it; " }
        }
        val base = skinPrefix + materials + ANATOMY
        return if (intimate) base + INTIMATE_ANATOMY else base
    }

    /**
     * Minimal structural defect guard for generators declaring `negative_prompt`.
     * Excludes legacy SD1.5 buzzword lists (`plastic skin`, `beauty smoothing`, `waxy skin`, etc.)
     * that distort contrast and push warm/red skin shifts on modern DiT and edit architectures.
     */
    fun defaultNegativePrompt(freckles: Boolean, intimate: Boolean, allowExplicitNegatives: Boolean = true): String = buildList {
        add("blurry")
        add("CGI")
        add("3D render")
        add("deformed anatomy")
        add("extra limbs")
        add("floating objects")
        add("clipped limbs")
        add("stretched selfie arm")
        add("impossible reflection")
        if (!freckles) {
            add("freckles")
            add("sunspots")
        }
        if (intimate) {
            if (allowExplicitNegatives) {
                add("distorted intimate anatomy")
                add("malformed breasts")
                add("malformed genitals")
            }
            add("impossible body twist")
        }
    }.joinToString(", ")

    fun presetStyleLine(presets: Set<ImagePreset>, selfie: Boolean = false): String? =
        ImagePreset.entries.filter { it in presets }.mapNotNull { preset ->
            when (preset) {
                ImagePreset.REAL_PHOTO -> if (selfie) {
                    "a natural true-to-life front-camera portrait in the place's own light: real human skin with visible pores, matte where dry, natural hair strands, sharp optical focus and balanced neutral white balance"
                } else {
                    "a real camera photograph in the place's own light: real human skin with visible pores, matte where dry, true neutral colours, physically plausible light, sharp optical focus and crisp background detail"
                }
                ImagePreset.RAW_PHONE ->
                    "an unedited everyday handheld snapshot in the place's own light: natural exposure and neutral white balance, real human skin with visible pores, matte where dry, realistic ambient light, sharp optical focus and crisp background detail"
                ImagePreset.CANDID -> if (selfie) {
                    "a spontaneous candid selfie caught in the moment: natural expression and relaxed posture looking toward the lens, real human skin with visible pores, matte where dry, separate natural hair strands and unpolished lighting"
                } else {
                    "a candid documentary photograph caught in the moment: posture and gaze follow what she is doing naturally, real human skin with visible pores, matte where dry, separate natural hair strands and unpolished ambient light"
                }
                ImagePreset.MINIMAL_PROCESSING ->
                    "minimal camera processing with natural contrast and neutral white balance: unretouched real skin with visible pores, matte where dry, separate hair strands and fabric weave in authentic light"
                ImagePreset.PRESERVE_FRAME -> null
            }
        }.takeIf { it.isNotEmpty() }?.joinToString("; ")

    /** Compact equivalents used strictly when fitting short-limit editors (e.g., 1500-char Qwen/FireRed), preserving micro-texture. */
    fun compactReplacements(): List<Pair<String, String>> = listOf(
        NATURAL_STYLE to "RAW-like real photo in the place's own light; sharp optical focus, crisp background, true neutral colours, white balance.",
        FRECKLED_SKIN to "real skin with visible pores, texture and her freckles, matte where dry; ",
        NATURAL_SKIN to "real skin with visible pores, natural texture, matte where dry; ",
        WATER_MATERIALS to "water only from its real source, a shower head or tap; on her a thin wet film, streams and drops, wet hair darker; ",
        MATERIALS to "separate hair strands and fabric weave; ",
        INTIMATE_ANATOMY to " Accurate natural adult female proportions and visible intimate anatomy matching the camera viewpoint.",
        ANATOMY to "correct anatomy and hands; natural proportions, real contact and gravity.",
    )
}
