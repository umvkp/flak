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
| CHR-07 | `/clear` and a new chat carry nothing of the old chat. | `ContextClearIsolationTest#clearingThenANewChatCarriesNothingOfTheOldChat` |

## IMG — Image generation (character chats included)

| ID | Contract | Tests |
|---|---|---|
| IMG-01 | A general permission to act («роби все на свій розсуд») starts no photo. *(failed on rc.26)* | `VisualRouterTest#aGeneralPermissionToActIsNoPhotoRequest` |
| IMG-02 | What asks for a photo still makes one. Bare discretion after a photo reaches the semantic decision but never authorizes generation by itself (user's general-permission contract, 2026-10-14). | `VisualRouterTest#photoRequestsStillStartAPhoto`, `VisualRouterTest#discretionPhrasingIsAnUnambiguousCharacterPhotoRequest`, `TextNeverStartsAnImageTest#realPhotoRequestsStillRoute` |
| IMG-03 | A retry asked in words after an attempt with unknown status goes to the chat's current generator, made from the original request's words and scene; never «Збережений генератор…», never the retry line in the prompt. *(failed on rc.26)* | `ImageRoutingTest#aRetryAskedInWordsAfterAnUnknownAttemptGoesToTheCurrentGeneratorWithTheOriginalRequest` |
| IMG-04 | An attempt that never left the device is sent again exactly as built, on the same generator; Retry keeps its own generator or the one the user chose. | `ImageRoutingTest#aRetryAskedInWordsOfAnUnsentAttemptOnTheSameGeneratorReplaysItExactly`, `ImageRoutingTest#retryOfAnOldMessageUsesItsOwnStillAvailableGeneratorAfterTheChatSwitched`, `ImageRoutingTest#changeGeneratorRetriesTheSameRequestThroughTheExplicitlyChosenOne`, `ImageRoutingTest#retryAfterTheOriginalGeneratorWasRemovedUsesTheCurrentCompatibleOneAndSaysSo` |
| IMG-05 | A request the provider refused for its content is not sent again unchanged; the card offers «Альтернатива». *(failed on rc.26; contract changed 2026-10-14 by the user: «Чи не повторює FlaK заблокований запит без реальних змін»)* | `ImageRoutingTest#aRefusedRequestIsNotSentAgainUnchanged`, `ImageRoutingTest#rejectedPhotoThenOrdinaryAddressStaysTextAndExplicitNewPhotoCreatesFreshImageJob` |
| IMG-06 | After the user switches the chat's generator, «давай, спробуй іншим» sends one new request to it, with lineage. *(failed on rc.26)* | `ImageRoutingTest#consentAfterSwitchingTheGeneratorSendsOneNewRequestToIt` |
| IMG-07 | «Альтернатива» edits the prompt the generator got and sends it to that generator in place of the card, same references and parameters; the refused or unedited wording is never sent. *(contract changed 2026-10-14 by the user: the dialog showed the user's line)* | `AlternativeFlowTest#anAlternativeEditsTheGeneratorPromptAndGoesToTheSameGeneratorInPlace`, `AlternativeFlowTest#theRefusedPromptOrTheUneditedRequestIsNeverSentAgain`, `AlternativeFlowTest#aDoubleTapAsksOnceAndConfirmingTwiceSendsOneImageRequest` |
| IMG-08 | After a failed photo the character knows which photo it was and whether it may have been made; never «not sent» for an unknown status, never an invented cause. *(failed on rc.26)* | `MediaConsentTest#anAttemptWhoseFateIsUnknownIsNeverToldAsNotSent`, `MediaConsentTest#aRefusedPhotoSaysWhichPhotoItWasAndThatItWasNotSent`, `PhotoClaimContextTest#aContentPolicyBlockNeverLetsTheCharacterInventATechnicalExcuse` |
| IMG-09 | Whose place it is comes from the user's words only and reaches the photo brief. *(failed on rc.26)* | `ImageRoutingTest#whosePlaceItIsTravelsFromTheUsersWordsToThePhotoBrief` |
| IMG-10 | A photo or a video is made only on the user's request or their agreement to the character's offer; the character's own initiative is an offer. *(contract changed 2026-10-14 by the user; failed on rc.26)* | `MediaConsentTest#theCharactersOwnPhotoWaitsForTheUsersAgreement`, `CharacterSuiteTest#theCharactersOwnPhotoIsAnOfferAndOrdinaryTalkStaysText`, `CharacterVideoTest#theCharactersOwnVideoIsAnOfferNotAStartedVideo`, `CharacterVisualIsolationTest#aBareConsentTakesHerPhotoOfferAndNothingElse` |
| IMG-11 | Ordinary conversation in a character chat makes no media request. | `CharacterSuiteTest#theCharactersOwnPhotoIsAnOfferAndOrdinaryTalkStaysText`, `TextNeverStartsAnImageTest#ordinaryTextAfterAPhotoStaysText`, `TextNeverStartsAnImageTest#aQuestionWithTiAndZrobyshIsNoPhoto` |
| IMG-12 | The character's face reference goes with every photo of her, a new one and a retry; another character's scene or reference never does. | `ImageRoutingTest#seedreamGetsTheFaceForANewPhotoAndThePhotoBeingChangedForAnEdit`, `CharacterVisualIsolationTest#aSeparateCharactersPhotoRequestNeverPicksUpAnotherCharactersSceneOrReference` |
| IMG-13 | A failed photo's details name the references that went out. *(failed on rc.26)* | `ImageRoutingTest#aFailedPhotoNamesTheReferencesItSent` |
| IMG-14 | A provider's content refusal is the provider's decision, attributed to it, never reworded and resent by FlaK. | `ImageRoutingTest#aSeedreamModerationRefusalIsTheProvidersContentDecision` |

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

## SCN — Scene context

| ID | Contract | Tests |
|---|---|---|
| SCN-01 | The next photo is the scene she just described, and her words know what her photo shows. | `CharacterVisualIsolationTest#aDressShesTryingOnIsTheNextPhotoAndStaysForTheNextFrame`, `PhotoClaimContextTest#aDeliveredPhotoSaysWhatItShowsButNeverAsLivedState` |
| SCN-02 | A derived reading never outranks the user's own words in the history. | `SemanticContextRegressionTest#aStaleSceneFocusNeverOutranksTheUsersCorrection`, `SemanticContextRegressionTest#theUsersWorldIsTheirOwnWordsWhileTheyAreInTheHistory` |
| SCN-03 | Concrete scenes are never rewritten by placeholders. | `ScenePlaceholdersTest#concreteScenesAreNeverRewritten` |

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
| UI-05 | A held character reply grows in instead of jumping. | `MainChatSmoothStreamingUiTest#aHeldCharacterReplyGrowsInInsteadOfJumping` |
