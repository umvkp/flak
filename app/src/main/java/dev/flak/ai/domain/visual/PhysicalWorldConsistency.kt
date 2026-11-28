package dev.flak.ai.domain.visual

import dev.flak.ai.domain.character.PhotoCapture

data class PhysicalSceneInput(
    val capture: PhotoCapture,
    val mirror: Boolean,
    val place: String = "",
    val requested: String = "",
    val composition: String = "",
    val action: String = "",
    val posture: String = "",
    val heldObjects: String = "",
    val nearbyObjects: String = "",
)

data class PhysicalSceneResult(
    val composition: String,
    val action: String,
    val posture: String,
    val heldObjects: String,
    val nearbyObjects: String,
    val adjustments: List<String> = emptyList(),
)

/**
 * Normalizes physical-world consistency across a single photographic scene before prompt compilation:
 * - resolves impossible posture-vs-action contradictions (e.g., lying down while walking across the room);
 * - clears stale held objects when both hands are explicitly occupied in another unrelated activity;
 * - deduplicates held objects from nearby objects so the same item does not float in two places;
 * - strips mirror-selfie vs front-camera contradictions and exaggerated selfie arm/wide-angle phrasing.
 */
object PhysicalWorldConsistency {
    private val CLAUSE_SPLIT = Regex("[^,;]+[,;]?")
    private val LYING_POSE = Regex("(?iu)\\b(lying|reclining|sprawled|on her back|on her stomach|on her belly|on her side|лежить|лежачи|лежит)\\b")
    private val SITTING_POSE = Regex("(?iu)\\b(sitting|seated|perched|crouching|kneeling|сидить|сидячи|сидит|на колінах)\\b")
    private val STANDING_POSE = Regex("(?iu)\\b(standing|upright|leaning against|стоїть|стоячи|стоит)\\b")
    private val LOCOMOTION_ACTION = Regex("(?iu)\\b(walking|jogging|running|striding|pacing|strolling|stepping|іде|йде|біжить|идет|бежит)\\b")
    private val STAND_UP_ACTION = Regex("(?iu)\\bstanding(\\s+up|\\s+upright|\\s+still|\\s+by)?\\b")
    private val LIE_DOWN_ACTION = Regex("(?iu)\\blying(\\s+down|\\s+flat|\\s+on)?\\b")
    private val BOTH_HANDS_BUSY = Regex("(?iu)\\b(with\\s+both\\s+hands|in\\s+both\\s+hands|both\\s+hands\\s+on|arms\\s+(?:crossed|folded|behind|raised)|hands\\s+(?:clasped|folded|behind|on\\s+her\\s+hips))\\b")
    private val MIRROR_SELFIE_PHRASE = Regex("(?iu)\\bmirror\\s+selfie\\b|\\b(?:photographing|taking\\s+(?:a\\s+)?photo\\s+of)\\s+herself\\s+in\\s+(?:the\\s+)?mirror\\b|\\bholding\\s+(?:the\\s+|her\\s+)?phone\\s+(?:up\\s+)?(?:to|at|toward|in\\s+front\\s+of)\\s+(?:the\\s+)?mirror\\b|\\bphone\\s+reflection\\b")
    private val NON_MIRROR_SELFIE_PHRASE = Regex("(?iu)\\b(?:without\\s+a\\s+mirror|no\\s+mirror\\s+selfie|direct\\s+front[- ]camera\\s+without\\s+mirror)\\b")
    private val STRETCHED_SELFIE_PHRASE = Regex("(?iu)\\b(?:outstretched|extended|reaching|straightened)\\s+(?:[\\p{L}]+\\s+){0,2}(?:arm|hand|wrist)\\b[^,;.]*\\b(?:camera|phone|smartphone|lens|viewer|selfie)\\b|\\b(?:wide[- ]angle|fisheye|distorted\\s+perspective)\\b[^,;.]*")
    private val STOP_WORDS = setOf(
        "a", "an", "the", "her", "his", "their", "my", "your", "some", "small", "large", "big",
        "little", "warm", "cold", "hot", "glass", "ceramic", "metal", "wooden", "plastic",
        "white", "black", "red", "blue", "green", "pink", "dark", "light", "in", "on", "of",
        "with", "hand", "hands", "holding", "held", "near", "beside", "by",
    )

    fun normalize(input: PhysicalSceneInput): PhysicalSceneResult {
        var composition = input.composition.trim()
        var action = input.action.trim()
        var posture = input.posture.trim()
        var held = input.heldObjects.trim()
        var nearby = input.nearbyObjects.trim()
        val adjustments = mutableListOf<String>()

        // 1. Strip mirror vs front-camera contradictions and exaggerated selfie arm/wide-angle phrasing.
        if (!input.mirror) {
            val compClean = stripMatchingClauses(composition, MIRROR_SELFIE_PHRASE)
            if (compClean != composition) {
                composition = compClean
                adjustments += "Composition: removed contradictory mirror-selfie phrasing"
            }
            val actClean = stripMatchingClauses(action, MIRROR_SELFIE_PHRASE)
            if (actClean != action) {
                action = actClean
                adjustments += "Action: removed contradictory mirror-selfie phrasing"
            }
            if (input.capture == PhotoCapture.SELFIE) {
                listOf(
                    "Composition" to composition,
                    "Action" to action,
                    "Posture" to posture,
                ).forEachIndexed { idx, (label, text) ->
                    val cleaned = stripMatchingClauses(text, STRETCHED_SELFIE_PHRASE)
                    if (cleaned != text) {
                        when (idx) {
                            0 -> composition = cleaned
                            1 -> action = cleaned
                            2 -> posture = cleaned
                        }
                        adjustments += "$label: removed stretched selfie-arm / wide-angle distortion"
                    }
                }
            }
        } else if (input.capture == PhotoCapture.SELFIE) {
            val compClean = stripMatchingClauses(composition, NON_MIRROR_SELFIE_PHRASE)
            if (compClean != composition) {
                composition = compClean
                adjustments += "Composition: removed non-mirror phrasing from mirror selfie"
            }
        }

        // 2. Resolve mutually exclusive posture vs locomotion/stance in Action.
        val conflictRx = when {
            LYING_POSE.containsMatchIn(posture) -> Regex("${LOCOMOTION_ACTION.pattern}|${STAND_UP_ACTION.pattern}")
            SITTING_POSE.containsMatchIn(posture) -> LOCOMOTION_ACTION
            STANDING_POSE.containsMatchIn(posture) -> LIE_DOWN_ACTION
            else -> null
        }
        if (conflictRx != null && action.isNotBlank() && conflictRx.containsMatchIn(action)) {
            val cleaned = stripMatchingClauses(action, conflictRx)
            if (cleaned != action) {
                action = cleaned
                adjustments += "Action: removed locomotion/stance contradicting posture"
            }
        }

        // 3. Drop stale heldObjects if both hands are explicitly occupied in another unrelated activity.
        val poseAndAction = "$action $posture"
        if (held.isNotBlank() && BOTH_HANDS_BUSY.containsMatchIn(poseAndAction)) {
            val heldTokens = contentTokens(held)
            val actionTokens = contentTokens(poseAndAction)
            val referencesHeldObject = heldTokens.any { it in actionTokens }
            val mirrorPhoneKeep = input.mirror && Regex("(?iu)\\b(phone|smartphone|camera)\\b").containsMatchIn(held)
            if (!referencesHeldObject && !mirrorPhoneKeep) {
                held = ""
                adjustments += "Holding: cleared stale held object because both hands are occupied elsewhere"
            }
        }

        // 4. Deduplicate held objects out of nearbyObjects so the same object is not both held and sitting nearby.
        if (held.isNotBlank() && nearby.isNotBlank()) {
            val heldItems = splitItems(held)
            val heldKeys = heldItems.map { orderedContentTokens(it) }.filter { it.isNotEmpty() }
            val nearbyItems = splitItems(nearby)
            val filteredNearby = nearbyItems.filterNot { item ->
                val nTokens = orderedContentTokens(item)
                val nSet = nTokens.toSet()
                val nHead = nTokens.lastOrNull()
                nTokens.isNotEmpty() && heldKeys.any { hTokens ->
                    hTokens.toSet() == nSet || (nHead != null && hTokens.lastOrNull() == nHead)
                }
            }
            if (filteredNearby.size < nearbyItems.size) {
                nearby = filteredNearby.joinToString(", ")
                adjustments += "Nearby: removed object already held in hand"
            }
        }

        return PhysicalSceneResult(
            composition = normalizePunctuation(composition),
            action = normalizePunctuation(action),
            posture = normalizePunctuation(posture),
            heldObjects = normalizePunctuation(held),
            nearbyObjects = normalizePunctuation(nearby),
            adjustments = adjustments,
        )
    }

    private fun stripMatchingClauses(text: String, rx: Regex): String {
        if (text.isBlank() || !rx.containsMatchIn(text)) return text
        val kept = CLAUSE_SPLIT.findAll(text)
            .map { it.value }
            .filterNot { rx.containsMatchIn(it) }
            .joinToString("")
        return normalizePunctuation(kept)
    }

    private fun splitItems(text: String): List<String> =
        text.split(',', ';').map { it.trim() }.filter { it.isNotBlank() }

    private fun orderedContentTokens(text: String): List<String> =
        Regex("[\\p{L}0-9]+").findAll(text.lowercase())
            .map { it.value }
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toList()

    private fun contentTokens(text: String): Set<String> = orderedContentTokens(text).toSet()

    private fun normalizePunctuation(text: String): String = text
        .replace(Regex("\\s{2,}"), " ")
        .replace(Regex("\\s+([,;])"), "$1")
        .trim(' ', ',', ';')
}
