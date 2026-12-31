package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.data.VisualSnapshot
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ParamSpec
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.SELFIE_VIEW
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoRealismProfile
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.recentPhotoExpressions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit coverage for natural photographic realism, live dynamic facial expression (non-cloned from face refs),
 * anti-AI-gloss micro-texture, moderated identity lock strength, and clean FLUX negation stripping.
 */
class PhotoExpressionAndRealismAuditTest {
    @Test
    fun expressionAppearsNearTopBeforeCompositionAndSceneWithAntiCloneFallback() {
        val withExpr = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Ania",
                identity = VisualIdentity(body = "slender"),
                scene = VisualScene(location = "dim apartment kitchen", action = "leaning on the counter", clothing = "grey hoodie"),
                request = PhotoRequest("SELFIE", "user asked", "leaning on the counter", null, null, true, PhotoCapture.SELFIE),
                currentRequest = "Зроби сумне селфі",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
                natural = true,
                expression = "eyes slightly narrowed, head tilted left, tight wry half-smile, looking slightly past the lens",
                cast = PhotoCast(others = "", takenBy = "SELF", composition = "chest-up selfie", faceInFrame = true, person = "a 24-year-old woman"),
                age = 24,
            ),
        )
        val exprIdx = withExpr.indexOf("Expression:")
        val compIdx = withExpr.indexOf("Composition:")
        val sceneIdx = withExpr.indexOf("Scene continuity:").takeIf { it >= 0 } ?: withExpr.indexOf("Current scene:")
        assertTrue("Expression must appear early in prompt (< 600 chars), was at $exprIdx:\n$withExpr", exprIdx in 1..600)
        assertTrue("Expression ($exprIdx) must precede Composition ($compIdx)", exprIdx < compIdx)
        assertTrue("Expression ($exprIdx) must precede scene summary ($sceneIdx)", exprIdx < sceneIdx)

        val blankExprWithRef = PhotoPromptAssembler.render(
            PhotoShotSpec(
                name = "Ania",
                identity = VisualIdentity(body = "slender"),
                scene = VisualScene(location = "city street", clothing = "olive jacket"),
                request = PhotoRequest("PORTRAIT", "user asked", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER),
                currentRequest = "Скинь фото",
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
                natural = true,
                expression = "",
                cast = PhotoCast(others = "", takenBy = "USER", composition = "medium portrait", faceInFrame = true, person = "a 24-year-old woman"),
                age = 24,
            ),
        )
        assertTrue(
            "Blank expression with face reference must emit anti-clone fallback:\n$blankExprWithRef",
            blankExprWithRef.contains("Expression: candid unposed expression for this moment, natural gaze and relaxed mouth."),
        )
        assertFalse(
            "Blank expression fallback must not contain negation-blind 'smile' token:\n$blankExprWithRef",
            blankExprWithRef.lines().first { it.startsWith("Expression:") }.contains("smile", ignoreCase = true),
        )
    }

    @Test
    fun faceReferenceLegendSelfieViewAndControlsDecoupleExpressionFromReference() {
        val face1 = CharacterReference(id = "f1", characterId = "c1", path = "/tmp/f1.jpg", mime = "image/jpeg", tags = ReferenceTag.json(listOf(ReferenceTag.FACE)))
        val face2 = CharacterReference(id = "f2", characterId = "c1", path = "/tmp/f2.jpg", mime = "image/jpeg", tags = ReferenceTag.json(listOf(ReferenceTag.FACE)))
        val idSet = IdentitySet.of(listOf(face1, face2))
        val legend = CharacterImagePromptCompiler.legend("Ania", listOf(face1, face2), idSet, user = 0, userRoles = "", previous = false)
        assertTrue(legend, legend.contains("identity only, not its expression, gaze, head tilt, pose or clothes"))
        assertTrue(legend, legend.contains("another angle — identity only, not its expression, gaze, pose or clothes"))

        assertFalse("SELFIE_VIEW must not force static lens stare", SELFIE_VIEW.contains("looking into the lens or at the screen"))
        assertTrue("SELFIE_VIEW ties gaze/tilt to live expression", SELFIE_VIEW.contains("gaze and head tilt follow her live expression"))

        val modelInfo = ModelInfo.parse(JSONObject().put("id", "vendor/identity-edit")).copy(
            params = listOf(ParamSpec.Range("face_strength", 0.0, 1.0, integer = false)),
        )
        val controls = CharacterImagePromptCompiler.identityControls(modelInfo, "c1", hasFaceReferences = true, repeatShot = false)
        assertEquals(0.70, controls.getDouble("face_strength"), 0.001)
    }

    @Test
    fun realismProfileUsesRaw28mmOpticsRealFinePoresAndCleanFluxNegationStripping() {
        val style = PhotoRealismProfile.NATURAL_STYLE
        val skin = PhotoRealismProfile.NATURAL_SKIN
        assertTrue(style.contains("natural 28mm camera lens perspective"))
        assertTrue(style.contains("mild ISO sensor noise"))
        assertTrue(skin.contains("real fine pores"))
        assertTrue(skin.contains("lifelike skin micro-texture"))
        assertTrue(skin.contains("natural tonal depth across face, neck and body"))
        listOf("visible pores", "fine vellus hair", "matte where dry", "crisp micro-contrast", "subtle fine texture", "gentle natural depth falloff", "soft highlight rolloff").forEach { old ->
            assertFalse("Must not contain old trigger «$old»", style.contains(old, ignoreCase = true) || skin.contains(old, ignoreCase = true))
        }

        val fluxModel = ModelInfo.parse(JSONObject().put("id", "black-forest-labs/flux-3-image"))
        val raw = "Reference images, in order: 1: Ania's face — identity only, not its expression, gaze, head tilt, pose or clothes.\n" +
            "Camera: front camera at eye level in front of her, natural lens perspective; gaze and head tilt follow her live expression; never from above, the side, behind or a distance.\n" +
            "Do not show: studio light, hoodie."
        val adapted = ImagePromptBudget.forGenerator(raw, fluxModel)
        assertFalse("No Do not show: $adapted", adapted.contains("Do not show"))
        assertFalse("No dangling fragments after multi-item negation strip: $adapted", adapted.contains("gaze, head tilt, pose or clothes") || adapted.contains("from above, the side"))
        assertFalse("No dangling '; .' or ', .': $adapted", Regex("[;,]\\s*\\.").containsMatchIn(adapted))
        assertTrue(adapted, adapted.contains("1: Ania's face — identity only."))
    }

    @Test
    fun recentPhotoExpressionsExtractsDistinctPriorExpressionsAndSkipsGenericFallbacks() {
        val snapshots = listOf(
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m1",
                intent = "CHARACTER_PHOTO",
                prompt = "Subject: Ania.\nExpression: candid unposed expression for this moment, natural gaze and relaxed mouth.\nStyle: natural.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m2",
                intent = "CHARACTER_PHOTO",
                prompt = "Subject: Ania.\nExpression: serious, looking past the lens (expression only; it does not change the outfit, place or light).\nStyle: natural.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m3",
                intent = "CHARACTER_PHOTO",
                prompt = "Subject: Ania.\nExpression: serious, looking past the lens.\nStyle: natural.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m4",
                intent = "CHARACTER_PHOTO",
                prompt = "Subject: Ania.\nExpression: open laugh, eyes crinkled, head tilted right.\nStyle: natural.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m5",
                intent = "CHARACTER_PHOTO",
                prompt = "Subject: Ania.\nExpression: biting lip, looking down.\nStyle: natural.",
            ),
        )
        val extracted = recentPhotoExpressions(snapshots, storedEmotional = "tired half-smirk", limit = 3)
        assertEquals(
            listOf(
                "tired half-smirk",
                "serious, looking past the lens",
                "open laugh, eyes crinkled, head tilted right",
            ),
            extracted,
        )
    }
}
