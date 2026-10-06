# FlaK 2.0.0-rc.8: natural reply length for characters (2026-10-06)

## Question

After the latest changes, character replies grew longer, kept coming back to older topics and said one thought in several ways.

## Prompt before and after

The request of the user's real character was read on Pixel 10 through Профіль → Стан → «Переглянути ефективний контекст». The user's chats run on ERNIE 4.5 VL, a model without tool calling. For such a model, the RC7 code sends no capability block, so the request differs from the pre-RC4 request only by the web-knowledge block, and only when the turn matches a fact. The growth came from per-character data that travels in every request.

| Part of `system` (tokens) | RC7 | RC8 |
| --- | --- | --- |
| Custom instructions | 3750 | 3750 |
| Profile | 704 | 704 |
| **Current state** | **1456–1580** | **719** |
| Boundaries in the state | 12 | 7 |

Causes:
1. **Reworded duplicates.** The extraction model words a stance topic afresh every time, and `StanceBook.sameTopic` needed a near-exact match. Five of the twelve boundaries repeated another one in different words.
2. **History in every turn.** Boundaries never expire, and each one carried its full «changed from …; because …» history in every request. The character got the same thought several times and answered at length.
3. **Open topics on one everyday word.** An old question («did you eat today?») came back on the single word «сьогодні», and the character asked it again.

## Fix (no truncation, no length rule)

- `StanceBook.sameTopic` compares word stems without filler words, so a reworded topic updates the same stance. `StanceBook.distinct` puts one stance per subject into the request: the newest one. Stored duplicates fold at the next state update.
- The «changed from» history is shown only within the session of the change (`TRANSITION_HOURS` = 6).
- An open topic returns when the turn shares at least two words with it, or half the words of a short topic.
- Instructions, profile, canon, memories, relationship, and the content of every distinct stance are unchanged. No sentence or token limit and no style rule were added.

## Regression tests (995/995)

- `CharacterContinuityTest.aRewordedPositionTravelsOnceAndAnOldChangeIsNotRetold` checks that:
  - three reworded pairs travel once, with the newest position of each;
  - every distinct stance stays;
  - an old change is not retold and a recent one is;
  - there is no reply-length rule.
- `CharacterContinuityTest.aRewordedTopicUpdatesTheSamePositionButUnrelatedOnesStaySeparate`
- `ContextIsolationTest.anOpenLoopDoesNotComeBackOnOneEverydayWord`

## Pixel 10

**Setup.** New chats with the real character on RC7 and RC8, on ERNIE, DeepSeek V4.1 Flash and Trinity Large Thinking. Each chat had three lines:
1. greeting;
2. «Як ти там?»;
3. «Трохи втомився сьогодні».

Three lines are below the memory-extraction threshold, so the runs added no memories. All 9 measurement chats were deleted afterwards.

**Results.**
- On every model and both builds, replies to short lines were 1–4 sentences.
- **DeepSeek on the RC8 build without the open-topic fix** answered «втомився сьогодні» with the old «did you eat» question again. On the final RC8 it answered «Іди сюди, Мась. Нічого поки не пояснюй, просто відпочинь.»
- **Trinity** stays generic on every build, as in `docs/RC7_VOICE_VERIFICATION.md`, and returned one empty response on RC8.
- **Limit.** One run per model is not a statistical length measure. The prompt-side cause is removed and pinned by tests; long-chat behaviour depends on the conversation itself.

**Build:** final RC8 APK SHA-256 `6982bbe781fd4d5d760b36a60cc13b319655dc58467921ddc6b699cbdda6fc04`, GriM v2, installed over data. An earlier RC8 build with the stance fix only was installed for the measurement and replaced.
