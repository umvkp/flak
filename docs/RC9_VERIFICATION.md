# RC9 / code 57 — verification evidence (2026-10-04)

Source: `codex/ui-refactor-rc18` @ `e223366` ("Compact media packets keep semantics; fix sheet oscillation"), parent `539d1da`.
APK: `app/build/outputs/apk/release/FlaK-1.0.0-rc.9-release.apk`, SHA-256 `a96b244959af7f02694c6309f1375c9eca3c3eca97e2cbdb13771386625fbb87`,
V2 signer certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4` (established GriM `FlaK-release-v2.jks`).

## Automated tests

- Full JVM/Robolectric suite: **818/818 passing** on `e223366` (`:app:testDebugUnitTest`, JDK 21, offline).
- New `CharacterMediaOutboundTest` (3/3): captures the **serialized HTTP boundary** for character photo
  requests on three transports — OpenRouter `images` (`input_references`), OpenRouter `chat`
  (`image_url` content parts), generic multipart `images/edits` — across first request, short
  follow-up («З іншого боку») and edit («Перероби це фото»). Asserts per turn:
  - sent prompt equals the inspector-visible prompt (`result.prompt`);
  - current request text and short visual scene summary (place/action/outfit/pose/props/light) present;
  - exactly the expected reference bytes/URLs (identity face; previous shot for repeat/edit; edit base first);
  - disabled/unrelated references and history attachments never serialized;
  - privacy sentinels (bio, canon, profile, instructions, memory, history, design scene/outfit) absent from the whole body.
- `VideoGenerationTest` additions: video prompt equals the stored `videoPrompt` metadata and the user
  request; short visual context present; **image-to-video exports only the current turn's attachment**
  (history attachment sentinel absent); exact frame bytes asserted for `input_references` and
  `frame_images`; `FIRST_FRAME` with 2 references is rejected before any request.
- `ChatSurfaceRc6Test.inspectorSheetStaysBoundedAndStillAcrossIdlePasses`: inspector sheet content is
  bounded by the dialog constraints and identical across consecutive idle passes.
- `ModelPickerStabilityTest.bottomRowStaysPut` still passes with the new `fillMaxHeight(0.92f)` sheet content.
- Compact-format assertion updates in `VisualEngineTest`/`ReferenceFidelityTest`/`ImageRoutingTest`
  preserve test intent (outfit/place/pose/props now live in the compact scene summary with lowercase
  labels); the restored semantic lines (identity lock, legend, framing, change, fidelity, wardrobe/shot
  relations, expression, full style text) keep the original assertions green unchanged.

## Root cause and fix for the sheet oscillation (blocks 1/11)

Material 3 `ModalBottomSheet` pre-consumes the top content inset using the **animated sheet offset**.
If that inset also participates in the content's measured height, height → expanded anchor → offset →
inset forms a feedback loop; the open sheet drifts vertically without input (RC8 prompt sheet) and the
model picker animation destabilizes. Fixes:

- `FlakBottomSheet` applies the top safe-drawing inset once via `modifier.windowInsetsPadding(...)` and
  pins `contentWindowInsets` to the bottom system bars only, so content measurement no longer depends
  on the animated offset.
- `PromptInspectorPanel` sizes its viewport from the dialog's own `BoxWithConstraints` max height
  (×0.8) instead of `LocalConfiguration.screenHeightDp`, which ignores the IME-shrunk dialog.
- `ModelPickerSheet` uses `Modifier.fillMaxHeight(0.92f)` of the real dialog constraints instead of a
  fixed configuration-derived height.

## Pixel 10 (Android 17) physical verification — RC9/code 57 installed **in place over RC8/code 56** (`adb install -r`, data preserved: chat history, images, character intact)

Probe method: 80×900 px crop column at the sheet drag handle, 8 samples ~0.3 s apart
(`/var/folders/.../opencode/sheet_probe.py`; pre-fix recording `/tmp/flak-ui-glitch.mp4` showed the
handle at 31 distinct positions with **258 position changes over 299 frames** — not added to Git).

1. **Prompt sheet (final prompt):** handle constant at y=643 in 8/8 samples — no oscillation. Content
   renders and scrolls; the inspector correctly shows the historical (pre-compact) prompt of an older
   generation, confirming inspector = actually-sent prompt.
2. **Prompt sheet rapid cycles:** 5 × open/close (~0.7–1.1 s cadence) — every reopen stable, final
   state normal, composer intact and empty.
3. **Model picker:** opens and settles at y=396 (three instrumented openings probed; transient
   first-sample offsets are the normal enter animation). Rapid open/close cycling does not wedge the
   UI; final state normal.
4. **Navigation smoke:** drawer (RC-9 version label, all sections), Usage screen renders, chat opens
   from recents, image viewer (6/6) opens with prompt preview and actions.

## Not yet verified / external gates

- A **new on-device generation** with the compact packet (paid provider call) has not been run; the
  outbound packet is proven at the HTTP boundary by tests, and the on-device inspector preview of a
  fresh generation would be the final end-to-end confirmation.
- Live image/video identity quality with the restored semantic lines is unverified.
- Full localization audit and the remaining blocks' acceptance criteria remain open (see DEVELOPMENT_PLAN.md).
