package dev.flak.ai.domain.photo

/**
 * Refactor stage 3.2 (RFC 5.3.4): the arms of the photo A/B the owner judges blind on real photos. Only the photo eval
 * (PhotoEvalCapture, EVAL_PHOTO_VARIANT) sets it; the app always runs [Variant.CURRENT], so its photo text stays as frozen.
 */
object PhotoExperiment {
    enum class Variant {
        /** (a) the app as it is: Seedream's short caption with today's skin text. */
        CURRENT,
        /** December 12 winner with the original grain and optics, for blind evaluation only. */
        ORIGINAL,
        /** (b) Seedream gets the full labelled layout, as before 2026-12-03. */
        LABELLED,
        /** (c) the short caption with the former experimental skin description ([PhotoPromptAssembler.CORE_SKIN]). */
        CORE,
        /** (d) the app as it is but without the Pose Engine, the «before» of RR-05. */
        NO_POSE_ENGINE,
    }

    @Volatile var variant: Variant = Variant.CURRENT
}
