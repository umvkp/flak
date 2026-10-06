# FlaK 2.0.0-RC-1 verification (`2.0.0-rc.1` / code 61), 2026-10-06

## Build

- **Source:** `umvkp/flak`, branch `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)). Code state is `2baf645`. The APK was built from `5c117ee` plus the version bump and release notes, which this file's commit records unchanged; the git SHA embedded in the build is `5c117ee`.
- **Signed APK:** `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.1/FlaK-2.0.0-rc.1-release.apk`
  - SHA-256 `d745443aaa876f54dbdcf1bc970709dc096382bcc06a7faf333131167a156841`.
  - `apksigner`: Verifies, V2 scheme. Signer is GriM v2, certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`.
  - `aapt`: versionCode `61`, versionName `2.0.0-rc.1`.
- **R8 mapping:** `FlaK-2.0.0-rc.1-mapping.txt`, SHA-256 `c2a8b64407a6d669388fe53f508e27c79c27d22b873cae81ee62b5a5ed9b73ad`. It is stored next to the APK, together with `SHA256SUMS.txt`.

## Tests

- **Full JVM/Robolectric suite on a Mac with JDK 21:** **941/941**, 0 failures, 0 errors, 0 skips.
- A first run failed only `ProductFeaturesTest.everyReleaseHasNotesAndAChangelogEntryForItsVersion`. The version had been bumped during that run, so the compiled `BuildConfig` was stale. A full re-run with the new version passed.
- This closes the open "fully green run" item of E1. The cloud run had 936/941 because of timing flakiness.

## Install: Pixel 10 `58051FDCR006GM`

- `adb install -r` over the `1.0.0-rc.12`/60 audit build, without clearing data.
- `firstInstallTime` is unchanged (2026-10-03 21:16:04). `lastUpdateTime` is 2026-10-06 06:52:56.
- The on-device `base.apk` SHA-256 equals the release hash.
- Cold start reaches the chat screen. There is no crash or ANR in logcat.
- **«Що нового» was not observed.** The launch used `monkey … 1`, which injects one random event after the start. That event most likely dismissed the dialog, which then counts as seen. The notes and heading match are covered by `ProductFeaturesTest`. Check the notes on the device in Settings → About.

## Not yet done on this APK

- **C3:** device actions in an ordinary chat, a Character chat and an Agent chat.
- **D1:** the rest of `docs/DEVICE_AUDIT_2_0.md`.

Both run on this APK, as the plan requires: one final APK, then one end-to-end device audit. Critical findings would require a 2.0.0-rc.2.

---

# FlaK 2.0.0-RC-2 (`2.0.0-rc.2` / code 62), 2026-10-06

RC2 contains two fixes for defects found by the C3 device audit of RC1. Nothing else changed.

## Build

- **Source:** commit `3b540a0` on `claude/laughing-mendel-j7bwnn`.
- **Signed APK:** `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.2/FlaK-2.0.0-rc.2-release.apk`
  - SHA-256 `9e15f29181b2f82b1fb7ab472313df2b3ffc510bd2392e0437f5b99da5c12a12`.
  - Signed with GriM v2 (V2 scheme), certificate `ca144524…f8a4`.
  - `aapt`: versionCode `62`, versionName `2.0.0-rc.2`.
- **R8 mapping:** SHA-256 `5df54da89e4309649042e690ea92e67520abf009e715503ec3c923b7edaa4e18`.
- **Tests:** full suite **943/943** (JDK 21, Mac).
- **Install:** `adb install -r` over RC1, data preserved (`firstInstallTime` 2026-10-03). The on-device hash matches. «Що нового у 2.0.0-rc.2» appeared at the first launch.

## C3: device actions on Pixel 10 (RC1 install, re-checked on RC2)

Model: DeepSeek V4.1 Flash (OpenRouter), chosen per chat.

| Owner | Scenario | Result |
| --- | --- | --- |
| Ordinary chat | «Постав таймер на 2 хвилини» → card «Таймер · 2 хв» → «Запустити» | **PASS.** `ACTION_CONFIRMATION_CONFIRMED`; the Clock shows a running timer; the reply «запущено» came only after the result. |
| Character (new test character «Тест Аудит») | Device-action group off (the default) | **PASS by design.** No device tool is offered, so nothing is executed. The model said it has no such tool. Groups are opt-in per character. |
| Character, Timers group on | Request → Back and scrim tap do not dismiss the card → «Скасувати» | **PASS.** `DECLINED`; card «скасовано»; neutral reply; no timer started. |
| Character, Timers group on | Repeat → «Запустити» | **PASS.** `CONFIRMED`; the timer runs; «Готово» only after the result. |
| Agent (new test agent «Тест Агент», Alarms group on) | «Постав будильник на 10:00» → «Встановити» | **RC1: FIXED in RC2.** The alarm was created (the system's next alarm became 10:00), but the agent was told `OPENED_UI … cannot verify` and asked the user to confirm it in Clock. **RC2: PASS.** The reply says the system confirms the 10:00 alarm; the card status is «виконано». |
| Tools sheet | Subtitle under «Модель чату» | **RC1: FIXED in RC2.** It read «DeepSeek: DeepSeek V4.1 Flash»; it is now «DeepSeek V4.1 Flash». |

Per the user's instruction, the remaining tests use an alarm at 10:00, not timers. The timer the character started was stopped before it rang.

## Animation and transition audit (RC1, Pixel 10)

Each scenario was measured with `dumpsys gfxinfo` (reset before, report after). Openings were also recorded with `screenrecord` and checked frame by frame for jumps, flicker or overlap.

| Scenario | Janky frames | p90 / p99 | Visual |
| --- | --- | --- | --- |
| Drawer open/close ×3 | 0.00% | 7 / 8 ms | PASS |
| Chat ⋮ menu ×3 | 1.29% | 7 / 19 ms | PASS |
| Tools sheet ×3 | 1.01% | 6 / 19 ms | PASS |
| Attach sheet ×3 | 0.87% | 6 / 17 ms | PASS |
| Tools sheet with the keyboard visible, ×4 recorded | 1.69% | 11 / 46 ms | **PASS.** The keyboard hides and the sheet rises within about 0.1–0.2 s, with no overlap or jump. A first run looked delayed, but the delay was caused by `uiautomator dump` running at the moment of the tap. |
| Tools → model picker; fling ×6; close | 0.28% | 7 / 10 ms | PASS |
| Rapid double or triple taps on Tools and ⋮ | 2.06% | 7 / 29 ms | **PASS.** Only one sheet or menu opens. |
| Library: tab swipes, scroll, Back | 1.24% | 7 / 21 ms | PASS |
| Long chat (about 320 messages), fling ×9 | 0.08% | 6 / 9 ms | PASS (scroll only; nothing sent) |
| Send, then a streaming answer («Пише… · Міркую…» → text) | 0.29% | 6 / 8 ms | **PASS.** No flicker; the bubble grows without a layout jump. |
| Confirmation sheet (device action) | n/a | n/a | **PASS.** It opens over the chat; Back and scrim taps do not dismiss it. |

- **Back from chat:** «needs two presses» was an adb artifact. `am start -n` without the LAUNCHER category created a second `MainActivity`. Notifications use `SINGLE_TOP`; a launcher start resumes the single instance.
- **Not run:**
  - Photo generation: the user's Photo module is off and the user's settings are not changed.
  - Video generation: paid, not authorized.
  - Rotation between loading and result: it needs a change of the system rotation setting, which was not made.

## Open

- **D1:** the rest of `docs/DEVICE_AUDIT_2_0.md` (Settings sections, character tabs, Deep Research, Usage, Connectors, notifications, app lock).
- **Test data left on the device:**
  - character «Тест Аудит» and agent «Тест Агент» with their chats;
  - the 10:00 alarm. It may exist twice, from the RC1 and RC2 checks.
