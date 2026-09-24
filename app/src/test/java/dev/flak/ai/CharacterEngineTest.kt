package dev.flak.ai

import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.ContextPart
import dev.flak.ai.domain.context.PartKind
import dev.flak.ai.domain.context.TokenBudget
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CharacterEngineTest {
    private val hour = 3_600_000L

    @Test
    fun stateChangesGraduallyAndDecaysTowardBaseline() {
        val irritated = StateSnapshot(mood = "annoyed", irritation = 0.9, energy = 0.5)
        val afterKindWord = irritated.nudge(StateDelta(mood = "softer", irritation = -0.9))
        assertEquals("one message moves at most one step", 0.65, afterKindWord.irritation, 1e-9)
        val later = irritated.decay(6 * hour, baselineEnergy = 0.7, baselineMood = "calm")
        assertEquals(0.5, later.irritation, 0.01) // half-life 6h toward 0.1
        assertEquals("annoyed", later.mood)
        assertEquals("calm", irritated.decay(13 * hour, 0.7, "calm").mood)
        assertSame("30 seconds changes nothing", irritated, irritated.decay(30_000, 0.7, "calm"))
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
        val accepted = ExtractionParser.accept(parsed.memories, existing = listOf("Lives in Kyiv"))
        assertEquals(listOf("User's favorite drink is coffee", "User might be a designer"), accepted.map { it.content })
        assertEquals("INFERENCE", accepted[1].certainty)
        assertEquals("PROMISE", parsed.openLoops.single().second)
        assertTrue(ExtractionParser.accept(parsed.memories, listOf("user's favorite drink is coffee!")).none { it.content.contains("coffee") })
    }

    @Test
    fun customInstructionsAreVerbatimAndOrdered() {
        val c =
            Character(
                name = "Yulia",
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
                name = "Yulia",
                instructions = "Do not end every answer with a question.",
                profile = CharacterProfile(dislikes = "rain, crowds").toJson().toString(),
            )
        assertTrue("ends_with_question" in QualityChecker.check(c, "Nice weather. Want to walk?", emptyList()))
        assertTrue(QualityChecker.check(c, "Мене звати Олена, привіт.", emptyList()).any { it.startsWith("name_drift") })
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
        val explicit = PhotoDecisionEngine.decide(off, req, "зроби селфі, будь ласка", emptyList(), 0)
        assertEquals("user", (explicit as PhotoDecision.Generate).initiatedBy)
    }

    @Test
    fun naturalAutonomyNeedsReasonCooldownAndNewVisualInfo() {
        val natural = Character(name = "A", photoAutonomy = "NATURAL")
        val req = PhotoRequest("OUTFIT", "show the new jacket", "trying on a green jacket", null, null, false)
        assertTrue(PhotoDecisionEngine.decide(natural, req, "cool", emptyList(), 0) is PhotoDecision.Generate)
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
        assertEquals("grey hoodie", nextDay.clothing)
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
        assertTrue(prompt.contains("no beauty filter", ignoreCase = true))
        assertNotEquals(recent.first().camera, chosen["camera"])
        val candid = CharacterImagePromptCompiler.gaze("CANDID", StateSnapshot(), emptyList())
        assertTrue(candid.startsWith("not looking"))
        val many = List(3) { photo("PORTRAIT", "x", 1L + it, gaze = "looking into the camera naturally") }
        assertFalse(CharacterImagePromptCompiler.gaze("PORTRAIT", StateSnapshot(), many).startsWith("looking into"))
    }

    @Test
    fun referencesAreChosenByRoleAndLimited() {
        val refs =
            listOf("PRIMARY", "FACE", "BODY", "HAIR", "OUTFIT", "STYLE").mapIndexed { i, r ->
                CharacterReference(id = "r$i", characterId = "a", path = "/p$i", role = r, sortOrder = i, created = i.toLong())
            }
        val selection = ReferenceSelection(refs, explicit = false, identity = IdentitySet.of(refs))
        val selfie = CharacterImagePromptCompiler.pickReferences("SELFIE", selection)
        assertTrue(selfie.size in 2..4)
        assertEquals("r0", selfie.first().id) // PRIMARY — the canonical face — always leads
        assertTrue(selfie.none { it.role == "BODY" })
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
    fun explicitPhotoRequestDetectionIsMultilingual() {
        listOf("скинь фото", "зроби селфі", "send me a selfie", "show me what you're wearing", "Покажи себе").forEach { assertTrue(it, PhotoDecisionEngine.isExplicitRequest(it)) }
        listOf("як справи", "what's up", "розкажи про себе").forEach { assertFalse(it, PhotoDecisionEngine.isExplicitRequest(it)) }
    }
}
