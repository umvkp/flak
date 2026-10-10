# Chat UI stabilization (FlaK 3.0, from rc.10)

Working plan; each step is done only with evidence (test or Pixel 10). No Full Stabilization Audit.

## 0. Close the cost audit (rc.10)
- [x] Yulia's 16,022-token request rebuilt from a backup and broken down (instructions 58%, profile 12%, history 14%, tool schemas 7%).
- [x] session_id present in the real request; Ember-1 caching works historically (164/408 hits); not yet confirmed with session_id (needs two turns < 10 min apart).
- [x] Seedream prompt contradictions found and fixed (avoid list, «visibly differ», «shot from t», action = pose).
- [ ] rc.10 build, full suite, push, report.

## 1. Reproduce on Pixel 10 (screen recordings, no paid calls unless approved)
- [ ] Gboard open: the end of a reply covered by a dark area above the composer (MiniMax-M3).
- [ ] First message in a new chat: content jumps too high, empty space above the composer.
- [ ] Composer bottom menu during/after choosing an image generator; mode switches by itself.
- [ ] Jump-to-latest button: when it shows, what it covers, where it scrolls.

## 2. Map every mechanism that moves the list (one table: who, when, what)
- requestScrollToItem in composition (send), glideTo/animateScrollBy, follow flag, atBottom, FAB, restore after viewer, IME padding, composer height, backdrop strip, contentPadding, reverseLayout, keys.
- Find conflicts: two owners of the same offset, padding that changes with the FAB/IME, keys that change.

## 3. Refactor to one owner
- One scroll controller (follow / not follow, one place that scrolls), one bottom inset (composer + IME), FAB derived from list state only, menus anchored outside the list.
- Keep design, animations and behaviour.

## 4. Regression tests (positions, not presence)
- First message, short/long chats, streaming, rapid sends, chat switch, IME open/close, mode switch, state restore, FAB, menu.
- Make SendScrollUiTest deterministic in CI (failed in CI №… for rc.9, passes locally).

## 5. One Pixel 10 device audit of Chat UI, then rc.11, docs, push.
