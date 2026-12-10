package dev.flak.ai

import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.ContextPart
import dev.flak.ai.domain.context.PartKind
import dev.flak.ai.domain.context.TokenBudget
import dev.flak.ai.domain.visual.TurnConstraints
import dev.flak.ai.domain.visual.AutonomousPhotoSafety
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CharacterEngineTest {
    private val hour = 3_600_000L

    @Test
    fun anExtractedMoodInAnotherLanguageNeverReachesTheState() {
        // MOOD-01: the 2026-11-04 backup stored «тревожный» in a Ukrainian chat; it travelled as «mood: тревожный».
        val russian = StateDelta.parse(JSONObject("""{"mood":"тревожный","stress":0.3}"""))
        assertNull(russian.mood)
        assertEquals(0.3, russian.stress, 1e-9)
        assertNull(StateDelta.parse(JSONObject("""{"mood":"ніжна"}""")).mood)
        assertEquals("playful", StateDelta.parse(JSONObject("""{"mood":" playful "}""")).mood)
        assertEquals("a bit anxious", StateDelta.parse(JSONObject("""{"mood":"a bit anxious"}""")).mood)
        val calm = StateSnapshot(mood = "playful")
        assertEquals("playful", calm.nudge(russian).mood)
    }

    @Test
    fun bareNewPhotoUsesIdentityWithoutLeakingPreviousWardrobeSceneOrCamera() {
        val identity = VisualIdentity(face = "oval face with freckles", hair = "brown hair",
            defaultAppearance = "sheer lingerie, bralette and panties beside a window",
            visualCanon = "hazel eyes; holding a smartphone beside a window")
        val previous = VisualScene(location = "bedroom window", clothing = "sheer lingerie",
            heldObjects = "smartphone", posture = "standing beside window", lighting = "studio light", updated = 10L)
        val fresh = VisualScene().next(null, null, null, 20L, identity)
        val request = PhotoRequest("PORTRAIT", "user asked", "", null, null, true, PhotoCapture.PHOTO_OF_CHARACTER)
        val prompt = CharacterImagePromptCompiler.compile(identity, fresh, StateSnapshot(), request, emptyList(), "",
            name = "CHARACTER2", continuingShot = false, natural = true).first
        assertTrue(prompt.contains("oval face with freckles") && prompt.contains("brown hair"))
        listOf("sheer", "lingerie", "bralette", "panties", "window", "smartphone", "studio light", "medium-format").forEach {
            assertFalse("stale detail: $it", prompt.contains(it, ignoreCase = true))
        }
        assertTrue(prompt.contains("unposed candid everyday snapshot"))
        val continued = CharacterImagePromptCompiler.compile(identity, previous, StateSnapshot(), request, emptyList(), "",
            continuingShot = true).first
        assertTrue(continued.contains("Clothing: sheer lingerie"))
        val explicit = CharacterImagePromptCompiler.compile(identity, fresh.copy(clothing = "black lingerie"), StateSnapshot(), request,
            emptyList(), "", continuingShot = false).first
        assertTrue(explicit.contains("Clothing: black lingerie"))
        val medium = CharacterImagePromptCompiler.compile(identity, fresh, StateSnapshot(), request, emptyList(), "",
            requestedCameraStyle = "medium-format camera as requested").first
        assertTrue(medium.contains("medium-format camera"))
        assertFalse(medium.contains("RAW-like phone"))
    }

    @Test
    fun autonomousPhotoDefaultsAreAffectionateAndDoNotInjectExplicitContent() {
        val prompt = AutonomousPhotoSafety.initial("Subject: Character 2. Place: living room. Action: reading.", clothingSpecified = false)
        assertTrue(prompt.contains("warm, private, affectionate snapshot"))
        assertFalse("FlaK adds no clothing rule of its own (docs/CONTENT_POLICY.md)", prompt.contains("clothing"))
        assertFalse(Regex("(?i)sexual|porn|nude|genital|fetish").containsMatchIn(prompt))
        val specified = AutonomousPhotoSafety.initial("Clothing: blue cardigan.", clothingSpecified = true)
        assertFalse(specified.contains("everyday clothing"))
    }

    @Test
    fun selfieCaptureIsDistinctFromAnOrdinaryPhotoAndAPhoneProp() {
        assertEquals(PhotoCapture.SELFIE, PhotoCapture.resolve("скинь селфі", "PORTRAIT"))
        assertEquals(PhotoCapture.PHOTO_OF_CHARACTER, PhotoCapture.resolve("скинь фото", "SELFIE"))
        assertEquals(PhotoCapture.CHARACTER_HOLDING_PHONE, PhotoCapture.resolve("фото, де ти тримаєш телефон", "SELFIE"))
        assertEquals("PORTRAIT", PhotoCapture.effectiveType(PhotoCapture.PHOTO_OF_CHARACTER, "SELFIE"))
        assertEquals("SELFIE", CharacterImagePromptCompiler.typeFor("скинь селфі"))
        assertEquals("PORTRAIT", CharacterImagePromptCompiler.typeFor("скинь фото"))
        val identity = VisualIdentity(face = "freckles")
        val scene = VisualScene(heldObjects = "phone")
        val selfie = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), PhotoRequest("SELFIE", "", "", null, null, true), emptyList(), "").first
        val held = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), PhotoRequest("PORTRAIT", "", "", null, null, true, PhotoCapture.CHARACTER_HOLDING_PHONE), emptyList(), "").first
        assertTrue(selfie.contains("front camera") && selfie.contains("arm's-length"))
        assertTrue(held.contains("separate camera") && held.contains("not a selfie"))
    }

    @Test
    fun environmentCaptureDoesNotCompileCharacterAnatomyOrGaze() {
        val capture = PhotoCapture.resolve("Згенеруй фото міста", "ENVIRONMENT")
        assertEquals(PhotoCapture.ENVIRONMENT, capture)
        assertEquals("ENVIRONMENT", PhotoCapture.effectiveType(capture, "ENVIRONMENT"))
        val prompt = CharacterImagePromptCompiler.compile(
            VisualIdentity(face = "freckles", visualCanon = "distinct facial proportions"),
            VisualScene(location = "city centre", posture = "sitting", emotional = "smiling"),
            StateSnapshot(), PhotoRequest("ENVIRONMENT", "", "city skyline", null, null, true, capture),
            emptyList(), "", name = "Ann",
        ).first
        assertTrue(prompt.contains("Capture: ENVIRONMENT"))
        assertFalse(prompt.contains("Capture: PHOTO_OF_CHARACTER"))
        assertFalse(prompt.contains("facial proportions") || prompt.contains("Gaze:") || prompt.contains("Pose:") || prompt.contains("Posture:"))
    }

    @Test
    fun currentFieldCorrectionsSupersedeSoftSceneFactsAcrossTurns() {
        val first = VisualScene(location = "bedroom", clothing = "wool sweater", heldObjects = "phone", action = "sitting in bed")
        val second = TurnConstraints.from("Ні, на кухні, у синій сорочці замість светра").scene(first)
        assertTrue(second.location.contains("kitchen"))
        assertTrue(second.clothing.contains("shirt"))
        assertFalse(second.clothing.contains("sweater"))
        assertTrue(second.action.isBlank())
        val third = TurnConstraints.from("без телефону").scene(second)
        assertTrue(third.heldObjects.isBlank())
        assertTrue(third.clothing.contains("shirt"))
    }

    @Test
    fun stateChangesGraduallyAndDecaysTowardBaseline() {
        val irritated = StateSnapshot(mood = "annoyed", irritation = 0.9, energy = 0.5)
        val afterKindWord = irritated.nudge(StateDelta(mood = "softer", irritation = -0.9))
        assertEquals("one message moves at most one step", 0.65, afterKindWord.irritation, 1e-9)
        val later = irritated.decay(6 * hour, baselineEnergy = 0.7, baselineMood = "calm")
        assertEquals(0.5, later.irritation, 0.01) // half-life 6h toward 0.1
        assertEquals("annoyed", later.mood)
        assertEquals("calm", irritated.decay(13 * hour, 0.7, "calm").mood)
        // CTX-15: the mood's word goes with its strength's half-life; what happened is remembered elsewhere.
        val nextMorning = irritated.decay(7 * hour, 0.7, "calm")
        assertEquals("calm", nextMorning.mood)
        assertFalse(nextMorning.describe(0.7, "calm").contains("annoyed"))
        assertSame("30 seconds changes nothing", irritated, irritated.decay(30_000, 0.7, "calm"))
        // PSY-06 (audit 9.5.0): a line every five hours does not keep a quarrel's word alive: it is as old as the reading that set it.
        val quarrelAt = 1_000_000_000L
        var hurt = StateSnapshot(mood = "hurt", irritation = 0.6, extractAt = quarrelAt)
        for (step in 1..3) hurt = hurt.decay(5 * hour, 0.7, "calm", now = quarrelAt + step * 5 * hour)
        assertEquals("calm", hurt.mood)
        assertEquals("hurt", StateSnapshot(mood = "hurt", extractAt = quarrelAt).decay(5 * hour, 0.7, "calm", now = quarrelAt + 5 * hour).mood)
    }

    @Test
    fun tiredStateIsExpressedInContext() {
        val tired = StateSnapshot(mood = "tired", energy = 0.1)
        assertTrue(tired.describe().contains("energy: very low"))
        assertTrue(StateSnapshot(energy = 0.9).describe().contains("energy: very high"))
        assertTrue(CharacterImagePromptCompiler.bodyLanguage(tired).contains("tired"))
    }

    @Test
    fun relationshipIsInternalAndGradual() {
        val r = Relationship(trust = 0.4).nudge(JSONObject().put("trust", 0.8))
        assertEquals(0.5, r.trust, 1e-9)
        assertFalse(r.describe().contains("0."))
    }

    @Test
    fun gapIsFactualAndSilentForShortPauses() {
        assertNull(describeGap(30_000))
        assertEquals("about 3 hours", describeGap(3 * hour))
        assertEquals("about 2 days", describeGap(50 * hour))
    }

    @Test
    fun memoryRankingPrefersRelevantImportantPinned() {
        val now = System.currentTimeMillis()
        val list =
            listOf(
                MemoryRecord(id = "1", ownerType = "CHARACTER", ownerId = "a", content = "User's favorite drink is coffee", importance = 3, updated = now),
                MemoryRecord(id = "2", ownerType = "CHARACTER", ownerId = "a", content = "User went hiking last spring", importance = 2, updated = now),
                MemoryRecord(id = "3", ownerType = "CHARACTER", ownerId = "a", content = "User's name is Mark", importance = 5, pinned = true, updated = now - 400L * 24 * hour),
                MemoryRecord(id = "4", ownerType = "CHARACTER", ownerId = "a", content = "Disabled coffee note", status = "DISABLED"),
            )
        val ranked = MemoryRanker.rank(list, "what drink do I like? coffee or tea", now, limit = 2)
        assertEquals(listOf("3", "1"), ranked.map { it.id }.sorted().reversed())
        assertTrue(ranked.none { it.id == "4" })
    }

    @Test
    fun extractionRejectsDuplicatesTrivialAndTemporary() {
        val raw =
            """Here: {"memories":[
              {"content":"User's favorite drink is coffee","type":"PREFERENCE","certainty":"CONFIRMED","importance":4},
              {"content":"User favorite drink coffee","type":"PREFERENCE","certainty":"CONFIRMED","importance":4},
              {"content":"ok","importance":5},
              {"content":"User seems annoyed today","type":"OTHER","certainty":"TEMPORARY","importance":3},
              {"content":"User might be a designer","type":"OTHER","certainty":"INFERENCE","importance":3},
              {"content":"Talked about weather briefly","importance":1}],
              "open_loops":[{"summary":"Promised to recommend a book","type":"PROMISE"}],"state":{"energy":0.1}}"""
        val parsed = ExtractionParser.parse(raw)
        val accepted = ExtractionParser.accept(parsed.memories, existing = listOf("Lives in London"))
        assertEquals(listOf("User's favorite drink is coffee", "User might be a designer"), accepted.map { it.content })
        assertEquals("INFERENCE", accepted[1].certainty)
        assertEquals("PROMISE", parsed.openLoops.single().second)
        assertTrue(ExtractionParser.accept(parsed.memories, listOf("user's favorite drink is coffee!")).none { it.content.contains("coffee") })
    }

    @Test
    fun customInstructionsAreVerbatimAndOrdered() {
        val c =
            Character(
                name = "Character 2",
                instructionMode = "advanced",
                instructionSections = JSONObject().put("DISLIKES", "Rain.").put("CORE_IDENTITY", "Architect from Lviv.").put("BEHAVIOR", "Do not end every answer with a question.").toString(),
            )
        val compiled = CharacterInstructions.compile(c)
        assertEquals(listOf("Core identity", "Behavior", "Dislikes"), compiled.map { it.first })
        assertEquals("Do not end every answer with a question.", compiled[1].second)
    }

    @Test
    fun qualityChecksFlagDriftWithoutRewriting() {
        val c =
            Character(
                name = "Оксана",
                instructions = "Do not end every answer with a question.",
                profile = CharacterProfile(dislikes = "rain, crowds").toJson().toString(),
            )
        assertTrue("ends_with_question" in QualityChecker.check(c, "Nice weather. Want to walk?", emptyList()))
        assertTrue(QualityChecker.check(c, "Мене звати Марина, привіт.", emptyList()).any { it.startsWith("name_drift") })
        assertTrue("assistant_phrasing" in QualityChecker.check(c, "Certainly! Here is", emptyList()))
        assertTrue(QualityChecker.check(c, "I love the rain so much", emptyList()).any { it.startsWith("contradicts_dislike") })
        assertTrue("repeated_opening" in QualityChecker.check(c, "Oh, you again! Good day", listOf("Oh, you again! Nice to see")))
        assertTrue(QualityChecker.check(c, "Fine. See you tomorrow.", emptyList()).isEmpty())
        assertTrue(QualityChecker.check(c.copy(quality = "{\"enabled\":false}"), "Certainly! Want to walk?", emptyList()).isEmpty())
    }

    private fun photo(type: String, scene: String, minutesAgo: Long, camera: String = "", gaze: String = "") =
        CharacterPhoto(imageId = dev.flak.ai.data.uid(), characterId = "a", photoType = type, scene = scene, camera = camera, gaze = gaze, created = System.currentTimeMillis() - minutesAgo * 60_000)

    @Test
    fun photoAutonomyOffNeverInitiatesButHonoursExplicitRequests() {
        val off = Character(name = "A", photoAutonomy = "OFF")
        val req = PhotoRequest("SELFIE", "show outfit", "sitting on the sofa", null, null, false)
        assertTrue(PhotoDecisionEngine.decide(off, req, "як минув день?", emptyList(), 0) is PhotoDecision.NoPhoto)
        val explicit = PhotoDecisionEngine.decide(off, req, "зроби селфі, будь ласка", emptyList(), 0, userAction = true)
        assertEquals("user", (explicit as PhotoDecision.Generate).initiatedBy)
        assertTrue(PhotoDecisionEngine.decide(off, req, "Це фото виглядає як RAW", emptyList(), 0) is PhotoDecision.NoPhoto)
    }

    @Test
    fun naturalAutonomyNeedsReasonCooldownAndNewVisualInfo() {
        val natural = Character(name = "A", photoAutonomy = "NATURAL")
        val req = PhotoRequest("OUTFIT", "show the new jacket", "trying on a green jacket", null, null, false)
        // IMG-10 (user 2026-10-14): initiative offers a photo, execution needs agreement.
        val offer = PhotoDecisionEngine.decide(natural, req, "cool", emptyList(), 0)
        assertTrue(offer is PhotoDecision.NoPhoto && offer.offerable)
        assertTrue(PhotoDecisionEngine.decide(natural, req, "Скинь", emptyList(), 0, userAction = true) is PhotoDecision.Generate)
        assertTrue(PhotoDecisionEngine.decide(natural, req, "cool", listOf(photo("OUTFIT", "different", 5)), 1) is PhotoDecision.NoPhoto)
        assertTrue(PhotoDecisionEngine.decide(natural, req, "cool", listOf(photo("OUTFIT", "trying on a green jacket", 90)), 1) is PhotoDecision.NoPhoto)
        assertTrue(PhotoDecisionEngine.decide(natural, req.copy(purpose = ""), "cool", emptyList(), 0) is PhotoDecision.NoPhoto)
        assertTrue(PhotoDecisionEngine.decide(natural, req, "cool", emptyList(), 5) is PhotoDecision.NoPhoto)
    }

    @Test
    fun sceneContinuityKeepsOutfitUntilACauseOrLongGap() {
        val identity = VisualIdentity(defaultAppearance = "grey hoodie", hair = "long dark hair")
        val now = System.currentTimeMillis()
        val first = VisualScene().next("red shirt", "living room", "reading", now, identity)
        val second = first.next(null, null, "making tea", now + 2 * 60_000, identity)
        assertEquals("red shirt", second.clothing)
        assertEquals("living room", second.location)
        val changed = second.next("black dress", null, null, now + 5 * 60_000, identity)
        assertEquals("black dress", changed.clothing)
        val nextDay = changed.next(null, null, null, now + 20 * hour, identity)
        assertEquals("", nextDay.clothing)
    }

    @Test
    fun promptCompilerIsActionFirstVariesCameraAndNeverUsesChatPrompt() {
        val identity = VisualIdentity(face = "oval face, freckles", hair = "long dark hair")
        val scene = VisualScene(clothing = "red shirt", location = "kitchen")
        val req = PhotoRequest("SELFIE", "show the moment", "making coffee at the counter", null, null, true)
        val recent = listOf(photo("SELFIE", "x", 10, CharacterImagePromptCompiler.camera("SELFIE", emptyList()), "looking into the camera naturally"))
        val (prompt, chosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, recent, "")
        assertTrue(prompt.indexOf("Action:") < prompt.indexOf("Pose") && prompt.indexOf("Pose") < prompt.indexOf("Camera:"))
        assertTrue(prompt.contains("red shirt") && prompt.contains("freckles"))
        assertTrue(prompt.contains("natural skin texture", ignoreCase = true))
        assertNotEquals(recent.first().camera, chosen["camera"])
        val candid = CharacterImagePromptCompiler.gaze("CANDID", StateSnapshot(), emptyList())
        assertTrue(candid.startsWith("not looking"))
        val many = List(3) { photo("PORTRAIT", "x", 1L + it, gaze = "looking into the camera naturally") }
        assertFalse(CharacterImagePromptCompiler.gaze("PORTRAIT", StateSnapshot(), many).startsWith("looking into"))
    }

    @Test
    fun newCharactersDefaultToNaturalPhotoModeOn() {
        assertTrue(Character(name = "A").naturalPhoto)
    }

    /**
     * DEVICE FAIL: "Покажи мені де ти зараз" (an ordinary, unstyled request) produced a posed-looking
     * selfie — direct gaze, "chest height, slight low angle" framing, a wall of realism buzzwords —
     * none of which the user asked for. Root cause: [CharacterImagePromptCompiler.gaze]'s default
     * branch always returned "looking into the camera naturally" and [CharacterImagePromptCompiler
     * .camera]'s SELFIE list always included a deliberately composed low-angle option, regardless of
     * whether anything called for it. Natural Photo Mode (natural = true) changes only these
     * unrequested defaults — the established scene (clothing/location/action) still drives the photo.
     */
    @Test
    fun naturalPhotoModeAvoidsForcedDirectGazeAndPosedFramingByDefault() {
        val identity = VisualIdentity(face = "oval face, freckles", hair = "long dark hair")
        val scene = VisualScene(clothing = "pajamas", location = "bedroom", action = "lying in bed, just woke up")
        val req = PhotoRequest("SELFIE", "show where they are", "", null, null, true)
        val (prompt, chosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", natural = true)
        assertNotEquals("looking into the camera naturally", chosen["gaze"])
        assertFalse("no unrequested composed low-angle framing", prompt.contains("slight low angle"))
        assertFalse("no wall of realism buzzwords", prompt.contains("no artificial bokeh"))
        assertTrue("a real moment, living skin",
            prompt.contains("unposed candid everyday snapshot") &&
                prompt.contains("authentic unretouched skin for her age") &&
                prompt.contains("her own freckles") &&
                prompt.contains("real fine pores"))
        // The scene the chat already established still drives the photo — natural mode changes
        // camera/gaze/style defaults only, never the content of the shot.
        assertTrue(prompt.contains("lying in bed"))
        assertTrue(prompt.contains("bedroom"))
        assertTrue(prompt.contains("pajamas"))
    }

    @Test
    fun naturalPhotoOffKeepsThePreviousDefaultBehaviorUnchanged() {
        val identity = VisualIdentity()
        val scene = VisualScene(action = "making coffee")
        val req = PhotoRequest("SELFIE", "", "", null, null, true)
        val (prompt, chosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", natural = false)
        assertEquals("looking into the camera naturally", chosen["gaze"])
        assertTrue(prompt.contains("a clear, natural photograph with realistic lighting, natural skin texture and believable proportions."))
    }

    @Test
    fun naturalPhotoModeKeepsContinuationOfThePreviousShotAndTheEstablishedScene() {
        val identity = VisualIdentity()
        val scene = VisualScene(location = "kitchen", clothing = "green sweater", action = "making coffee")
        val req = PhotoRequest("SELFIE", "", "", null, null, true)
        val (prompt, _) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", continuingShot = true, natural = true)
        assertTrue(prompt.contains("Same moment and place as the previous photo"))
        assertTrue(prompt.contains("kitchen"))
        assertTrue(prompt.contains("green sweater"))
    }

    /**
     * dev.22 P1 DEVICE FAIL: "Перероби" right after a bare "Покажи своє фото" showed a related-
     * looking image, but the Prompt Inspector still showed generic "Action: going about their day".
     * Root cause: when NEITHER this request nor the stored scene says what is happening (both blank
     * — a bare first photo with no scene of its own, immediately followed by a bare rework with
     * nothing new to add either), the compiler used to fall back to a hardcoded, fabricated "going
     * about their day" EVEN while continuing from a real previous photo — directly contradicting its
     * own very next-door continuity line ("same moment and place... keep everything unless stated
     * otherwise") with an invented, unrelated claim. Continuing from a real reference must let that
     * continuity (and the actual reference image bytes sent alongside it) speak for itself instead.
     */
    @Test
    fun continuingAPhotoWithNothingNewNeverFabricatesAGenericActionClaim() {
        val identity = VisualIdentity()
        val scene = VisualScene() // nothing recorded yet — the bare first photo had no scene of its own
        val req = PhotoRequest("SELFIE", "", "", null, null, true) // "Перероби": no new scene stated either
        val (prompt, _) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", continuingShot = true, natural = true)
        assertFalse("must not fabricate an unrelated specific claim when continuing with nothing new", prompt.contains("going about their day"))
        assertFalse("no dangling empty Action: line either", prompt.contains("Action: ."))
        assertTrue("the continuity line alone must carry it", prompt.contains("Same moment and place as the previous photo"))
    }

    @Test
    fun explicitCameraAndStyleRequestsWinOverNaturalPhotoDefaults() {
        val identity = VisualIdentity()
        val scene = VisualScene(location = "kitchen", action = "making coffee")
        val req = PhotoRequest("SELFIE", "", "", null, null, true)
        val lock = dev.flak.ai.domain.visual.AttributeLock(framing = "close-up portrait, direct gaze")
        val (prompt, chosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", lock = lock, styleOverride = "CINEMATIC", natural = true)
        assertTrue(chosen.getValue("camera").contains("close-up portrait, direct gaze"))
        assertTrue(prompt.contains("cinematic photograph"))
    }

    @Test
    fun naturalPhotoModeNeverWeakensIdentityWording() {
        val identity = VisualIdentity()
        val scene = VisualScene()
        val req = PhotoRequest("SELFIE", "", "", null, null, true)
        val (prompt, _) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", hasReferences = true, natural = true)
        assertTrue(prompt.contains("her face exactly as in the face reference images"))
        assertTrue(prompt.contains("Do not replace them with a different or generic person"))
    }

    /** The compiler is a stateless object — a character with the setting OFF right before/after one with it ON must not affect that other character's result. */
    @Test
    fun naturalPhotoSettingNeverLeaksBetweenCharacters() {
        val identity = VisualIdentity()
        val scene = VisualScene()
        val req = PhotoRequest("SELFIE", "", "", null, null, true)
        val (_, naturalChosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", natural = true)
        val (_, defaultChosen) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", natural = false)
        assertNotEquals(naturalChosen["gaze"], defaultChosen["gaze"])
        val (_, naturalAgain) = CharacterImagePromptCompiler.compile(identity, scene, StateSnapshot(), req, emptyList(), "", natural = true)
        assertEquals(naturalChosen["gaze"], naturalAgain["gaze"])
    }

    /** PHO-15 (audit 9.5.0): a face reference whose file is gone is left out while another face is there; with none, as before. */
    @Test
    fun aMissingReferenceFileDoesNotBlockHerOtherFaces() {
        val refs = listOf("PRIMARY", "FACE").mapIndexed { i, r -> CharacterReference(id = "r$i", characterId = "a", path = "/p$i", role = r, sortOrder = i, created = i.toLong()) }
        val (kept, skipped) = ReferenceSelection.forChatWithFiles(refs, dev.flak.ai.data.ChatConfig(), exists = { it.id != "r0" })
        assertEquals("r1", kept.identity.primaryFace?.id)
        assertEquals(1, skipped)
        val (none, noneSkipped) = ReferenceSelection.forChatWithFiles(refs, dev.flak.ai.data.ChatConfig(), exists = { false })
        assertEquals("r0", none.identity.primaryFace?.id)
        assertEquals(0, noneSkipped)
    }

    @Test
    fun referencesAreChosenByRoleAndLimited() {
        val refs =
            listOf("PRIMARY", "FACE", "BODY", "HAIR", "OUTFIT", "STYLE").mapIndexed { i, r ->
                CharacterReference(id = "r$i", characterId = "a", path = "/p$i", role = r, sortOrder = i, created = i.toLong())
            }
        val selection = ReferenceSelection(refs, explicit = false, identity = IdentitySet.of(refs))
        val selfie = CharacterImagePromptCompiler.pickReferences("SELFIE", selection)
        assertEquals(refs.size, selfie.size)
        assertEquals("r0", selfie.first().id) // PRIMARY — the canonical face — always leads
        assertTrue(selfie.any { it.role == "BODY" })
        assertTrue(CharacterImagePromptCompiler.pickReferences("FULL_BODY", selection).any { it.role == "BODY" })
    }

    @Test
    fun qualityProfileMapsOnlyToDeclaredParameters() {
        val info = ModelInfo.parse("""{"id":"m","_api":"images","supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","16:9"]},"quality":{"type":"enum","values":["low","medium","high"]}}}""")
        val p = CharacterImagePromptCompiler.parameters("HIGH", "SELFIE", info)
        assertEquals("3:4", p.getString("aspect_ratio"))
        assertEquals("high", p.getString("quality"))
        assertFalse(p.has("resolution"))
        assertEquals(0, CharacterImagePromptCompiler.parameters("HIGH", "SELFIE", ModelInfo.parse("""{"id":"x"}""")).length())
    }

    @Test
    fun tokenBudgetKeepsInstructionsAndRecentHistoryFirst() {
        val instructions = ContextPart(PartKind.CHARACTER_INSTRUCTIONS, "rules ".repeat(50), 0, required = true)
        val canon = ContextPart(PartKind.CHARACTER_CANON, "canon ".repeat(50), 1, required = true)
        val knowledge = ContextPart(PartKind.KNOWLEDGE, "doc ".repeat(3000), 5)
        val memory = ContextPart(PartKind.MEMORY, "mem ".repeat(40), 4)
        val history = (1..60).map { Turn(if (it % 2 == 0) "assistant" else "user", "message $it ".repeat(30)) }
        val result = TokenBudget.fit(listOf(knowledge, memory, canon, instructions), history, Turn("user", "now"), budget = 2500)
        assertTrue(result.parts.any { it.kind == PartKind.CHARACTER_INSTRUCTIONS })
        assertTrue(result.parts.any { it.kind == PartKind.CHARACTER_CANON })
        assertTrue(result.parts.any { it.kind == PartKind.MEMORY })
        assertFalse(result.parts.any { it.kind == PartKind.KNOWLEDGE })
        assertEquals(history.last(), result.history.last())
        assertTrue(result.history.size >= 4)
        assertTrue(result.droppedHistory > 0)
        assertTrue(result.tokens <= 2500)
        assertEquals(PartKind.CHARACTER_INSTRUCTIONS, result.parts.first().kind)
    }

    // Instruction-stability P0: the profile tab (identity/behavior rules/boundaries/etc.) is as
    // canonical as custom instructions and canon — a long chat must never silently drop it just
    // because the budget got tight. Before this fix it was priority 2 and NOT required, so it could
    // be truncated or dropped exactly like a droppable memory or knowledge chunk.
    @Test
    fun characterProfileSurvivesTokenPressureLikeInstructionsAndCanon() {
        val instructions = ContextPart(PartKind.CHARACTER_INSTRUCTIONS, "rules ".repeat(50), 0, required = true)
        val canon = ContextPart(PartKind.CHARACTER_CANON, "canon ".repeat(50), 1, required = true)
        val profile = ContextPart(PartKind.CHARACTER_PROFILE, "Boundaries: won't discuss her ex. ".repeat(80), 2, required = true, count = 3)
        val knowledge = ContextPart(PartKind.KNOWLEDGE, "doc ".repeat(3000), 5)
        val history = (1..60).map { Turn(if (it % 2 == 0) "assistant" else "user", "message $it ".repeat(30)) }
        val result = TokenBudget.fit(listOf(knowledge, canon, instructions, profile), history, Turn("user", "now"), budget = 2500)
        assertTrue("profile must never be silently dropped by the budget", result.parts.any { it.kind == PartKind.CHARACTER_PROFILE })
        assertFalse(result.droppedParts.any { it.kind == PartKind.CHARACTER_PROFILE })
        assertTrue(result.parts.any { it.kind == PartKind.CHARACTER_INSTRUCTIONS })
        assertTrue(result.parts.any { it.kind == PartKind.CHARACTER_CANON })
    }

    @Test
    fun resolvedUserActionRatherThanPhotoWordsControlsManualPhotoPath() {
        val off = Character(name = "Character 2", photoAutonomy = "OFF")
        val request = PhotoRequest("SELFIE", "show a moment", "at home", null, null, false)
        assertTrue(PhotoDecisionEngine.decide(off, request, "Це фото виглядає як RAW", emptyList(), 0) is PhotoDecision.NoPhoto)
        assertEquals("user", (PhotoDecisionEngine.decide(off, request, "Зроби кадр з іншого боку", emptyList(), 0,
            userAction = true) as PhotoDecision.Generate).initiatedBy)
    }
}
