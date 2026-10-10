# Chat UI stabilization (FlaK 3.0, from rc.10)

Working plan; each step is done only with evidence (test or Pixel 10). No Full Stabilization Audit.

## 0. Close the cost audit (rc.10)
- [x] Yulia's 16,022-token request rebuilt from a backup and broken down (instructions 58%, profile 12%, history 14%, tool schemas 7%).
- [x] session_id present in the real request; Ember-1 caching works historically (164/408 hits); not yet confirmed with session_id (needs two turns < 10 min apart).
- [x] Seedream prompt contradictions found and fixed (avoid list, «visibly differ», «shot from t», action = pose).
- [x] rc.10 build, full suite (1398/1398), push.

## 1. Reproduce on Pixel 10 (screen recordings, no paid calls unless approved)
- [x] Gboard open: the end of a reply covered by a dark area above the composer — the opaque jump-button strip (reproduced in Yulia's chat).
- [x] First message in a new chat: message under the top bar, screen empty to the composer — top-aligned list (recording).
- [x] Composer bottom menu: the Tools sheet height frozen at the collapsed layout; presets cut (user confirmed this is the bug).
- [x] Jump-to-latest: shows only after leaving the end; floats above the composer.

## 2. Map every mechanism that moves the list (one table: who, when, what)
- requestScrollToItem in composition (send), glideTo/animateScrollBy, follow flag, atBottom, FAB, restore after viewer, IME padding, composer height, backdrop strip, contentPadding, reverseLayout, keys.
- Find conflicts: two owners of the same offset, padding that changes with the FAB/IME, keys that change.

Result of step 2: seven scroll owners (restore, pin in composition on Send, glideTo, notification focus, repin on composer size, jump button, user drag). None of the reported defects came from them competing; the causes were layout: list alignment, an opaque overlay not counted in the list's bottom padding, a frozen sheet height. A larger scroll refactor was not needed for these defects.

## 3. Refactor to one owner (rc.13, done)
- [x] `ChatScrollController` (`ui/chat/ChatScroll.kt`) owns every move of the list: follow flag, pin of the user's message in composition, glide to a new reply row, notification focus, repin after the composer resized, «До останнього», restore after the viewer, saved viewport. `ChatScreen`/`MessageList` only call it; the follow flag is no longer a MutableState passed between composables.
- [x] Defect found while moving it: a drag during the glide cancelled `animateScrollBy`, the effect ended with its target still set. Glides now run under `collectLatest` and always clear their own target.
- [x] One bottom inset (ime ∪ navigation bars on the outer column) was already in place; the FAB is derived from the list state (`showJump`); no in-input mode card inside the composer (see §6).
- Design, animations and behaviour unchanged.

## 4. Regression tests (positions, not presence)
- [x] `ChatScrollControllerTest` (7): a drag leaves the end and a reply never steals the reading position; the user's own message is at the end in every frame it is laid out; a reply row glides into view while following; a drag during a glide clears it; jump returns and follows; a saved viewport comes back on the same item; focus on an older item without following.
- [x] Existing: `SendScrollUiTest` (every frame, keyboard open, quick sends), `JumpToLatestClearanceUiTest`, `ChatScrollEffectGuardTest`, `ChatSurfaceRc6Test`, `ImeSafeMenuTest`, `LandingModesTest` (composer height equal in every mode).
- First message, short/long chats, streaming, rapid sends, chat switch, IME open/close, mode switch, state restore, FAB, menu.
- Make SendScrollUiTest deterministic in CI (failed in CI №… for rc.9, passes locally).

## 5. Pixel 10 device audit (rc.10, 2026-10-10)
- [x] First message, new chat, Gboard open (recording): sits on the composer; writing row glides in; reply grows upward.
- [x] Second message after a reply (recording): no jump. A send while a reply streams is not possible (Send is Stop).
- [x] Gboard closed: last reply above the composer. Chat switch and back: opens at the end. App relaunch: restored at the end.
- [x] Jump button with Gboard: no dark block; tap → end, button gone.
- [x] Tools: all seven presets and Deep Research in view; collapse returns to the compact sheet.
- [x] Image mode from Tools: chip with the generator, ✕ exits; a generator chosen in chat settings keeps chat mode.
- Open: SendScrollUiTest failed once in CI (rc.9 push) and passes locally (3/3); watch CI.

## 6. Mode card regression (rc.13)
- The in-input «Зображення · Seedream 4.5 ✕» card was removed in the 1.0 chat/image pass (`docs/CHAT_IMAGE_DEFECTS_HANDOFF.md` block 2) and came back in 3.0 rc.4 (`b56b1f9`, start-screen modes looked dead). Its guard only checked one content description («Вимкнути Зображення»), so the new card's different description passed. Removed again; the mode shows on the highlighted Tools button (state description), the hint and the Send glyph; the Tools radio leaves it. `LandingModesTest` now checks the composer height and any « · » text inside it.

## 7. Pixel 10 (rc.13, 2026-10-10)
- [x] Send with Gboard open (screen recording, frame sheet): the message appears above the composer, the thread glides up, «Пише…» row under it; keyboard stays.
- [x] Drag up → «До останнього»; tap → end, button gone. App reinstall + relaunch → chat at its end.
- [x] Seedream 4.5 picked by hand: no card in the field; Tools button highlighted, hint «Опишіть зображення»; the Tools radio leaves the mode.
