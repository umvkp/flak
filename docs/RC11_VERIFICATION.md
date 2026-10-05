# RC11 verification — FlaK 1.0.0-RC-11 (`1.0.0-rc.11` / code 59), 2026-10-05

## Build

- Source: `umvkp/flak`, branch `claude/laughing-mendel-j7bwnn`, built from commit `dbdfd13` (on top of `e208c66`; `776e803` bumps the version, `b3936b9` and `dbdfd13` are the device-found fixes below). Documentation-only commits follow; they do not change the APK contents.
- Signed APK: `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/FlaK-1.0.0-rc.11-release.apk`
  - SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, 9.0 MB.
  - `apksigner verify`: Verifies; one V2 signer, `CN=FlaK, OU=Android Release, O=GriM, L=Kyiv, ST=Kyiv, C=UA`, certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4` (external GriM v2 key `FlaK-release-v2.jks`, alias `flak-release-v2`; no debug fallback).
  - `aapt dump badging`: `dev.flak.ai`, versionCode `59`, versionName `1.0.0-rc.11`, compile/target SDK 37.
- R8 mapping for this exact build: `.../releases/FlaK-1.0.0-rc.11/FlaK-1.0.0-rc.11-mapping.txt`, SHA-256 `becadbbfb0d39e799ada555b7b0541aefedbc1c98780769c9e9a4c8c6c4fc70b`. Both hashes are in `SHA256SUMS.txt` next to them. Keep the mapping with the APK for any future tombstone/stack trace.
- Two interim RC11 builds (from `776e803` and `b3936b9`) were installed on the Pixel only during this verification and were never distributed; the APK above replaces them.

## Tests

- Full JVM/Robolectric suite at `dbdfd13`: **882/882**, 0 failures/errors/skips (880 before this session + `RecoveryRetryNoticeTest` + `CharacterVideoTest.theProfileVideoModelIsTheCharacterChatsVideoChoice`; `CharacterVideoInputTest` first-frame case extended).
- Environment note: Robolectric runs `sdk=36`, which needs **JDK 21**. Under JDK 17 every Robolectric class fails with `Android SDK 36 requires Java 21` (68 failures, not a code defect). Release builds work with JDK 21 too.
- The earlier container-only failures (`ImageSpeedBenchmarkTest`, two `AppUiTest` cases) all passed on this Mac.

## Installation (Pixel 10 `58051FDCR006GM`, Android 17 `CP3A.260905.009`)

- Before: `1.0.0-rc.10`/58, installed APK SHA-256 `3de775542f6223c8c365305fd65cd4ea0b91a45699babc1d08f959a6260be0ba`.
- `adb install -r` without clearing data. After: `1.0.0-rc.11`/59, the on-device `base.apk` SHA-256 matches the signed APK above. `firstInstallTime` stays `2026-10-03 21:16:04`. Character chats, photos, settings and an unsent draft survived both updates. The Room v21→22 migration ran on the real data: the existing character opens with the «Відео» tab and video enabled by default.

## Device results

Paid calls were limited to the minimum the user authorized. Text routing/replies used ERNIE 4.5 VL; images used Seedream 5.0 Pro / FLUX.2 Klein 4B; videos used Seedance 2.0 Mini (rejected by the provider) and Wan 2.7.

| Area | Result |
| --- | --- |
| Stop during photo, request already at the provider | PASS. In the character chat, "Send me a selfie photo of you at home" was routed to `CHARACTER_PHOTO` (Seedream 5.0 Pro). Stop at «Очікую відповідь генератора… · 9 с» logged `PROVIDER_REQUEST_CANCELLED phase=PROVIDER_WAIT` → `JOB_FAILED state=RECOVERY_REQUIRED`. Card: «Статус фото на сервері невідомий»; auto-retry disabled. No crash. |
| Stop during photo, before sending | PASS. Stop right after routing: `IMAGE_PREPARATION_CANCELLED phase=PREPARING` → `JOB_CANCELLED`, card «Створення зображення зупинено» with «Повторити». |
| Retry after Stop | PASS. «Повторити» on the cancelled card: `JOB_RETRY attempt=2`, delivered with FLUX.2 Klein 4B (`COMPLETED_WITH_IMAGE`, about 43 s provider wait). |
| «Змінити генератор» | The picker opens and the chosen generator (FLUX.2 Klein 4B) becomes this chat's image model; the next photo and the retry used it. On a `RECOVERY_REQUIRED` card the engine refuses a blind re-send by design (`NetworkFailureTest`, `BackgroundExecutionTest`) and posts the reason. The success path from a provider-error card was not reproduced: no provider error occurred naturally. |
| **Defect found → fixed** | «Повторити» on the `RECOVERY_REQUIRED` card did nothing visible because `retryPhoto` dropped the refusal. Fixed in `b3936b9`: the reason is posted («Попередній запит міг бути прийнятий генератором…»), and no request is sent. Rechecked on the final APK. |
| `[FlaK delivered…]` leak | PASS for the new turn. After the delivered photo, "Nice photo, what are you cooking today?" got a normal in-character reply with no `[FlaK` text in the UI. The user asked not to search older history. |
| Character video: profile tab | PASS. «Відео» tab: toggle, model list from the catalog's video models, and duration/quality/aspect chips that change with the selected model (Seedance 2.0 Mini: 4–8 s, 480p/720p; Wan 2.7: 2–10 s, 720p/1080p). Settings persisted. |
| **Defect found → fixed** | «Надішли мені відео на 5 секунд» answered «Оберіть модель відео» although the profile had a model. `OwnerInfo` carried only the character's text/image models to the composer. Fixed in `b3936b9` (+ regression test). |
| **Defect found → fixed** | The next attempt failed before any provider call with «Внутрішня помилка FlaK — Ця відеомодель підтримує лише один кадр, але персонаж має кілька активних референсів». OpenRouter `/videos/models` lists no model with `input_references`, only `first_frame` (some also `last_frame`). So any character with more than one reference could get no video at all. Fixed in `dbdfd13`: the PRIMARY-first reference is the first frame. An image attached to the request that competes with it is still refused. |
| Character video: direct request + duration | PASS on the final APK with Wan 2.7: `VIDEO_INPUT_READY references=1 appearanceInjected=true transport=FIRST_FRAME` → `JOB_COMPLETED` in about 96 s. The player shows **0:05** (the requested 5 s beat the profile default of 4 s), 9:16, with the character's appearance. |
| Character video: provider moderation | Seedance 2.0 Mini returned HTTP 400 `InputImageSensitiveContentDetected.PrivacyInformation` ("may contain real person") for the photoreal reference frame. This is ByteDance policy, not a FlaK defect. The card reads «OpenRouter відхилив запит» with details and «Змінити модель». |
| Stability | No Java crash, ANR or native crash in `dropbox` after 15:04 (RC11 install). The three `SIGSEGV` entries of 2026-10-05 (10:00, 11:03, 13:11) are all from RC10 before this install. |

## Observations not changed (no user-visible defect)

- A definite HTTP 400 at video submit is stored as job state `RECOVERY_REQUIRED` (`ChatEngine.generateVideo`: SENDING with no remote id), although nothing was accepted. The card is correct («OpenRouter відхилив запит»), and a new request works.
- The failure-details dialog of a video says «Операція: Відповідь».

## Still open

- Stop during a live video (after submit), the character's own-initiative video, and «вимкнене відео» were not run on the device. They have source tests (`CharacterVideoTest`); live video Stop would be a further paid call.
- The success path of «Змінити генератор» from a real provider-error card was not reproduced.
- Root cause of the RC10 native SIGSEGV is still unconfirmed. No recurrence on RC11 during this session. If it recurs, capture the tombstone and use the mapping above.
- Roadmap gates outside this RC: full localization, Google picker/OAuth live check, wider outbound-privacy inventory.
