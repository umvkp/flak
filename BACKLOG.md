# Backlog

## Known Limitations: Multi-Word and Digit-Containing Character Names

Observed while aligning public-release test fixtures (`fix/public-release-tests`, production code left unchanged per scope rules):

1. **`RoomTurns` member tagging and disambiguation** ([RoomTurns.kt](app/src/main/java/dev/flak/ai/domain/room/RoomTurns.kt))
   - `word = Regex("[\\p{L}'’ʼ]+")` and `tag = Regex("@([\\p{L}'’ʼ]+)")` (`L37–38`) ignore digits and stop `@`-mentions at whitespace, so `@Character 2` or `@Bot1` truncates before the digit/second token.
   - `names` (`L50–60`) tokenizes `member.name` with `word` and matches 4+ letter tokens by their 3-letter prefix, causing members sharing a first word or stem (e.g., `"Character 1"` and `"Character 2"`, or `"Agent Alpha"` and `"Agent Beta"`) to collide.
   - `one` / `tagged` (`L69–78`) compares `it.name.trim().equals(w, ignoreCase = true)` (`L72`), which never matches a multi-word or digit-bearing `it.name` because `w` is a single letter-only token.

2. **`@`-mentions autocomplete and room parity** ([Mentions.kt](app/src/main/java/dev/flak/ai/domain/Mentions.kt))
   - `typing` (`L61–66`) returns `null` when `token.endsWith(' ')`, closing autocomplete as soon as the user types the space inside a multi-word character name (`"@First "`).
   - `find` (`L45–58`) supports full multi-word/digit names via `regionMatches`, whereas `RoomTurns.tagged` (`RoomTurns.kt:38, 77–78`) only matches single letter-only tokens.

3. **Visual routing and address detection** ([VisualReferents.kt](app/src/main/java/dev/flak/ai/domain/visual/VisualReferents.kt), [Intent.kt](app/src/main/java/dev/flak/ai/domain/visual/Intent.kt), [MediaLedger.kt](app/src/main/java/dev/flak/ai/domain/visual/MediaLedger.kt))
   - `ImageReferentResolver.absoluteBefore` (`VisualReferents.kt:29`) matches `(\\d+)\\s*$imageWord`, so a trailing digit in a character name before a photo keyword (e.g., `"Character 2 фото"`) is misparsed as an ordinal media reference `#2` and routed to `TEXT_RESPONSE` (`Intent.kt:620–623`).
   - `ImageReferentResolver.LEAD` (`VisualReferents.kt:80`) accepts only `[\\p{L}'’]+` (no digits), so `"<Name> 2, фото ..."` fails `isFreshDescription` (`L100–104`).
   - `MultimodalIntentRouter.opensWithNoun` (`Intent.kt:663–668`) drops leading address tokens with `it.startsWith(name.take(3))` against the whole `characterName` instead of tokenizing multi-word names, stopping at word 2 / digits.
   - `MultimodalIntentRouter.questionAfterAddress` (`Intent.kt:357–362`) strips only one whitespace-delimited token (`substringBefore(' ')`), and `MediaAuthorization.isAddress` (`MediaLedger.kt:131–137`) ignores short tokens (`length < 3`) and digits.

4. **Character quality check name-drift detection** ([Runtime.kt](app/src/main/java/dev/flak/ai/domain/character/Runtime.kt))
   - `QualityChecker.check` (`L780–782`) extracts only one capitalized letter-only token after `"Мене звати"` / `"My name is"` / `"I am"` and checks `!character.name.contains(n, true)`. Two multi-word or numbered names sharing a first word (e.g., `"Character 2"` vs `"Character 8"`, or `"Anna Smith"` vs `"Anna Jones"`) fail to flag `name_drift`.

5. **Gender inference name list** ([AdultWordsSection.kt](app/src/main/java/dev/flak/ai/domain/character/AdultWordsSection.kt))
   - `gender` (`L50–59`) splits `c.name` on `[\\s·\\-_(),]+` to read `firstName`, making multi-word strings inside `knownFemNames` (`L24`, e.g., `"character 1"`, `"character 2"`, `"character 3"`) unreachable dead entries.

## Flaky Tests

1. **`AlternativeFlowTest.aRefusedAlternativeSaysItWasTheAlternative`** ([AlternativeFlowTest.kt](app/src/test/java/dev/flak/ai/AlternativeFlowTest.kt#L488-L509))
   - Flaky `StateFlow` collection race: `vm.alternative` transitions through `ChatViewModel.Alternative.Sending` to `null` before the collector coroutine records `Sending` under CI load (`L491-499`). Observed in CI run `46415107159` (passed on rerun).
