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

## 3. Refactor to one owner
- One scroll controller (follow / not follow, one place that scrolls), one bottom inset (composer + IME), FAB derived from list state only, menus anchored outside the list.
- Keep design, animations and behaviour.

## 4. Regression tests (positions, not presence)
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
