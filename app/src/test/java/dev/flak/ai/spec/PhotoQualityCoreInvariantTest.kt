package dev.flak.ai.spec

import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-F01 (STAGE2_TEST_PLAN_2026-12-11 § 3, RR-01..03): whatever the scene — long, short, odd — the quality anchors of the photo
 * reach the generator after every word limit. Today the anchors are the current texts; Stage 3 step 3 replaces them with the
 * Quality Core chosen by the A/B of real photos, and this test then checks that Core verbatim.
 */
class PhotoQualityCoreInvariantTest {
    private val words = ("soft warm light window evening kitchen sofa grey fabric blanket laptop coffee mug phone hand hair loose " +
        "smiling looking away sitting standing leaning wall jeans sweater dress towel mirror steam bathroom street rain lamp " +
        "shadow plant shelf books candle bed pillow balcony city lights night morning golden hour cafe table chair").split(' ')

    private fun phrase(random: java.util.Random, max: Int) = (0 until random.nextInt(max + 1)).joinToString(" ") { words[random.nextInt(words.size)] }

    @Test fun invF01_theQualityAnchorsSurviveEveryWordLimit() {
        val random = java.util.Random(2026_12_11)
        val types = listOf("SELFIE", "MIRROR", "PORTRAIT", "FULL_BODY", "CANDID")
        repeat(5000) { i ->
            val freckles = random.nextInt(4) == 0
            val compact = random.nextBoolean()
            val spec = PhotoShotSpec(
                name = "Character 3",
                identity = VisualIdentity(
                    face = "oval face, full lips", hair = "shoulder-length dark-blonde hair", eyes = "grey-green eyes", body = "slim",
                    skin = if (freckles) "fair skin with light freckles" else "",
                ),
                scene = VisualScene(
                    location = phrase(random, 40), clothing = phrase(random, 60), lighting = phrase(random, 30),
                    action = phrase(random, 50), posture = phrase(random, 40), nearbyObjects = phrase(random, 40),
                    hair = phrase(random, 15), heldObjects = phrase(random, 10), physical = phrase(random, 20),
                ),
                request = PhotoRequest(types[random.nextInt(types.size)], phrase(random, 30), "", null, null, true),
                currentRequest = phrase(random, 30),
                referenceLabels = if (random.nextBoolean()) listOf("IDENTITY_PRIMARY_FACE") else emptyList(),
                freshScene = random.nextBoolean(),
                natural = true,
                compact = compact,
                cast = PhotoCast(others = "", takenBy = if (random.nextBoolean()) "SELF" else "", person = "a 23-year-old woman"),
                age = 23,
            )
            val prompt = PhotoPromptAssembler.render(spec)
            if (compact && prompt.startsWith("Candid")) {
                val skin = if (freckles) PhotoPromptAssembler.SEEDREAM_SKIN_FRECKLED else PhotoPromptAssembler.SEEDREAM_SKIN
                assertTrue("#$i compact: skin anchor lost\n$prompt", prompt.contains(skin))
                assertTrue("#$i compact: camera anchor lost\n$prompt", prompt.contains(PhotoPromptAssembler.SEEDREAM_CAMERA))
            } else if (!compact) {
                assertTrue("#$i labelled: style line lost\n$prompt", prompt.contains("Style: "))
                assertTrue("#$i labelled: skin line lost\n$prompt", prompt.contains("Skin and anatomy: "))
            }
        }
    }
}
