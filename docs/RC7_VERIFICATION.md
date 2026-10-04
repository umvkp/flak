# RC7 verification — 2026-10-03

## Handoff update — 2026-10-04 (source newer than signed RC7)

- Pixel 10 `58051FDCR006GM` is connected through ADB; `dumpsys package dev.flak.ai` reports the installed signed `1.0.0-rc.7`, code 55. No current-source APK was installed, so the physical device does not verify the source changes below. The visible character chat had active image generation during inspection; no restart or data operation was performed.
- Confirmed Google Docs parsing defect: `readDoc` looked for `textRun` on `body.content[]`, while Docs places it in `paragraph.elements[]`. Source now extracts paragraph runs and table cells and validates the document ID. Focused MockWebServer `GoogleSheetsApiTest`: **5 tests, 0 failures, 0 errors**. No live Google OAuth/API check was performed.
- A full-suite run caught a draft/new-character-chat race. Delayed draft restoration could erase newer typing, and delayed persistence could target a different chat. Session selection and draft generations now prevent those paths; a rapid A → B regression was added. Markdown uses the Lint-accepted `LineBreaker` constant with the same break strategy value. Final full `:app:testDebugUnitTest`: **812 tests, 0 failures, 0 errors, 0 skipped**; separate `:app:lintDebug`: **0 errors, 992 warnings, 2 hints**; `:app:assembleDebug`: PASS. The debug APK is not a distributable release. Running lint and test tasks in one Gradle invocation hit a transient generated-Hilt-file race; separate commands succeeded.
- The Google file picker selection routes in `Shell.kt` still pop without consuming the selected file. This and the outstanding localization/device/release gates are tracked in `plan.md` and `HANDOFF.md`. No new signed APK or source archive was produced for this handoff.

## Newer source work (not in signed RC7)

- Character pipeline audit: mock provider requests and owner-chat race tests cover saved instructions, 30-turn history, owner isolation, disabled device actions, and absent/unsupported model handling. Existing character records were not edited. The debug Network Inspector can show request bodies in developer diagnostics; ordinary chat does not show them. This does not verify how a live model behaves on a closed topic.
- Disabled PHOTO/VIDEO model categories are now gated by the persisted module settings. An orphaned owner chat keeps its history but cannot issue a provider request as a global chat. No release version or signed APK was changed for this pass.
- Final source check after these fixes: `:app:testDebugUnitTest :app:assembleDebug` passed with **805 tests, 0 failures, 0 errors**. The suite includes mock HTTP final-request inspection, a 30-turn character history, missing-owner/new-chat race cases, model-resolution gates and media tests. No Pixel 10, live model/provider behavior, or physical animation/keyboard pass was available; these are still open.
- A follow-up context framing change marks old memories, inferred state and open loops as potentially stale data. The closed-topic mock request now includes an older memory/open loop and the newer user closure so the final payload can be checked without mutating stored character data. Final `:app:testDebugUnitTest :app:assembleDebug` passed with **806 tests, 0 failures, 0 errors**.
- Developer Network Inspector now keeps complete text request bodies up to 1 MB (with credentials redacted) and explicitly marks larger multimodal requests as truncated. It holds the last 10 requests in memory; this diagnostic is not surfaced in ordinary chat.
- Video submission now prepares and validates local reference bytes before marking the job as sent. An invalid local image fails without a network POST or recovery-required state; an ambiguous HTTP submission still requires recovery and is not replayed. Focused `VideoGenerationTest` passed, including both cases. The subsequent full `:app:testDebugUnitTest :app:assembleDebug` run passed: **796 tests, 0 failures, 0 errors**. Pixel 10 remains absent from ADB.
- Character photo/video prompt assembly now incorporates stable profile appearance; active image references are included in supported provider payloads. A model reference limit reports a failure before sending instead of silently dropping character images. Video diagnostics record model, modality, reference count, appearance injection and transport method without image bytes or credentials.
- The prompt inspector displays the actual stored image/video prompt; the copy action uses that visible text. The assistant response bubble, semantic notice presentation, stable Tools sheet and local video player were also changed.
- These are source/debug changes only. `version.properties`, the signed release APK and source archives were not updated. Pixel 10 was absent from `adb devices`; real provider appearance matching, playback, animation stress tests and dark/light device checks remain unverified. Local fixture tests cannot prove generated identity fidelity.
- Final local run after these edits: `:app:testDebugUnitTest` **795 tests, 0 failures, 0 errors**; `:app:assembleDebug` passed. The debug APK is `app/build/outputs/apk/debug/FlaK-1.0.0-rc.7-debug.apk` and was not installed. Mock HTTP integration tests inspect actual image/video request bodies, including prompt text and encoded reference images; no paid provider generation was performed.

## Post-candidate source fixes (no new APK)

- Commit `d0c7923` fixes the Send composer being recreated on every cleared draft; the focused field now persists. It also sequences Chat Settings dismissal before Model Picker, stabilizes picker state while closing, makes the actual final image prompt visible and scrollable, removes the duplicate model row from chat `⋮`, expands the character chip into its available slot, recognizes additional video/18+ metadata, refreshes old video catalogs once, and uses the FLAK themed image-saved notice.
- `:app:compileDebugKotlin` passed; the full `:app:testDebugUnitTest` suite passed with **783 tests, 0 failures** after updating tests that expected the removed menu row and the old notice constructor. Android SDK XML schema and annotation-processor compatibility warnings remain. These results cover local source behavior; they do not establish a physical IME or animation pass.
- No release APK was built or installed for these fixes, and `version.properties` was not changed. `adb devices -l` returned no connected device, so Pixel 10 Send, picker motion, dark/light appearance and image notice still require a device pass. The photo viewer and its animation files were not changed.
- A full-app localization audit was added to `plan.md` as an open task. The General hint was moved to language resources; other hardcoded UI strings remain.

The previous signed candidate is `1.0.0-rc.7`, versionCode `55`, built before the post-candidate source fixes above. This document separates that artifact's checks from the newer source-only checks. Previous physical RC6 evidence remains in `docs/RC6_VERIFICATION.md`.

## Changes reviewed

- The model name is rendered once above assistant text, generated images and videos; tapping it opens full identity. The image/video label has additional top spacing to balance the gap around it.
- Video uses OpenRouter's asynchronous model catalog, create, poll and authenticated content endpoints. A locally downloaded MP4 is stored with the message and library entry, except in incognito. A known remote job can resume polling without a second create request. If create acceptance is uncertain, automatic replay is blocked.
- Downloads ignore server-supplied URLs, disallow redirects, enforce a 250 MB ceiling and check the MP4 header before publishing a result. The initial request chooses the shortest offered duration and 720p where available.
- Tools sheet height stays stable when image presets expand; opening after the keyboard has a bounded wait.

## Source verification

- Focused video/chat surface tests: 12 passed after correcting the mock server path assertion.
- A first full source run: 781 tests, 3 failures. Two were stale UI/version expectations and one was the release-notes gate for the newly incremented RC7 version. The three focused reruns passed after updating tests and docs.
- Full JVM suite on the earlier signed RC7 candidate source: **781 tests, 0 failures**. The newer source-only fixes were retested separately above: **783 tests, 0 failures**.
- No paid provider call was used; video tests run against local mock responses.

## Artifact and device verification

- For the earlier candidate only, `:app:assembleRelease` completed with the external release signing environment. `aapt dump badging`: `dev.flak.ai`, versionCode `55`, versionName `1.0.0-rc.7`.
- `apksigner verify`: valid v2 signature, one signer, release certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`. APK SHA-256: `0497b558143ac43305d03cd6da10fc5b72c716a1e811f36b1db44c7515162746`.
- Earlier source tar.gz and zip were prepared from the candidate snapshot; they do not include `d0c7923` or later commits. Their hashes are recorded alongside those artifacts.
- Pixel 10 `58051FDCR006GM`: not visible in `adb devices -l` during this RC7 work. Installation and on-device screenshots are pending; no uninstall or data clear has been performed.

## Open checks

- Physically inspect model-label spacing, keyboard/Tools transition, chat navigation and video playback on Pixel 10. A fixture screenshot is not a phone pass.
- Live OpenRouter video output and billing behavior, Google consent/Sheets write, biometric/system-code flows and lockscreen notification privacy need their external environments. No paid generation is used solely to verify this RC.
