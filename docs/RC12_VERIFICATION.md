# RC12 verification: FlaK 1.0.0-RC-12 (`1.0.0-rc.12` / code 60), 2026-10-05

RC12 contains the global context-pipeline audit and its fixes. Architecture, the defects found and the known limits are in `docs/CONTEXT_ARCHITECTURE.md`.

## Build

- **Source:** `umvkp/flak`, branch `claude/laughing-mendel-j7bwnn`.
  - `a26509d`: context fixes and `ContextPipelineTest`.
  - `5234984`: version bump and release notes. The APK is built from this commit.
- **Signed APK:** `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/FlaK-1.0.0-rc.12-release.apk`
  - SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3`.
  - `apksigner`: Verifies. One V2 signer: GriM v2, certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`.
  - `aapt`: versionCode `60`, versionName `1.0.0-rc.12`.
- **R8 mapping:** `FlaK-1.0.0-rc.12-mapping.txt`, SHA-256 `0cd30cb898173982fbb67f85c1075b5a9c853351f3a67f0b2f0e0cf350b611a6`. It is stored next to the APK, together with `SHA256SUMS.txt`.

## Tests

- **Full JVM/Robolectric suite: 896/896**, 0 failures, 0 errors, 0 skips. JDK 21 is required for Robolectric `sdk=36`.
- **New: `ContextPipelineTest` (14 tests).** Every assertion is made on the body the mock provider received:
  - compaction is the default, and an explicit choice of another strategy is kept;
  - short chat: the system turn comes first, the dialogue is in order and ends with the request;
  - long chat: older turns are compacted, the oldest fact reaches the summarizer, and a covered turn is never sent twice;
  - while compaction is pending, every turn after the cursor is still sent, with no summary request per turn;
  - after an edit, a summary of deleted turns is not sent;
  - the summarizer receives neither stopped reply text nor service blocks;
  - delivered and failed videos appear as `<runtime>` facts, and a runtime block echoed by the model is removed from the stored reply;
  - conflicting memories are dated and listed oldest first, with the rule that the later one is current;
  - a reply stored after the request is not placed in front of it;
  - isolation between chats, characters and a new chat of the same character (history and summary);
  - a model switch keeps the same history and summary;
  - retry sends the request once and leaves out the replaced answer;
  - tool records and failed replies stay out of later turns;
  - an explicit `LAST_N` setting keeps its window and starts no compaction.
- **Adapted to the new batching contract.** `CharacterContinuityTest`: the summary prompt for character and plain chats, and a stale or hanging summary that does not delay the answer, now use one batch of turns. `CharacterSuiteTest.chat()` now skips the background summary request when it picks out the answer request.

## Device: Pixel 10 `58051FDCR006GM`

- **Install.** `adb install -r` over RC11 without clearing data. The on-device APK hash matches; `firstInstallTime` is unchanged at 2026-10-03 21:16. The «Що нового у 1.0.0-rc.12» banner shows the RC12 notes.
- **Live calls.** Text only, with ERNIE 4.5 VL through OpenRouter: about 5 replies plus the background compaction requests. No image or video was generated.

| Scenario | Result |
| --- | --- |
| Long character chat, turn 1. Юлія, about 320 stored messages, never summarized before. | «Контекст запиту»: 80 history messages, 242 older not included, no summary block, 9123 tokens / 107 000. Compaction started in the background with no reported error. |
| Video awareness. Question: «Тобі сподобалось відео, яке ти мені сьогодні надіслала?» | **PASS.** The character confirms she sent a video. RC11 sent that video turn with empty content, so it never reached the model. No `[FlaK…]` text appears. |
| Turn 2. Question: «Нагадай, з чого почалася наша розмова» | **PASS.** The request carries the block «Earlier conversation summary ≈426». The reply refers to the beginning of the conversation (warm messages, then a photo request). 80 messages, 15 older not yet included: compaction was still catching up within its 5-round limit. |
| Turn 3, steady state | **PASS.** Summary ≈421 plus **47** history messages, **0** left out, 8560 tokens. The gap closed, and the request is smaller than in turn 1. The first attempt failed with `NetworkError` after 3 s of waiting for the provider, a real connection drop. «Повторити» then completed normally. |
| Isolation: new chat with the same character | **PASS** for context. «Контекст запиту»: 1 history message, no summary, 0 memories, and no world or scene block from the other chat. The model still invented a «відео з танцюючою твариною» and a «торт», which contradicts the other chat's facts (a lunch, a 5-second video). This shows no leakage; it is ERNIE ignoring the instruction not to invent past events. |
| Stability | No Java crash, ANR or native crash in `dropbox` after the RC12 install. |

## Observations, not changed

- A new chat of a character that has no text model of its own, when no global text model is set, asks the user to «Оберіть текстову модель». This is existing model-resolution behavior (`missingCharacterModelNeverFallsThroughToTheGlobalModel`). ERNIE was selected for that one new chat during the test.
- Character state (mood, relationship, stances) is shared by all chats of a character by design. It appears in the new chat's request as «Current state».
- Known context limits are listed in `docs/CONTEXT_ARCHITECTURE.md`. The main one: the last 4 turns are always kept, even when an oversized attached document pushes them over the budget.

## Open

- On the device: long Project/Agent chats, compaction after an edit, and conflicting memories. These are covered by the tests above but were not reproduced live.
- The RC10 native SIGSEGV did not recur under RC11 or RC12. If it does, use the mapping of the build that crashed.
