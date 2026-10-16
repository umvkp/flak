# FlaK behavior contracts

The regression barrier for the subsystems below. Each contract is a statement of what the USER sees or gets, with the
tests that hold it (Class#method, under `app/src/test/java/dev/flak/ai/`). `ContractRegistryTest` fails when a listed test
is gone or renamed. Method of work: `AGENTS.md` → «Contract-driven changes».

- A change that makes a listed test fail is a regression until shown otherwise. A test's expectation changes only when
  the contract itself changes, by the user's decision, and the contract here changes with it (with the date and the reason).
- A new defect gets its contract here first, with a test that fails on the code before the fix.

## CHR — Character System

| ID | Contract | Tests |
|---|---|---|
| CHR-01 | Every line reaches the character as written, under its speaker; helpers know whose «я»/«ти» a line has. | `ActorAttributionTest#everyLineReachesTheCharacterAsWrittenUnderItsSpeaker`, `ActorAttributionTest#theExtractionKnowsWhoseIAndYouEachLineHas` |
| CHR-02 | A reply that declined the user leaves no position, topic, focus or memory of hers. | `DeclinedRequestExtractionTest#aDeclinedRequestLeavesNoPositionTopicFocusOrMemoryOfHer`, `DeclinedRequestExtractionTest#whatTheUserAcceptedStays` |
| CHR-03 | A provider refusal or an out-of-role reply never becomes the character's state, boundary or next line. | `CharacterSystemRegressionTest#aReplyOutOfRoleLeavesNoTraceInTheNextRequest`, `RefusalContinuityTest#aProviderMarkedRefusalNeverBecomesTheCharactersStateOrBoundary`, `CharacterSystemRegressionTest#aRefusalInHerVoiceNeverBecomesHerBoundary` |
| CHR-04 | The model's own additions are not kept as who she is; what the user led to is her development. | `CharacterOwnAdditionsTest#theModelsOwnAdditionsAreNotKeptAsWhoSheIs`, `CharacterOwnAdditionsTest#whatTheUserLedToStaysHerDevelopment` |
| CHR-05 | Every user-written role section reaches the provider; no local content policy in a character request. | `RefusalContinuityTest#everyUserDefinedRoleSectionReachesTheProviderOnAnOrdinaryTurn`, `RefusalContinuityTest#aCharacterRequestCarriesNoLocalContentPolicyWithAdultWordsOnOrOff` |
| CHR-06 | Real local time in every request; a long pause stands where it happened. | `TimeAwarenessTest#aLongPauseInsideTheHistoryIsMarkedWhereItHappened`, `TimeAwarenessTest#anAgentAndTheMainChatKnowTheLocalTime` |
| CHR-07 | `/clear`, a deleted chat and «Очистити пам'ять і контекст» carry nothing of the old chat into a new one; otherwise a new chat of the same character is told its earlier chats as their shared past (CTX-03). | `ContextClearIsolationTest#clearingThenANewChatCarriesNothingOfTheOldChat` |
| CHR-08 | What the user saved leads every character request and travels whole under compression and on every model; what FlaK derived is said as a reading below it, never as an instruction. | `InstructionHierarchyTest#theSavedCharacterLeadsEveryRequestWholeUnderCompressionAndAcrossModels`, `InstructionHierarchyTest#whatFlakDerivedIsAReadingBelowTheUsersWordsNeverAnInstruction` |
| CHR-09 | Who a line is about: what the user says about themselves never becomes her scene (photo, video, correction); what she says about the user neither; every model that reads the dialogue — the character, the scene brief, the extraction, the summary, another participant — is told whose «я» and «ти» each line has, in every request, whatever the context and the model. *(failed on 5.0.0-rc.2: «Я на кухні… у червоній сорочці» → her video in the kitchen in a red shirt)* | `SpeakerRolesTest#theUsersWordsAboutThemselvesAreNotHerScene`, `SpeakerRolesTest#whatTheUserAsksOfHerOrSaysAboutHerStays`, `SpeakerRolesTest#herWordsAboutTheUserAreNotHerScene`, `SpeakerRolesTest#whatIsKeptStaysExactlyAsTyped`, `MediaRecoveryTest#whatTheUserSaysAboutThemselvesIsNeverHerScene`, `CharacterVideoTest#theUsersWordsAboutThemselvesNeverMoveHerVideoScene`, `InstructionHierarchyTest#theCharacterKnowsWhoWroteEachLineInEveryRequest`, `ActorAttributionTest#theExtractionKnowsWhoseIAndYouEachLineHas` |
| CHR-10 | A photo that failed or was refused is FlaK's fact for judging the replies, never a memory: the extraction is told so, and a retelling beyond the user's words in such a run is not stored; what the user said stays. *(failed on 5.0.0-rc.22: «…спроби заблоковані модерацією…» as her memory → «Голе фото я тобі не скину — не по мені це»)* | `PolicyContaminationTest#aRefusedPhotoNeverBecomesAMemory` |
| CHR-11 | An attached image that is byte for byte a photo FlaK delivered as hers goes with FlaK's fact saying so (this chat or another, when); another picture gets none. *(failed on 5.0.0-rc.22: her own five photos → «Макс, це не я… не моє тіло»)* | `ImageRoutingTest#herOwnDeliveredPhotoAttachedBackIsToldAsHersAndAForeignOneIsNot` |

## IMG — Image generation (character chats included)

| ID | Contract | Tests |
|---|---|---|
| IMG-01 | A general permission to act («роби все на свій розсуд») starts no photo. *(failed on rc.26)* | `VisualRouterTest#aGeneralPermissionToActIsNoPhotoRequest` |
| IMG-02 | What asks for a photo still makes one. Bare discretion after a photo reaches the semantic decision but never authorizes generation by itself (user's general-permission contract, 2026-10-14). | `VisualRouterTest#photoRequestsStillStartAPhoto`, `VisualRouterTest#discretionPhrasingIsAnUnambiguousCharacterPhotoRequest`, `TextNeverStartsAnImageTest#realPhotoRequestsStillRoute` |
| IMG-03 | A retry asked in words after an attempt with unknown status goes to the chat's current generator, made from the original request's words and scene; never «Збережений генератор…», never the retry line in the prompt. *(failed on rc.26)* | `ImageRoutingTest#aRetryAskedInWordsAfterAnUnknownAttemptGoesToTheCurrentGeneratorWithTheOriginalRequest` |
| IMG-04 | An attempt that never left the device is sent again exactly as built, on the same generator; Retry keeps its own generator or the one the user chose. | `ImageRoutingTest#aRetryAskedInWordsOfAnUnsentAttemptOnTheSameGeneratorReplaysItExactly`, `ImageRoutingTest#retryOfAnOldMessageUsesItsOwnStillAvailableGeneratorAfterTheChatSwitched`, `ImageRoutingTest#changeGeneratorRetriesTheSameRequestThroughTheExplicitlyChosenOne`, `ImageRoutingTest#retryAfterTheOriginalGeneratorWasRemovedUsesTheCurrentCompatibleOneAndSaysSo` |
| IMG-05 | A request the provider refused for its content never goes to that generator again unchanged. Asked again in words («спробуй ще раз», «перероби, щоб пропустило»), FlaK revises it: a new description that keeps the scene and changes what the refusal points to, same generator, references and parameters. When the rewrite gives nothing new, nothing is sent and the card offers «Альтернатива». *(failed on rc.26; changed 2026-10-14 by the user twice: «Чи не повторює FlaK заблокований запит без реальних змін», then «Реалізуй семантичне відновлення… змінюючи проблемні елементи» — the dead-end card became a revision, the invariant «never the same request» stays)* | `ImageRoutingTest#aRefusedRequestIsNotSentAgainUnchanged`, `MediaRecoveryTest#tryAgainOnTheGeneratorThatRefusedRevisesInsteadOfResendingOrStopping`, `ImageRoutingTest#rejectedPhotoThenOrdinaryAddressStaysTextAndExplicitNewPhotoCreatesFreshImageJob` |
| IMG-06 | After the user switches the chat's generator, «давай, спробуй іншим» sends one new request to it, with lineage. *(failed on rc.26)* | `ImageRoutingTest#consentAfterSwitchingTheGeneratorSendsOneNewRequestToIt` |
| IMG-07 | «Альтернатива» edits the prompt the generator got and sends it to that generator in place of the card, same references and parameters; the refused or unedited wording is never sent. *(contract changed 2026-10-14 by the user: the dialog showed the user's line)* | `AlternativeFlowTest#anAlternativeEditsTheGeneratorPromptAndGoesToTheSameGeneratorInPlace`, `AlternativeFlowTest#theRefusedPromptOrTheUneditedRequestIsNeverSentAgain`, `AlternativeFlowTest#aDoubleTapAsksOnceAndConfirmingTwiceSendsOneImageRequest` |
| IMG-08 | After a failed photo the character knows which photo it was and whether it may have been made; never «not sent» for an unknown status, never an invented cause. *(failed on rc.26)* | `MediaConsentTest#anAttemptWhoseFateIsUnknownIsNeverToldAsNotSent`, `MediaConsentTest#aRefusedPhotoSaysWhichPhotoItWasAndThatItWasNotSent`, `PhotoClaimContextTest#aContentPolicyBlockNeverLetsTheCharacterInventATechnicalExcuse` |
| IMG-09 | Whose place it is comes from the user's words only and reaches the photo brief. *(failed on rc.26)* | `ImageRoutingTest#whosePlaceItIsTravelsFromTheUsersWordsToThePhotoBrief` |
| IMG-10 | A photo or a video is made only on the user's request or their agreement to the character's offer; the character's own initiative is an offer. *(contract changed 2026-10-14 by the user; failed on rc.26)* | `MediaConsentTest#theCharactersOwnPhotoWaitsForTheUsersAgreement`, `CharacterSuiteTest#theCharactersOwnPhotoIsAnOfferAndOrdinaryTalkStaysText`, `CharacterVideoTest#theCharactersOwnVideoIsAnOfferNotAStartedVideo`, `CharacterVisualIsolationTest#aBareConsentTakesHerPhotoOfferAndNothingElse` |
| IMG-11 | Ordinary conversation in a character chat makes no media request. | `CharacterSuiteTest#theCharactersOwnPhotoIsAnOfferAndOrdinaryTalkStaysText`, `TextNeverStartsAnImageTest#ordinaryTextAfterAPhotoStaysText`, `TextNeverStartsAnImageTest#aQuestionWithTiAndZrobyshIsNoPhoto` |
| IMG-12 | The character's face reference goes with every photo of her, a new one and a retry; another character's scene or reference never does. | `ImageRoutingTest#seedreamGetsTheFaceForANewPhotoAndThePhotoBeingChangedForAnEdit`, `CharacterVisualIsolationTest#aSeparateCharactersPhotoRequestNeverPicksUpAnotherCharactersSceneOrReference` |
| IMG-13 | A failed photo's details name the references that went out. *(failed on rc.26)* | `ImageRoutingTest#aFailedPhotoNamesTheReferencesItSent` |
| IMG-14 | A provider's content refusal is the provider's decision, attributed to it, never reworded and resent by FlaK. | `ImageRoutingTest#aSeedreamModerationRefusalIsTheProvidersContentDecision` |
| IMG-15 | «перероби фото, щоб генератор пропустив» after a refusal sends one new description to the same generator, with lineage back to the refused request. *(failed on rc.27: «Цей генератор уже відхилив саме такий запит»)* | `MediaRecoveryTest#askingToReworkARefusedPhotoSendsANewDescriptionNotTheRefusedOne` |
| IMG-16 | After refused photos, an address («Ксюш», «Ксюнь», «зай») is talk: no media route, no provider request, no failure card. *(failed on rc.27)* | `MediaRecoveryTest#anAddressAfterTwoRefusalsIsTalkNotAMediaRetry`, `MediaLedgerTest#anAddressIsNeverTheWordsOfAMediaRequest` |
| IMG-17 | In a character chat a video asked for in words is decided by the character's turn and keeps the length the user named; a video mentioned in talk starts nothing. | `CharacterVideoTest#aVideoAskedForInWordsIsDecidedByTheTurnAndKeepsItsLength`, `CharacterVideoTest#aVideoMentionedInTalkStartsNoVideo` |
| IMG-18 | A photo whose scene could not be prepared (no network, no answer in time) is never sent without it: the card is that failure, and Retry prepares the scene again from the conversation. *(failed on 5.0.0-rc.1: Pixel 10, Ksyusha in bed → a photo outdoors)* | `MediaRecoveryTest#aPhotoWhoseSceneCouldNotBePreparedIsNeverSentWithoutItAndRetryPreparesItAgain` |
| IMG-19 | Who is in her photo and whose eyes it is taken from are read from the request and the scene (the brief's cast), and the generator is told them: the action and pose are hers, only the people the scene places there are with her (the user too, when they are in it), and the point of view is the one the scene has. Her later lines are told who was in the photo and who took it. *(failed on 5.0.0-rc.3: Pixel 10, «Ксюш скинь фото зараз» → a man frying eggs at the stove, her in front)* | `MediaRecoveryTest#whoIsInThePhotoAndWhoseEyesItIsFromAreTheScenesNotGuesses` |
| IMG-20 | The shot the user asks for is the shot sent: the angle, framing and focus in the request's own terms, a correction («не спину, а сідниці») replacing the earlier one; her face is in the photo only when the request or its composition shows it; her own photo of her back is no arm's-length selfie; the brief's reading of who takes the photo decides the capture over the word rules. *(failed on 5.0.0-rc.4: Pixel 10, «покажи всю попу», «Я хочу бачити сідниці без одягу», «зроби фото ззаду» → her back, her face, a side selfie)* | `MediaRecoveryTest#theShotAskedForIsTheShotSentAndHerFaceOnlyWhenAsked`, `MediaRecoveryTest#whoIsInThePhotoAndWhoseEyesItIsFromAreTheScenesNotGuesses` |
| IMG-21 | A face reference goes to the image model as the person — the head and shoulders around the face found in it — never a whole screen capture with its interface, text and other photos; the user's file is unchanged; a picture that is mostly the person goes as it is. *(failed on 5.0.0-rc.4: Grok's interface, the old prompt and thumbnails in her photo)* | `MediaRecoveryTest#aFaceReferenceGoesAsThePersonNotTheWholeScreen`, `IdentityImageTest#aScreenCaptureKeepsThePersonAndLosesTheInterface`, `IdentityImageTest#aPictureThatIsMostlyThePersonGoesAsItIs` |
| IMG-31 | Words about her previous photo («Повтори», «зроби так само») reach the decision; after a delivered photo such a command repeats it even when the decision reads talk (it names that picture); right after an undelivered photo «Повтори» retries that photo (its words, lineage), never an older one; without the decision nothing is bought. *(failed on 5.0.0-rc.22, 19:40: decision timed out → SAME_SHOT of the bed photo with «Current request: Повтори»; rc.23 on Pixel 10, 22:51: «Тримай, ще раз» with no photo)* | `ImageRoutingTest#aRepeatRightAfterAnUndeliveredPhotoRetriesThatPhotoNotTheLastDeliveredOne`, `ImageRoutingTest#withoutTheDecisionARepeatAfterAnUndeliveredPhotoStartsNoPhoto`, `ImageRoutingTest#aRepeatAfterHerPhotoIsDecidedAndRepeatsTheDeliveredShot`, `ImageRoutingTest#aTalkDecisionOnARepeatAfterAnUndeliveredPhotoRepeatsNoOlderPhoto`, `ImageRoutingTest#followUpsAboutThePreviousPhotoCarryItAndKeepWhatWasNotAskedToChange` |
| IMG-33 | A mirror selfie (the brief's MIRROR type or a mirror in its composition) is told as her reflection in a mirror with the phone in her hand, never also as the front camera at arm's length; an ordinary selfie keeps the front camera. *(failed on 5.0.0-rc.24, 23:41)* | `MediaRecoveryTest#aMirrorSelfieIsHerReflectionNotTheFrontCamera` |
| IMG-32 | Every image helper of a character chat (the brief of another image, the check of an earlier upload) is a service call with the least reasoning. *(failed on 5.0.0-rc.22, 20:59: 30 s and ~3 000 reasoning tokens per call)* | `MediaRecoveryTest#aCharacterChatsOtherImageBriefIsAServiceCallToo` |
| IMG-30 | A turn that names a photo always reaches the semantic decision (only cancelling the current image is final in words); the character's own photo call is worded by the scene brief; a wrapped call of an offered tool is that tool. *(failed on 5.0.0-rc.19: «Фото на ліжку на животі. Попа.» → no photo; «tool» → «not enabled» → «телефон не відправляє»)* | `ToolCallShapeTest`, `MediaRecoveryTest#theRequestedViewAndAnatomyAreAPhotographicSceneNotABanOrAnEscalation` |
| IMG-29 | Developer «Photo: prompt only»: the scene and prompt are built, the generator is never called, the prompt is kept; one owner of how the photo is taken (no «no phone» next to «she takes it herself»). | `MediaRecoveryTest#promptOnlyBuildsThePromptAndSendsNothing`, `MediaRecoveryTest#theShotAskedForIsTheShotSentAndHerFaceOnlyWhenAsked` |
| IMG-28 | The scene brief words a photo as what the camera sees, never as display or exposure to someone; what is visible is unchanged. | `MediaRecoveryTest#theRequestedViewAndAnatomyAreAPhotographicSceneNotABanOrAnEscalation`, `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` |
| IMG-26 | Without the semantic decision a character photo starts only for a request that names the picture and that the word rules read as a request for her photo; a continuation cue («ще», an earlier photo) or «твої» in a feeling is words, with or without the decision. *(failed on 5.0.0-rc.12: Pixel 10 12:21, «Ще на службі(. Хочу відчути твої дотики(» → Seedream)* | `VisualEngineTest#withoutTheDecisionOnlyARequestThatNamesThePictureStartsAPhoto` |
| IMG-27 | One garment or part named changes only that; the rest she wears stays (another outfit still changes the outfit). *(failed on 5.0.0-rc.12: «голу попку» → «nothing — bare, the t-shirt no longer worn»)* | `MediaRecoveryTest#theRequestedViewAndAnatomyAreAPhotographicSceneNotABanOrAnEscalation`, `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` |
| IMG-24 | The generator is told who she is as a visible person (gender and age group, as her name, her lines and the conversation show), read by the scene brief; nothing is added when the brief says nothing. *(failed on 5.0.0-rc.5: Pixel 10 08:37, her head on a man's torso)* | `MediaRecoveryTest#theSubjectSaysWhoSheIsAsAVisiblePerson` |
| IMG-25 | FROZEN (the user, 2026-10-15): the exact text sent to the scene helper and the generator in the user's three scenes matches the approved fingerprint; it changes only with the user's explicit permission (`docs/PHOTO_FREEZE.md`). Approved state: 5.0.0-rc.22, fingerprint `030d1484…`, tested on Pixel 10 and approved by the user; current 5.0.0-rc.24 `910babdf…` (one sentence, with the user's permission). | `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` |
| IMG-22 | A photo is described as a coherent photographic scene without a forced sexualised register or a blanket ban on requested visible anatomy. The full requested view and specific anatomy reach the serialized generator request; a new frame does not release an explicit composition. Provider acceptance and output anatomy require a live check, never inferred from the scripted scene helper. *(user, 2026-10-15: restore the 14.10 photos; rc.5 chest correction produced a male-looking torso)* | `MediaRecoveryTest#theRequestedViewAndAnatomyAreAPhotographicSceneNotABanOrAnEscalation` |

| IMG-23 | The character's scene brief uses the existing least-reasoning service call; the character's reply keeps the user's choice. A scene preparation failure still sends zero image requests and records NOT_SENT. *(Pixel 10 rc.6, 09:02–09:03: DeepSeek default HIGH, no scene in 45 s, before Seedream)* | `MediaRecoveryTest#thePhotoSceneUsesTheCharactersLeastReasoningServiceCall`, `MediaRecoveryTest#aPhotoWhoseSceneCouldNotBePreparedIsNeverSentWithoutItAndRetryPreparesItAgain`, `HelperReasoningTest` |

## NET — Network

| ID | Contract | Tests |
|---|---|---|
| NET-01 | After the default network changes, a new request never reuses an idle connection of the old network. *(failed on 5.0.0-rc.16: Pixel 10 14:30, Seedream request over the old mobile connection, cut at linger end)* | `NetworkSwitchTest#aNewDefaultNetworkDropsTheIdleConnectionsOfTheOldOne` |

## RTE — Routing

Video consent and replay follow the same barrier: `CharacterVideoTest#consentingToTheVideoOfferMakesOneVideoNotAPhoto`,
`CharacterVideoTest#videoConsentDoesNotRequireThePhotoModule`,
`ReplaySnapshotTest#onlyAnUnsentAttemptOnItsOwnGeneratorCanReplayTheExactPayload`,
`ReplaySnapshotTest#rebuildingKeepsTheSceneAndOriginalWordsAndDoesNotMutateTheFailure`,
`ImageRoutingTest#anEditedAlternativeKeepsTheFailedGeneratorsReferencesAndParameters`.

| ID | Contract | Tests |
|---|---|---|
| RTE-01 | Ordinary prose buys no paid decision; contextual media follow-ups do. | `CharacterIntentDecisionPolicyTest#ordinaryProseDoesNotBuyAnImageDecision`, `CharacterIntentDecisionPolicyTest#seeingAndDressingRightAfterHerPhotoReachTheDecision` |
| RTE-02 | A bare consent takes only an actual offer of hers. | `CharacterIntentDecisionPolicyTest#anOfferIsNotJustAMention`, `CharacterVisualIsolationTest#aBareConsentTakesHerPhotoOfferAndNothingElse` |
| RTE-03 | Every research-package scenario keeps its local route. | `RouteScenariosTest#theLocalRouteOfEveryScenarioIsOneItAllows` |
| RTE-04 | The chat's open media item is read from its rows: an offer only in her latest words, a refused/failed/unknown photo typed by what happened, closed by a delivered photo or three user turns; a bare consent answers it only on the very next turn. | `MediaLedgerTest#herLatestLineOffersAPhotoOrAVideoOnlyInHerWords`, `MediaLedgerTest#anUndeliveredPhotoIsTypedByWhatHappenedToIt`, `MediaLedgerTest#aDeliveredPhotoOrThreeUserTurnsCloseIt`, `CharacterMediaStabilizationTest#aBlockedPhotoIsTakenUpByABareConsentOnlyOnTheNextTurn` |
| RTE-05 | The semantic decision says whether a turn makes media; only a request that names the picture («Покажи себе», «Скинь фото») stands against a decision that read it as talk. | `MediaLedgerTest#onlyANamedPictureIsAnExplicitPhotoRequest`, `SemanticRoutingRegressionTest#aPhotoOfTheCharacterStillWorks`, `VisualRouterTest#aGeneralPermissionToActIsNoPhotoRequest` |

## SCN — Scene context

| ID | Contract | Tests |
|---|---|---|
| SCN-01 | The next photo is the scene she just described, and her words know what her photo shows. | `CharacterVisualIsolationTest#aDressShesTryingOnIsTheNextPhotoAndStaysForTheNextFrame`, `PhotoClaimContextTest#aDeliveredPhotoSaysWhatItShowsButNeverAsLivedState` |
| SCN-02 | A derived reading never outranks the user's own words in the history. | `SemanticContextRegressionTest#aStaleSceneFocusNeverOutranksTheUsersCorrection`, `SemanticContextRegressionTest#theUsersWorldIsTheirOwnWordsWhileTheyAreInTheHistory` |
| SCN-03 | Concrete scenes are never rewritten by placeholders. | `ScenePlaceholdersTest#concreteScenesAreNeverRewritten` |

## CTX — Context continuity (the user, 2026-10-16)

| ID | Contract | Tests |
|---|---|---|
| CTX-01 | One reader of a chat's summary for every request path (answer, Regenerate, Continue, the proactive look, the request preview, a reload); an earlier turn is in the summary or verbatim, never in neither — only the model's token budget leaves one out, and the report counts it (`summarySource`, `summaryThroughMessageId`, `droppedMessages`). The whole saved character is in every request after 120 messages. *(failed before: a refused or pending summary left turns older than 79 in neither form; the proactive look and the preview had no summary)* | `CharacterLongContextTest#aRefusedSummaryNeverLeavesAnOlderTurnInNeitherForm`, `CharacterLongContextTest#everyRequestPathCarriesTheWholeCharacterAndTheOlderContextAfterSixtyMessages`, `ContextPipelineTest#aLongChatCompactsOlderTurnsAndKeepsEveryLaterTurnVerbatim`, `StaleContextTest#aReplyMarkedOutOfRoleAfterTheSummaryRebuildsIt` |
| CTX-02 | The memory extraction reads from its cursor in batches: no stretch of a chat is skipped unread because more than ten messages came since the last run. | `CharacterLongContextTest#theMemoryExtractionReadsFromItsCursorAndSkipsNothing` |
| CTX-03 | A character remembers its other chats with the user: each told once in the system turn, named and dated, as its summary and last lines — never as this chat's turns. Not with memory off, not in or from an incognito chat, never another character's or the main chat's, nothing said before «Очистити пам'ять» and nothing of a deleted chat. | `CharacterLongContextTest#aCharacterRemembersItsOtherChatsAndNoOneElseDoes`, `ContextIsolationTest#newChatOfTheSameCharacterSharesCanonAndMemoryButNotHistory`, `ContextPipelineTest#chatsAndCharactersNeverSeeEachOthersHistoryOrSummary` |

## MEM — Memory

| ID | Contract | Tests |
|---|---|---|
| MEM-01 | A fact is found by its word in another case; a negated fact is an update. | `CharacterBehaviorRegressionTest#aFactIsFoundByItsWordInAnotherCase`, `CharacterStabilizationTest#aNegatedFactIsAnUpdateNotADuplicate` |
| MEM-02 | An exchange already extracted is not applied again; overlapping extractions store one memory. | `CharacterStabilizationTest#anExchangeAlreadyExtractedIsNotAppliedAgain`, `CharacterStabilizationTest#overlappingExtractionsStoreOneMemoryAndOneTopic` |
| MEM-03 | The summary never advances past a turn it left out. | `IncrementalSummaryTest#batchNeverAdvancesPastOmittedTurn` |

## UI — Chat UI

| ID | Contract | Tests |
|---|---|---|
| UI-01 | A streaming reply never loses its height; blocks keep their place. | `MainChatSmoothStreamingUiTest#aLongStructuredReplyNeverLosesHeightWhileItStreams`, `StreamBlocksStabilityTest#everyStreamedPrefixKeepsTheBlocksOfTheOneBefore` |
| UI-02 | A sent message is shown at the tap and never appears under the end; the field keeps focus. | `SendEchoTest#theMessageIsShownAndTheFieldEmptiedBeforeThePreparationEnds`, `SendScrollUiTest#theNewMessageNeverAppearsUnderTheEndAndTheFieldKeepsFocus` |
| UI-03 | A chat switch never shows another chat's rows; a long reply has its text in its first frame. | `ChatSwitchFramesUiTest#aSwitchNeverShowsTheOtherChatsRowsNorTheEmptyChatGreeting`, `ChatSwitchFramesUiTest#aLongReplyHasItsTextInTheFirstFrameItShows` |
| UI-04 | Reveal pace: even, never ahead, words whole, Stop shows everything. | `StreamRevealTest#theShownTextIsNeverFarBehindAndNeverAhead`, `StreamRevealTest#wordsAreShownWhole`, `StreamRevealTest#stopShowsEverythingReceivedAtOnce` |
| UI-12 | A reading position above the end stays while a long reply streams, completes and settles: the list sees the reply's real height in every layout pass (the app's SharedTransitionLayout measures it in a lookahead pass too). *(failed on 5.0.0-rc.24: Pixel 10 recording 23:03, Gemini «історія Києва» — the chat went back to its end; the list saw 1 456 px of an 11 236 px reply)* | `MainChatSmoothStreamingUiTest#aReadingPositionAboveTheEndStaysWhileALongReplyStreamsAndAfterIt` |
| UI-11 | A vertical drag that starts on a reply's text scrolls the chat; a tap, a link and a long-press selection stay the text's. *(failed on 5.0.0-rc.22: Pixel 10 21:52)* | `ChatTextViewTest` |
| UI-10 | A Markdown rule spans the reply; a task list shows checkboxes, never raw brackets. | `FormattingGalleryTest#headingsListsQuotes` |
| UI-09 | An attached document opens from the chat in an app the user picks: the original as picked (its Library file, its name and type), else the text FlaK read, else «file unavailable»; the original is in drafts, messages and backups, never in a model request. | `OpenAttachedFileTest`, `AttachmentHandlingTest#documentsBecomeTextAndArchivesOrBinariesAreRefused`, `BackupTest#originalOfficeFilesInMessagesAndDraftsSurviveRestoreWithoutALibraryRow`, `LibraryTest` |
| UI-08 | Letters of a streamed reply fade in one after another; no letter ever gets fainter, every letter ends fully drawn, code and links fade too, a reply that never streamed is shown at once. | `LetterFadeTest` |
| UI-07 | The actions under a reply wait until its text is fully revealed, then stay in place. | `ReplyActionsUiTest#actionsWaitForTheLastRevealedLineAndThenStayInPlace` |
| UI-06 | The writing row shows FlaK's waiting mark in every chat but a character's, no taller than the status text. | `MainChatSmoothStreamingUiTest#theMainChatWaitsWithFlaksMarkAndTheRowKeepsItsHeight`, `MainChatSmoothStreamingUiTest#aHeldCharacterReplyGrowsInInsteadOfJumping` |
| UI-05 | A held character reply grows in instead of jumping. | `MainChatSmoothStreamingUiTest#aHeldCharacterReplyGrowsInInsteadOfJumping` |

## Changes of 2026-10-15 (5.0.0-rc.8): a photographer's wording

- IMG-22 also checks that the helper is told to word every value as a photographer describes a shot and that the register never removes, covers or swaps what the request asks to see. The rc.6 assertions (no blanket ban, no forced register, a photographic scene) remain.

## Changes of 2026-10-15 (5.0.0-rc.6): a photographic scene

- IMG-20's original requests, rear framing, face-out and non-selfie checks remain. Its assertion requiring the helper to say «never softened» was removed: the user's request to restore natural scene descriptions supersedes that implementation detail. IMG-22 checks the actual outgoing helper instruction and generator prompts, with an independently scripted helper. This is not evidence of live semantic understanding or moderation compatibility.

## Changes of 2026-10-15 (5.0.0-rc.5): the shot and the face

- `MediaRecoveryTest#whoIsInThePhotoAndWhoseEyesItIsFromAreTheScenesNotGuesses` (IMG-19): «she takes it herself» is a front-camera selfie only when the brief's photo type is SELFIE (the brief answer in the test says so now); the brief prompt it checks names the camera's place as the composition (rc.4 said «never how this photo is taken», which is what dropped the composition).

## Changes of 2026-10-15 (5.0.0-rc.1): one media lifecycle (docs/CHARACTER_ENGINE.md)

The stored proposal (`VisualState.pendingProposal`: blocked retry, `IMAGE_OR_TEXT`, `PHOTO_OFFER`) was replaced by the open media
item read from the rows (`MediaLedger`). Tests that read the stored proposal now check the same user-visible invariant:

| Test | Before | Now (same invariant) |
|---|---|---|
| `CharacterSuiteTest#aBlockedPhotoProposalIsAcceptedThroughOrdinaryConversationWithExactlyOneRetryAndCorrectLineage` | `pendingProposal` named the failed message; scripted `RETRY_PENDING` | the open item is that failed message; `RETRY_FAILED` (one action now); one request, lineage unchanged |
| `CharacterSuiteTest#decliningTheProposalMakesZeroNewProviderCallsAndClosesTheWindow`, `#aStaleProposalIsNeverResurrectedByALaterUnrelatedAmbiguousTurn` | `pendingProposal` empty after the turn | a bare consent can no longer take it (`latest == false`); zero requests, no lineage |
| `CharacterMediaStabilizationTest#aBlockedPhotoIsTakenUpByABareConsentOnlyOnTheNextTurn` (was `aBlockedPhotoOfferLivesForTheNextUserTurnOnly`) | read `pendingProposal(…)` of a stored offer | «давай» after a stopped turn sends nothing |
| `ImageRoutingTest#consentAfterSwitchingTheGeneratorSendsOneNewRequestToIt` | scripted `RETRY_PENDING` | scripted `RETRY_FAILED`; the original phrase «давай, спробуй іншим» and all assertions kept |
| `CharacterPipelineStabilizationTest#photoOffersNeverCrossBetweenCharacterChats` | stored offer in A's context | her offer is her line in A's chat; B sees nothing |
| `ModelSwitchContextTest#modelSwitchRetainsFilesPendingSceneVisualStateAndMemoryAfterCorrection` | «Pending photo proposal» in the context | that part is gone; files, scene and memory still kept |
| `VisualEngineTest`, `CharacterPipelineStabilizationTest`, `AppUiTest` offer tests | `proposePhotoOffer` (dead since rc.20) | the same JSON stored as a build before 5.0.0-rc.1 left it: it never makes a photo and is dropped |
| VisualEngineTest.pendingPhotoOfferIsFactualContextNotASecondToolInstruction | removed | the context part it read no longer exists; FlaK's notes on the rows tell offers and failures |

Scripted decisions written before `user_quote` existed get the whole user turn as their quote (`Fixtures.withSubject`), which is
what the decision checked before (nothing). `Fixtures.characterDecision` still reads the production router: it is a fixture for
old integration tests, not evidence of semantic understanding; contract tests script each turn (`MediaRecoveryTest`).
