# FlaK development roadmap

This is the canonical project roadmap. Work through the blocks in the priority order below. A block is `DONE` only after its acceptance criteria have been verified; a working implementation, an old release note, or a passing compile alone is insufficient. `plan.md` and `HANDOFF.md` retain release history and the immediate handoff, not competing priorities.

Audit baseline: source and tests on `codex/ui-refactor-rc18`, 2026-10-04. The last completed full JVM/Robolectric run before the current edits was 812/812 passing (`plan.md`). RC8/code 56 was signed and installed over RC7 on Pixel 10 without clearing data, but physical verification found an oscillating prompt sheet. Focused character photo/video tests pass after the privacy edit; the full suite, a rebuilt APK and outbound-body/device verification for this edit are still pending. No block below is marked `DONE`.

## 1. Stability & Reliability — IN PROGRESS

- **Objective:** Predictable operation through errors, interruptions, backgrounding and restart without data loss.
- **Current state:** Chat lifecycle, draft-race, cancellation and provider-error code/tests exist (`ChatLifecycleTest`, `ShellNewChatRaceTest`, `ProviderErrorOwnershipTest`). The Pixel 10 prompt sheet currently shifts vertically without input; full device stress and network fault coverage are incomplete.
- **Tasks:** Audit crashes/ANRs, lifecycle and process restoration, simultaneous chats, streaming, long replies, retry/timeout/cancel and unstable network. Fix the reproduced sheet oscillation at its state/layout source; inspect memory leaks and races.
- **Dependencies:** Blocks 10 and 12 for persisted state and regression evidence.
- **Tests/verification:** Fault injection, rapid open/close/interruption cycles, background/foreground and cold restart, long-response and weak-network runs; inspect logs and Pixel 10 video.
- **Acceptance:** No reproduced crash, stuck state, silent duplicate paid request, lost draft/history or animation loop in the tested matrix.

## 2. Security & Privacy — IN PROGRESS

- **Objective:** Protect credentials and user data at rest, in logs and at every outbound boundary.
- **Current state:** `Credentials`, `ConnectorCredentials`, app lock and notification-privacy code/tests exist. A complete outbound-data inventory and request-body inspection across all endpoints do not yet exist.
- **Tasks:** Inventory **every external provider request** (LLM, image, video, search, tools, Google, attachments, telemetry/logs). For each, record endpoint, purpose, source fields, required fields, redaction, retention and consent. Enforce operation-specific data minimization; audit secrets/PII in logs and debug output, credential storage and network transport.
- **Dependencies:** Block 3 supplies the outbound firewall; blocks 5, 7–9 expose all routes; block 12 proves it.
- **Tests/verification:** Mock endpoints capture final bodies and headers; secret/PII sentinels must be absent unless explicitly required and authorized. Check release logs and encrypted storage.
- **Acceptance:** Every outbound route is inventoried and tested; no unrelated context, private data or credentials leave the device or appear in logs.

## 3. Context Privacy Firewall — IN PROGRESS

- **Objective:** Construct the smallest authorized context envelope for each external operation.
- **Current state:** Character photo/video reference selection and prompt budgeting exist (`Photos.kt`, `ImagePromptBudget.kt`). Current work removes a full visual-design JSON from photo requests and uses short visual context; it is not yet a centralized, verified firewall. No complete final-body privacy suite exists.
- **Tasks:** Put an explicit policy boundary before all provider adapters. Allow only the current operation's request, required parameters, an opt-in/task-relevant sanitized summary and explicitly relevant media. Keep full chat, user biography, character instructions/memory and unrelated attachments local unless that particular operation requires them. Record field provenance and reject ambiguous exports.
- **Dependencies:** Block 2 defines policy; blocks 4/5 provide context and outbound adapters; block 12 verifies final requests.
- **Tests/verification:** Capture actual final image, video, text, search and tool request bodies with private sentinel data in unrelated chat/memory/files; assert exclusion. Verify copy-final-prompt matches the sent prompt.
- **Acceptance:** Each route passes a minimum-data test and an explicit relevant-data test; no route bypasses the firewall.

## 4. Context & Memory — IN PROGRESS

- **Objective:** Relevant, ordered, isolated context without stale memory overruling the latest user or character instructions.
- **Current state:** `ContextAssembler`, `TokenBudget`, character scope and long-chat tests exist (`LongChatContextAuditTest`, `ContextIsolationTest`, `CharacterEffectiveContextPreviewTest`). The full provider-by-provider runtime request matrix is unverified.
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
- **Current state:** Character reference routing, `generateAdapted`, prompt inspector, image/video tests and OpenRouter video path exist. Pixel 10 exposed a 15,305-character image prompt containing a full visual JSON; compact outbound prompt work is in progress. Live image/video identity and output quality remain unverified.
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
- **Current state:** Room database, migrations, preferences, credentials and backup code/tests exist (`MigrationTest`, `BackupTest`, `BackupRestoreTest`). RC8 in-place install retained user data; clean-install, restore and crash consistency are not fully verified.
- **Tasks:** Inventory stored chat/character/project/media metadata, encryption needs, deletion/retention, migrations and backup boundaries. Verify incognito cleanup and restart recovery.
- **Dependencies:** Block 2 privacy requirements; block 12 test matrix.
- **Tests/verification:** Migration fixtures, restore round-trip, interrupted write, update-from-previous and clean-install device checks.
- **Acceptance:** No history loss/corruption or unintended persistence/export in the tested paths.

## 11. UI/UX & Performance — IN PROGRESS

- **Objective:** Stable navigation, responsive layouts and smooth accessible interactions.
- **Current state:** Chat header/composer/model-picker UI and tests exist. RC8 on Pixel 10 shows continuous vertical movement of the prompt sheet; user also reports unstable model-picker animation. Full localization and visual audit remain open.
- **Tasks:** Fix shared sheet/layout/inset/state cause; verify navigation, drawer, composer, IME, scrolling, banners, accessibility, themes, localization and memory/CPU in long chats. Do not alter the photo viewer animation without a specific requirement.
- **Dependencies:** Block 1 first; block 6 for text geometry; block 12 for device regression.
- **Tests/verification:** Pixel 10 video plus 20 rapid open/close/reversal cycles per changed animation, keyboard and dark/light checks, UI tests and profiling.
- **Acceptance:** No flicker, repeated transition, jump or incorrect end state; controls remain usable and readable across supported layouts.

## 12. Testing & Regression — IN PROGRESS

- **Objective:** Automated proof of behavior plus honest physical/external verification.
- **Current state:** Unit, Robolectric and androidTest suites exist; the last full pre-edit JVM run was 812/812. Focused character photo/video tests pass, but final outbound-body privacy tests and device animation stress tests are missing.
- **Tasks:** Add adapter-level final-request capture, negative privacy sentinels, race/fault tests, UI golden/interaction checks and a repeatable device smoke protocol. Keep results tied to a specific commit/APK.
- **Dependencies:** Every preceding block contributes its acceptance tests.
- **Tests/verification:** Full JVM/instrumentation/lint/build runs plus recorded Pixel 10 tests; report skips and external gates explicitly.
- **Acceptance:** All applicable tests pass on the final source, and device/external claims have direct evidence.

## 13. Release / Production Readiness — IN PROGRESS

- **Objective:** Reproducible, signed, privacy-reviewed release that upgrades safely.
- **Current state:** Signed RC8/code 56 APK passed signature verification and installed over RC7 on Pixel 10. It is a test candidate, not a verified final release; current source has newer uncommitted changes and the sheet defect is open.
- **Tasks:** Finish preceding gates, R8/ProGuard and manifest/permission audit, versioning, migration/upgrade checks, secret/debug exclusion, performance and final signed APK/source packaging from one commit.
- **Dependencies:** Blocks 1–12 acceptance criteria.
- **Tests/verification:** Clean and in-place install, certificate/hash/version checks, launch/smoke, full regression and artifact/source parity.
- **Acceptance:** Final signed APK and source match the verified commit, no blocking known defects remain, and every outstanding external limitation is disclosed.
