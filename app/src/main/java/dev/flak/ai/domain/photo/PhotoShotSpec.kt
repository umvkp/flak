package dev.flak.ai.domain.photo

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.FidelityMode
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation

/**
 * Typed specification for compiling one character photo prompt cleanly without ad-hoc concatenation
 * or overlapping quality/skin statements.
 */
data class PhotoShotSpec(
    val name: String,
    val identity: VisualIdentity,
    val scene: VisualScene,
    val request: PhotoRequest,
    val currentRequest: String,
    val referenceLabels: List<String> = emptyList(),
    val freshScene: Boolean = false,
    val moved: Boolean = false,
    val shotRelation: ShotRelation = ShotRelation.UNSPECIFIED,
    val wardrobeRelation: WardrobeRelation = WardrobeRelation.KEEP,
    val style: String = "RAW_PHONE",
    val natural: Boolean = false,
    val avoid: List<String> = emptyList(),
    val legend: String = "",
    val change: String = "",
    val framing: String = "",
    val expression: String = "",
    val expressionLocked: Boolean = false,
    val fidelity: FidelityMode = FidelityMode.BALANCED,
    val sourceGuide: String = "",
    val requestSuppliesScene: Boolean = false,
    val cast: PhotoCast? = null,
    val presetStyle: String? = null,
    val age: Int? = null,
    val aspectRatio: String? = null,
    /** T2: Seedream reads a short caption best — only the 4-slot caption and one reference line, 25–40 words, nothing negative. */
    val compact: Boolean = false,
)
