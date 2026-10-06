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
