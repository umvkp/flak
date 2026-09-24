# Changelog

Format: `## [version] - YYYY-MM-DD`, sections Added / Changed / Fixed / Removed / Known Issues.

## [0.9.0-dev.14] - 2026-09-24

Follow-up to a dev.13 real-device report: "Stop threw me out of the app — in an agent chat, and in a character chat while it was generating a photo and text together." **The reported crash is not confirmed fixed in this build.** See `docs/TASKS.md` ("STOP crash follow-up") for the full account of what was tried (targeted domain-layer and full Compose UI reproductions of both exact scenarios, all passing without crashing) and why: without a real stack trace from the device, this is still an open investigation, not a resolved one.

### Fixed
- Adjacent defect found while investigating (real, but not confirmed as the reported crash): the `http_request` agent tool built a fresh `OkHttpClient` per call and used its raw blocking `execute()`, which ignores coroutine cancellation entirely — Stop would not actually interrupt this call until its own 45 s timeout, and every call spun up a new connection pool/dispatcher instead of sharing the app's one client. Now shares the injected client and uses the same cancellation-aware `awaitResponse()` already used elsewhere. A narrower, pre-existing gap remains: a slow response *body* (after headers already arrived) is still an uncancellable blocking read — not fixed here, since it is not confirmed related to the reported crash and touches a shared read path used elsewhere.

### Tests
- `NetworkFailureTest.stopDuringAnAgentsHttpRequestToolCancelsPromptlyNotAfterTheCallTimeout` (failed before the fix, confirmed via `git stash`).
- `NetworkFailureTest.stopDuringAnAgentsToolExecutionNeverThrows`, `stopWhileACharacterIsGeneratingTextAndAPhotoTogetherNeverThrows`, `AppUiTest.stoppingAnAgentDuringItsOwnToolCallNeverCrashesTheUi`, `stoppingACharacterWhileItWritesTextAndAPhotoTogetherNeverCrashesTheUi` — all pass, kept as regression coverage even though they did not reproduce the reported crash.

### Known Issues
- The reported STOP crash in agent chats and in character chats generating a photo and text together is **not confirmed fixed**. Needs `adb logcat -s AndroidRuntime:E FlaK:* -v time` captured across the crash to actually pin down.

## [0.9.0-dev.13] - 2026-09-24

Real device bug batch (8 reports from dev.12). Every fix has a regression test confirmed to fail before the fix and pass after (verified with `git stash`, not just "green once"). None of these is closed DONE on real-device evidence — all DEVICE PENDING until confirmed on a phone.

### Fixed
- **CRITICAL**: STOP during generation could crash the app. `ProviderClient.chat()`'s streaming `Callback.onFailure` treated any `IOException` as a real network failure, including the one our own `awaitClose { call.cancel() }` causes on Stop — a race that could misclassify a clean cancellation as `Failed` instead of `Cancelled` (an existing sibling function, `execute()`, already guarded against exactly this). Now checks `!isActive` and closes as a cancellation instead, mirroring `execute()`. Confirmed with a repeated-rapid-Stop-taps test that failed deterministically before the fix.
- **CRITICAL**: a turn could end `Completed` with literally nothing shown — no text, no image, no tool call — indistinguishable from a stuck reply (reasoning-only output, empty choices, a bare `finish_reason` with no content delta). `ChatEngine.run()` only ever checked "were there tool calls", never "is there anything visible". Now such a turn ends `Failed` with a specific reason (`ErrorKind.EmptyResponse`) and Retry, never a silent success.
- Character chat: the character's own text could deny having just sent a photo. A direct photo request bypasses the text model entirely, leaving that assistant message's `text` blank; `ContextAssembler` only ever encodes images for `user`-role turns, so on the next turn the model's own history showed a completely empty turn where it had actually sent a photo — it had no way to know otherwise. Assistant turns with images but blank text now carry a factual note in their own history ("You sent a photo in this turn").
- "Скинь фото на свій розсуд" (send a photo at your own discretion) often produced no photo. The router already routed it the same as "скинь фото", but a bare follow-up ("на свій розсуд" alone, without repeating "фото") had no dedicated pattern. Added an explicit discretion pattern, guarded so it never hijacks an unrelated reply with no photo context.
- The keyboard never switched to normal sentence mode (no auto-capitalize after ".", no autocorrect) in the chat composer or the image-prompt field — both left `KeyboardOptions` at its default (`capitalization = None`). Now request sentence capitalization and autocorrect, via one shared constant.
- Character-chat streaming looked visually jerky. `MarkdownText` re-parsed the whole accumulated Markdown from scratch, synchronously on the main thread, on every streaming tick under 1500 chars — true for most of a reply, more expensive as it grows. The synchronous fast path now runs only once, for a message's very first frame (no scrollback pop-in); every later re-parse during streaming moves off the main thread.
- Deep Research: "Додати вказівку" while a research was actively running had no effect. The UI/service already wrote the instruction to the row, but the running `ResearchEngine` only ever reads its checkpoint/config once, at the very start of a (possibly long) run, and its own frequent `save()` calls silently overwrote the addition with that stale in-memory copy before it was ever read. `save()` now merges in any externally-added pending instructions and always adopts the freshest config (the engine itself never writes to config, so this is safe); also fixes the identical race for "виключити домен" mid-run.
- Under a pure photo message (no visible text), "Гілка з цієї відповіді" (branch, which didn't work there) and "Копіювати відповідь" (copy, which had nothing to copy) are now hidden; every other action (Поділитися, Деталі відповіді…) stays, and the text-message action bar is unaffected.

### Added
- Import instructions/prompts from a file (TXT/MD/PDF/DOCX/XLSX/PPTX — the same safe extractor already used for character reference files) wherever they were previously only typed by hand: Character → Інструкції, Agent → System instruction, Project → Інструкції проєкту, and per-chat instructions. Always opens an editable preview titled with the source file name before anything is saved; never confused with ordinary knowledge attachment (a separate reference row).

### Known Issues
- A character does not spontaneously initiate sending a photo on its own very often. The tool (`generate_character_image`) is already offered on every character-chat turn with an image model, and its description already invites autonomous use ("use when… showing is more natural than describing"); how often a given model actually chooses to call it on its own is model behavior, not a code defect, and is intentionally not forced (a photo must never appear on an ordinary text reply that didn't ask for one).
- `ImageSpeedBenchmarkTest` (unrelated to this release) remains timing-sensitive to the build environment; confirmed to fail identically on the commit before this batch, so not a regression here.

## [0.9.0-dev.12] - 2026-09-24

### Fixed
- Character turns that produced a photo instead of text never updated `CharacterState` (mood, relationship, scene, last-interaction time), memory or open topics: `ChatEngine.run()`'s direct-image branch returned before the end-of-turn continuity call. `retryImage()` had the same gap on every path (success and failure). Both now run continuity whenever the turn ends `Completed`, never on `Cancelled`.
- Crash: Character → State → «Переглянути ефективний контекст» for a character with no chat yet, or a chat with only the character's own greeting. `ContextAssembler.assemble` requires a user turn and threw; the exception escaped a bare `viewModelScope.launch` uncaught. Now guarded with a friendly message; any other assembly failure is caught instead of crashing.
- Character instructions could be silently truncated or dropped in a long chat: the Profile tab's fields (identity, personality, values, behavior rules, boundaries, relationship/memory rules, initiative, goals) were priority-2 and not protected from the token budget, unlike canon and custom instructions. Now protected the same way.
- A character chat's vision context (reference photos sent to a vision-capable text model) could omit the canonical face reference when the chat's own reference picker selection excluded it, despite a code comment claiming "identity first". Fixed to always lead with the canonical face/body, matching the image-generation pipeline.
- `CharacterPhoto` metadata (and its file references) survived deleting a single chat, deleting all chats, or deleting a character via project deletion — it has no cascading foreign key and the existing cleanup helper was only wired into incognito-chat teardown. Fixed in all three places.
- Character editor: unsaved edits could disappear silently on back navigation (system/gesture back and the top-bar arrow both left instantly). Now both ask before discarding. Known remaining gap: the draft still does not survive a real process death or screen rotation.
- Character → Профіль model picker: the "Провайдери" button in the empty state did nothing. Now opens Settings → Провайдери.

### Added
- Diagnostic log `CHARACTER_STATE_UPDATED` (`adb logcat -s FlaK/Job`) recording characterId/conversationId/old and new last-interaction time on every continuity update, for verifying the "Ще не спілкувалися" repro on a real device.

### Tests
- `CharacterContinuityTest.stateAndTimeUpdateAfterARealConversationAndFeedTheNextTurn`, `CharacterEffectiveContextPreviewTest` (crash guards + a deterministic lower-level invariant test), `CharacterEngineTest.characterProfileSurvivesTokenPressureLikeInstructionsAndCanon`, `CharacterSuiteTest.resetStateClearsOnlyDynamicStateAndNothingElse`, `ContextIsolationTest.newChatOfTheSameCharacterSharesCanonAndMemoryButNotHistory`, `CleanupTest` (extended), `OwnersTest.deletingProjectWithMembersAlsoClearsCharacterPhotos`.

### Known Issues
- "Ще не спілкувалися" after a real conversation (State screen) is not fully explained: the plain-text code path traced correct end-to-end in this pass; if it reproduces again, capture `adb logcat -s FlaK/Job` for the `CHARACTER_STATE_UPDATED` line.
- Character editor drafts do not survive process death or rotation.
- `ImageSpeedBenchmarkTest` (a wall-clock parallelism benchmark, unrelated to this release's changes) is timing-sensitive to the build environment and not validated against a real device.

## [0.9.0-dev.11] - 2026-09-24

### Changed
- Legacy tasks #16–#33 audited against `docs/LEGACY_REQUIREMENTS.md` (added to the repo); results with test evidence and device status per task are in `docs/TASKS.md`.

### Fixed
- Device FAIL (dev.10): Deep Research said "add a search key (Tavily, Brave or Serper)" although DuckDuckGo needs none. Root causes: Deep Research, chat and agent screens treated search as available only with an API key (in chat this switched "Веб" off for tool-calling models, so no search ran), and a `searchBackend=Tavily` saved by an older version failed on the missing key instead of using DuckDuckGo. One rule now (`effectiveSearchBackend`): an API backend without a key runs on DuckDuckGo — research, the `web_search` tool and every screen; the red banner is gone (an info note says when a chosen API backend has no key).
- Device FAIL (dev.10): "згенеруй цю саму дівчину але світле волосся на кухні" produced another person. Root causes: the router did not know "цю саму / того самого / цього ж / її ж / його ж / те саме, але", so it was a new generation without the previous picture; and a follow-up on a route "without image input" silently dropped the reference. Now such follow-ups send the previous image as the reference (`input_references`) with "keep the same person", and when the route cannot take an input image (published reference support) or there is no previous image, nothing is generated: "Ця модель не може взяти попереднє фото за основу" with "Використати <сумісна модель>".
- README: version (said 0.9.0-dev.7), APK name pattern (`FlaK-<version>-<type>.apk`), and two outdated claims — an automatic retry after a provider content-policy refusal (removed in dev.9) and "the model picked in the main chat changes the default" (per chat since dev.8). README now lists `/clear`, the time-to-first-token details and the compatible-model action.

### Tests
- `DuckDuckGoParserTest.parsesTheLiveResultsPageCapturedToday` (real html.duckduckgo.com page, FlaK User-Agent), `DuckDuckGoIntegrationTest.apiBackendWithoutAKeyFallsBackToDuckDuckGo`, `researchSearchWithAKeylessApiBackendRunsOnDuckDuckGo` (replace two tests that asserted the failing behaviour).
- `VisualRouterTest.sameSubjectFollowUpsContinueThePreviousImage`, `ImageRoutingTest.t10_sameSubjectFollowUpSendsThePreviousImageAsTheReference` (exact previous-image bytes in the outbound request), `t10b_sameSubjectOnARouteWithoutImageInputGeneratesNothingAndOffersACompatibleModel`.
- `NetworkFailureTest.stopWhilePreparingContextSendsNothingAndLeavesNoRunningState`: Stop while waiting for the chat's first summary cancels at once; the answer request is never sent; message Cancelled, job CANCELLED, Stop gone.
- `ModelSwitchContextTest`: the real outbound request of a character chat after a model switch, for OpenRouter, OpenAI-compatible (Gemini preset) and Anthropic — one system prompt first (Anthropic `system`), complete ordered history from the previous model, the latest message last and once, the new model asked. Passes without code changes: request construction is not the cause of the reported generic/repeated replies.

## [0.9.0-dev.10] - 2026-09-24

### Added
- Time-to-first-token telemetry T0…T7: tap on Send → engine job → context ready → HTTP call → connected → sent → headers / first bytes → first text (or first reasoning). Each stage's duration and the slowest stage are stored with the answer (`meta.ttft`), shown in the message details ("Час до першого токена … від натискання", "Найповільніший етап") and logged as `TTFT` in `FlaK/Job`.

- "Використати <модель>" on the "Ця модель не підтримує референс-фото персонажа" card: a catalog image model that takes reference images (published support first, then the same provider, then recently used). One tap makes it this chat's image model and retries the same request in the same card. Never applied silently.

- `/clear` (also `/очистити`) clears the chat's context: it is not sent to the model; a "Контекст очищено" divider is added, the thread stays visible, and nothing before the divider reaches a model again (answer context, summary, character runtime, image pipeline — one filter in `recentHistory`, no schema change). Agent/character long-term memory is not touched. Exports show the divider.

### Changed
- With the "summary + recent" context strategy only a chat's first summary is awaited; afterwards the stored summary is used for the turn and refreshed in the background (one refresh per chat at a time). Before, the moving window made almost every turn of a long chat wait for a full extra model call before the answer.

### Fixed
- STOP state has one source of truth: `ChatEngine.active` is derived only from the engine's job registry (the same one Stop cancels), published when the job is registered — before it starts — and cleared only when the job has fully completed. Previously a separate set was updated from inside the running coroutine, so Stop appeared late (Send stayed enabled for a moment) and one operation's end could clear another's state. The chat derives `running` from the open chat id instead of the re-emitted conversation row, so a model / image model / chat setting switch cannot flip Stop back to Send.
- Debug diagnostics: `ACTIVE_CHANGED start|end` in `FlaK/Job` logcat.

### Tests
- `AppUiTest.interruptedTextAnswerRetriesInPlaceWithoutDuplicates`: a text answer cut by process death shows "Генерацію перервано", keeps its partial text, sends nothing by itself; "Повторити" replaces it in place with exactly one request and no duplicate turn.
- `AppUiTest.clearCommandResetsTheChatContextWithoutSendingIt`.
- `ChatLifecycleTest.photosUseTheChatsSelection…` expected the pre-dev.9 reference label; updated to the intentional `IDENTITY_PRIMARY_FACE`.
- `ImageRoutingTest.t2b_incompatibleModelOffersACompatibleOneThatTheSameRequestThenUses`.
- `ImageSpeedBenchmarkTest`: controlled before/after benchmark of FlaK's share of image time (report in `app/build/reports/benchmark-image.txt`): preparation 979 ms vs ≥ 1707 ms sequential with two 800 ms preparation calls; 3000×3000 reference encode 348 ms cold vs 0 ms cached (Robolectric, fixed provider delay; not a device measurement).
- `RequestTraceTest` (T0…T7 stages, bottleneck, reasoning-first), `CharacterContinuityTest.staleSummaryDoesNotDelayTheAnswer`.
- `NetworkFailureTest.activeStateFollowsTheJobRegistryAndSurvivesAModelSwitch`, `AppUiTest.switchingModelDuringGenerationKeepsStopAndStopStillCancels`.

### Known Issues
- The reported "STOP disappears after switching model" was not reproduced under Robolectric (the new UI scenario passes on the old code too); device check pending.

## [0.9.0-dev.9] - 2026-09-24

### Added
- DuckDuckGo (built-in) web search without an API key, the default for new users: `DuckDuckGoBackend` + isolated `DuckDuckGoParser` (NO_RESULTS vs PARSE_ERROR, RATE_LIMITED / BLOCKED / NETWORK_ERROR / TIMEOUT with bounded backoff, no CAPTCHA bypass), DDG redirect URLs normalized to real destinations; `web_search` results are marked `fetched:false`, `url_reader` `fetched:true` only after a real fetch. Existing Tavily/Brave/Serper stay as optional backends. Per-agent web permission unchanged.
- Shared SSRF guard (`network/Ssrf.kt`) used by `PageReader`, `HttpDocumentFetcher` and DDG: loopback, private LAN, link-local/metadata, IPv6 ULA blocked on every redirect hop.
- Notification grouping: one stable group `flak_ai_messages` with an updating summary (`InboxStyle`), one notification per conversation (id from conversationId), opening a chat clears its notification and removes an orphaned summary.
- Character state continuity: `Stance` / `StanceKind` (preference, strong preference, opinion, desire, intention, discomfort, uncertainty, boundary) stored in the character state and fed into the next turn with previous value and cause of change; boundaries are not silently downgraded; `voice_drift` quality diagnostics (format/length), no phrase blacklist.
- Full model names: `ModelIdentity` (provider / display name from metadata / exact id), ids wrap between their parts and are never cut to a common prefix; "Деталі моделі" sheet with "Копіювати ID моделі" from the chat header (long press / menu), message header, research and image screens, picker.
- Image pipeline: capability-aware identity routing (a character with canonical FACE/PRIMARY references is never sent to a model that cannot take reference images — explicit "Ця модель не підтримує референс-фото персонажа" card instead of another person), deterministic reference order (PRIMARY FACE → FACE → BODY), `ImageParams.normalize` (internal defaults sent only when model metadata confirms them; unsupported explicit values = actionable error), NEW SCENE vs CONTINUE SCENE (a new neutral request does not inherit the old scene, transcript or blocked prompt), immutable per-request snapshot for Retry, failure kinds UNSUPPORTED_PARAMETER / NO_COMPATIBLE_PROVIDER / REFERENCE_NOT_SUPPORTED / CONTENT_POLICY / PROVIDER_REJECTED with the downstream provider named (OpenRouter → xAI / Black Forest Labs), debug diagnostics (request id, scene source, references, transport, parameters sent/omitted, prompt hash, prep/provider ms).
- "це ти", "оце твоє фото", "ось як ти виглядаєш", "запам'ятай свою зовнішність" with an attached photo make it the character's FACE reference (stored, survives restart); a plain photo never does.
- Deep Research cold-start reconciliation: research rows left "active" by a dead process become PAUSED unless WorkManager really still runs them.

### Changed
- Chat list is laid out bottom-up (`reverseLayout`): the end of the last answer — including code blocks and the action bar — is always reachable above the composer without sending another message; auto-follow only while near the bottom.
- Agent image generation is a real capability gate at three layers (tool offer, router, `VisualEngine.execute`): an agent without "Генерація зображень" never calls an image provider.
- Default image resolution/quality are no longer sent ("2K" came from a middle-of-the-list default).
- Provider content-policy refusals are final: no automatic rephrasing, no provider hopping, no repeated tool call in the same turn (the dev.7 "one clearer rephrasing" is removed).
- Character summaries label turns `User:` / `<Name>:` instead of `assistant:`; the "Реалістичний персонаж" template no longer says "may disagree".

### Fixed
- Last lines / action bar of long answers hidden under the composer until the next message.
- Agent with image generation off could still generate images through the direct image router.
- Every AI answer created a separate notification.
- Research state stuck "running" forever after the process was killed.
- Character reference photo given in chat was used once and forgotten; its face drifted in later photos.
- OpenRouter "No provider … supports the requested parameter(s): resolution 2K".
- A statement with a photo ("оце твоє фото") started an image generation nobody asked for.

### Known Issues
- Open (not fixed yet): STOP disappears after switching model during an active generation; character context/repetition after model switch (gemini generic reply); `/clear` command; latency telemetry and TTFT work; image-studio automatic compatible-model routing (explicit error instead).
- Not verified on a real device: all of the above (Robolectric/JUnit only).

## [0.9.0-dev.8] - 2026-09-23

### Added
- About (Settings → Про FlaK): name, version and build taken from the build configuration (`versionName` / `versionCode` from `version.properties`, never written in the UI), "Копіювати версію", "Що нового" for the installed version and "Усі зміни" (RELEASE_NOTES.md is bundled into the APK at build time). After an update, "Що нового" is shown once.
- Update checker (Про FlaK → Оновлення): current version, latest available, last check. Source: a GitHub repository (`owner/repo` or its URL; releases including pre-releases, drafts ignored) or an HTTPS JSON manifest (`versionName`, `versionCode`, `url`, `notes`). Automatic check at most once a day (cached), "Перевірити зараз" on demand; "Доступна FlaK X" with "Що нового" and "Завантажити оновлення", which opens the link — Android itself asks to confirm the installation. FlaK has no update server of its own: nothing is checked until a source is set.
- Diagnostics (Settings → Діагностика): FlaK version, build, build type, commit, Android version, device model, active provider and model, provider connection status, last network error, last generation error, notification permission, background tasks; "Копіювати діагностику". Never API keys, auth tokens, prompts or file contents; errors are reduced to time, title and type.
- Pinned chats: a "Закріплені" section at the top of the drawer, then the recent chats. The pin order is stable (`pinnedAt`) — activity in a pinned chat does not reorder it; pin/unpin from the long-press menu or the chat menu; small pin icon.
- Temporary (incognito) chat: from the drawer (icon next to "Новий чат") or the chat menu ("Тимчасовий чат", same kind of chat: main, character, agent or project). Indicator in the header. Not in the drawer, search, gallery or backups; writes no long-term memory, character state or shared scene. Closing it — or leaving it for another chat — asks "Закрити тимчасовий чат? Історія цього чату буде видалена." and deletes the chat with its messages, attachments, generated images, jobs, research, photo metadata and summaries. Leftovers of a session that ended with the process are deleted at the next start. Temporary chats cannot be pinned, branched or duplicated.
- Per-chat settings (chat menu → Налаштування чату): model, image model, prompt adaptation, generation fidelity, web search, tools, reasoning, temperature, instructions for this chat, memory (agent/character chats) and the character's reference selection. Every row starts at "Глобально"; "Як у глобальних налаштуваннях" resets the chat. A chat's setting wins over the global default (prompt adaptation included).
- Reference Manager for characters: several tags per photo (Обличчя, Волосся, Фігура, Анатомія, Одяг, Поза, Стиль, Сцена, Інше), enabled switch, manual order (Вище / Нижче), notes and a default set. Per-generation selection in the chat settings: "Вибрати всі", "Очистити", "Як у персонажа". Identity references (face, hair, body) are always sent before outfit/pose/style/scene ones.
- Model capabilities in the model details: Text, Vision / image input, Image generation, Image editing, Files, Tools, Reasoning, Audio input, Audio output, Realtime voice, Video input, Video generation — each Supported / Unsupported / Unknown from the provider's published data. Unknown is never shown as unsupported; audio in/out, realtime voice, video in and video generation are separate facts.
- Prompt inspector: a thin, low-contrast "Промпт ⌄" in the action row of image messages (no extra height when collapsed); it expands smoothly to Original, Adaptation and Final provider prompt (or "Запит надіслано без змін"), reference counts by kind and "Копіювати фінальний промпт". Prompt text only — no keys, auth or image data.
- APK file names carry the version: Gradle builds `FlaK-<version>-debug.apk` / `FlaK-<version>-release.apk`.
- Room schema v10 (`MIGRATION_9_10`): `pinnedAt`, `incognito`, `chatConfig` on conversations; `tags`, `enabled`, `sortOrder`, `notes`, `inDefaultSet` on character references (old roles become tags, the old primary photo first).
- Tests: `ProductFeaturesTest` (per-chat settings resolution, tags and reference priority, selection, version comparison, update availability, GitHub sources, capability matrix, prompt inspector, release notes, a notes/changelog entry for every version), `ChatLifecycleTest` (temporary chat: no memory/state/gallery/search/backup, purge on close and at start; per-chat request bodies; chat adaptation and image model; reference selection in the real photo pipeline and no automatic identity references; update checks with cache; diagnostics without keys or prompts; pinned order), `MigrationTest` 9 → 10, new `AppUiTest` scenarios.

### Changed
- A model picked inside a chat now belongs to that chat only (main chats too); the global default is set in Settings → Моделі. The image model picked in a character chat belongs to that chat (the character's own image model is set in its profile).
- Web search and reasoning toggled in the composer apply to the open chat only.
- The version card moved from Settings → Загальні to "Про FlaK" and "Діагностика".
- The generated photo of a character is at most a scene hint for the next one; it becomes an identity reference only through the explicit "Зробити основним референсом" action.

### Known Issues
- The update checker was tested against a local HTTPS server with GitHub-shaped responses, not the real GitHub API; FlaK has no update server, so a source must be set.
- A temporary chat of a process that the system killed is deleted at the next app start, not at the moment of the kill.
- "Інструменти" in the chat settings is all-or-nothing (no per-tool choice).
- Deep Research started from a temporary chat is listed on the Deep Research screen until the temporary chat is closed.
- Not verified on a real device in this iteration (see `docs/QA_CHECKLIST.md`).

## [0.9.0-dev.7] - 2026-09-23

### Added
- One response state machine: Preparing → Connecting → Thinking → Streaming → Completed (or ToolRunning / Failed / Cancelled). "Підключення…" is shown only until the connection to the provider is established and the request is sent (OkHttp `EventListener` per call: call start, DNS, connection acquired, request sent, response headers, first byte); from then on the answer shows "Міркую…" until the first token. With large attachments the status is "Надсилаю вкладення…" while they upload.
- Request timings per answer (stored in the message, shown in Details → "Етапи запиту" and "Стани"): `request_created`, `request_started`, `dns`, `connection_established`, `headers_received`, `first_chunk_received`, `first_text_token`, `stream_finished`, plus the state transitions. Debug builds also log one `FlaK/Timing` line per answer.
- Image reference fidelity. An attached photo with "зроби так", "те саме, але…", "як на фото" or, in a character chat, "покажи своє фото" is a reference: outfit, scene, framing, lighting, pose and props come from it (identity comes from the character's own references when it has any). Priority: latest explicit request > attached reference > explicit outfit/scene/pose/framing > character identity > style > conversation flavour > enhancement.
- Attribute lock: explicit attributes from the latest request (garments with colour and sleeves, scene, light, time of day, framing, props, "замість…/без…/instead of…") and from the reference override the stored scene; the conversation's old outfit/place/light are named as "Do not show" so they do not drift back. The user's reference photo is sent to the image model with a legend (character identity vs. the user's reference: match its outfit/scene/framing, not its face). A vision-capable chat model writes a short REFERENCE_BRIEF of the photo (no face description) for a precise prompt.
- Settings → Images: "Адаптація запиту" (Вимкнено / Безпечно — default / Посилено) and "Точність генерації" (Точно / Збалансовано — default / Творчо; with a reference Balanced behaves as Strict), radio rows with an info dialog.
- Prompt adaptation for image prompts only (chat messages are always sent verbatim). Safe turns colloquial/ambiguous style words into precise visual language and never changes explicit attributes; Strong also appends "Preserve exactly: …" / "Avoid: …" from the attribute lock; Off sends the words as written. Original and adapted prompt with reasons are shown in the image inspector ("Показати початковий запит (до адаптації)").
- After a provider content-policy refusal: at most one clearer, non-explicit rephrasing, only when an ambiguous style word in the original has such a reading with the same content. Sensual style wording is rephrased only for an explicitly stated adult subject; FlaK never adds an age or "adult"; anything that may involve a minor, or explicit content, is never rephrased or retried. A second refusal is one failure card that says the clearer wording was refused too.
- Debug-only `FlaK/Image` trail: RAW USER IMAGE REQUEST, REFERENCE IMAGES COUNT, REFERENCE MODE, CHARACTER INSTRUCTIONS SUMMARY, ADAPTATION MODE, ORIGINAL PROMPT, ADAPTED PROMPT, ADAPTATION REASON, FINAL IMAGE GENERATION PROMPT (text only).
- Failure category "content blocked by provider" ("<Провайдер> відхилив запит за своїми правилами", type "Provider content policy" in Details).
- Tests: `StreamingStateTest` (thinking before the first token, headers only with the first token, keep-alive comments, a chunk followed by a pause, 10 identical requests with the same state sequence and progressive text, character chat), `PromptFidelityTest` (attribute extraction, reference modes, lock priorities, Off/Safe/Strong, signals, one rephrasing rule), `ReferenceFidelityTest` (regression cases A–D: kitchen reference, tank top instead of sweater, couch → kitchen, mug kept; refusal → one rephrasing; Off; no stated adult; second refusal; plain chat reference), UI tests for "Міркую…" instead of "Підключення…" and the new image settings.

### Changed
- Streamed text is persisted with a throttle that always writes the trailing chunk: a chunk followed by a pause is visible immediately instead of waiting for the next chunk or the end of the answer. The first chunk is written at once.
- An attached image in a character chat with a photo request is routed to the character photo pipeline (0.9 confidence); in a plain chat to image generation.
- Character photo prompts: framing from the lock drives the camera, pose from the reference, mood only changes the facial expression; Strict/Creative fidelity lines; the previous shot is not reused as a reference when the user attached one.
- The chat UI tests that held the provider response now expect "Міркую…" (the request was already sent), not "Підключення…".

### Fixed
- "Підключення…" stayed on screen for 15–20 s while the model was thinking and the whole answer then appeared at once: the status stayed Connecting until the first model event (there was no transport stage), and the 50 ms write throttle dropped the last chunk before a pause.
- Character photo requests ignored the photo the user attached; the scene was taken from the conversation brief (sweater, couch, evening) instead of the reference (kitchen, tank top, daylight, mug).
- Explicit words in the latest request ("в білій майці", "на кухні", "вдень") could be overridden by the character's stored scene.

### Known Issues
- Not verified against real providers in this iteration: the 10-request Gemini streaming check on a phone (Wi-Fi and LTE), real content-policy refusals, and whether a given image model actually follows the reference and locked attributes (FlaK guarantees they are in the request). See `docs/QA_CHECKLIST.md`.
- Gemini's OpenAI-compatible endpoint sends the answer in few large chunks after thinking; FlaK shows each chunk as it arrives but cannot make the provider stream finer.
- Prompt adaptation rules are lexicon-based (Ukrainian, English, Russian); unknown wording is passed as written.
- The reference brief needs a vision-capable chat model; without one the photo still goes to the image model, without a text description.

## [0.9.0-dev.6] - 2026-09-23

### Added
- Background execution: every request is one persistent `GenerationJob` (Room schema v9, `MIGRATION_8_9`) with chat, message, request, provider, model, prompt, attachment references, character, state, attempt and error. The request runs in the application-scoped engine (not a screen) and is kept alive by a `dataSync` foreground service started at the user's action, with an ongoing notification and "Скасувати".
- Notifications: channels "Завдання ШІ, що виконуються" and "Готові результати". When FlaK is in the background, exactly one notification per finished attempt ("Зображення готове" / "Відповідь готова" / "Не вдалося створити зображення" with the root cause); tapping opens the right chat scrolled to the result. In the foreground only the in-chat state changes.
- Contextual POST_NOTIFICATIONS offer on the first generation (never at first launch); denying keeps everything working without the notification.
- Recovery after process death / Force Stop: unfinished jobs become "Генерацію перервано" with Retry (no endless loader, nothing re-sent automatically).
- Controlled retry for connection failures before a request is sent (DNS, connect, no route): 2 / 5 / 10 s, then one failure.
- Debug-only lifecycle log (`FlaK/Job`): JOB_CREATED, JOB_STARTED, APP_BACKGROUND, WORKER_RUNNING, PROVIDER_REQUEST_STARTED, NETWORK_RETRY, JOB_COMPLETED, NOTIFICATION_POSTED, JOB_FAILED, JOB_CANCELLED, JOB_RECOVERED (no keys, base64 or file content).
- Image generation canvas: a large square animated field (dot matrix gathered by slow attractors, soft wave and glow in FlaK mint/teal on deep green), drawn in one Canvas without recomposition per frame; real phases only (preparing / generating / waiting for network), no invented percentages; reduced-motion variant; cross-fade and size settle into the result.
- Character reference files: photos (JPG/PNG/WEBP) and text files (TXT/MD/PDF) with preview, name, type, size, replace and remove; text files are given to the chat model as labelled reference context, photos stay image references; instructions stay separate and first.
- One compact failure card per root cause with Retry / Change model / Details (provider, host, error type, HTTP, request ID, technical message).
- Up to 10 images per message (gallery picker and attach limit).
- Tests: `NetworkFailureTest`, `BackgroundExecutionTest`, `CharacterFilesTest`, `MultimodalPayloadTest`, new `AppUiTest` scenarios (network failure card, Connecting/streaming above the composer + Stop, canvas → background → notification → result, cancelled image, notification offer, character files).

### Changed
- Image generation failures are classified by cause (DNS, no connection, timeout, TLS, auth, rate limit, model unavailable…); the operation (image / answer) is context, not the category.
- When the image host is unreachable during a model tool call, the turn ends with that one failure instead of asking the model again.
- Retry of an image repeats the same request in the same message (same prompt, references, character, tool arguments; same job, next attempt); a second tap while it runs is ignored and Stop cancels it.
- Generated and attached images keep their aspect ratio (no random cropping) inside a bounded box that has its final size before the pixels load.
- User file chips show name, type and size.
- Research runs use the shared "Завдання ШІ" notification channel.

### Fixed
- Two error cards for one DNS failure ("Не вдалося створити зображення" + "Немає з’єднання з провайдером"); raw exception text as the primary message.
- Retry left the image card in a loading state when the provider returned no image; cancelled retries lost the original request.
- Retry of a failed answer could race with a running one and drop the answer.
- Header of an image turn showed the text model instead of the image model.
- File chips of multi-part messages displayed raw JSON.

### Known Issues
- Real-device matrix (Home, screen off, lock, Wi-Fi↔LTE, notification tap, permission denied, process kill) is simulated in Robolectric only; not run on a phone in this iteration. See `docs/QA_CHECKLIST.md`.
- A request interrupted by process death cannot be resumed: the supported image APIs are single HTTP requests without a remote job id.
- IME (on-screen keyboard) behaviour during generation is not covered by automated tests (Robolectric has no keyboard).
- Gemini's reply to images was not verified with a real key.

## [0.9.0-dev.5] - 2026-09-23

### Fixed
- Model picker "jump" at the bottom of the list: leftover scroll/fling at the end of the list was handed to the bottom sheet, which moved by ~124 dp and sprang back. Reproduced in `ModelPickerStabilityTest` (325 px shift on dev.4, 0 px now).
- Model picker order and geometry are fixed while it is open: favorites, "recent", background catalog refreshes and status results update only the row itself; fixed 64 dp rows; no empty-state flash or "reset" row insertion on open.

### Added
- Capability icons per model (image generation, vision, tools, reasoning, files, audio); image generation and vision are separate capabilities.
- Central capability fallback for providers that publish no modalities (e.g. plain OpenAI-style `/models`).
- Availability status dot (green available / grey not checked / red unavailable with reason) from a cached `ModelAvailabilityService`: one model-list request per provider, TTL, timeout, bounded concurrency, plus evidence from real chat requests.
- Quick filters: All, Available, Image (generation only), Local, Favorites.

## [0.9.0-dev.4] - 2026-09-23

### Added
- Agent tools `start_research`, `check_research_status`, `read_research_report`, limited to the agent's own conversation and project.
- About card in Settings → General (version, status, build, commit) with "Copy diagnostics" (no keys, no chat content).
- Deep Research engine tests (duplicates, primary-source follow, verbatim quotes, contradictions, citation repair).
- `tools/apk_regex_check.py` and `tools/icu_literals.py`: check regexes with ICU4C, the engine Android uses.

### Fixed
- Primary documents linked from a mirrored article are followed regardless of which copy is read first.

### Removed
- Unused legacy research state machine.

## [0.9.0-dev.3] - 2026-09-23

### Fixed
- App closed on sending any message or generating an image: the intent router used the `(?U)` regex flag, which Android's ICU regex engine rejects (it works on the JVM, so JVM tests passed). Replaced with portable word boundaries; a test now rejects ICU-incompatible flags.
- Errors during a send are shown as a notice/failure card instead of closing the app.

## [0.9.0-dev.2] - 2026-09-23

### Added
- Context-aware multimodal chat: images are generated from natural language in any chat (no image mode needed), with a hybrid intent router (message + conversation type + active image + visual topic + attachments) and a `generate_image` tool for ambiguous cases.
- Conversation-scoped visual context and generation snapshots (Room schema v8, `MIGRATION_7_8`), used for follow-ups ("ще одне", "з іншого ракурсу", "зроби фон світлішим") and restored after restart.
- Character scene state per chat (location, activity, clothing, held objects…), updated from the conversation and from the continuity pass; optional shared continuity per character.
- Image runtime inspector in message details (intent, subject, character, references, model, compiled prompt).
- Settings → Cleanup: delete all chats / projects / agents / characters, clear all memory and context — separate, confirmed, transactional, with counts.
- Deep Research defaults in Settings (depth, auto-start, project files).

### Fixed
- Added saving of generated images through Android MediaStore (original bytes, correct MIME, `FlaK_<timestamp>` names, success shown only after the item is finalized; Retry on failure).
- Fixed chat composer covering assistant responses: the list now uses the composer's measured height as bottom padding and stays pinned when the composer grows or the keyboard opens.
- Fixed layout jumps when switching models (fixed-width model chip, frozen picker catalog while closing).
- Fixed keyboard obscuring Save/Apply controls (keyboard dismissed on Save/Done, scrollable sheets above the keyboard).
- Fixed Character RAW photo requests losing Character identity: photos in a character chat are always of that character; RAW is a capture style; identity comes only from the character's own canonical references.
- Improved Character visual-reference continuity (previous shot used only as scene reference).
- Reworked Deep Research UX (question → optional plan → start → progress → report; advanced options hidden).
- Reduced scrolling jank in long conversations.

### Changed
- Redesigned Settings navigation and category iconography (grouped sections, colored icon tiles).
- Image mode now runs through the same pipeline (in a character chat it produces a photo of the character).

### Performance
- Reduced unnecessary Chat recompositions (Markdown block cache, no per-item placement animation).
- Streaming updates are batched (persisted at most every 50 ms; only the last Markdown block is re-parsed).
- Improved LazyColumn stability (stable keys and content types, no smooth scroll per token).
