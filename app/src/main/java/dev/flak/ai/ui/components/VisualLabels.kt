package dev.flak.ai.ui.components

import androidx.annotation.StringRes
import dev.flak.ai.R
import dev.flak.ai.data.ImageRoutingMode
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.domain.visual.FidelityMode

/** Localized names of the image settings; the enums keep their names for logs and stored values. */
@StringRes fun AdaptationMode.titleRes(): Int = when (this) {
    AdaptationMode.INHERIT_GLOBAL -> R.string.adaptation_inherit
    AdaptationMode.OFF -> R.string.adaptation_off
    AdaptationMode.SAFE -> R.string.adaptation_safe
    AdaptationMode.ENHANCED -> R.string.adaptation_enhanced
}

@StringRes fun AdaptationMode.hintRes(): Int = when (this) {
    AdaptationMode.INHERIT_GLOBAL -> R.string.adaptation_inherit_hint
    AdaptationMode.OFF -> R.string.adaptation_off_hint
    AdaptationMode.SAFE -> R.string.adaptation_safe_hint
    AdaptationMode.ENHANCED -> R.string.adaptation_enhanced_hint
}

@StringRes fun FidelityMode.titleRes(): Int = when (this) {
    FidelityMode.STRICT -> R.string.fidelity_strict
    FidelityMode.BALANCED -> R.string.fidelity_balanced
    FidelityMode.CREATIVE -> R.string.fidelity_creative
}

@StringRes fun FidelityMode.hintRes(): Int = when (this) {
    FidelityMode.STRICT -> R.string.fidelity_strict_hint
    FidelityMode.BALANCED -> R.string.fidelity_balanced_hint
    FidelityMode.CREATIVE -> R.string.fidelity_creative_hint
}

@StringRes fun ImageRoutingMode.labelRes(): Int = when (this) {
    ImageRoutingMode.PRIMARY_MODEL -> R.string.image_routing_primary
    ImageRoutingMode.SEPARATE_GENERATOR -> R.string.image_routing_separate
    ImageRoutingMode.NONE -> R.string.image_routing_none
}
