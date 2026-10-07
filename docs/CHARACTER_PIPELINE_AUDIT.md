# Character Pipeline audit (2026-10-07)

Source only, after RC8. Nothing here is in an APK, and nothing was checked on Pixel 10: this session runs in the cloud, without the device or an OpenRouter key.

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

## «киць»
The device runs RC8 or earlier. For a fresh chat, the RC8 request is the same as RC3 apart from the capability line. Finding 4 would have been a cause from HEAD onwards, and it is removed. In an existing chat on the device, the cause can only be in that character's own stored data: stances, memories or the summary. Finding 2 is a mechanism that keeps such data alive.

## What is still needed from the device
The exact cause on the user's character can be confirmed only from its real request, through Профіль → Стан → «Переглянути ефективний контекст» (AGENTS rule). Check its «Where X stands now» list for restated positions about being real, being close or love, then retest on a new RC.

## Test run
Full JVM/Robolectric suite: 1041 tests, 1037 pass in one run. Three UI and timing tests pass when run separately (`ChatBranchTest.aTypedCancellation…`, `AppUiTest.composerModeExit…`, `AppUiTest.projectCreation…`). `ImageSpeedBenchmarkTest` is the known 4-core container timing benchmark.
