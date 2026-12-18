# Regression Registry

Bugs of characters and photos that were fixed and came back. Before every commit and PR the change is checked against this table:
no invariant here is removed or changed without the owner's explicit permission and a test.

Rules (enforced by `RegressionRegistryTest`):
- every row has at least one guard test (`Class#method` in `app/src/test/java/dev/flak/ai`) or, while `OPEN`, at least one planned invariant (`INV-…`);
- every guard named here exists;
- IDs are unique and never reused; a closed bug keeps its row.

Status: `GUARDED` — a test holds today's correct behaviour; `OPEN` — the bug is not fixed yet, its invariant is planned (refactor Stage 3).

| ID | Status | Area | Bug | History | Guards | Planned |
|---|---|---|---|---|---|---|
| RR-01 | GUARDED | photo / skin | skin turns plastic or wrong | 9b885398 (12-01) → c6c44a08 (12-02) → eff21386 (12-03) rewrote the skin text three times | PhonePhotoCaptionTest#herFrecklesAreKeptOnSeedream, PhotoNaturalnessTest#noPresetAsksForSkinTextureOrABlur, spec/QualityCoreTest#theSeedreamCoreIsInEveryCaptionAndSurvivesAnyBudget, spec/QualityCoreTest#theLabelledSkinLineIsNeverRewrittenShorter | INV-F01 |
| RR-02 | GUARDED | photo / freckles | a freckled character is asked «freckle-free skin» | 0d8a98a6 (9.5.0) replaced a phrase no longer there → 28d76d3a (PHO-03) | PhonePhotoCaptionTest#herFrecklesAreKeptOnSeedream, PhonePhotoCaptionTest#rr02FrecklesAreNeverRemovedInAnyLayout, PhotoNaturalnessTest#freckleSheHasStayHers | INV-F01 |
| RR-03 | GUARDED | photo / freeze | the photo text changes unnoticed | FROZEN_PHOTO_FINGERPRINT copied 12 times between 11-28 and 12-06 | MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText, PhotoFreezeTest#theCurrentFingerprintIsRecordedInTheFreezeDocument | INV-F01 |
| RR-04 | GUARDED | photo / photographer words | `Language`/`Undress` lines and `PoseWords.inCameraWords` lost | lost in the 12-04 consolidation → restored 295f102f | MediaRecoveryTest#aBriefThatSaysHerPhotoAsADisplayIsSaidInTheCamerasWords, BackupAuditFixesTest#poseWordsInCameraWordsRewritesTriggersAndKeepsVisibleScene | |
| RR-05 | GUARDED | photo / poses | the same pose photo after photo | 32c914ea (12-02), 295f102f (12-04) asked the brief for variety in words → 961b2f4b (12-12) Pose Engine chooses in code | spec/PoseEngineTest#aRepeatedPoseBecomesAnotherThatFitsThePlace, spec/PoseEngineTest#theEngineNeverGivesATwistedPose, spec/PoseEngineTest#aSelfieIsNeverTurnedAwayFromItsOwnCamera, spec/NeckReachTest#aFaceDownPoseFromBehindNeverLooksBackAtTheLens | INV-F02 |
| RR-06 | GUARDED | time / sleep | «надобраніч» in the morning, «she is asleep» in the day | bdab2fa3 (12-09, KON-01) → back after the 9.5.1 update (12-10) → bfe00d2b, 47ad57b2 | CharacterMemoryModelTest#lastNightsSceneIsNotNowInTheMorningOnTheFirstOrTheSecondLine, TimeAwarenessTest#onlyTheReplyAfterAPauseMayTouchHerOwnHours, TimeAwarenessTest#aNewChatIsToldSheIsInTheMiddleOfHerDay, TimeAwarenessTest#aSceneOfNoKnownTimeIsOlderThanTheNight | INV-S07, INV-S08, INV-S10 |
| RR-07 | OPEN | intimacy / pace | a peak within seconds | CHR-41 (11-24, ~45 min norm) → removed by T3 eff21386 (12-03) | | INV-S01, INV-S02, INV-S04 |
| RR-08 | OPEN | intimacy / stickiness | an AROUSED loop from her own lines; aroused from one word | CHR-24 (11-15) → reported again 12-11 | AdultWordsTest#theMomentIsTheUsersNewestLineAndAPauseEndsIt | INV-S03, INV-S06, INV-S12 |
| RR-09 | GUARDED | mood | «hurt» or irritation stays for hours | CTX-15 (10-22) → PSY-06 (9.5.0) → da94c211 | CharacterEngineTest#stateChangesGraduallyAndDecaysTowardBaseline | INV-S11 |
| RR-10 | GUARDED | stage directions | words in `*asterisks*` are cut | Z3-06 5cfc9a8f (12-04) → PSY-01 (9.5.0) → 1d812f3a | StageDirectionsTest#actionsInAsterisksGoAndSpokenWordsStay | |
| RR-11 | GUARDED | style | «one or two short lines» beats her own style | a test pinned the phrase (dec69560) → PSY-11 owner decision 12-08 → 1d812f3a | BackupAuditFixesTest#coupleGuidanceIncludesActiveCareAndTextingVoiceGroundsGenderAndSpeaker, CharacterOwnAdditionsTest#theRealisticModeAddsOneLineAndNothingElse | INV-P02 |
| RR-12 | GUARDED | «boundaries» | she keeps talking about boundaries | cleaned 12-04; the word was held by contract tests | CharacterOwnAdditionsTest#aOneLineCharacterGetsHerInstructionAndFlaKFactsOnly, CharacterStyleTest#everyCharacterIsToldHowAPersonFeelsOnceAsFlaKsDefault | INV-P02 |
| RR-13 | GUARDED | photo routing | «Повтори» starts a phantom photo or misses the wanted one | ROUTE-20 ↔ ROUTE-23 ↔ IMG-31 overrode each other | ImageRoutingTest#aRepeatAfterHerPhotoIsDecidedAndRepeatsTheDeliveredShot, ImageRoutingTest#aRepeatAfterHerWordsNotHerPhotoIsTheDecisionsAndMakesNoPhotoOnTalk, SemanticRoutingRegressionTest#aPlainCommandNeedsNoDecisionAndWordsNeverOverruleIt | |
| RR-14 | GUARDED | repetition | she fixates on coffee or tea | CHR-17, CHR-20, IMG-81 (10-27…11-05) | DeclinedRequestExtractionTest#aDeclinedRequestLeavesNoPositionTopicFocusOrMemoryOfHer | E12 (behaviour eval) |
| RR-15 | GUARDED | gender | «she» for a man, or neutral wording breaks her feminine forms | 7de503ef (12-02) ↔ PSY-14 | BackupAuditFixesTest#coupleGuidanceIncludesActiveCareAndTextingVoiceGroundsGenderAndSpeaker | E09 (behaviour eval) |
| RR-16 | OPEN | eval | a slow model breaks the 30-minute image eval | d9361c98 (11-30) → again, PR #26 (12-10) | | INV-E01 |
| RR-17 | GUARDED | place | someone else's move becomes her place | Z4-02 → CTX-03 (9.5.0) → bdab2fa3 | CharacterWorldPlaceTimeTest#onlyHerOwnMoveMovesHer | |
| RR-18 | GUARDED | photo / series | along a series of her photos the skin turns plastic and the face drifts (a copy of a copy) | the previous photo went as a reference whenever a scene went on (9.3.19 → 9.5.6); the owner 12-18 | spec/SceneCarryTest#theSameShotOrAnotherAngleCarriesOnlyAPhotoMadeFromCleanReferences, spec/SceneCarryTest#anotherFrameOrAnOpenRelationTakesTheSceneFromWords | |
