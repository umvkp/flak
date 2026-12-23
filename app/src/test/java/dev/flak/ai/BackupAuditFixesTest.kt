package dev.flak.ai

import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.Message
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.VisualSnapshot
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.HISTORY_GAP_MS
import dev.flak.ai.domain.character.IdentitySet
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.StateDelta
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.historyTimeNote
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.context.dayPartForChat
import dev.flak.ai.domain.context.localTimeLine
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.domain.photo.PhotoPromptAssembler
import dev.flak.ai.domain.photo.PhotoShotSpec
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MediaItem
import dev.flak.ai.domain.visual.MediaLedger
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.OutfitContinuity
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.ReferenceModes
import dev.flak.ai.domain.visual.ReferenceRole
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.dayPartLightGuidance
import dev.flak.ai.domain.visual.recentPhotoShots
import dev.flak.ai.ui.chat.parseMermaidFlowchart
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAuditFixesTest {
    @Test fun moodUnchangedIsIgnoredOnParseAndDescribe() {
        for (ignored in listOf("unchanged", "UNCHANGED", "none", "null", "n/a", "same", "clear", "reset")) {
            val delta = StateDelta.parse(JSONObject().put("mood", ignored))
            assertNull("Expected null mood delta for $ignored", delta.mood)

            val snap = StateSnapshot.parse(JSONObject().put("mood", ignored).toString())
            assertEquals("", snap.mood)
            assertFalse(snap.describe(baselineMood = "cheerful").contains("mood:"))
            assertFalse(StateSnapshot(mood = ignored).describe().contains("mood:"))
        }
        assertEquals("calm", StateSnapshot.parse("{}").mood)
        assertEquals("playful", StateDelta.parse(JSONObject().put("mood", "playful")).mood)
        assertTrue(StateSnapshot(mood = "playful").describe().contains("mood: playful"))
    }

    @Test fun identitySetPrefersRealFaceOverGeneratedDefault() {
        val generatedDefault = CharacterReference(
            id = "gen-1",
            characterId = "char-1",
            path = "/tmp/gen.png",
            role = "PRIMARY",
            tags = ReferenceTag.json(listOf(ReferenceTag.FACE)),
            inDefaultSet = true,
            sortOrder = 0,
        )
        val realNonDefault = CharacterReference(
            id = "real-1",
            characterId = "char-1",
            path = "/tmp/real.jpg",
            role = "OTHER",
            tags = ReferenceTag.json(listOf(ReferenceTag.FACE)),
            inDefaultSet = false,
            sortOrder = 1,
        )
        val identity = IdentitySet.of(
            listOf(generatedDefault, realNonDefault),
            generated = { it.id == "gen-1" },
        )
        assertEquals("real-1", identity.primaryFace?.id)
    }

    @Test fun mermaidBlankNodeLabelDoesNotThrow() {
        val parsed = parseMermaidFlowchart("flowchart TD\nA[\" \"] --> B[x]")
        assertNotNull(parsed)
        assertEquals(2, parsed!!.layers.flatten().size)
    }

    @Test fun createFileToolSpecExplicitlyRequiresUserRequest() {
        val spec = FileTools.specs.first { it.name == FileTools.CREATE }
        assertTrue(spec.description.contains("Use ONLY when the user explicitly asks"))
        assertTrue(spec.description.contains("NEVER call proactively"))
    }

    /** PHO-10 (audit 9.5.0): «nude» as a colour stays a colour; her dress is not undress, and a brick wall is not her skin. */
    @Test fun nudeAsAColourIsNoUndress() {
        val dressed = PoseWords.inCameraWords(JSONObject()
            .put("clothing", "a black knee-length dress, nude tights and black heels")
            .put("location", "a cafe with an exposed brick wall"))
        assertEquals("a black knee-length dress, nude tights and black heels", dressed.getString("clothing"))
        assertEquals("a cafe with an exposed brick wall", dressed.getString("location"))
        assertFalse(dev.flak.ai.domain.character.BodyFrame.undressed("a black dress, nude tights, nude lipstick"))
        assertFalse(dev.flak.ai.domain.character.isPrivateIntimateClothing("a nude-coloured slip dress"))
        // The word of undress is still undress.
        assertEquals("undressed under the blanket", PoseWords.inCameraWords(JSONObject().put("clothing", "nude under the blanket")).getString("clothing"))
        assertTrue(dev.flak.ai.domain.character.BodyFrame.undressed("nude in the bath"))
    }

    @Test fun poseWordsInCameraWordsRewritesTriggersAndKeepsVisibleScene() {
        val raw = JSONObject()
            .put("clothing", "naked under the running shower, towel removed")
            .put("composition", "shot from behind, exposed buttocks presenting for him")
            .put("posture", "standing in the shower, posing for the camera")
        val rewritten = PoseWords.inCameraWords(raw)
        assertEquals("undressed under the running shower, towel removed", rewritten.getString("clothing"))
        assertEquals("shot from behind, visible buttocks", rewritten.getString("composition"))
        assertEquals("standing in the shower", rewritten.getString("posture"))

        val preserved = PoseWords.inCameraWords(
            JSONObject()
                .put("clothing", "none, towel removed")
                .put("composition", "her bare back and the curve of her bottom visible")
                .put("posture", "no top"),
        )
        assertEquals("none, towel removed", preserved.getString("clothing"))
        assertEquals("her bare back and the curve of her bottom visible", preserved.getString("composition"))
        assertEquals("no top", preserved.getString("posture"))
    }

    @Test fun outfitContinuityGapEndedDetectsPauseBoundary() {
        val t0 = 1_000_000_000L
        assertFalse(OutfitContinuity.gapEnded(t0, listOf(t0 + 60_000L), t0 + 120_000L))
        assertTrue(OutfitContinuity.gapEnded(t0, listOf(t0 + HISTORY_GAP_MS + 1L), t0 + HISTORY_GAP_MS + 10_000L))
        assertTrue(OutfitContinuity.gapEnded(t0, emptyList(), t0 + HISTORY_GAP_MS))
    }

    @Test fun recentPhotoShotsExtractsDistinctSummaries() {
        val snapshots = listOf(
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m1",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "PORTRAIT")
                    .put("location", "grey fabric sofa in living room")
                    .put("clothing", "cream knit sweater")
                    .toString(),
                prompt = "Framing: chest-up selfie.\nExpression: soft smile.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m2",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "FULL_BODY")
                    .put("location", "bright kitchen counter")
                    .put("clothing", "oversized grey hoodie and leggings")
                    .toString(),
                prompt = "Composition: full-length candid shot from doorway.",
            ),
            VisualSnapshot(
                conversationId = "c1",
                messageId = "m3",
                intent = "CHARACTER_PHOTO",
                context = JSONObject()
                    .put("photoType", "FULL_BODY")
                    .put("location", "bright kitchen counter")
                    .put("clothing", "oversized grey hoodie and leggings")
                    .toString(),
                prompt = "Composition: full-length candid shot from doorway.",
            ),
        )
        val shots = recentPhotoShots(snapshots, limit = 4)
        assertEquals(2, shots.size)
        assertTrue(shots[0].contains("PORTRAIT"))
        assertTrue(shots[0].contains("place: grey fabric sofa"))
        assertTrue(shots[0].contains("outfit: cream knit sweater"))
        assertTrue(shots[0].contains("framing: chest-up selfie"))
        assertTrue(shots[1].contains("FULL_BODY"))
        assertTrue(shots[1].contains("framing: full-length candid shot"))
    }

    @Test fun dayPartLightGuidanceFollowsSeasonAndAllowsExplicitTimeOverride() {
        val zone = ZoneId.of("Europe/Kyiv")
        val decNightMs = ZonedDateTime.of(2026, 12, 4, 20, 45, 0, 0, zone).toInstant().toEpochMilli()
        val decNightGuide = dayPartLightGuidance(decNightMs, zone)
        assertTrue(decNightGuide, decNightGuide.contains("night / after dark") && decNightGuide.contains("unless"))
        assertFalse(decNightGuide, decNightGuide.contains("NEVER"))

        val decAfternoonDarkMs = ZonedDateTime.of(2026, 12, 4, 16, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(dayPartLightGuidance(decAfternoonDarkMs, zone).contains("night / after dark"))

        val decNoonMs = ZonedDateTime.of(2026, 12, 4, 13, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(dayPartLightGuidance(decNoonMs, zone).contains("daytime"))

        val juneEveningMs = ZonedDateTime.of(2026, 6, 15, 20, 30, 0, 0, zone).toInstant().toEpochMilli()
        val juneEveningGuide = dayPartLightGuidance(juneEveningMs, zone)
        assertTrue(juneEveningGuide, juneEveningGuide.contains("evening"))
        assertFalse(juneEveningGuide, juneEveningGuide.contains("night / after dark"))

        val juneLateAfternoonMs = ZonedDateTime.of(2026, 6, 15, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(dayPartLightGuidance(juneLateAfternoonMs, zone).contains("daytime"))
    }

    /** IMG-175 (the owner, 2026-12-10): at night a window in her photo is the real view outside, never a black pane; daytime is unchanged. */
    @Test fun aNightWindowShowsTheWorldOutside() {
        val zone = ZoneId.of("Europe/Kyiv")
        val night = dayPartLightGuidance(ZonedDateTime.of(2026, 12, 10, 21, 0, 0, 0, zone).toInstant().toEpochMilli(), zone)
        assertTrue(night, night.contains("real view outside") && night.contains("never a flat black or empty window"))
        val preDawn = dayPartLightGuidance(ZonedDateTime.of(2026, 12, 10, 6, 30, 0, 0, zone).toInstant().toEpochMilli(), zone)
        assertTrue(preDawn, preDawn.contains("real view outside"))
        val noon = dayPartLightGuidance(ZonedDateTime.of(2026, 12, 10, 13, 0, 0, 0, zone).toInstant().toEpochMilli(), zone)
        assertFalse(noon, noon.contains("window in frame"))
    }

    @Test fun referenceModesIsolateTryOnOutfitAndPoseFromStudioOrDaylight() {
        assertEquals(listOf(ReferenceRole.OUTFIT), ReferenceModes.of("Вдягни цю", characterHasOwnReferences = true))
        assertEquals(listOf(ReferenceRole.OUTFIT), ReferenceModes.of("Оця дашуль. Я цю хочу", characterHasOwnReferences = true))
        assertEquals(listOf(ReferenceRole.OUTFIT), ReferenceModes.of("Отака як на фото тільки рожева в тебе", characterHasOwnReferences = true))

        assertEquals(
            listOf(ReferenceRole.POSE, ReferenceRole.FRAMING),
            ReferenceModes.of("хочу щоб поза була така як на фото", characterHasOwnReferences = true),
        )
        val hairstyleRoles = ReferenceModes.of("зачіска така як на фото", characterHasOwnReferences = true)
        assertNotEquals(listOf(ReferenceRole.OUTFIT), hairstyleRoles)
        assertTrue(ReferenceRole.POSE in hairstyleRoles && ReferenceRole.SCENE in hairstyleRoles)

        val charPoseCopy = ReferenceModes.of("Зайчик зроби таке ж фото", characterHasOwnReferences = true)
        assertTrue(charPoseCopy.containsAll(listOf(ReferenceRole.POSE, ReferenceRole.FRAMING, ReferenceRole.OUTFIT)))
        assertFalse(ReferenceRole.LIGHTING in charPoseCopy)
        assertFalse(ReferenceRole.SCENE in charPoseCopy)

        val genericFull = ReferenceModes.of("Зроби таке ж фото", characterHasOwnReferences = false)
        assertEquals(ReferenceRole.FULL, genericFull)
    }

    @Test fun seedreamCaptionIncludesTimeAndCleansNoise() {
        val spec = PhotoShotSpec(
            name = "Dasha",
            identity = VisualIdentity(body = "slim"),
            scene = VisualScene(
                location = "indoors at home in the bedroom",
                lighting = "warm bedside lamp light",
                time = "night, 21:00",
                clothing = "white short-sleeve t-shirt",
                action = "lying on the bed",
                posture = "resting comfortably with none",
                heldObjects = "none",
                physical = "natural skin texture with visible pores",
            ),
            request = PhotoRequest("PORTRAIT", "", "", null, null, true),
            currentRequest = "",
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            natural = true,
            compact = true,
            cast = PhotoCast(others = "", takenBy = "USER", person = "a 22-year-old woman"),
        )
        val prompt = PhotoPromptAssembler.render(spec)
        assertTrue(prompt, prompt.contains("night, 21:00"))
        assertFalse(prompt, prompt.contains("in indoors"))
        assertFalse(prompt, prompt.contains("with none"))
        assertFalse(prompt, prompt.contains("holding none"))
        assertFalse(prompt, prompt.contains("natural skin texture with visible pores"))
    }

    @Test fun seedreamToggleSeedSupportedOnRepeatShot() {
        val raw = JSONObject()
            .put("id", "bytedance-seed/seedream-5-5")
            .put("_api", "images")
            .put("input_modalities", JSONArray().put("text").put("image"))
            .put("supported_parameters", JSONObject().put("seed", JSONObject().put("type", "boolean")))
        val info = ModelInfo.parse(raw)
        val controls = CharacterImagePromptCompiler.identityControls(info, "dasha-id", hasFaceReferences = true, repeatShot = true)
        assertTrue("Expected numeric seed when ParamSpec.Toggle is supported", controls.has("seed") && controls.getLong("seed") >= 0L)
    }

    @Test fun coupleGuidanceIncludesActiveCareAndTextingVoiceGroundsGenderAndSpeaker() {
        val couple = Relationship.roleGuidance("beloved", person = true).orEmpty()
        assertTrue(couple.contains("active care (offering warmth, tea or comfort when they are cold, tired or stressed)"))
        assertTrue("Couple guidance <= 1100 chars (was ${couple.length})", couple.length <= 1100)

        val femaleVoice = CharacterTemplateText.textingVoice("Даша", hasExamples = true, gender = "female")
        assertTrue(femaleVoice.contains("consistent female first-person verb forms"))
        assertTrue(femaleVoice.contains("never mix up who said or did what"))

        val neutralVoice = CharacterTemplateText.textingVoice("Character 5", hasExamples = false, gender = "")
        assertFalse(
            neutralVoice,
            Regex("(?i)(love|romant|tender|moral|ethic|dignit|boundar|consent)").containsMatchIn(neutralVoice),
        )
        // PSY-14 (audit 9.5.0): a man is never «she».
        val maleVoice = CharacterTemplateText.textingVoice("Олег", hasExamples = false, gender = "male")
        assertFalse(maleVoice, Regex("(?i)(?<![a-z])(she|her)(?![a-z])").containsMatchIn(maleVoice))
        // PSY-11 (the owner, 2026-12-08): her own style or a story comes first — no «one or two short lines», no ban on actions.
        val ownStyle = CharacterTemplateText.textingVoice("Даша", hasExamples = false, gender = "female", ownStyle = true)
        assertFalse(ownStyle, ownStyle.contains("one or two short lines") || ownStyle.contains("no *actions*"))
        assertTrue(ownStyle.contains("never mix up who said or did what"))
        assertTrue(ownStyle, ownStyle.contains("parentheses"))
        val keepsActions = CharacterTemplateText.textingVoice("Даша", hasExamples = false, gender = "female", ownStyle = true, keepsActions = true)
        assertTrue(keepsActions, keepsActions.contains("narration and actions"))
    }

    @Test fun userLocationCorrectionUpdatesCharacterWorldAndIgnoresQuestions() {
        val base = CharacterWorld(characterLocation = "на сходах", updated = 1_000L, characterLocationAt = 1_000L)

        val homeCorrected = base.applyTransitionFromText("ти ж вдома он фото робила", "m1", "USER", 2_000L)
        assertEquals("вдома", homeCorrected.characterLocation)

        val bedCorrected = base.applyTransitionFromText("ти на ліжку фото робила", "m2", "USER", 3_000L)
        assertEquals("на ліжку", bedCorrected.characterLocation)

        assertEquals("на сходах", base.applyTransitionFromText("Ти вдома?", "m3", "USER", 4_000L).characterLocation)
        assertEquals("на сходах", base.applyTransitionFromText("Може ти вдома", "m4", "USER", 5_000L).characterLocation)
        assertEquals("на сходах", base.applyTransitionFromText("Ти в нормі", "m5", "USER", 6_000L).characterLocation)
    }

    @Test fun pastTensePhotoMentionRoutesToTextEvenWithPendingPhoto() {
        val pendingCtx = RouterContext(
            type = ConversationType.CHARACTER,
            hasActiveImage = true,
            activeImageIsCharacter = true,
            pendingCharacterPhoto = true,
        )
        val reminder = MultimodalIntentRouter.route("ти ж вдома он фото робила", pendingCtx)
        assertEquals(ImageIntent.TEXT_RESPONSE, reminder.intent)

        assertTrue(MultimodalIntentRouter.refersToAlreadyTakenPhoto("ти ж вдома он фото робила"))
        assertTrue(MultimodalIntentRouter.refersToAlreadyTakenPhoto("ти вже скидала фото"))
        assertTrue(MultimodalIntentRouter.refersToAlreadyTakenPhoto("ти фоткалась вдома"))
        assertTrue(MultimodalIntentRouter.refersToAlreadyTakenPhoto("you took a photo earlier"))

        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("ти не скидала фото"))
        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("ти фото не робила"))
        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("you haven't sent a photo"))
        assertFalse(MultimodalIntentRouter.refersToAlreadyTakenPhoto("скинь фото як ти вдома"))

        val realRequest = MultimodalIntentRouter.route("скинь фото", pendingCtx)
        assertEquals(ImageIntent.CHARACTER_PHOTO, realRequest.intent)
    }

    @Test fun dayPartForChatTracksClockAndLeavesLocalTimeLineInvariant() {
        val kyiv = ZoneId.of("Europe/Kyiv")
        fun at(hour: Int) = ZonedDateTime.of(2026, 12, 5, hour, 30, 0, 0, kyiv).toInstant().toEpochMilli()

        assertEquals("morning", dayPartForChat(at(9), kyiv))
        assertEquals("midday / lunchtime", dayPartForChat(at(13), kyiv))
        assertEquals("afternoon", dayPartForChat(at(16), kyiv))
        assertEquals("evening", dayPartForChat(at(20), kyiv))
        assertEquals("night", dayPartForChat(at(1), kyiv))

        val line = localTimeLine(at(13), kyiv)
        assertFalse("localTimeLine must stay invariant for visual fingerprints: $line", line.contains("midday / lunchtime"))
    }

    @Test fun staleContentPolicyRefusalExpiresInMediaLedgerAfterTtl() {
        val t0 = 1_796_454_150_000L
        val req = Message(conversationId = "c", role = "user", text = "Покажи попу", created = t0)
        val refused = Message(
            conversationId = "c",
            role = "assistant",
            status = "Failed",
            created = t0,
            meta = JSONObject().put(
                "imageFailure",
                JSONObject()
                    .put("kind", "InvalidRequest")
                    .put("imageKind", "CONTENT_POLICY")
                    .put("remoteRequestState", "PROVIDER_RESPONSE")
                    .put("intent", ImageIntent.CHARACTER_PHOTO.name)
                    .put("request", JSONObject()),
            ).toString(),
        )
        val freshCurrent = Message(conversationId = "c", role = "user", text = "Повтори", created = t0 + 5 * 60_000L)
        assertEquals(
            MediaItem.Outcome.REFUSED,
            (MediaLedger.read(listOf(req, refused, freshCurrent), freshCurrent, characterChat = true) as MediaItem.Undelivered).outcome,
        )
        val staleCurrent = Message(conversationId = "c", role = "user", text = "Попу покажи", created = t0 + MediaLedger.REFUSED_TTL_MS + 60_000L)
        assertNull(MediaLedger.read(listOf(req, refused, staleCurrent), staleCurrent, characterChat = true))
    }

    @Test fun historyTimeNoteMarksLongerPausesAndDayPartTransitionsWithoutChangingGapMs() {
        assertEquals(3 * 3_600_000L, HISTORY_GAP_MS)
        val kyiv = ZoneId.of("Europe/Kyiv")
        val morning = ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, kyiv).toInstant().toEpochMilli()
        assertNull(historyTimeNote(morning, morning + 5 * 60_000L, kyiv))

        val samePartLater = historyTimeNote(morning, morning + 50 * 60_000L, kyiv)
        assertNotNull(samePartLater)
        assertTrue(samePartLater!!, samePartLater.contains("50 minutes") && samePartLater.contains("morning"))

        val beforeNoon = ZonedDateTime.of(2026, 12, 5, 11, 50, 0, 0, kyiv).toInstant().toEpochMilli()
        val afterNoon = ZonedDateTime.of(2026, 12, 5, 12, 5, 0, 0, kyiv).toInstant().toEpochMilli()
        val dayPartShift = historyTimeNote(beforeNoon, afterNoon, kyiv)
        assertNotNull(dayPartShift)
        assertTrue(dayPartShift!!, dayPartShift.contains("midday / lunchtime"))
    }

    @Test fun userLocationCorrectionWithPastVerbWorksWhenAnchoredToPhotoReminderOnly() {
        val base = CharacterWorld(characterLocation = "на сходах", updated = 1_000L, characterLocationAt = 1_000L)

        val homeReminder = base.applyTransitionFromText("Ти ж вдома була, фото он скидала", "m1", "USER", 2_000L)
        assertEquals("вдома", homeReminder.characterLocation)

        val bedReminder = base.applyTransitionFromText("Ти вже на ліжку була, он фото робила", "m2", "USER", 3_000L)
        assertEquals("на ліжку", bedReminder.characterLocation)

        assertEquals("на сходах", base.applyTransitionFromText("Ти вчора була на роботі", "m3", "USER", 4_000L).characterLocation)
        assertEquals("на сходах", base.applyTransitionFromText("Ти була на роботі", "m4", "USER", 5_000L).characterLocation)
    }
}
