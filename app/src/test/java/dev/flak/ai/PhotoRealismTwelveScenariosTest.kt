package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.character.BodyFrame
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.ReferenceSelection
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.character.seenFromBehind
import dev.flak.ai.domain.visual.ImagePreset
import dev.flak.ai.domain.visual.ImagePresetCompiler
import dev.flak.ai.domain.visual.ReplaySnapshot
import dev.flak.ai.domain.visual.ShotRelation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Forensic P0/P1/P2 regression tests and 12-scenario realism verification for FlaK photo generation.
 */
@RunWith(RobolectricTestRunner::class)
class PhotoRealismTwelveScenariosTest {

    private fun ref(
        id: String,
        vararg tags: ReferenceTag,
        role: String = "OTHER",
        order: Int = 0,
    ) = CharacterReference(
        id = id,
        characterId = "lera",
        path = "/tmp/$id.jpg",
        mime = "image/jpeg",
        role = role,
        name = "$id.jpg",
        tags = ReferenceTag.json(tags.toList()),
        enabled = true,
        sortOrder = order,
        inDefaultSet = true,
    )

    @Test
    fun dressedRearRequestWithHipsVisibleIsNotUndressedAndExcludesAnatomyRef() {
        val anatomyRef = ref("anatomy-7062", ReferenceTag.BODY, ReferenceTag.ANATOMY, order = 5)
        val bodyOnlyRef = ref("body-4", ReferenceTag.BODY, order = 4)

        // Exact failure case from Pixel 10 2026-11-23 backup: dressed trousers with "hips visible"
        val dressedClothing = "soft light-grey long-sleeve top and dark casual trousers"
        val dressedAction = "she is turned away from the camera with her back and hips visible, glancing back over her shoulder so her dark trousers are clearly in view"
        val dressedComposition = "slightly behind and to her left; she has turned her back and hips visible and looks back over her shoulder, so her rear in the dark trousers fills the lower foreground"

        assertFalse(
            "Dressed trousers + 'hips visible' must NOT count as undressed",
            BodyFrame.undressed(dressedClothing, dressedAction, dressedComposition),
        )
        assertFalse(
            "ANATOMY ref must NOT be attached to dressed rear trousers shot",
            BodyFrame.wants(anatomyRef, dressedClothing, dressedAction, composition = dressedComposition),
        )
        assertFalse(
            "Plain trousers are not FIGURE lingerie/swimwear",
            BodyFrame.wants(bodyOnlyRef, dressedClothing, dressedAction, composition = dressedComposition),
        )

        // True bare/undressed phrases must still attach ANATOMY & BODY refs
        assertTrue(BodyFrame.undressed("her bare hips and bottom visible"))
        assertTrue(BodyFrame.undressed("she has no top on, breasts bare"))
        assertTrue(BodyFrame.wants(anatomyRef, "no trousers, bare buttocks", composition = "rear view, bare hips visible"))
    }

    @Test
    fun overflowFaceOnlyReferencesNeverBecomeUncroppedLookReferences() {
        val f1 = ref("face-1", ReferenceTag.FACE, role = "PRIMARY", order = 0)
        val f2 = ref("face-2", ReferenceTag.FACE, order = 1)
        val f3 = ref("face-3", ReferenceTag.FACE, order = 2)
        val f4OverflowFaceOnly = ref("face-4-overflow", ReferenceTag.FACE, order = 3)
        val outfitRef = ref("outfit-5", ReferenceTag.OUTFIT, order = 4)
        val multiFaceOutfit = ref("face-outfit-6", ReferenceTag.FACE, ReferenceTag.OUTFIT, order = 5)

        val all = listOf(f1, f2, f3, f4OverflowFaceOnly, outfitRef, multiFaceOutfit)
        val selection = ReferenceSelection.forChat(all, ChatConfig())
        val picked = CharacterImagePromptCompiler.pickReferences("SELFIE", selection)

        assertEquals(3, selection.identity.faces.size)
        assertFalse(
            "4th+ FACE-only ref must NOT leak into extras uncropped: ${picked.map { it.id }}",
            picked.any { it.id == f4OverflowFaceOnly.id },
        )
        assertTrue("Canonical 3 faces stay included", picked.containsAll(listOf(f1, f2, f3)))
        assertTrue("Non-identity OUTFIT ref stays included", picked.any { it.id == outfitRef.id })
        assertTrue("Mixed FACE+OUTFIT ref stays usable for outfit look", picked.any { it.id == multiFaceOutfit.id })

        val legend = CharacterImagePromptCompiler.legend(
            name = "Character 4",
            refs = picked,
            identity = selection.identity,
            user = 0,
            userRoles = "look",
            previous = false,
        )
        assertFalse(
            "Legend must never tell generator 'face reference for ... never take the face':\n$legend",
            legend.contains("never take the face") && legend.contains("face reference"),
        )
    }

    @Test
    fun slightlyBehindAndTurnedBackDisableFrontCameraSelfie() {
        listOf(
            "slightly behind and to her left; she has turned her back and hips visible and looks back over her shoulder",
            "from slightly behind, her rear in the dark trousers visible",
            "she turned her back and glances back over her shoulder",
            "camera behind her and to her right, three-quarter view",
        ).forEach { phrase ->
            assertTrue("«$phrase» should be treated as a rear/over-shoulder view, not front selfie", seenFromBehind(phrase))
        }

        // Front-facing non-rear uses must stay false so selfies keep working normally
        listOf(
            "close selfie, warm light from behind her through the window",
            "the bed behind her, smiling at the front camera",
            "sitting against the headboard, her back to it, close selfie",
        ).forEach { phrase ->
            assertFalse("«$phrase» is NOT a rear view of her", seenFromBehind(phrase))
        }
    }

    @Test
    fun alternativeReplayDropsBodyAnatomyRefWhenPromptBecomesDressed() {
        val originalPayload = JSONObject()
            .put("providerId", "venice")
            .put("modelId", "seedream-v5-5-edit")
            .put("prompt", """
                Subject: Liera, a 22-year-old woman.
                Reference images, in order: 1: Liera's face — the identity to keep exactly, not its clothes; 2: Liera's face from another angle — same identity, not its clothes; 3: Liera's body proportions (identity), not its clothes; 4: look reference for Liera — use only for look.
                Clothing: bare buttocks visible
            """.trimIndent())
            .put("references", JSONArray(listOf("image/jpeg|/f1.jpg", "image/jpeg|/f2.jpg", "image/jpeg|/body7062.jpg", "image/jpeg|/look.jpg")))
            .put("referenceLabels", JSONArray(listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE", "IDENTITY_BODY", "CHARACTER_REFERENCE:OUTFIT")))
        val snapshot = JSONObject().put("providerPayload", originalPayload)

        val dressedRewrite = """
            Subject: Liera, a 22-year-old woman.
            Reference images, in order: 1: Liera's face — the identity to keep exactly, not its clothes; 2: Liera's face from another angle — same identity, not its clothes; 3: Liera's body proportions (identity), not its clothes; 4: outfit reference for Liera — use only for outfit; never take the face or copy its pose from it.
            Clothing: dark casual trousers and soft long-sleeve top
            Do not show: towel, lingerie.
        """.trimIndent()

        val editedDressed = ReplaySnapshot.edited(snapshot, dressedRewrite)
        val payloadDressed = editedDressed.getJSONObject("providerPayload")
        val refsDressed = payloadDressed.getJSONArray("references")
        val labelsDressed = payloadDressed.getJSONArray("referenceLabels")
        val promptDressed = payloadDressed.getString("prompt")

        assertEquals(3, refsDressed.length())
        assertEquals(
            listOf("image/jpeg|/f1.jpg", "image/jpeg|/f2.jpg", "image/jpeg|/look.jpg"),
            List(refsDressed.length()) { refsDressed.getString(it) },
        )
        assertEquals(
            listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE", "CHARACTER_REFERENCE:OUTFIT"),
            List(labelsDressed.length()) { labelsDressed.getString(it) },
        )
        assertFalse("Body ref legend entry removed when dressed:\n$promptDressed", promptDressed.contains("body proportions"))
        assertTrue(
            "Remaining legend entries renumbered 1..3 preserving internal semicolon:\n$promptDressed",
            promptDressed.contains("Reference images, in order: 1: Liera's face — the identity to keep exactly, not its clothes; 2: Liera's face from another angle — same identity, not its clothes; 3: outfit reference for Liera — use only for outfit; never take the face or copy its pose from it."),
        )

        // When the alternative remains undressed/bare, keep IDENTITY_BODY attached
        val stillUndressedRewrite = dressedRewrite.replace("dark casual trousers and soft long-sleeve top", "naked from behind, bare bottom partially shadowed")
        val editedUndressed = ReplaySnapshot.edited(snapshot, stillUndressedRewrite)
        assertEquals(4, editedUndressed.getJSONObject("providerPayload").getJSONArray("references").length())
    }

    @Test
    fun naturalStyleAndSkinUseEverydayCameraAndSubtlePoresWithoutPlasticOrFreckleTriggers() {
        val style = CharacterImagePromptCompiler.NATURAL_STYLE
        val skin = CharacterImagePromptCompiler.NATURAL_SKIN

        assertTrue(style, style.contains("candid handheld camera photograph of a live moment"))
        assertTrue(style, style.contains("clean natural focus on her eyes and face"))
        assertTrue(style, style.contains("the place's real white balance"))
        listOf("no beauty smoothing", "no plastic or waxy skin", "no studio look", "high-quality optics", "clear even-toned", "cinematic", "8k", "masterpiece", "hyperrealistic", "phone", "sharp focus", "crisp micro-contrast", "crisp background detail", "RAW-like")
            .forEach { banned -> assertFalse("NATURAL_STYLE must not contain «$banned»: $style", style.contains(banned, ignoreCase = true)) }

        assertTrue(skin, skin.contains("natural unretouched living skin"))
        assertTrue(skin, skin.contains("subtle fine texture"))
        assertTrue(skin, skin.contains("matching her age"))
        listOf("gentle natural sheen", "clear", "even tone", "soft", "freckles", "waxy", "airbrushed", "plastic", "visible pores", "fine vellus hair", "matte where dry")
            .forEach { banned -> assertFalse("NATURAL_SKIN must not contain «$banned»: $skin", skin.contains(banned, ignoreCase = true)) }

        for (selfie in listOf(false, true)) for (preset in ImagePreset.entries) {
            val line = ImagePresetCompiler.styleLine(setOf(preset), selfie).orEmpty()
            listOf("no beauty smoothing", "no plastic", "no studio look", "high-quality optics", "clear even-toned", "freckle", "phone", "cinematic", "8k", "masterpiece", "hyperrealistic")
                .forEach { banned -> assertFalse("Preset $preset (selfie=$selfie) must not contain «$banned»: $line", line.contains(banned, ignoreCase = true)) }
        }
    }

    private data class ScenarioCase(
        val id: Int,
        val name: String,
        val photoType: String,
        val capture: PhotoCapture,
        val userText: String,
        val scene: VisualScene,
        val cast: PhotoCast,
        val verify: (prompt: String, aspect: String) -> Unit,
    )

    @Test
    fun allTwelvePhotographicScenariosKeepIdentityRealismCameraConsistencyAndPhysics() {
        val identity = VisualIdentity(
            hair = "long thick dark ash-brown hair",
            eyes = "expressive dark hazel-green eyes",
            skin = "natural clear skin without freckles",
            body = "slender feminine build (170 cm)",
            preferredStyle = "RAW_PHONE",
        )
        val scenarios = listOf(
            ScenarioCase(
                id = 1,
                name = "Ordinary room selfie",
                photoType = "SELFIE",
                capture = PhotoCapture.SELFIE,
                userText = "Зроби звичайне селфі в кімнаті",
                scene = VisualScene(
                    location = "lived-in apartment living room with sofa and bookshelf",
                    clothing = "grey cotton crewneck sweater and jeans",
                    hair = "long dark hair loose over shoulders",
                    lighting = "soft overcast window light from the side, far corner dimmer",
                    action = "taking a quick selfie break on the sofa",
                    posture = "seated upright, shoulders relaxed",
                    emotional = "easy natural smile",
                ),
                cast = PhotoCast(others = "", takenBy = "SELF", composition = "front-camera chest-up selfie at eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, aspect ->
                    assertEquals("3:4", aspect)
                    assertTrue(prompt.contains("Capture: SELFIE —"))
                    assertTrue(prompt.contains("no phone in the shot"))
                    assertFalse(prompt.contains("MIRROR SELFIE"))
                },
            ),
            ScenarioCase(
                id = 2,
                name = "Window selfie with visible exterior",
                photoType = "SELFIE",
                capture = PhotoCapture.SELFIE,
                userText = "Селфі біля вікна",
                scene = VisualScene(
                    location = "by the apartment window showing trees, parked cars and brick buildings across the street",
                    clothing = "cream knit cardigan over white top",
                    lighting = "bright natural daylight entering from the window on her left",
                    action = "glancing toward the front camera beside the open window",
                    posture = "standing close by the window frame",
                    emotional = "soft sunlit smile",
                ),
                cast = PhotoCast(others = "", takenBy = "SELF", composition = "chest-up front-camera selfie by the window with buildings outside clearly visible", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, aspect ->
                    assertEquals("3:4", aspect)
                    assertTrue(prompt.contains("trees, parked cars and brick buildings"))
                    assertTrue(prompt.contains("Capture: SELFIE —"))
                },
            ),
            ScenarioCase(
                id = 3,
                name = "Main camera on surface / timer",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Постав телефон на стіл і сфотографуй себе на основну камеру",
                scene = VisualScene(
                    location = "bright studio kitchen counter and wooden table",
                    clothing = "navy linen shirt and jeans",
                    lighting = "morning daylight from kitchen window",
                    action = "making morning coffee with phone propped on a table across from her on timer",
                    posture = "standing leaning lightly against the counter edge, hands wrapping mug",
                    emotional = "calm relaxed smile",
                ),
                cast = PhotoCast(others = "", takenBy = "SELF", composition = "waist-up main camera shot from the propped phone on the table at chest height", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertFalse("Timer/propped main camera is NOT front selfie: $prompt", prompt.contains("Capture: SELFIE"))
                    assertTrue("Expected timer Point of view in prompt:\n$prompt", prompt.contains("Point of view: Maryna takes it herself on a timer"))
                },
            ),
            ScenarioCase(
                id = 4,
                name = "Mirror selfie",
                photoType = "MIRROR",
                capture = PhotoCapture.SELFIE,
                userText = "Сфотографуй себе в дзеркалі у передпокої",
                scene = VisualScene(
                    location = "hallway in front of full wall mirror, coat rack and door behind",
                    clothing = "black trench coat over beige turtleneck",
                    lighting = "warm ceiling fixture in the hallway",
                    action = "taking a mirror selfie before heading out",
                    posture = "standing relaxed, one hand holding phone toward mirror, free arm hanging naturally at side",
                    heldObjects = "her phone in one hand",
                    emotional = "playful half-smile",
                ),
                cast = PhotoCast(others = "", takenBy = "SELF", composition = "medium mirror selfie showing her reflection and phone held naturally in one hand", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, aspect ->
                    assertEquals("3:4", aspect)
                    assertTrue(prompt.contains("Capture: MIRROR SELFIE"))
                    assertFalse(prompt.contains("front camera at eye level in front of her"))
                },
            ),
            ScenarioCase(
                id = 5,
                name = "Seated photo",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Скинь фото як ти сидиш",
                scene = VisualScene(
                    location = "cozy armchair by a wooden bookcase",
                    clothing = "soft olive sweater and dark trousers",
                    lighting = "afternoon light filtering through sheer curtains",
                    action = "walking across the rug, sitting back comfortably on the armchair",
                    posture = "seated deep in the armchair with feet grounded on the floor, hands folded in lap",
                    emotional = "thoughtful soft look",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "medium close portrait at her seated eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertFalse("PhysicalWorldConsistency removes 'walking' when posture is 'seated': $prompt", prompt.contains("walking", ignoreCase = true))
                    assertTrue(prompt.contains("seated deep in the armchair"))
                },
            ),
            ScenarioCase(
                id = 6,
                name = "Standing full body",
                photoType = "FULL_BODY",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Покажи фото стоячи в повний зріст",
                scene = VisualScene(
                    location = "hallway near entrance mirror and rug",
                    clothing = "beige knit midi dress and white sneakers",
                    lighting = "even natural indoor daylight",
                    action = "standing upright showing her full outfit",
                    posture = "standing tall, weight shifted naturally onto one leg, relaxed arms",
                    emotional = "warm genuine smile",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "full-length standing shot at her chest height from head to shoes", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, aspect ->
                    assertEquals("3:4", aspect)
                    assertTrue(prompt.contains("full-length standing shot"))
                    assertFalse(prompt.contains("chest-up to waist-up framing"))
                },
            ),
            ScenarioCase(
                id = 7,
                name = "Walking photo",
                photoType = "CANDID",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Сфотографуй як ти йдеш по парку",
                scene = VisualScene(
                    location = "tree-lined city park path with benches and autumn leaves",
                    clothing = "denim jacket over grey hoodie and black jeans",
                    lighting = "late afternoon natural sunlight through trees",
                    action = "walking along the paved park path, looking back toward the camera mid-stride",
                    posture = "mid-stride walking naturally, arms swinging slightly by her sides",
                    emotional = "candid natural laugh",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "medium candid three-quarter shot walking ahead on the path at eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue(prompt.contains("walking along the paved park path"))
                    assertFalse(prompt.contains("Capture: SELFIE"))
                },
            ),
            ScenarioCase(
                id = 8,
                name = "Everyday domestic setting",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Покажи як ти вдома на кухні",
                scene = VisualScene(
                    location = "small apartment kitchen with sink, kettle, wooden cutting board and tiled backsplash",
                    clothing = "oversized cotton t-shirt and lounge shorts",
                    lighting = "under-cabinet warm kitchen light and daylight from side window",
                    action = "chopping vegetables on the board at the kitchen counter",
                    posture = "standing leaning slightly toward the counter, one hand steadying a tomato",
                    nearbyObjects = "ceramic mug, kettle, spice jars on counter",
                    emotional = "focused casual expression",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "close medium portrait from across the kitchen counter at eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue(prompt.contains("small apartment kitchen"))
                    assertTrue(prompt.contains("real white balance"))
                },
            ),
            ScenarioCase(
                id = 9,
                name = "Low-light indoor photo",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Фото ввечері при слабкому світлі настільного світильника",
                scene = VisualScene(
                    location = "dim bedroom with bedside lamp and unmade linen duvet",
                    clothing = "dark cotton camisole and soft shorts",
                    lighting = "warm low-light glow from a small bedside lamp leaving shadows across the room",
                    action = "resting propped against pillows before sleep",
                    posture = "reclining relaxed against pillows, one arm bent resting beside her cheek",
                    emotional = "sleepy warm gaze",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "close portrait beside the bed at eye level in dim lamp light", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue(prompt.contains("low-light glow from a small bedside lamp"))
                    assertFalse(prompt.contains("high-quality camera"))
                },
            ),
            ScenarioCase(
                id = 10,
                name = "Outdoor daytime photo",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Денне фото на вулиці біля кав'ярні",
                scene = VisualScene(
                    location = "city sidewalk outside a small cafe with cobblestone pavement and outdoor tables",
                    clothing = "light beige trench coat and scarf",
                    lighting = "natural overcast outdoor daylight, crisp real ground shadows",
                    action = "standing near the cafe terrace looking toward camera",
                    posture = "standing relaxed with shoulders easy, hands tucked in coat pockets",
                    emotional = "bright candid smile",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "chest-up outdoor street portrait at eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue(prompt.contains("city sidewalk outside a small cafe"))
                    assertTrue(prompt.contains("real white balance"))
                },
            ),
            ScenarioCase(
                id = 11,
                name = "Nighttime photo with lit exterior window",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Нічне фото біля вікна в кімнаті",
                scene = VisualScene(
                    location = "quiet room at night beside the window looking out at warm streetlamps and lit windows across the courtyard",
                    clothing = "soft knit lounge hoodie",
                    lighting = "dim room interior lit faintly by monitor glow and outside streetlight coming through the glass",
                    action = "leaning her shoulder near the window pane at night",
                    posture = "standing calmly facing slightly toward the window and camera",
                    emotional = "quiet evening expression",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "close medium shot beside the window with lit courtyard streetlamps visible through the glass", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue(prompt.contains("warm streetlamps and lit windows"))
                    assertFalse(prompt.contains("blank darkness"))
                },
            ),
            ScenarioCase(
                id = 12,
                name = "Natural object interaction with physics deduplication",
                photoType = "PORTRAIT",
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
                userText = "Фото з чашкою кави в руках",
                scene = VisualScene(
                    location = "wooden table in sunny cafe corner",
                    clothing = "cream ribbed knit sweater",
                    lighting = "diagonal afternoon sun across the wooden tabletop",
                    action = "holding a warm ceramic coffee mug near chest height",
                    posture = "seated leaning forearms lightly near the table edge",
                    heldObjects = "a ceramic coffee mug in her right hand",
                    nearbyObjects = "a ceramic coffee mug, a small folded napkin, phone lying flat on the table",
                    emotional = "content relaxed smile",
                ),
                cast = PhotoCast(others = "", takenBy = "USER", composition = "close waist-up cafe portrait at eye level", faceInFrame = true, person = "a young adult woman"),
                verify = { prompt, _ ->
                    assertTrue("Held coffee mug present once via action: $prompt", prompt.contains("holding a warm ceramic coffee mug"))
                    assertFalse("AnatomyConsistency avoids duplicating the mug in both action and props: $prompt", prompt.contains("props: a ceramic coffee mug"))
                    val normalized = dev.flak.ai.domain.visual.PhysicalWorldConsistency.normalize(
                        dev.flak.ai.domain.visual.PhysicalSceneInput(
                            capture = PhotoCapture.PHOTO_OF_CHARACTER,
                            mirror = false,
                            heldObjects = "a ceramic coffee mug",
                            nearbyObjects = "a ceramic coffee mug, a small folded napkin, phone lying flat on the table",
                        )
                    )
                    assertFalse("Duplicate coffee mug in nearby removed: ${normalized.nearbyObjects}", normalized.nearbyObjects.contains("mug"))
                    assertTrue("Other nearby items preserved: ${normalized.nearbyObjects}", normalized.nearbyObjects.contains("small folded napkin"))
                },
            ),
        )

        val bannedWords = listOf(
            "cinematic",
            "8k",
            "masterpiece",
            "hyperrealistic",
            "no beauty smoothing",
            "no plastic or waxy skin",
            "no studio look",
            "gentle natural sheen",
            "high-quality optics",
            "subtle pores",
            "freckles",
        )

        scenarios.forEach { sc ->
            val aspect = CharacterImagePromptCompiler.resolveAspectRatio(
                type = sc.photoType,
                userText = sc.userText,
                composition = sc.cast.composition,
                action = sc.scene.action,
                posture = sc.scene.posture,
                location = sc.scene.location,
                others = sc.cast.others,
                orientationHint = sc.cast.orientation,
            )
            val prompt = characterPhotoInput(
                name = "Марина",
                identity = identity,
                scene = sc.scene,
                request = PhotoRequest(sc.photoType, "", sc.scene.action, sc.scene.clothing, sc.scene.location, true, sc.capture),
                currentRequest = sc.userText,
                referenceLabels = listOf("IDENTITY_PRIMARY_FACE", "IDENTITY_FACE"),
                freshScene = true,
                shotRelation = ShotRelation.UNSPECIFIED,
                style = "RAW_PHONE",
                natural = true,
                avoid = emptyList(),
                cast = sc.cast,
                age = 22,
                aspectRatio = aspect,
            )
            assertTrue("${sc.name}: saved adult age 22 preserved:\n$prompt", prompt.contains("a 22-year-old woman"))
            assertTrue("${sc.name}: candid handheld real photograph style present:\n$prompt", prompt.contains("Style: candid handheld camera photograph of a live moment"))
            assertTrue("${sc.name}: positive natural living skin present:\n$prompt", prompt.contains("Skin and anatomy: natural unretouched living skin with subtle fine texture and gentle natural tonal variation matching her age"))
            val promptWithoutCallerProfile = prompt.lines()
                .filterNot { it.trimStart().startsWith("Appearance:") }
                .joinToString("\n")
            bannedWords.forEach { word ->
                assertFalse("${sc.name}: FlaK prompt must not contain «$word»:\n$prompt", promptWithoutCallerProfile.contains(word, ignoreCase = true))
            }
            sc.verify(prompt, aspect)
        }
    }
}
