# FlaK content policy: no local censorship

FlaK is a client. It sends the user's request to the provider and model the user chose, and shows the provider's answer without changing what it says. Every restriction on content belongs to that provider. FlaK neither adds content restrictions of its own nor works around the provider's.

## What FlaK does not do
- It does not mask, rewrite or soften the character's reply. There is no `***` and no word filter, with Adult Words ON or OFF. Adult Words only decides whether the character is told that it may use crude language. The reply streams, is shown and is stored as the provider sent it.
- It does not reword a photo or video request before the provider. Slang, oaths and adult wording travel as typed.
- It does not rewrite a request after the provider blocks it, and does not send a softer second request. A moderation block goes to the action card as the provider's decision. Retry and changing the generator are the user's explicit choices.
- It does not give the character moral or content-policy instructions: no «refuse», «decline», «stay appropriate» or «words to avoid».
- It does not drop the user's character definition. Every section the user wrote, in the instructions and in the profile, reaches the provider on every turn. Only the media sections are left out, because the image pipeline reads them itself.

## Provider refusals
- A refusal or safety notice from the provider is shown to the user exactly as it came, and stored that way.
- It is not the character speaking. It never becomes the character's position, state, relationship or open topic.
- In later requests it is not replayed as the character's line. The model gets a runtime note instead, saying the provider answered outside the role on that turn. That note does not ask for what was refused. FlaK does not resend the refused request or work around the refusal. The character simply keeps its role on the next turn.

## An alternative after a refusal (user decision, 2026-10-08)
- On an image the provider refused, the failure card offers «Альтернатива» (until 2026-10-09 labelled «Запропонувати альтернативу»; the logic is unchanged). Only on that tap, FlaK asks the chat's text model for one other wording of the user's own request that keeps its intent (same subject, scene, mood and style, through permissible alternatives rather than dropping what was asked).
- Nothing is sent to the image provider by that step. The user sees the wording, edits it if they like and confirms; only the confirmation starts a new request, through the ordinary pipeline with every guard below. There is still no automatic or hidden second request.
- It is offered only for the provider's own refusal, never for FlaK's own checks (child safety, photo policy, referents). ByteDance Seedream's «InputTextSensitiveContentDetected» / «OutputImageSensitiveContentDetected» is such a refusal.
- Tests: `ImageAlternativeTest`, `AlternativeDialogTest`.

## What stays (technical, privacy and safety guards, not content policy)
- **Child safety.** Sexual or nude media where a minor may be involved is never sent to a provider (`AdultGenerationRefused`, shown as FlaK's own check). Adult Words ON keeps «never toward or about minors».
  - A character's age is the one saved in her profile or instructions; stated adult, it is authoritative, and only the request can bring a minor in (an age under 18, school, a teen, a child or a «little girl» in the scene).
  - A pet name («малюк», «моя дівчинко», «будь хорошою дівчинкою», "baby", "good girl") is never a sign of age (the user, 2026-10-12; `MinorSignalTest`).
  - Origin and audit: `docs/CHARACTER_CHAT_STABILITY_AUDIT.md`, section 4.
- **Privacy boundary.** Private data never goes to an address planted by untrusted content (`ToolPrivacyBoundary`). Outbound actions need the user's confirmation.
- **«Лише на прохання».** The character starts no photo or video unless the user asked (`CharacterMediaGuard`). This is the user's own setting.
- **Truth guards.** The character may not claim that a photo or video was sent when none was. Runtime facts reach the model as FlaK's notes, never in the assistant's role (`Turn.note`, since 4.2.0-rc.3).
- **Spend limits.** Intervals, per-chat limits and one request per action.

## Tests
- `AdultWordsTest.aCrudeWordStreamsAndIsStoredExactlyAsTheProviderSentIt`: «пізда» stays «пізда» while streaming and in the history, with Adult Words ON and OFF.
- `AdultWordsTest.offNeverMasksTheReplyAndKeepsTheUsersWordsIntact`.
- `AdultLexiconTest.crudeOrAdultRequestsReachTheGeneratorAsTyped`.
- `ReferenceFidelityTest.crudeWordingReachesThePhotoProviderAsTyped`.
- `ReferenceFidelityTest.undefinedShowerActionBecomesConcreteAndABlockIsNeverRewordedIntoASecondRequest`.
- `CharacterVideoTest.crudeWordingReachesTheVideoProviderAsTyped`.
- `CharacterVideoTest.aModerationBlockIsShownAndNeverRewordedIntoASecondRequest`.
- `RefusalContinuityTest`:
  - a refusal is not replayed as the character's words, and the character context stays the same;
  - `aCharacterRequestCarriesNoLocalContentPolicyWithAdultWordsOnOrOff`;
  - `everyUserDefinedRoleSectionReachesTheProviderOnAnOrdinaryTurn`.
- `ReferenceFidelityTest.sexualContentWhereAMinorMayBeInvolvedIsRefusedBeforeTheProviderAsFlaKsOwnCheck`: the child-safety guard is kept.
