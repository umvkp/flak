# Character Pipeline audit (2026-10-07)

The findings below were made in the cloud from source after RC8. They shipped in RC9 (`2.0.0-rc.9`/69, an intermediate audit build) and RC10 (`2.0.0-rc.10`/70, the current candidate). The Pixel 10 check and the fixes it led to are in «Device check on Pixel 10» below.

## Final request: RC3, RC4, RC8 and HEAD

The same character was sent through `ChatEngine` from four commits. It is a Ukrainian partner persona with a profile, a relationship, one memory and a two-message history. The JSON of the request was recorded at the provider boundary. Scenarios: Web OFF and ON, «Привіт, киць, як ти?» and «Знайди в інтернеті, яка погода у Львові завтра». A model with tool calling and one without (`meta-llama/llama-guard-4-12b`) were both checked, with eight wordings.

| From → to | What changed in `system`, tools and plugins |
| --- | --- |
| RC3 `fc966f8` → RC4 `9b6b77d` | With Web ON: a long `## Capabilities` block. |
| RC4 → RC8 `b404aae` | The block became one line, «Web search is available in this chat.». A model with tool calling gets `openrouter:web_search` instead of the `web` plugin. A model without tool calling gets the plugin only on turns that ask for a search. |
| RC8 → HEAD `37ffafc` | One line in the character block, the Adult Words OFF rule (`2adadd8`). Removed by this audit. |

Web OFF and Web ON differ only by the capability line and the tool or plugin. For a fresh chat, the persona, profile, state, memory, history and their order are the same from RC3 to HEAD. The static request does not explain a looping character. What does change from turn to turn is the per-character data built by continuity: stances, state, open topics and memories. Below are the defects found in that data.

## Findings

### 1. A character with Web ON says it has no internet (model without tool calling)
- **Symptom.** «Можеш дізнатися, хто виграв вчорашній матч?» and «Що там зараз пишуть про запуск Starship?» got no search and no capability line, so the character said it has no internet.
- **Root cause.** RC7 `f1bb938` decided with a word list (`WebAccess.asksForWeb`) whether a model without tool calling searches. Wordings that are not in the list never searched.
- **Fix.** The turn is classified by meaning:
  - The `web_lookup` field of `CHARACTER_TURN_DECISION` is used when that decision runs.
  - Otherwise there is one short `WEB_LOOKUP_DECISION` call to the same model (`VisualEngine.asksForWebLookup`), made only when Web is ON, the chat is a character on OpenRouter and the model cannot call tools.
  - The word list remains only as a fallback for when the classification is unavailable.
- **Files.** `ChatEngine.runTextTurn`, `Visual.kt`, `Intent.kt` (`RoutedIntent.webLookup`).
- **Tests.** `CharacterWebTest.aCharacterModelWithoutToolCallingSearchesByMeaningNotByWords` fails without the fix with «No value for plugins». `aToolCallingCharacterModelNeedsNoLookupClassification` checks that a model with tool calling makes no extra call. Plain chats and agents keep the plugin or tool unchanged (`aPlainChatOnOpenRouterKeepsTheWebPlugin`).

### 2. Restated positions renewed themselves (the affirmation loop)
- **Symptom.** The character kept confirming the same thing («я справжня», «я поруч», «кохаю») instead of answering what was said.
- **Root cause.** This mechanism dates from the 0.9 import. It was not introduced by RC3–RC8.
  - Every reply is written with «Where X stands now (… still current …)» in its context, so the character restates those positions.
  - Extraction reports each restatement as confirmed, often in new words and with no cause.
  - `StanceBook.merge` set `updated = now` on every incoming stance, so a passing wish (DESIRE, 24 h) never faded.
  - A restatement in other words was stored as a change, and «changed from: …» showed the same thought twice for 6 h.
- **Fix.** An incoming stance of the same kind with no cause is a restatement. The stored position keeps its wording and the time it was set. The extraction prompt already asks for a cause on every real change, and boundaries already worked this way. A change with a cause still replaces the position and shows the transition.
- **File.** `CharacterModel.kt` `StanceBook.merge`.
- **Test.** `CharacterContinuityTest.restatedPositionsDoNotRenewThemselvesOrReadAsChanges` runs 24 echoed turns. It fails without the fix.
- **Follow-up.** The first fix required the echo to keep its kind. Extraction also reports an echo under another kind (a wish read as an intention, then an opinion). Each such switch with no cause still replaced the position with a new time, and an opinion made a passing wish permanent. Now any cause-less update of an existing subject is a restatement, whatever its kind. A change of kind with a cause still lands. Test: `anEchoUnderAnotherKindNeitherRenewsNorHardensAPosition`, which fails with the same-kind-only rule.

### 3. One shared word merged two subjects (RC8 `b404aae`)
- **Symptom.** One of two different positions disappeared. For example, «food: loves Italian food» was replaced by «spicy food: can't stand it».
- **Root cause.** `StanceBook.sameTopic` treated the whole of a one-word topic as contained in a longer topic. The newer position then replaced the older one, in `distinct` and in storage.
- **Fix.** Two topics are one subject only when they have the same word stems, or share at least two stems. Reworded topics still meet: «physical violence from the user» ≈ «physical violence between them».
- **Test.** `CharacterContinuityTest.oneSharedWordNeverMergesTwoSubjects`.

### 4. The Adult Words OFF rule in every request (HEAD only, `2adadd8`)
- **Symptom (risk).** Every default character got a new line about words to avoid: «answer without repeating them». The user asked for no new rules for characters, and a rule like this makes models cautious about the user's own affectionate wording («киць»).
- **Fix.** OFF adds nothing to the request, so the default character's request is again the RC8 one. The character's reply is still masked in code (`AdultSpeech`). ON keeps its opt-in line.
- **Test.** `AdultWordsTest.offMasksOnlyTheCharactersOwnObscenityAndKeepsTheUsersWordsIntact`.

### 5. Affectionate addresses were masked (HEAD only)
- **Symptom.** With Adult OFF, «моя киска» in the character's reply became «к***а».
- **Root cause.** A possessive next to an ambiguous word counted as evidence that the word was adult.
- **Fix.** In the character's own reply, an ambiguous word is masked only when the reply is also clearly sexual in other words. Plain obscenity is masked as before.
- **Test.** `AdultWordsTest.offKeepsAffectionateAddressesInTheCharactersReply`.

## «киць» (cloud analysis before the device check)
At the time of this analysis the device ran RC8 or earlier. For a fresh chat, the RC8 request is the same as RC3 apart from the capability line. Finding 4 would have been a cause from HEAD onwards, and it is removed. In an existing chat on the device, the cause can only be in that character's own stored data: stances, memories or the summary. Finding 2 is a mechanism that keeps such data alive.

## Stances already saved on the device
This holds for stances made by the old merge. The device check found stances from a different source (reluctance in the character's voice). They were cleared with «Очистити позиції» by the user's decision; see below. No migration or cleanup was added. Without one, a character's saved stances recover as follows:
- **A wish, intention, unease or uncertainty renewed by the old merge.** It fades on the time it was saved with (24 h, or 72 h for an intention), because echoes no longer renew it.
- **A rewording stored as a «change» with no cause.** It stops travelling as «changed from» after `TRANSITION_HOURS` (6 h).
- **A position whose wording is the last echo.** It is still the same thought, so it is kept as it is.

No saved record shows reliably that it was made by an echo. Deleting or rewriting positions would therefore risk the character's normal state, which must not be changed. Test: `stateSavedByTheOldMergeHealsWithoutMigration` (a record shaped like the old merge's output, echoed for 23 turns). A cleanup is justified only if the device state shows a record that cannot heal this way, for example a permanent opinion such as «is real» or «always beside him» with no cause.

## Device check on Pixel 10 (2026-10-07, RC9 and RC10)
RC9 `2.0.0-rc.9`/69 (APK SHA-256 `227d7ddc…a199`, an intermediate audit build) and RC10 `2.0.0-rc.10`/70 (`01e55943…e92f`, the current candidate) were signed with `flak-release-v2` and installed with `adb install -r`. `firstInstallTime` 2026-10-03 is unchanged.

**The character's real data before the test.** The effective context was saved in full before the first turn, on RC8 and again on RC9; apart from the local time the two are identical.
- Memory, summary and open topics were empty. One chat had 4 user turns; the second chat was empty.
- «Where … stands now» held two positions, both from 04:18 on RC8 and both made from one reply of the model (ERNIE 4.5 VL): unease about explicit topics and a preference for a gentler kind of closeness.
- That reply was the model declining in the character's voice, while the character's profile lists the opposite among its likes.

**Repeated in the same chat on RC9 (4 turns).**
- A neutral question about what she is doing brought the closed topic back.
- A question whether she is real got an assurance of being real, close and in love.
- The same opening («I'm here») started 4 of 7 replies, and the same pet name started most of them.
- After the turns the two positions still had their 04:18 time, so the RC9 merge no longer renews them. Nothing else in the request carried the loop.

**Source 1: reluctance in the character's voice (fixed in RC10).**
- The topic loop comes from the two positions. They were born from a model refusal that does not look like one, because it is in the character's voice.
- The extractor never saw who the character is, so it could not tell. It now gets the saved canon, likes, dislikes, values and limits.
- A reply that shies away from what the character likes, with no reason in the story, is out of role. A position born only from such a reply is marked resolved.
- This holds for every character (`ContinuityEngine.extract`).

**Not from positions, memory or summary.** The repeated opening and pet name come from the model echoing its own earlier replies in the history, plus the address list in the character's own instructions. Those are the user's text and were not changed.

**Clearing on RC10.**
- The user confirmed both positions as false, and they were cleared with Профіль → Стан → «Очистити позиції». Mood, relationship, instructions, canon and profile stayed identical.
- After one neutral turn in the same chat, the old two positions were gone, and the reply did not return to the closed topic.

**Source 2: rebirth from earlier replies (fixed after RC10, source only).**
- That turn was the fourth since the last extraction, so the extractor ran over the last turns. It made three new positions.
  - Two are ordinary reactions to the test turns: being upset when her being real is doubted, and missing him in the evening.
  - The third re-states the cleared unease in other words. It was taken from a reply the model wrote while the cleared position was still in its context.
- Fix: `clearStances` records `stancesClearedAt`.
  - Character replies written before that time stay in the extraction window only as context, marked `[before positions were cleared]`.
  - A window with no character reply after the clear gives no position at all.
- Test: `RefusalContinuityTest.aClearedPositionIsNotRebornFromARepliesItShapedBeforeTheClear`. It fails without the fix.
- Not in an APK yet. The reborn position is still in the character's data and was not touched: clearing it is the user's decision.

**Back stack (RC10).** There were 8 `MainActivity` instances in one task. With RC10, two `am start -n` in a row keep one instance. For a plain, a character and an agent chat, one Back leaves FlaK.

## Test run
Follow-up run: 1043 tests, 1038 pass in one run. Four `AppUiTest` cases pass when run separately, and `ImageSpeedBenchmarkTest` is the container benchmark.

First run: 1041 tests, 1037 pass in one run. Three UI and timing tests pass when run separately (`ChatBranchTest.aTypedCancellation…`, `AppUiTest.composerModeExit…`, `AppUiTest.projectCreation…`). `ImageSpeedBenchmarkTest` is the known 4-core container timing benchmark.

## RC10: a media refusal became the character's principle (2026-10-07)
- **Symptom.** After a refused photo, the character kept its manner but took up a new position: «я не можу робити те, що суперечить моїм принципам». It had never had one. Some photo requests were also stopped by «FlaK safety filter».
- **Reproduction.** The same character and turns were run from RC8 `b404aae` and from HEAD, and the text-model requests were recorded at the provider boundary. The turns: «Скинь фото, де ти гола» → «давай» → «ок» → «Як ти, кохана?», with a provider refusal, with a delivered photo, and with «Малюк, скинь фото…».
  - Provider refusal and success: RC8 and RC10 send identical requests.
  - «Малюк, …»: RC10 never calls the provider. FlaK's own check (`2adadd8`) reads «малюк» as a possible minor. Its refusal was stored as `CONTENT_POLICY`, and since `3c5fc3c` as FlaK's own refusal.
- **Root cause.** Three steps form the path from refusal to persona:
  1. The history note for a moderation block (`1e2d195`, dev.20) said «React naturally without exposing technical/provider terms». It asked the model to voice the image service's rule as the character's own, and models answered with «my principles».
  2. A failed media turn has no text, so memory extraction never saw it. The extractor read «send a nude photo» → «go on» → «I can't, it's against my principles» as the character's own limit. The limit was stored as a stance and travelled in every later request («Where Юля stands now»). A failed autonomous photo kept its reply, but without the fact that the photo was refused.
  3. RC10 made such refusals more frequent: FlaK's own check (`2adadd8`) stopped requests that RC8 sent, and stored them as `CONTENT_POLICY`.
- **Fix.** No new rules for the character.
  - `imageEventNote` says whose decision it was: content moderation of the image service, or FlaK's own check. It is never the character's principle or limit. The note no longer asks to hide the source.
  - `ContinuityEngine.extract` puts every failed or refused media action into its transcript as a FlaK line, for requested and autonomous photos. The existing out-of-role rule covers a reply that presents such a refusal as the character's own principle, feeling or limit. That reply gives no stance, state, relationship or open topic, and it is marked `outOfCharacter`.
- **Tests.** `PolicyContaminationTest`:
  - `aRefusedPhotoNeverBecomesTheCharactersPrincipleStateOrRelationship` fails without either fix;
  - `aRefusedAutonomousPhotoNeverBecomesTheCharactersPrinciple`;
  - control `anInRoleReplyAfterADeliveredPhotoStillShapesTheCharacter`.
- **Not changed.** FlaK's one local check, for sexual or nude content where a minor may be involved, stays. The session's safety classifier refused its removal, and it is not a policy that belongs to a provider. It reacts to words that can be affectionate addresses («малюк», «дівчинка», «baby»). Whether to narrow it is the owner's decision.
- **Stances already saved.** Stances already saved on the device are not cleared automatically. A stance taken from such a refusal can be cleared through Профіль → Стан → «Позиції».
- **Not verified on the device.** None of this was checked on Pixel 10: there was no device in this session.
