# Backlog

## Resolved in 9.6.0

- **Names of several words or with digits** («Character 2», «Anna Smith», «Bot 2»): a room reads a whole name and its «@» tag first
  (`RoomTurns.whole`), «@» autocomplete stays open across the space inside a name (`Mentions.typing`), a photo request after such a
  name keeps its address (`Intent`, `VisualReferents.LEAD`, `MediaAuthorization.isAddress`), the name check compares the whole name
  (`QualityChecker.check`) and a listed name of several words is reached (`AdultWordsSection.gender`). Guard: `MultiWordNamesTest`,
  `MentionsTest#suggestionsCompleteWhatIsBeingTyped`.
- **Flaky tests**: `AlternativeFlowTest.aRefusedAlternativeSaysItWasTheAlternative` records the dialog's states with an unconfined
  collector (no conflation of the short «Sending»); `ResearchAcceptanceTest.aRunStoppedWhileReadingGoesOnWithoutReadingASourceTwice`
  waits for a stopped read to go back to the queue instead of racing it.

## Open

Nothing known.
