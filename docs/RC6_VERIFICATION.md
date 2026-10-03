# RC6 verification — 2026-10-03

Candidate: `1.0.0-rc.6`, versionCode `54`. Device: Pixel 10 `58051FDCR006GM`, Android 17, 1080×2424, density 420. Baseline installed RC5/code 53, firstInstallTime `2026-10-03 07:36:04`; no uninstall/data-clear performed. Final RC6 APK SHA-256: `176d1107b30326ec7116d7e902ac7516f2e63227677d93efd82101703ff56698`.

## Source findings (not inherited completion labels)

- The header's `fillMaxHeight` regression was fixed by `bebcd54`. Current edits remove the remaining duplicate top offset; the panel reserves compact height above chat content.
- Character context is confined to the chat navigation destination and hidden while owner identity disagrees with the selected conversation. Context taps now open that owner, not Connectors.
- The prior agent reintroduced assistant bubbles and removed the image stage/timer call. RC6 restores the selectable document and live elapsed stage without a duplicate final image caption.
- Image prompt shortening had dropped appearance/edit guardrails. RC6 preserves those constraints before fitting optional fields to 2000 characters.
- Historical schema 19 was accidentally regenerated with video columns. Restored its original schema/hash; migration tests validate history preservation to v21.
- The old Google flow combined an Android-unsupported custom URI scheme with a nonmatching manifest host. Replaced it with Google Play services AuthorizationClient 22.0.0; no embedded client secret or manual refresh-token exchange.
- Sheets create/update/append are now reachable from chat tools only with a write grant. Every write has a preview/confirmation. RAW values; bounded rows/cells/payload. Only PUT can retry transient failures. Create/append POSTs never automatically replay.
- App lock lacked USE_BIOMETRIC; notification privacy covered only one family. Permission and all notification families are fixed; inline reply requires authentication.
- The keyed draft connection dropped focus after Send. Focus is restored to its replacement only if the composer had focus when Send was tapped.
- Assistant model identity is now one short label above text or generated image, with provider and exact ID in its details sheet. Image actions no longer repeat it. The historical free-form teal animation replaces RC4's dashed rings; status, elapsed timer and stop control stay in their existing state path.

## Tests actually executed

- One general run on intermediate source: **771 tests, 42 failures**. Those failures were investigated, not declared pre-existing.
- Focused rerun of affected classes after initial corrections: 191 tests, 15 failures (new/remaining old UI contracts).
- Subsequent affected UI/model/layout rerun: 80 tests, 2 failures. Preset selection semantics and the new picker test interaction corrected.
- Final focused run: **7 tests, 0 failures** (composer focus/draft replacement, image caption geometry, unchanged prompt copy, Tools slot selection, two successive preset requests, stale draft protection and IME geometry).
- Earlier focused passes: AppLockSession 4 tests, Sheets HTTP 4 tests, notification privacy 1 test, header layout 1 test, migration class 13 tests. Theme/visual routing/engine/lifecycle/product/keyboard-option classes passed in the affected-class rerun.
- Final general JVM suite on RC6 source: **773 tests, 0 failures**. The preceding full runs exposed one obsolete provider-caption expectation and one diagnostics-loading race in test code; both were corrected before this clean run.
- No paid provider generation was executed for these source tests: MockWebServer/fixture responses only.

## Physical-device checks

- `apksigner verify`: valid v2 signature, one signer, release certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`. `aapt dump badging`: `dev.flak.ai`, versionCode `54`, versionName `1.0.0-rc.6`.
- `adb -s 58051FDCR006GM install -r ...` returned `Performing Streamed Install` / `Success` twice (second pass included the model-prefix correction). Installed code 54; `firstInstallTime` remained `2026-10-03 07:36:04`, so the update preserved app data.
- Opened the installed app: prior Юлія chat history and composer visible, header at top. Existing generated photo has exactly one `Seedream 5.0 Pro` label above it; tapping the label opened details with OpenRouter, catalog name and exact model ID. This validates display of a stored photo, not a new paid generation.
- Opened drawer: «Новий чат» is first on its bottom row. Opened Images: library grid visible and no Юлія pill. Opened a normal chat: two historic text replies and composer visible, short `Nova 2 Lite` labels above replies, no Юлія pill. No black screen was observed in these paths.
- RC5 Settings baseline screenshot: `screenshots/rc5-baseline.png`. The RC6 captures used for inspection contain private chat photos/prompts and are kept outside the repository; they are not release source artifacts.
- Physical keyboard transition, live streaming, fresh image/video generation, app-lock authentication, notification lockscreen presentation and Google consent/write remain untested on this pass.

## Open external gates

- Video is still selection-only: `ChatViewModel.sendVideo()` currently posts `chat_vm_video_not_implemented`. No provider request, stored result, or chat video renderer exists. The Tools card must not be reported as working generation.
- The user-recorded Tools sheet/keyboard animation glitch has not been physically rechecked after this RC6 build. Do not infer it was fixed from the UI tests.
- Google needs a Cloud Android OAuth client matching `dev.flak.ai` and release SHA-1 `67:63:A1:FC:5C:02:3C:E2:07:4A:F1:B6:71:56:FB:E6:E4:96:CC:D5`, enabled APIs and configured consent/test account. Until real consent and an actual Sheet create/fill succeed, live Google functionality remains unverified.
- Biometric/device-code success and grace on a physical device require the owner's authentication. No PIN or biometric is synthesized or stored by FlaK.
- Live generation animation/provider output fidelity is not proved by fixture tests or static screenshots. No unnecessary paid image/video/research requests are made.
