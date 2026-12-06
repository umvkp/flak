package dev.flak.ai.domain.visual

import dev.flak.ai.domain.character.VisualScene

/**
 * IMG-130: the scene a delivered photo shows when its prompt was rewritten after a refusal («Альтернатива», a rework the user asked
 * for). Such a request keeps the refused attempt's snapshot — its generator, references and parameters — and only its prompt is new
 * ([ReplaySnapshot.edited]); the snapshot's scene is the one the generator refused. Saved as the chat's scene, it went into every next
 * frame: 13.11 23:21–23:23 on 8.6.12, «Ще фото», «Ще», «Киця фото зроби» after the delivered «sheet drawn up across her chest» each
 * said «outfit: undressed, the sheet slipped down to her waist, her bare breasts in view» and Seedream refused them in 4–5 s, and
 * «Інше фото» went as another frame of that refused moment.
 *
 * What the photo shows is what its prompt told the generator: the scene line the prompt carries («Scene continuity:» or «Current
 * scene:», `visualSceneSummary`'s «place: …; action: …; outfit: …; pose: …; props: …; light: …»). A field the rewritten prompt does
 * not say is not on the photo either, so the refused value is never kept for it; the place and its light stay the attempt's when
 * the prompt does not restate them. Her accessories, physical and emotional state are not what a rewrite changes and stay.
 */
internal object SceneShown {
    private val LINE = Regex("(?im)^\\s*(?:Scene continuity|Current scene)\\s*:\\s*(.+)$")
    private val FIELD_LINE = Regex("(?im)^\\s*(Place|Light|Lighting|Clothing|Outfit|Pose|Posture|Action|Holding)\\s*:\\s*(.+?)\\.?\\s*$")

    private val COMPOSITION = Regex("(?im)^\\s*(?:Composition|Framing)\\s*:\\s*(.+?)(\\s*\\(this framing comes first\\))?\\.?\\s*$")
    private val COMPACT_WEARING = Regex("(?i)(?:^|[.;,\\n]\\s*)(?:she\\s+is\\s+)?(?:wearing|dressed\\s+in)\\s+([^;\\n]+)")
    private val MIRROR_SUFFIX = Regex("(?i),\\s*(?:phone in hand|she is alone|only her own reflection|standing\\b|sitting\\b|lying\\b|leaning\\b|in (?:her|a|the)\\b|on (?:the|her)\\b).*$")

    /** The framing the delivered prompt asked for, or nothing when it says none — never the refused attempt's. */
    fun composition(prompt: String): String = COMPOSITION.find(prompt)?.groupValues?.get(1)?.trim().orEmpty()

    fun of(prompt: String, attempt: VisualScene): VisualScene {
        val summaryLine = LINE.find(prompt)?.groupValues?.get(1)
        val fields = if (summaryLine != null) {
            summaryLine.split(';').mapNotNull { part ->
                val colon = part.indexOf(':')
                if (colon <= 0) null else part.substring(0, colon).trim().lowercase() to part.substring(colon + 1).trim().trimEnd('.').trim()
            }.toMap()
        } else {
            val fromLines = FIELD_LINE.findAll(prompt).associate { m ->
                val key = when (val k = m.groupValues[1].trim().lowercase()) {
                    "lighting" -> "light"
                    "clothing" -> "outfit"
                    "posture" -> "pose"
                    "holding" -> "props"
                    else -> k
                }
                key to m.groupValues[2].trim().trimEnd('.').trim()
            }
            if (fromLines.isNotEmpty()) fromLines
            else {
                val worn = COMPACT_WEARING.find(prompt)?.groupValues?.get(1)
                    ?.replace(MIRROR_SUFFIX, "")
                    ?.trim()
                    ?.trimEnd('.', ',', ';')
                    ?.trim()
                    .orEmpty()
                if (worn.isNotBlank()) mapOf("outfit" to worn) else emptyMap()
            }
        }
        fun said(key: String) = fields[key].orEmpty()
        return attempt.copy(
            location = said("place").ifBlank { attempt.location },
            lighting = said("light").ifBlank { attempt.lighting },
            clothing = said("outfit"),
            posture = said("pose"),
            action = said("action"),
            heldObjects = said("props"),
        )
    }
}
