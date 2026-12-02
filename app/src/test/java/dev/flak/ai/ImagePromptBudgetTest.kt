package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.PromptTooLong
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImagePromptBudgetTest {
    private fun grok() = ModelInfo.parse(JSONObject().put("id", "x-ai/grok-imagine-image-2.0"))

    /** Block 8: the previous-shot reference must not offer the old outfit once the latest
     * request names one — the reference stays attached for identity, not as a wardrobe source. */
    @Test fun previousShotLegendDropsTheOutfitOfferWhenTheRequestNamesOne() {
        val identity = dev.flak.ai.domain.character.IdentitySet(null, emptyList(), emptyList())
        val withOffer = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend(
            "Mira", emptyList(), identity, 0, "", previous = true)
        assertTrue(withOffer, withOffer.contains("(outfit, place, pose)"))
        val overridden = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend(
            "Mira", emptyList(), identity, 0, "", previous = true, previousOutfitOverridden = true)
        assertTrue(overridden, overridden.contains("its clothing is outdated"))
        assertFalse(overridden, overridden.contains("(outfit, place, pose)"))
    }

    /** Block 8: transient scene state never outranks the latest request — when the current
     * instruction names clothing/place/pose, the continuity line must not assert the old ones. */
    @Test fun sceneContinuityLineDefersToTheRequestWhenItNamesSceneAttributes() {
        fun input(supplies: Boolean) = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Mira",
            identity = dev.flak.ai.domain.character.VisualIdentity(),
            scene = dev.flak.ai.domain.character.VisualScene(clothing = "a white tank top"),
            request = dev.flak.ai.domain.character.PhotoRequest("PORTRAIT", "", "selfie", null, null, true),
            currentRequest = "ще одне селфі, але у білій футболці",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.EDIT,
            wardrobeRelation = dev.flak.ai.domain.visual.WardrobeRelation.KEEP,
            style = "", natural = false, avoid = emptyList(),
            requestSuppliesScene = supplies,
        )
        val overridden = input(true)
        assertTrue(overridden, overridden.contains("the clothing, place and pose stated in the latest request override"))
        assertFalse(overridden, overridden.contains("keep the outfit, hair, room and objects"))
        val kept = input(false)
        assertTrue(kept, kept.contains("keep the outfit, hair, room and objects"))
    }

    /**
     * The trim kept Subject/Appearance-labelled chunks only by name; «Current request:» and the
     * reference legend had no label, were glued to Appearance and vanished with it when a face
     * reference was present. The user's words and the image roles are never trimmed away.
     */
    @Test fun aTrimNeverDropsTheUsersRequestTheImageRolesOrTheNamedStyle() {
        val identity = dev.flak.ai.domain.character.IdentitySet(null, emptyList(), emptyList())
        val legend = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Character 2", emptyList(), identity, 1, "pose", previous = false, editBase = true)
        val prompt = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Character 2",
            identity = dev.flak.ai.domain.character.VisualIdentity(body = "athletic figure " + "with a long canonical description ".repeat(30)),
            scene = dev.flak.ai.domain.character.VisualScene(location = "пляж", clothing = "бікіні", posture = "сидить на піску"),
            request = dev.flak.ai.domain.character.PhotoRequest("PORTRAIT", "", "selfie", null, null, true),
            currentRequest = "залиш позу, зміни купальник на червоний",
            referenceLabels = listOf("PREVIOUS_SHOT_TO_EDIT", "IDENTITY_PRIMARY_FACE", "USER_REFERENCE:POSE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.EDIT,
            style = "AS_REQUESTED:аніме", natural = false, avoid = emptyList(),
            legend = legend,
        ) + "\nLight: " + "soft generic realism commentary ".repeat(200)
        assertTrue("the packet has an Appearance section to drop", prompt.contains("Appearance:"))
        val result = ImagePromptBudget.prepare(prompt, ModelInfo.parse(JSONObject().put("id", "vendor/model").put("max_prompt_length", 2500)), identityReferenceAvailable = true)
        assertTrue(result, result.length <= 2500)
        assertTrue(result, result.contains("Current request: залиш позу, зміни купальник на червоний"))
        assertTrue(result, result.contains("1: the photo being changed"))
        assertTrue(result, result.contains("аніме"))
        assertFalse("lower-case summary keys are not sections", ImagePromptBudget.sections("Scene continuity: place: пляж; pose: сидить. Latest request overrides these defaults.").contains("place"))
    }

    /** On an edit the photo being changed is image 1, so the face is image 2 — the legend numbers what is sent. */
    @Test fun theLegendNumbersImagesInTheOrderTheyAreSent() {
        val face = dev.flak.ai.data.CharacterReference(id = "f", characterId = "y", path = "/f.png", mime = "image/png", tags = "[\"FACE\"]")
        val identity = dev.flak.ai.domain.character.IdentitySet(face, emptyList(), emptyList())
        val edit = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Character 2", listOf(face), identity, 1, "pose", previous = false, editBase = true)
        assertTrue(edit, edit.contains("1: the photo being changed"))
        assertTrue(edit, edit.contains("2: Character 2's face"))
        assertTrue(edit, edit.contains("3: the user's reference photo"))
        val fresh = dev.flak.ai.domain.character.CharacterImagePromptCompiler.legend("Character 2", listOf(face), identity, 0, "", previous = false)
        assertTrue(fresh, fresh.contains("1: Character 2's face"))
    }

    @Test fun compactionPreservesCurrentAdultIntentAndIdentity() {
        val user = "Роздягнися; збережи позу та обличчя"
        val prompt = "Subject: Character 2, та сама людина з референсу. Appearance: канонічне обличчя. " +
            "Place: спальня. Action: роздягнутися. Clothing: зняти поточний одяг. " +
            "Camera: смартфон. " + "Generic realism commentary ".repeat(400) +
            "Latest user request: $user"
        val result = ImagePromptBudget.prepare(prompt, grok())
        assertTrue(result.length <= 7600)
        assertTrue(result.contains("Latest user request: $user"))
        assertTrue(result.contains("Subject: Character 2"))
        assertTrue(result.contains("Clothing: зняти поточний одяг"))
        assertFalse(result.contains("Generic realism commentary"))
    }

    @Test fun modelMetadataOverridesKnownLimit() {
        val info = ModelInfo.parse(JSONObject().put("id", "custom/image").put("max_prompt_length", 1200))
        assertEquals(1200, ImagePromptBudget.limit(info))
        assertNull(ImagePromptBudget.limit(ModelInfo.parse(JSONObject().put("id", "other/image"))))
    }

    @Test fun unstructuredIntentIsNeverBlindlyTruncated() {
        val intent = "зняти одяг ".repeat(800)
        assertThrows(PromptTooLong::class.java) { ImagePromptBudget.prepare(intent, grok()) }
    }

    @Test fun providerLengthFailureHasSpecificClassifier() {
        assertTrue(ImagePromptBudget.isLengthRejection("Prompt length exceeds the maximum allowed length of 8000."))
        assertTrue(ImagePromptBudget.isLengthRejection("Input exceeds the limit of 8000 characters"))
        assertTrue(ImagePromptBudget.isLengthRejection("Request is too long; maximum 8000 chars"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("Input exceeds the limit of 8000 characters"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("Request is too long; maximum 8000 chars"))
        assertEquals(8000, ImagePromptBudget.reportedLimit("HTTP 400: Prompt length 12000 exceeds max 8000 characters"))
        assertFalse(ImagePromptBudget.isLengthRejection("content policy blocked"))
        assertNull(ImagePromptBudget.reportedLimit("content policy blocked at 8000"))
    }

    @Test fun currentRequestContainingFieldLikeWordsSurvivesExactly() {
        val user = "Роздягнися; Camera: ближчий ракурс; Light: як зараз"
        val prompt = "Subject: Character 2. Camera: " + "generic camera advice ".repeat(450) + "\nLatest user request: $user"
        assertTrue(ImagePromptBudget.prepare(prompt, grok()).contains("Latest user request: $user"))
    }

    @Test fun canonicalFaceReferenceReplacesVerboseDuplicateIdentityProse() {
        val prompt = "Subject: Character 2, та сама людина з референсу. Appearance: " + "опис очей і шкіри; ".repeat(450) +
            "body: slim, athletic; features: full bust. " +
            " Fixed visual traits: " + "дубль канону; ".repeat(350) +
            " Scene continuity: same room. Action: turn toward the camera.\nLatest user request: Роздягнися"
        val result = ImagePromptBudget.prepare(prompt, grok(), identityReferenceAvailable = true)
        assertTrue(result.length <= 7600)
        assertTrue(result.contains("canonical identity from the supplied face/body reference images"))
        assertTrue("written body and features survive Appearance compaction: $result", result.contains("body: slim, athletic; features: full bust"))
        assertTrue(result.contains("Action: turn toward the camera"))
        assertTrue(result.contains("Latest user request: Роздягнися"))
        assertFalse(result.contains("дубль канону"))
    }

    /**
     * The user, 2026-10-22: «оптимізуй промти кількість символів які йдуть генератору чи моделі». Backup 05:08, 21:28: «Current
     * visual request: taking a quick selfie while she waits at the checkout with her shopping» and «action: …» the same words twice,
     * «Point of view: Character 1 takes this photo herself.» under a selfie's own Capture line. Each said once; nothing of the scene lost.
     */
    @Test fun aPhotoPromptSaysEachThingOnce() {
        val activity = "taking a quick selfie while she waits at the checkout with her shopping"
        fun input(type: String, takenBy: String) = dev.flak.ai.domain.character.characterPhotoInput(
            name = "Character 1",
            identity = dev.flak.ai.domain.character.VisualIdentity(),
            scene = dev.flak.ai.domain.character.VisualScene(location = "a small market, at the checkout", action = activity, heldObjects = "a jar of honey"),
            request = dev.flak.ai.domain.character.PhotoRequest(type, "", activity, null, null, false,
                if (type == "SELFIE") dev.flak.ai.domain.character.PhotoCapture.SELFIE else dev.flak.ai.domain.character.PhotoCapture.PHOTO_OF_CHARACTER),
            currentRequest = "",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = false,
            shotRelation = dev.flak.ai.domain.visual.ShotRelation.ANOTHER_FRAME,
            style = "", natural = true, avoid = emptyList(),
            cast = dev.flak.ai.domain.character.PhotoCast("", takenBy, composition = "waist-up, at her eye level"),
        )
        val selfie = input("SELFIE", "SELF")
        assertEquals(selfie, 1, Regex(Regex.escape(activity)).findAll(selfie).count())
        assertFalse("the selfie's Capture line says whose camera it is: $selfie", selfie.contains("Point of view:"))
        assertTrue(selfie, selfie.contains("Capture: SELFIE") && selfie.contains("props: a jar of honey"))
        assertTrue(selfie, selfie.contains("Same place, a new moment."))
        val taken = input("PORTRAIT", "USER")
        assertTrue("someone else's photo keeps its point of view: $taken", taken.contains("Point of view: the user takes it"))
        assertEquals(taken, 1, Regex(Regex.escape(activity)).findAll(taken).count())
    }

    /**
     * IMG-69 (the user, 2026-10-24: «промпт під особливості генератора»): FLUX reads no negation — a «Do not show» line and a
     * «never …» or «no …» tail are words it draws. For it they are left out; every other line and generator keeps them.
     */
    @Test fun aGeneratorThatReadsNoNegationGetsOnlyWhatIsThere() {
        val prompt = listOf(
            "Subject: Character 1, a young adult woman — her face exactly as in the face references.",
            "Current scene: place: bedroom; outfit: a grey t-shirt and light shorts.",
            "Point of view: an unseen photographer; nobody in the frame holds a camera.",
            "Camera height: her eye level or lower, never above her.",
            "Style: real phone snapshot in the place's own light, no retouching or studio look.",
            "Anatomy: two arms, two hands of five fingers and two legs per person; no extra or merged limbs.",
            "Do not show: sweater, hoodie, night.",
        ).joinToString("\n")
        val flux = ImagePromptBudget.forGenerator(prompt, ModelInfo.parse(JSONObject().put("id", "black-forest-labs/flux-3-image")))
        assertFalse(flux, flux.contains("Do not show") || flux.contains("hoodie"))
        listOf("never above her", "no retouching", "no extra or merged", "nobody in the frame").forEach { assertFalse("«$it» left out: $flux", flux.contains(it)) }
        listOf("Camera height: her eye level or lower.", "Style: real phone snapshot in the place's own light.", "Anatomy: two arms, two hands of five fingers and two legs per person.",
            "Point of view: an unseen photographer.", "outfit: a grey t-shirt and light shorts").forEach { assertTrue("«$it» kept: $flux", flux.contains(it)) }
        val seedream = ImagePromptBudget.forGenerator(prompt, ModelInfo.parse(JSONObject().put("id", "bytedance-seed/seedream-4.5")))
        assertEquals("a generator that reads instructions gets them all", prompt, seedream)
    }

    /**
     * IMG-133 (Pixel 10, 2026-11-14 11:01 and 11:12): Venice's own uncensored editor takes 1 500 characters and her photo prompt was
     * 1 970–2 046, so FlaK refused it before sending. The prompt of that frame (its scene made up here) now fits: FlaK's fixed wording
     * is said short, then the scene summary loses its last clauses; the request and the composition go word for word. A generator
     * that takes the whole prompt gets it byte for byte.
     */
    @Test fun aPromptFitsAFifteenHundredCharacterEditorWithTheRequestWordForWord() {
        val c = dev.flak.ai.domain.character.CharacterImagePromptCompiler
        val requested = "Requested for this photo: now lying on the bed in a loose T-shirt, one knee drawn up, looking at the lens"
        val composition = "Composition: three-quarter shot from the foot of the bed, camera a step back at mattress height, facing her; she lies on her back on rumpled white sheets, one knee drawn up and out to the side, the other leg along the sheet, one arm above her head on the pillow, warm bedside lamp to the left, window behind her at dusk"
        val scene = "Scene continuity: place: a small bedroom with a wooden bed, white rumpled sheets and a bedside lamp; action: resting after a long day, talking to him on the phone a moment ago; outfit: a loose grey T-shirt and nothing else; pose: lying on her back, one knee drawn up, one arm above her head; props: a phone, a glass of water; mood: relaxed and teasing; time: evening, the last light through the window"
        val prompt = listOf(
            "Subject: Mira, a young adult woman — same woman as the face references (facial structure, eye colour, skin tone, age); the rest of her as Appearance says; fresh live expression, gaze, head angle and lighting for this moment.",
            "Appearance: eyes: green; hair: long dark brown, wavy; body: slim.",
            "Reference images, in order: 1: Mira's face — match her identity and facial structure only, not its expression, gaze, head tilt, pose or clothes.",
            requested, composition, scene,
            "Point of view: the user takes it, behind the camera.",
            "Camera height: her eye level or lower, never above her.",
            "Expression: a soft, teasing half smile.",
            "Style: " + c.NATURAL_STYLE,
            "Skin and anatomy: " + c.body(false),
        ).joinToString("\n")
        assertTrue("the frame of 11:12 was about 1 900–2 000: ${prompt.length}", prompt.length in 1800..2200)
        fun model(limit: Int) = ModelInfo.parse(JSONObject().put("id", "qwen-edit-uncensored").put("_api", "images").put("max_prompt_length", limit)
            .put("input_modalities", org.json.JSONArray().put("text").put("image")).put("output_modalities", org.json.JSONArray().put("image")))
        val fitted = ImagePromptBudget.prepare(prompt, model(1500), identityReferenceAvailable = true)
        assertTrue("${fitted.length}: $fitted", fitted.length <= 1425)
        assertTrue("the request word for word", fitted.contains(requested))
        assertTrue("the composition word for word", fitted.contains(composition))
        assertTrue("where she is stays", fitted.contains("place: a small bedroom with a wooden bed, white rumpled sheets and a bedside lamp"))
        assertTrue("what she wears stays: $fitted", fitted.contains("outfit: a loose grey T-shirt and nothing else"))
        // IMG-159 (the user, 2026-11-24: «пріоритетне збереження ідентичності, анатомії, сцени, пози, одягу, композиції»): her pose now
        // stays, so the camera height — the composition already places the camera — goes before it.
        assertTrue("her pose stays: $fitted", fitted.contains("pose: lying on her back, one knee drawn up, one arm above her head"))
        listOf("authentic unretouched skin for her age with real fine pores", "correct anatomy and hands", "the face references", "fresh live expression, gaze, head angle and light",
            "Point of view", "Expression:", "Style:").forEach {
            assertTrue("«$it» stays", fitted.contains(it))
        }
        assertEquals("a generator that takes it all gets it as before", prompt, ImagePromptBudget.prepare(prompt, model(10000), identityReferenceAvailable = true))
        // Place and outfit are never dropped: a prompt that fits only without them is refused, never sent without her clothes.
        // IMG-159: the secondary context now goes first, so the outfit that cannot fit is one longer than the generator takes.
        val tooMuch = prompt.replace("outfit: a loose grey T-shirt and nothing else", "outfit: " + "a long description of every garment, ".repeat(40))
        assertTrue(runCatching { ImagePromptBudget.prepare(tooMuch, model(1500), identityReferenceAvailable = true) }.exceptionOrNull() is PromptTooLong)
    }

    /**
     * IMG-159 (backup 2026-11-24 06:36, «Ще фото»): Venice's 1 500-character editors got a 3 109-character photo prompt; after the
     * short wording and the optional lines its required lines alone were 1 842 characters and FlaK sent nothing («Обов'язковий
     * контекст фото (1842 символів) перевищує ліміт моделі 1500»). The user: «семантичне скорочення другорядного контексту без
     * втрати критичного; жодних помилок, коли промпт перевищує ліміт». The secondary context goes by whole clauses; who she is,
     * what is asked, her pose, what she wears and the anatomy line stay.
     */
    private fun kitchenFrame(): String {
        val c = dev.flak.ai.domain.character.CharacterImagePromptCompiler
        return listOf(
            "Subject: Mira, a 22-year-old woman — same woman as the face references (facial structure, eye colour, skin tone, age); the rest of her as Appearance says; fresh live expression, gaze, head angle and lighting for this moment.",
            "Appearance: eyes: expressive dark hazel-green eyes; skin: clean, even, natural skin without freckles; body: slender, feminine (170 cm), harmonious figure.",
            "Reference images, in order: 1: Mira's face — match her identity and facial structure only, not its expression, gaze, head tilt, pose or clothes; 2: Mira's face from another angle — identity only, not its expression, gaze, pose or clothes; 3: Mira's body proportions (identity), not its clothes.",
            "Requested for this photo: another frame of the same moment, her head turned back toward the camera",
            "Composition: medium shot from behind at a slight angle, a step back from her, camera at her shoulder height, her back and the towel slipping low on her hips in view, her head turned back over her shoulder toward the lens, the counter and window with evening city lights in the background (this framing comes first).",
            "Scene continuity: place: kitchen at home, wooden cabinets, a kettle and a pot on the stove, a carton of milk and two mugs on the counter, a window with evening city; action: standing at the counter, one hand resting on the countertop edge, the other keeping the towel loosely against her chest; outfit: undressed, a towel held loosely against her front and slipping low on her hips, her back and the curve of her bottom visible from behind; pose: standing with her weight on one leg, her body angled slightly away from the camera, head turned toward the lens; props: a towel held against her chest; light: warm ceiling light and a small lamp over the counter, the window showing city lights outside, soft shadows in the corners of the kitchen.",
            "Same place, a new moment.",
            "Only Mira is in the photo.",
            "Point of view: an unseen photographer; nobody in the frame holds a camera.",
            "Camera height: her eye level or lower, never above her.",
            "Rear-view clothing orientation: show the back side of her outfit naturally as seen from behind (back straps, seams, rear pockets, back of the fabric), never front-side details on her back.",
            "Style: " + c.NATURAL_STYLE,
            "Skin and anatomy: " + c.body(false, intimate = true),
        ).joinToString("\n")
    }

    private fun editor(limit: Int) = ModelInfo.parse(JSONObject().put("id", "qwen-edit-uncensored").put("_api", "images").put("max_prompt_length", limit)
        .put("input_modalities", org.json.JSONArray().put("text").put("image")).put("output_modalities", org.json.JSONArray().put("image")))

    @Test fun anOverLimitPhotoPromptIsShortenedByMeaningNotRefused() {
        val prompt = kitchenFrame()
        assertTrue("the frame of 06:36 was about 3 100: ${prompt.length}", prompt.length in 2900..3300)
        val fitted = ImagePromptBudget.prepare(prompt, editor(1500), identityReferenceAvailable = true)
        assertTrue("${fitted.length}: $fitted", fitted.length <= 1425)
        listOf("Subject: Mira", "Reference images, in order: 1:", "Requested for this photo: another frame of the same moment, her head turned back toward the camera",
            "outfit: undressed, a towel held loosely against her front and slipping low on her hips, her back and the curve of her bottom visible from behind",
            "pose: standing with her weight on one leg", "place: kitchen at home", "Composition: medium shot from behind at a slight angle",
            "Skin and anatomy:", "intimate anatomy", "Style:").forEach { assertTrue("«$it» stays: $fitted", fitted.contains(it)) }
        listOf("light:", "props:", "Camera height:", "action:").forEach { assertFalse("«$it» is secondary: $fitted", fitted.contains(it)) }
        // Cut only between clauses: every clause kept of the lines FlaK shortens by meaning is word for word a clause of the original.
        fun clauses(text: String) = text.lines().filter { l -> listOf("Requested", "Composition", "Scene continuity", "Point of view").any(l::startsWith) }
            .flatMap { it.split(Regex("[,;]|\\.(?=\\s|$)")) }.map { it.trim().removeSuffix(".").substringAfterLast(": ") }.filter(String::isNotBlank)
        val originalClauses = clauses(prompt).toSet()
        clauses(fitted).forEach { assertTrue("«$it» is a whole clause of the original", it in originalClauses) }
        assertFalse("no ellipsis", fitted.contains("…") || fitted.contains("..."))
        assertFalse("no dangling separators", Regex("[,;]\\s*[.\\n]|[,;]$").containsMatchIn(fitted))
    }

    @Test fun aPromptThatFitsIsSentByteForByte() {
        val prompt = kitchenFrame()
        assertEquals(prompt, ImagePromptBudget.prepare(prompt, editor(10000), identityReferenceAvailable = true))
        val exact = (prompt.length / 0.95).toInt() + 2
        assertEquals("at the edge of the safe share", prompt, ImagePromptBudget.prepare(prompt, editor(exact), identityReferenceAvailable = true))
    }

    @Test fun styleLosesTrailingClausesBeforeCompositionLosesFraming() {
        val base = listOf(
            "Subject: Mira.",
            "Composition: medium shot from behind, camera at shoulder height, her back and shoulders visible, looking over her shoulder.",
            "Scene continuity: place: kitchen at home; outfit: a linen dress; pose: standing by the counter.",
            "Style: RAW-like candid snapshot, natural room light, balanced white balance, authentic exposure.",
        ).joinToString("\n")
        // Safe ceiling forces shortenClauses only by removing trailing Style clauses while keeping all Composition framing clauses intact.
        val limitForStyleTrimOnly = base.length - 20
        val limit = (limitForStyleTrimOnly / 0.95).toInt() + 1
        val fitted = ImagePromptBudget.prepare(base, editor(limit), identityReferenceAvailable = false)
        assertTrue("Composition framing must survive while Style sheds trailing clauses first:\n$fitted",
            fitted.contains("looking over her shoulder"))
        assertFalse("Style trailing clause should be trimmed before Composition framing:\n$fitted",
            fitted.contains("authentic exposure"))
    }

    @Test fun theShortWordingCoversEveryLongFixedLine() {
        val c = dev.flak.ai.domain.character.CharacterImagePromptCompiler
        listOf(c.NATURAL_STYLE, c.MATERIALS, c.WATER_MATERIALS, c.ANATOMY, c.body(false), c.body(true), c.body(false, water = true)).forEach { long ->
            assertTrue("«${long.take(30)}…» has a shorter form", c.compact(long).length < long.length)
        }
        assertEquals("a line FlaK does not own is not touched", "Requested for this photo: a smile.", c.compact("Requested for this photo: a smile."))
    }
}
