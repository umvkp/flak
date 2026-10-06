# FlaK development roadmap

This is the canonical project roadmap. Work through the blocks in the priority order below. A block is `DONE` only after its acceptance criteria have been verified; a working implementation, an old release note, or a passing compile alone is insufficient. `plan.md` and `HANDOFF.md` retain release history and the immediate handoff, not competing priorities.

Latest build (2026-10-06): FlaK **2.0.0-rc.3** (code 63, `e203f9e`) is signed with GriM v2 and installed on Pixel 10. Tests: 945/945. APK SHA-256 `6b5ba645…8499`.
- RC1 (code 61) contained the 2.0 work plan.
- RC2 (code 62) fixed the alarm verification found in the C3 device check.
- RC3 is the visual consistency pass (`docs/VISUAL_AUDIT_2_0.md`).

Still open: the functional audit D1, the PR #1 description (D3) and the final check E1.

Previous source note: Latest source (2026-10-06): Після RC12 (лише source, у жодному APK; `version.properties` — `1.0.0-rc.12`/60): робочий план 2.0 — A1–A3 персонаж завжди в ролі, медіа-маршрутизація детермінована й блокується вимкненими модулями, короткі «так/давай» підтверджують медіа лише після власного запиту користувача (`0da99a5`, `1fc3407`); A4 нормалізація відповідей reasoning-моделей OpenRouter (`91699d0`); A5 confirmation pipeline device actions (`af4f132`); B1 «Модель чату» першим пунктом в «Інструментах» (`948d286`); C1–C2 єдина дизайн-система меню `FlakMenus.kt` (`2baf645`); retrieval для follow-up і budget-aware контекст (`2c9fe2b`). Повний хмарний прогін на цьому коді (`b49d1aa`): 941 тест, 936 PASS у загальному прогоні; чотири тести пройшли окремо, таймінговий бенчмарк падає в 4-ядерному контейнері. Повністю зелений прогін на цьому HEAD ще потрібен (деталі — `plan.md`). Відкрито: C3/D1 device-аудит на Pixel 10, D2 FlaK `2.0.0-rc.1` (підпис GriM v2), D3 оновити [PR #1](https://github.com/umvkp/flak/pull/1), E1 фінальна звірка — `plan.md`, `HANDOFF.md`.

RC12 (`1.0.0-rc.12`/code 60, 2026-10-05): глобальний аудит контексту (`a26509d`). Типовою стала compaction (`SUMMARY_PLUS_RECENT`) без розриву між summary й сирою історією та з оновленням раз на 20 ходів; summary видаленої історії відкидається; зупинені відповіді й службові блоки не підсумовуються; відео стали runtime-фактами в історії; спогади датовані й упорядковані; відповідь після поточного запиту не ставиться перед ним. 896/896 тестів (`ContextPipelineTest` перевіряє тіло запиту mock-провайдера). Підписаний APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (з `5234984`, GriM v2, mapping поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`), встановлено `adb install -r`. Pixel 10: summary з'являється з 2-го ходу, у сталому стані 0 відкинутих повідомлень, персонаж знає про надіслане відео, новий чат не бачить історії/summary іншого. Архітектура — `docs/CONTEXT_ARCHITECTURE.md`, докази — `docs/RC12_VERIFICATION.md`.

RC11 (2026-10-05): Підписаний RC11 (`1.0.0-rc.11`/code 59) зібрано з `dbdfd13` зовнішнім ключем GriM v2 (APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, cert `ca144524…f8a4`, mapping збережено поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/`) і встановлено на Pixel 10 через `adb install -r` без очищення даних. Повний прогін **882/882**. Device PASS: Stop під час фото (до відправки → Cancelled; після → RecoveryRequired без крашу), retry після Stop, «Змінити генератор» → новий генератор, без `[FlaK…]` у новій репліці, вкладка «Відео», пряме відео персонажа 5 с (Wan 2.7). Під час перевірки знайдено й виправлено три дефекти: відеомодель профілю не доходила до композера; «Повторити» на картці RecoveryRequired мовчало; персонаж із кількома референсами не міг отримати відео на жодній моделі OpenRouter (усі лише `first_frame`). Деталі — `docs/RC11_VERIFICATION.md`.

Earlier source note (2026-10-05, now in RC11): гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає. Device verification, a matching signed RC and the RC10 native SIGSEGV root cause remain open.

Historical audit baseline (2026-10-05, `1be333d`): the ten-block chat/image defect pass, character photo pipeline stabilization and context optimization were then source-only, with 857/857 tests. This snapshot predates RC11, RC12 and the 2.0 work plan; current status is above and in `HANDOFF.md`.

## 1. Stability & Reliability — IN PROGRESS

- **Objective:** Predictable operation through errors, interruptions, backgrounding and restart without data loss.
- **Current state:** Chat lifecycle, draft-race, cancellation and provider-error code/tests exist (`ChatLifecycleTest`, `ShellNewChatRaceTest`, `ProviderErrorOwnershipTest`). The sheet oscillation fix remains device-verified (`docs/RC9_VERIFICATION.md`). RC10 removes viewport-measurement-driven list scrolling and waits for actual IME closure before opening the prompt sheet; 20 open/close cycles on Pixel 10 reached the correct state without an idle restart. The empty-space tap no longer clears composer focus (source + passing UI test, device open). Request-state classification is now honest end to end: exactly one pre-submit transport retry with a rotated request id, and a user Stop after transmission is an ambiguous `RecoveryRequired` failure, never a fake `Cancelled`. Natural content movement as the keyboard closes is still visible. One transient blank frame after a rapid settings Back/menu sequence was observed once during RC10 smoke; subsequent controlled returns and rapid repetitions did not reproduce it. Network/background/memory fault matrix remains open. 2026-10-05: the Stop-after-send classification no longer races the asynchronous `imagePhase` write (deterministic regression test), retry Stop uses the same classification, and `ChatEngine.run` is split into phase functions (65 430 → 2 628 bytes of JVM bytecode) after the installed RC10 crashed with a native SIGSEGV in ART while resuming that method; the exact native root cause is unconfirmed.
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
- **Current state:** `ContextAssembler`, `TokenBudget`, character scope and long-chat tests exist (`LongChatContextAuditTest`, `ContextIsolationTest`, `CharacterEffectiveContextPreviewTest`). RC10 limits open loops and unpinned memories to topic-relevant turns, preserves pinned facts, and orders recent history by database insertion rather than unreliable wall-clock timestamps; final-request and future-timestamp regression tests pass. The character context is now sectioned: media/photo instruction sections never enter a chat turn's context (the image pipeline reads them from the character entity), the immutable persona core always travels, and long situational sections are retrieved by per-turn topic relevance (short sections always ride along; no arbitrary token cap). Local time moved out of the leading instructions block into the state part, keeping the system prefix byte-stable across turns so provider automatic prefix caching can engage. A short turn measured ≈1841 → 672 tokens with identity, canon, state and fixed facts intact (`CharacterPipelineStabilizationTest`). Per-category token contributions and history tokens are recorded in `ContextReport`. The full provider-by-provider runtime request matrix and live model behavior remain unverified. RC12 audit (2026-10-05): compaction (`SUMMARY_PLUS_RECENT`) is the default and gapless (every turn after the summary cursor travels verbatim; one refresh per 20 unsummarized turns; summaries of deleted history are dropped); video turns are runtime facts; memories are dated and oldest-first; `ContextPipelineTest` checks the mock provider request body. Pixel 10: summary from the 2nd turn, 0 dropped messages at steady state, isolation of a new chat confirmed. Known limits in `docs/CONTEXT_ARCHITECTURE.md`.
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
- **Current state:** Compact photo/video packets are verified at the HTTP boundary for first photo, repeat, edit and video, including reference bytes/roles and prompt/inspector parity. The deictic same-photo fix was device-verified on Pixel 10 (`VisualReferents.kt`, `docs/RC9_VERIFICATION.md`). The pending photo-offer path has accept/modify/reject/unrelated regression tests plus a bounded deterministic consent fallback for semantic-decision outages; offers are consumed exactly once and never conflict with explicit new/edit/retry requests. Descriptive photo requests no longer die with ReferentNotFound before any provider call; autonomous photos resolve references from the conversation's own delivered-image policy instead of the user's conversational text, and capture geometry follows the tool's own photo type. Transport-limit failures are `ReferenceTransportFailed` (references exist but do not fit the model), and a user-requested photo held by the character's photo policy surfaces as `PhotoPolicyHold` with the real reason and no retry advice. A live provider-generated offer followed by acceptance is still unverified; so is output-quality verification for this specific flow. 2026-10-05: video length is sent as the API `duration` from the model's catalog `supported_durations`; media retry survives a generator/model/provider change; characters have their own video settings (Room v22 `videoConfig`), direct and opt-in autonomous video with a minimal identity/scene/reference prompt — tested with mock providers only. RC11 device (2026-10-05, Pixel 10): Stop before send → Cancelled, Stop in PROVIDER_WAIT → RecoveryRequired, retry after Stop and «Змінити генератор» work; a direct character video («Надішли мені відео на 5 секунд», Wan 2.7) returned a 5 s, 9:16 clip with the PRIMARY reference as first frame. OpenRouter video models expose only first/last frame inputs; a photoreal reference frame was rejected by ByteDance moderation (provider policy). Live video Stop and own-initiative video remain unverified on device (`docs/RC11_VERIFICATION.md`).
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
- **Current state:** Tool, Agent and Project implementations and isolation tests exist (`AgentImageCapabilityTest`, `ProjectRepositoryTest`, `ContextIsolationTest`). Full permission and outbound-action audit is open. A5 (2026-10-05, source + JVM tests only, Pixel 10 not yet re-verified): device-action confirmation no longer turns a non-decision into CANCELLED — the sheet closes only via its two buttons, a missing/never-displayed sheet is an internal error, no decision in time is "no decision", a second request waits instead of cancelling the first, the card shows "awaiting confirmation" while pending, and the model gets a neutral fact instead of raw `CANCELLED`/"did not confirm" (`DeviceActionConfirmationTest`).
  Character + Web and Assistant mode (2026-10-06, source + JVM tests only, no APK, no live provider call and no Pixel 10 check yet): web search for a Character is decided once per turn (`WebAccess`) and drives both the request and a typed `## Capabilities` block. Before this, the Character got working search but no word of it and answered in role that it had no internet. Assistant mode (`Character.assistantMode`, Room v23, default OFF) gives the same character an assistant's abilities, not a second personality: it uses autonomous read-only tools, and its voice, relationship and memories stay unchanged. The relationship shapes motivation and tone, never accuracy, permissions or security. The ON context equals OFF plus one abilities block. `AssistantModeBehaviourTest` covers a scripted model across small talk, a tool-heavy task and small talk again. It checks that no tool is forced and replies are unedited, that every requested tool runs to a completed in-character answer, that no service text reaches the history, and that persona, relationship and memory are identical to OFF at every step. No defect found. Real model behaviour still needs the device check. Permissions come from character settings only (`CharacterPermissions`, no access to `CharacterState`), and outbound device actions are always confirmed in this mode (`CharacterWebTest`, `MigrationTest`). A code-level privacy boundary (`ToolPrivacyBoundary`) checks the arguments of outbound tool calls in this mode. It allows by default, asks only before obviously sensitive data goes to an address of unknown origin, and blocks only a confident injection exfiltration (`PrivacyBoundaryTest`). Character Web learning (`Character.webLearning`, Room v24, default OFF) distils up to 3 facts per turn into `CharacterKnowledge`, only from web results that turn already received, so it adds no background traffic. Every fact is validated in code, with its source, timestamp and confidence. Learning is capped at 10 sessions per day and 200 entries. Facts come back in later chats as low-priority reference data. The profile has view, delete and clear (`WebLearningTest`, `LearnedKnowledgeUiTest`). Pixel 10 check (2026-10-06, RC4→RC6, `docs/RC4_VERIFICATION.md`, 989/989), on Юлія with real OpenRouter calls:
  - Covered: small talk, a multi-search task, personal talk, Web learning and reuse in a new chat. All pass after two fixes.
  - Fix 1: in a Character chat, the OpenRouter `web` plugin searched every message and broke the persona. Now search is the model-decided `openrouter:web_search` server tool, or, for a model without tools, the plugin with an in-role `search_prompt`.
  - Fix 2: Web learning stored junk from those forced searches and «facts» about the character. Now it keeps only sources the answer used and rejects facts that name the character.
  - Not exercised on the device: the privacy boundary (no outbound data in the scenarios) and local `web_search` (OpenRouter is the only provider).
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
- **Current state:** Unit, Robolectric and androidTest suites exist. The current source passes **857/857** JVM/Robolectric tests, 0 failures/errors/skips, and `assembleDebug` succeeds. New coverage includes `CharacterPipelineStabilizationTest` (photo-offer acceptance matrix incl. paraphrases and the decision-outage fallback, autonomous photo path, reference resolution, error taxonomy, chat isolation, context optimization with before/after token measurement) and resolver field-source tests. HTTP-boundary media privacy tests, deictic edit, photo-offer accept/modify/reject/unrelated and closed-topic final-request tests pass. The installed signed APK predates all of this; live offer/model behavior, instrumentation suite and adapter-level capture for text/search/tool routes remain open.
- **Tasks:** Add adapter-level final-request capture, negative privacy sentinels, race/fault tests, UI golden/interaction checks and a repeatable device smoke protocol. Keep results tied to a specific commit/APK.
- **Dependencies:** Every preceding block contributes its acceptance tests.
- **Tests/verification:** Full JVM/instrumentation/lint/build runs plus recorded Pixel 10 tests; report skips and external gates explicitly.
- **Acceptance:** All applicable tests pass on the final source, and device/external claims have direct evidence.

## 13. Release / Production Readiness — IN PROGRESS

- **Objective:** Reproducible, signed, privacy-reviewed release that upgrades safely.
- **Current state:** Signed RC11/code 59 APK (GriM v2 cert `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`, SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, built from `dbdfd13`, R8 mapping kept with it) installed in place on Pixel 10 with data preserved; 882/882 tests; device results and the three device-found fixes in `docs/RC11_VERIFICATION.md`. Earlier: signed RC10/code 58 (`50c23f82…`). The candidate is not declared production-ready because live provider offer/behavior, full localization, broader security audit and other roadmap gates remain open.
- **Tasks:** Finish preceding gates, R8/ProGuard and manifest/permission audit, versioning, migration/upgrade checks, secret/debug exclusion, performance and final signed APK/source packaging from one commit.
- **Dependencies:** Blocks 1–12 acceptance criteria.
- **Tests/verification:** Clean and in-place install, certificate/hash/version checks, launch/smoke, full regression and artifact/source parity.
- **Acceptance:** Final signed APK and source match the verified commit, no blocking known defects remain, and every outstanding external limitation is disclosed.
