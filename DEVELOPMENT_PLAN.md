# FlaK development roadmap

This is the canonical project roadmap. Work through the blocks in the priority order below. A block is `DONE` only after its acceptance criteria have been verified; a working implementation, an old release note, or a passing compile alone is insufficient. `plan.md` and `HANDOFF.md` retain release history and the immediate handoff, not competing priorities.

Audit baseline: source and tests on `codex/ui-refactor-rc18`, 2026-10-04. Signed RC10/code 58 (SHA-256 `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`) was installed over RC9 on Pixel 10 `58051FDCR006GM` with `adb install -r`; stored character photos/history remained visible. The installed APK passed `assembleRelease` including `lintVitalRelease`, and its source passed 825/825 JVM/Robolectric tests. A later source-only empty-tap focus fix passes the full **826/826** suite but is not in that APK. Photo-offer semantics and closed-topic context selection have final-request regression tests, while a live provider-generated offer and the chosen model's later behavior remain unverified. The IME-to-prompt-sheet transition and compact save notice were checked on device; see `docs/RC10_VERIFICATION.md` for exact evidence and limitations. The next ordered defect pass, including the unmeasured 114+ second reference-loading report, is in `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`. Broad roadmap blocks remain in progress.

## 1. Stability & Reliability — IN PROGRESS

- **Objective:** Predictable operation through errors, interruptions, backgrounding and restart without data loss.
- **Current state:** Chat lifecycle, draft-race, cancellation and provider-error code/tests exist (`ChatLifecycleTest`, `ShellNewChatRaceTest`, `ProviderErrorOwnershipTest`). The sheet oscillation fix remains device-verified (`docs/RC9_VERIFICATION.md`). RC10 removes viewport-measurement-driven list scrolling and waits for actual IME closure before opening the prompt sheet; 20 open/close cycles on Pixel 10 reached the correct state without an idle restart. A later source-only edit removes empty-space tap focus clearing with a passing UI test; physical verification and a matching signed APK remain open. Natural content movement as the keyboard closes is still visible. One transient blank frame after a rapid settings Back/menu sequence was observed once during RC10 smoke; subsequent controlled returns and rapid repetitions did not reproduce it. Network/background/memory fault matrix remains open.
- **Tasks:** Audit crashes/ANRs, lifecycle and process restoration, simultaneous chats, streaming, long replies, retry/timeout/cancel and unstable network. Fix the reproduced sheet oscillation at its state/layout source; inspect memory leaks and races.
- **Dependencies:** Blocks 10 and 12 for persisted state and regression evidence.
- **Tests/verification:** Fault injection, rapid open/close/interruption cycles, background/foreground and cold restart, long-response and weak-network runs; inspect logs and Pixel 10 video.
- **Acceptance:** No reproduced crash, stuck state, silent duplicate paid request, lost draft/history or animation loop in the tested matrix.

## 2. Security & Privacy — IN PROGRESS

- **Objective:** Protect credentials and user data at rest, in logs and at every outbound boundary.
- **Current state:** `Credentials`, `ConnectorCredentials`, app lock and notification-privacy code/tests exist. Character photo and video outbound bodies are now captured at the serialized HTTP boundary with privacy sentinels (`CharacterMediaOutboundTest`, `VideoGenerationTest`): bio/canon/profile/instructions/memory/history/design JSON never leave the device. The remaining routes (text chat, search, tools, Google connectors, attachments) still lack a complete inventory.
- **Tasks:** Inventory **every external provider request** (LLM, image, video, search, tools, Google, attachments, telemetry/logs). For each, record endpoint, purpose, source fields, required fields, redaction, retention and consent. Enforce operation-specific data minimization; audit secrets/PII in logs and debug output, credential storage and network transport.
- **Dependencies:** Block 3 supplies the outbound firewall; blocks 5, 7–9 expose all routes; block 12 proves it.
- **Tests/verification:** Mock endpoints capture final bodies and headers; secret/PII sentinels must be absent unless explicitly required and authorized. Check release logs and encrypted storage.
- **Acceptance:** Every outbound route is inventoried and tested; no unrelated context, private data or credentials leave the device or appear in logs.

## 3. Context Privacy Firewall — IN PROGRESS

- **Objective:** Construct the smallest authorized context envelope for each external operation.
- **Current state:** Character photo/video requests now send only the current request, a bounded visual scene summary and the explicitly selected references; the compact packet keeps the device-proven semantic instructions (identity lock, reference legend, framing, change, fidelity, wardrobe/shot relations, expression, style) without private data — verified by HTTP-boundary tests. This is still per-route work, not a centralized policy boundary; text/search/tool routes remain unaudited.
- **Tasks:** Put an explicit policy boundary before all provider adapters. Allow only the current operation's request, required parameters, an opt-in/task-relevant sanitized summary and explicitly relevant media. Keep full chat, user biography, character instructions/memory and unrelated attachments local unless that particular operation requires them. Record field provenance and reject ambiguous exports.
- **Dependencies:** Block 2 defines policy; blocks 4/5 provide context and outbound adapters; block 12 verifies final requests.
- **Tests/verification:** Capture actual final image, video, text, search and tool request bodies with private sentinel data in unrelated chat/memory/files; assert exclusion. Verify copy-final-prompt matches the sent prompt.
- **Acceptance:** Each route passes a minimum-data test and an explicit relevant-data test; no route bypasses the firewall.

## 4. Context & Memory — IN PROGRESS

- **Objective:** Relevant, ordered, isolated context without stale memory overruling the latest user or character instructions.
- **Current state:** `ContextAssembler`, `TokenBudget`, character scope and long-chat tests exist (`LongChatContextAuditTest`, `ContextIsolationTest`, `CharacterEffectiveContextPreviewTest`). RC10 limits open loops and unpinned memories to topic-relevant turns, preserves pinned facts, and orders recent history by database insertion rather than unreliable wall-clock timestamps; final-request and future-timestamp regression tests pass. Saved character instructions are unchanged. The full provider-by-provider runtime request matrix and live model behavior remain unverified.
- **Tasks:** Audit role/order, budget/truncation, summaries, short/long-term memory, deduplication, aging, Project/Character/global isolation, New Chat and restart. Exclude image compiler metadata from conversational memory.
- **Dependencies:** Blocks 2/3 constrain export; blocks 5 and 10 supply routing and storage.
- **Tests/verification:** 30+ turn scenarios, summary compression, character A/B/global switching, New Chat, provider switch and restart; inspect final request roles and retained instructions.
- **Acceptance:** Current instructions and user corrections survive; no stale or cross-owner context leak; history and memory remain consistent.

## 5. Providers & Model Routing — IN PROGRESS

- **Objective:** Route each modality through supported models and provider-specific minimal payloads.
- **Current state:** `ModelResolver`, `ModelInfo`, `ModelAvailability`, provider adapters and routing tests exist. Live compatibility and final outbound envelope parity across providers are not fully verified.
- **Tasks:** Audit capability detection, text/image/video selection, fallbacks, rate limits, timeouts, streaming, provider errors and retry safety. Define operation-specific payload mapping per adapter; reject unsupported references or parameters explicitly.
- **Dependencies:** Blocks 2/3 for privacy policy, block 12 for mock-provider tests.
- **Tests/verification:** Mock every adapter and failure class; compare final roles/body/media with selected capabilities. Spot-check live routes only when authorized and available.
- **Acceptance:** Correct model and modality receive only required data; failures are actionable and never silently reroute or duplicate a paid request.

## 6. Chat Text Rendering — IN PROGRESS

- **Objective:** Readable, selectable, stable plain text and Markdown in streaming and completed answers.
- **Current state:** `MarkdownRenderer`, `ChatTextSpecimenTest`, `MarkdownTableTest` and selection/scroll tests exist. Physical visual comparison across the supplied ChatGPT screenshots, long code/table overflow, IME and streaming remains open.
- **Tasks:** Verify typography, paragraphs, headings, emphasis, lists, quotes, code, links, tables, Unicode/uk/en, selection/copy and partial Markdown while streaming. Keep FlaK containers and functionality.
- **Dependencies:** Block 1 stability and block 11 layout behavior.
- **Tests/verification:** Golden/specimen UI tests and Pixel 10 screenshots for short/long/streaming text, wide content and selection across scroll.
- **Acceptance:** Content renders and copies correctly without clipping, layout jumps or lost selection in all supported states.

## 7. Image / Video Generation Pipeline — IN PROGRESS

- **Objective:** Correct generation with stable identity, minimal context, faithful references and safe cancellation.
- **Current state:** Compact photo/video packets are verified at the HTTP boundary for first photo, repeat, edit and video, including reference bytes/roles and prompt/inspector parity. The deictic same-photo fix was device-verified on Pixel 10 (`VisualReferents.kt`, `docs/RC9_VERIFICATION.md`). The pending photo-offer path now has accept/modify/reject/unrelated regression tests, including the actual modified scene/outfit in the outbound request. A live provider-generated offer followed by acceptance is still unverified; so is output-quality verification for this specific flow.
- **Tasks:** Finish compact photo/video request construction; preserve current user intent, visual scene summary and actual reference transport. Audit edit/continuation, parameters, errors, Stop/retry and final prompt display. Never attach whole chat/persona/memory automatically.
- **Dependencies:** Blocks 2/3 privacy policy and block 5 capability routing.
- **Tests/verification:** Inspect final outbound bodies and reference bytes/roles for first photo, repeat, image-to-video, text-to-video and edit. Verify generated results on device without treating compile as image-quality evidence.
- **Acceptance:** Prompts are relevant and bounded, private unrelated data absent, references actually sent where supported, identity/context consistent, failure and cancellation truthful.

## 8. Files & Attachments — IN PROGRESS

- **Objective:** Safe import, preview, parsing and explicit use of user-selected files.
- **Current state:** `Documents`, attachment/context tests and Google Docs parsing tests exist. The Google picker still closes without an actionable file selection in the active chat; live OAuth is unverified.
- **Tasks:** Audit MIME/type, size, corrupt/large files, permissions, PDF/docs/archives, previews and file provenance. Attachments must not flow to later providers merely because they were imported. Finish the picker action and search escaping.
- **Dependencies:** Blocks 2/3 for export gating, block 10 for storage.
- **Tests/verification:** Fixture and device import/preview tests, malicious/corrupt/oversize files and final outbound-body assertions for unrelated attachments.
- **Acceptance:** Files are processed or rejected clearly; only explicitly relevant content is sent to the chosen operation.

## 9. Tools / Agents / Projects — IN PROGRESS

- **Objective:** Scoped actions and isolated project/agent/character data with explicit permissions.
- **Current state:** Tool, Agent and Project implementations and isolation tests exist (`AgentImageCapabilityTest`, `ProjectRepositoryTest`, `ContextIsolationTest`). Full permission and outbound-action audit is open.
- **Tasks:** Trace tool invocation, device actions, search and file access; enforce owner scope and user confirmation where required. Verify disabled capabilities are not advertised to models.
- **Dependencies:** Blocks 2–5 for privacy, context and routing.
- **Tests/verification:** Cross-owner leakage and permission-denial tests, fake tool/provider request capture, device action smoke.
- **Acceptance:** No agent/project/character can access or export another owner's data without an explicit authorized route.

## 10. Data & Local Storage — IN PROGRESS

- **Objective:** Durable, consistent local data and controlled backup/restore.
- **Current state:** Room database, migrations, preferences, credentials and backup code/tests exist (`MigrationTest`, `BackupTest`, `BackupRestoreTest`). RC10 in-place install retained visible character chat/photo history; no stored row was cleared for the context-ordering fix. Clean install, full restore and crash consistency are not fully verified.
- **Tasks:** Inventory stored chat/character/project/media metadata, encryption needs, deletion/retention, migrations and backup boundaries. Verify incognito cleanup and restart recovery.
- **Dependencies:** Block 2 privacy requirements; block 12 test matrix.
- **Tests/verification:** Migration fixtures, restore round-trip, interrupted write, update-from-previous and clean-install device checks.
- **Acceptance:** No history loss/corruption or unintended persistence/export in the tested paths.

## 11. UI/UX & Performance — IN PROGRESS

- **Objective:** Stable navigation, responsive layouts and smooth accessible interactions.
- **Current state:** Chat header/composer/model-picker UI and tests exist. The prompt-sheet/model-picker oscillation fix is device-verified (`docs/RC9_VERIFICATION.md`). RC10's compact image-saved notice was checked on the final APK: one readable row with inline action and no observed image movement. The IME-to-sheet path passed 20 device cycles on an interim signed build and one final RC10 smoke, with natural IME reflow still visible. Full localization, dark/light notice matrix and whole-app visual audit remain open.
- **Tasks:** Fix shared sheet/layout/inset/state cause; verify navigation, drawer, composer, IME, scrolling, banners, accessibility, themes, localization and memory/CPU in long chats. Do not alter the photo viewer animation without a specific requirement.
- **Dependencies:** Block 1 first; block 6 for text geometry; block 12 for device regression.
- **Tests/verification:** Pixel 10 video plus 20 rapid open/close/reversal cycles per changed animation, keyboard and dark/light checks, UI tests and profiling.
- **Acceptance:** No flicker, repeated transition, jump or incorrect end state; controls remain usable and readable across supported layouts.

## 12. Testing & Regression — IN PROGRESS

- **Objective:** Automated proof of behavior plus honest physical/external verification.
- **Current state:** Unit, Robolectric and androidTest suites exist. The installed RC10 source passed **825/825** JVM/Robolectric tests; after the separate empty-tap edit the full source suite passed **826/826**, 0 failures/errors/skips. HTTP-boundary media privacy tests, deictic edit, photo-offer accept/modify/reject/unrelated and closed-topic final-request tests pass. The final signed APK passed launch/navigation/image-save/prompt-sheet smoke; 20 IME-to-sheet cycles were recorded on an interim signed build containing the same UI change. Live offer/model behavior, instrumentation suite and adapter-level capture for text/search/tool routes remain open.
- **Tasks:** Add adapter-level final-request capture, negative privacy sentinels, race/fault tests, UI golden/interaction checks and a repeatable device smoke protocol. Keep results tied to a specific commit/APK.
- **Dependencies:** Every preceding block contributes its acceptance tests.
- **Tests/verification:** Full JVM/instrumentation/lint/build runs plus recorded Pixel 10 tests; report skips and external gates explicitly.
- **Acceptance:** All applicable tests pass on the final source, and device/external claims have direct evidence.

## 13. Release / Production Readiness — IN PROGRESS

- **Objective:** Reproducible, signed, privacy-reviewed release that upgrades safely.
- **Current state:** Signed RC10/code 58 APK (GriM v2 cert `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`, SHA-256 `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`) built and installed in place on Pixel 10 with visible data preserved. Installed-build source passed 825/825 JVM tests; `assembleRelease` and `lintVitalRelease` passed. Final smoke covered launch, character/global chat, settings, image save and prompt sheet. A later source-only empty-tap fix passed 826/826 but requires a new signed build/device test. The candidate is not declared production-ready because live provider offer/behavior, full localization, broader security audit and other roadmap gates remain open.
- **Tasks:** Finish preceding gates, R8/ProGuard and manifest/permission audit, versioning, migration/upgrade checks, secret/debug exclusion, performance and final signed APK/source packaging from one commit.
- **Dependencies:** Blocks 1–12 acceptance criteria.
- **Tests/verification:** Clean and in-place install, certificate/hash/version checks, launch/smoke, full regression and artifact/source parity.
- **Acceptance:** Final signed APK and source match the verified commit, no blocking known defects remain, and every outstanding external limitation is disclosed.
