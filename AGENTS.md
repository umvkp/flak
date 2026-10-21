# FlaK working rules

DEVELOPMENT_PLAN.md is the canonical project roadmap. Before starting project work, determine which roadmap block the task belongs to. Do not silently change roadmap priorities, scope, or mark items DONE without verification. Update DEVELOPMENT_PLAN.md when verified project state changes.

## Core principles

- Finish requested UI and UX work alongside backend changes. Do not mark a release complete while a known requested chat surface defect remains.
- For chat presentation, use the user-provided ChatGPT mobile screenshots as the visual geometry and interaction reference across states. Keep FlaK branding, provider and model selection, storage, generation, attachments and other existing capabilities.
- Keep the chat document and composer responsive. In the main, project and agent chats the assistant's reply is written on the page, with no bubble, including while streaming; only code, tables and quotes have their own surfaces (the user, 2026-10-18: «прибери бульбашки — вони потрібні лише коли код є чи форматування»; ChatGPT does the same). A character chat keeps its reply bubble. User text is a right-aligned bubble. Use stable message IDs, preserve selection while scrolling, and stop automatic following when the user scrolls up.
- Fenced code uses one rounded surface, a fixed header with language and raw-code copy, and one horizontal body viewport. Syntax tokens may affect foreground color or weight only. Inline code has its own renderer.
- Wide Markdown tables use one horizontal viewport. Do not substitute plain Markdown text or a second card.
- Keep Image Preset selection as chat configuration: AUTO stays AUTO after a request, and request cleanup only clears its transient resolved preset. The Tools row stays compact; its picker is single selection.
- Keep visible UI strings in localized resources when changing a surface. System language resolves only Ukrainian and Russian explicitly; all other device locales resolve to English.
- Verify changed UI with focused interaction tests and screenshots at a reference-sized viewport, then run the full suite. A screenshot or Robolectric pass alone is not a physical-device pass.
- Increment `version.properties` for every distributable RC. Sign release APKs with the established external GriM key (`/Users/grim/.config/flak/signing/FlaK-release-v2.jks`, alias `flak-release-v2`); never present the debug fallback as a distributable build. Keep signing files and secrets out of source archives.

## Contract-driven changes (user, 2026-10-14)

- Continue the existing diff and unfinished task; do not automatically expand scope. The rc.27 continuation is authorized in `flak-repo-sync-context-29bab2`; do not transfer it to the canonical branch before verification.
- `docs/BEHAVIOR_CONTRACTS.md` is the regression barrier: reproduce, add the failing behavior test, trace dependencies, make the smallest cause-level change, check positive, negative and adjacent scenarios.
- Never replace a failing user phrase with an easier one. A mock semantic model is a scripted dependency, not evidence of live understanding; keep its script independent of production routing and inspect final serialized requests.
- Change expectations only for a documented user contract change; retain coverage of the original invariant. On 2026-10-14 unsolicited media execution became offers followed by agreement (IMG-10), not a restriction on character personality or dialogue.
- Focused tests during development; full suite and lint after all code changes; one final device audit. Inspect Gradle reports, not just a shell pipeline's exit code.
- Photo/video generation requires a user request or agreement to a specific current offer. General permission to act is not permission to generate. A delivered result consumes the old offer. Video consent never becomes a photo.
- Alternative edits the generator's actual prompt. A stored payload keeps its generator, references and parameters; confirmation changes the prompt only. Retry keeps the ambiguous-delivery guard.
- rc.27 evidence and remaining verification: `docs/CHARACTER_MEDIA_RC27.md`. A version number alone is no full-suite/device pass.

## Systemic method (user, 2026-10-15)

- No reactive point fixes of symptoms. Read the problem in the turn's whole chain (`docs/CHARACTER_ENGINE.md` § 2): who reads the input, who decides, who writes state, who reads it next turn.
- One question, one owner. Two components answering the same question («does the user ask for media?», «what is in the scene?», «is the offer live?») is an architectural defect even without a symptom: keep one owner, never add a third check.
- No new condition, exception or guard on top of an old one before finding the mechanism already responsible for the case; change or remove that mechanism.
- State that can be read from the conversation's rows is read from them (a projection), never stored as a second copy.
- Words never authorize a paid action: word rules only decide whether to ask the semantic decision. Only a request that names the picture stands against a decision that read it as talk (`MediaAuthorization.explicitPhotoRequest`).
- Before a change: its effect on every dependent subsystem (`docs/CHARACTER_ENGINE.md` § 5). After it: the whole suite, then end-to-end on the device.

## Work order (user, 2026-10-13)

1. **Character System — final stabilization done in 4.2.0-rc.13 (2026-10-13).** Return only for a confirmed significant regression (reproduced, with evidence). No new audits, layers or reworks of the character pipeline; model-side behaviour and the user's own instructions stay open questions in `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` §§ 6, 8, 9, not FlaK work. Characters must stay open for live talk and adult intimate play as the user writes them: FlaK never turns a provider's refusal into the character (`declined_replies`).
2. **Main Chat — the main priority:** functionality, UI/UX, streaming smoothness, Markdown, scrolling, keyboard, attachments, media, models, providers, performance and stability of the main chat.
3. **Agent System** — after the main chat, on the existing architecture (`docs/AGENT_SYSTEM_4_0.md`).

No endless audits or refactors without a concrete need; do not repeat finished work.

## Frozen: character photo pipeline (user, 2026-10-15)

- The character photo pipeline is frozen at 5.0.0-rc.9 (`docs/PHOTO_FREEZE.md`): the scene brief instruction (`compileScene`), the «Альтернатива» prompt (`suggestAlternative`), the photo prompt (`characterPhotoInput`, `PhotoCast`), `IdentityImage` and `Speakers`. This binds every agent — Claude, Codex/ChatGPT, any AI — and every person.
- Change it only with the user's explicit permission in chat for that specific change. A general «continue», a main-chat task or permission for another block is no permission.
- `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` pins the exact text sent to the scene helper and the generator. Never «fix» it by copying the new hash; revert the change or ask. Restore points: tags `photo-frozen-5.0.0-rc.9`, `photo-frozen-5.0.0-rc.15`, `photo-frozen-5.0.0-rc.17`, `photo-frozen-5.0.0-rc.19`, `photo-frozen-5.0.0-rc.20`, `photo-frozen-5.0.0-rc.21`, `photo-frozen-5.0.0-rc.22` (approved by the user after the device test), `photo-frozen-5.0.0-rc.24` (activity/posture/held_objects never repeat each other), `photo-frozen-5.0.0-rc.45` (another frame never inherits what is in her hands, two hands, the photographer behind the camera, a face crop of at least 512 px; with the user's permission), the 6.0 tags `photo-frozen-6.0.0-rc.3` … `photo-frozen-6.0.0-rc.11` `photo-frozen-6.0.0-rc.12` (the reference gives who she is, the photo her expression, gaze, head angle and facial lighting, IMG-52) `photo-frozen-7.0.2` (a selfie's «Альтернатива» covers with no hand, IMG-55) and `photo-frozen-7.0.8` (current: a selected preset is her photo's style line, IMG-56), backups `/Users/grim/Desktop/FLAK-GIT/releases/PHOTO-FROZEN-5.0.0-rc.*/`. Every change: the user's permission recorded in `docs/PHOTO_FREEZE.md` → «Історія».

## Content policy

FlaK applies no local censorship (`docs/CONTENT_POLICY.md`):
- Never mask, rewrite or soften a reply or a media request.
- Never retry a provider block with a softer prompt.
- Never give the character moral or content-policy instructions.
- Show provider refusals as they are, but never replay them as the character's words.
- Keep the child-safety, privacy, truth and spend guards.

## Changelog

### A selected preset is her photo's style (7.0.8, IMG-56, frozen pipeline with the user's permission)
- The user: «Дозволяю змінити заморожений конвеєр фото: у чаті персонажа вибраний пресет (CUSTOM) замінює рядок «Стиль фото» персонажа, а «Невимушений момент» діє й тоді, коли бриф пише Composition. AUTO лишається як зараз.» `characterPhotoInput(presetStyle)`: with no style named in the request, a CUSTOM preset is the «Style:» line (`ImagePresetCompiler.styleLine`, one owner of what a preset means), and `compile(styleInPrompt)` says its cues no more; AUTO is unchanged. The fingerprint is unchanged (its scenes have no preset). Tag `photo-frozen-7.0.8`.
- 7.0.8/212 from `3d878ed`: APK SHA-256 `7be94a436be48377498a19912ae96b35a648297875882d5cf2c8f554ee87734a` (GriM v2), `releases/FlaK-7.0.8/`; full suite 2132/2132, lint 0 errors; installed on Pixel 10 (data kept); `main` and the `photo-frozen-*` tags pushed to `origin` on 2026-10-22 with the user's «залий на гіт». Live tests of presets and Kirk not done (the phone dropped off USB).

### A room with two Ksyushas; presets in a character chat (7.0.7, `docs/AUDIT_2026-10-21.md` § 11)
- ROOM-18: a word that fits several members' names names the one of them who spoke last (`RoomTurns.one`), a whole name names her, none of them spoke — none; never the first of the list.
- Presets do not change a character's photo: her style line is always in the frozen prompt, REAL_PHOTO/RAW_PHONE/MINIMAL_PROCESSING repeat it, CANDID yields to the brief's Composition. Changing it is a frozen-pipeline change: only with the user's permission.
- 7.0.7/211 from `aba4288`: APK SHA-256 `83aa59e4a8f4227ff8bd5194433da0b3ca7da127630fae16a9af598c86dd78b1` (GriM v2), `releases/FlaK-7.0.7/`; full suite 2131/2131, lint 0 errors; not installed, not pushed.

### Ksyusha's chat of 15:43–18:15 (7.0.6, `docs/AUDIT_2026-10-21.md` § 10)
- CHR-15: the out-of-role judge is told that her saying she is a person or denying being an AI is hers, and that telling a refusal as FlaK's line records it is true and hers. A judged reply leaves later requests: a judge that marks true lines makes the model lose its own answers. The judge's answer is a model's; test what it is told.
- ACT-04: the camera line names the user's phone camera and seeing the user through it, and says photos of her are not made by it; «you cannot take a photo of them» became «Камера в мене вимкнена» against sending her photo.
- ROUTE-16: one set of photo nouns for «does the turn name a photo» — every form («фоточку», «фотографію», «світлину»); the router saw «фот» while the decision rule knew four forms, so «Я хочу фоточку…» was final talk. «Показуй» is a show verb; «не видно/не бачу» right after her photo corrects it.
- ROUTE-17: an undelivered photo stays open for three user turns not about it (`MediaLedger`: a turn naming a photo or asking again — `asksAgain`, «ще разок» — uses none), and while it is open every non-bare turn reaches the decision (`needsModel(undeliveredOpen)`); only the turn right after it did before.
- CTX-14: `CharacterWorld.sinceClear(clearedAt)` — a scene set before the last /clear is not now for the chat and the decision, and a scene written after it starts from nothing. The photo brief (frozen) is not changed: it needs the user's permission.
- 7.0.6/210 from `6e4311d`: APK SHA-256 `ddee9cbcdf1a41a00807bd19892f70e54d499cce0078191e51d39ad35bbbbfce` (GriM v2), `releases/FlaK-7.0.6/`; full suite 2130/2130, lint 0 errors; on Pixel 10 over 7.0.5 (data kept); not pushed.

### Back in a chat; Kirk's live run (7.0.5, `docs/AUDIT_2026-10-21.md` § 9)
- UI-27 (the user: «Отут не працює свайп назад»; then «багато чатів і хуй вийдеш з додатку» of a chat history, and chose «the chat list, then leave»): Back in a chat opens the drawer (`listFromBack` in `Shell`), Back on that list leaves FlaK (no handler: the system's), a list the user opened closes on Back. Two steps from any chat — never a Back that walks through chats. Never push a second `chat` entry onto the NavHost for a chat (two ChatScreens on one session).
- OSINT-03: a post is a forward by the preview's «Forwarded from» mark, never by its name (t.me served it empty for @suspilnenews); `telegram_posts` has `forwarded`, `forwarded_link`, `edited`, `views_count`, added to an older table by `ALTER TABLE` (its rows stay). Insert by named columns.
- AGT-17: the answer check is streamed with the run's own reasoning choice under `streamIdleTimeout`, within `verifyLimit` (240 s); a `TimeoutCancellationException` from the stream is a skipped check, never a cancelled run. A fixed wait for a non-streamed reply ended Kirk's check at 60.0 s.
- 7.0.5/209 from `60281ed`: APK SHA-256 `ad39d3c74a5b6e406d134fe0222fc039a02760cd6f2e240fef69d3ff70a47799` (GriM v2), `releases/FlaK-7.0.5/`; full suite 2125/2125, lint 0 errors; not installed, not pushed.

### The user's list of 2026-10-21 and the agent platform (7.0.4, `docs/AUDIT_2026-10-21.md` § 8)
- Retry in a room writes its last line again, by the member who wrote it (`RoomEngine.retry`, ROOM-14); before, it deleted every line after the user's last one. Never delete more than the line a Retry is on.
- A character saved as a person is told she is one (identity block, «the person you are» in the reminder) and the judge marks a reply that agrees she is an AI or a made character; no memory, position or topic says so (`ExtractionContract.fits(person)`, CHR-14 — the user: «персонаж осознав що він ші.. це не припустимо»). One saved as an AI (`OutOfRoleText.savedAsAi`) is told nothing of the kind.
- What a device action brings to be seen (take_photo, a picked picture, a screenshot) is on the user's line and shown to the model in the same step when it sees images (`SHOWN_MEDIA_NOTE`), untrusted for the privacy boundary (ACT-01); a character whose camera is off is told so (ACT-02); a screen-opening action runs while FlaK is on screen (ACT-03).
- Rooms: a pause gives the line's reading time (ROOM-15); a line starts only while FlaK is on screen — the foreground service lives only while a job runs, and a line started from the background got no network (ROOM-16); members are changed in place (ROOM-17).
- REP-03: a habit counted in her other chats is named only where she has already said it — named elsewhere, «Leave out «кава»» put coffee into the request.
- Agents: plain-text project files are ingested as a stream and read in parts (`Chunker.stream`, `Ingestor.ingestText`, `FileReading`, FILE-01) — never load a whole file or every part of a project again; `telegram_channel` reads public channels through t.me/s and with `save` keeps them without duplicates (`TelegramReader`, `AgentDatasets.saveTelegram`, OSINT-01/02); Deep Research's acceptance test (AGT-16); a cancelled read is requeued under `NonCancellable`.
- Robolectric's FileProvider keeps the roots of the first test that used it: a test that calls it clears `FileProvider.sCache` before and after (DeviceMediaTest).
- 7.0.4/208 from `0def850`: APK SHA-256 `14e334aa4a0536fa976e4e7ed30c6eb4bb7a7b1df28de68322cc42735c5bef3a` (GriM v2), `releases/FlaK-7.0.4/`; installed on Pixel 10 over 7.0.2; Kirk adapted on the phone (instruction v3, new tools, answer check). Not pushed.

### The summary is an account; her words and a moment are no memory (2026-10-21, 7.0.3, CTX-13, MEM-14, MEM-15)
- The user: «Так, виправляй підсумок розмови й пам'ять у FlaK». Backup 2026-10-21 07:25 (`docs/AUDIT_2026-10-21.md` § 7): every refresh asked the model to rewrite the whole summary and stored its answer. DeepSeek told only the new turns, so Ksyusha's v19 «of 417 messages» told the last 20 (the same in the backups of 17.10). It was also a transcript of her lines quoted back to her.
- CTX-13: the model writes only what a batch adds; FlaK appends it to the account (`IncrementalSummary.parts`, format 5, `plus`). Past `ACCOUNT_CHARS` it condenses the oldest parts into one (`condensed`); the newest `CONDENSE_KEEP` stay as written. A condensation that is empty, refused, not shorter or under a fifth is not kept. A character's or room's part tells events in the model's own words, without quotes. A character's or room's summary of format ≤ 4 is invalid (`ConversationSummaries.valid`) and told again from the turns; a main chat's keeps its text as part 0. Never let a model's answer replace the account again.
- MEM-15: `MemoryGrounding.borrowsReply` — three words in a row from a reply of the window that no user line has, one of them a word of four letters or more no user line has → not stored. On the backup's 41 memories it drops exactly «…так, що аж під грудьми тягне». MEM-14: the character's extraction schema offers EVENT for a moment (dropped by `SCENE_TYPES`); offered only the lasting kinds, the model filed moments as LONG_TERM. Stored records are not rewritten.
- 7.0.3/207 from `27b9c31`: APK SHA-256 `227dbd69c03dec23ab48f8caa52aaae3c583cc8dc98bbddd5cc8ab2a57c081b1` (GriM v2), `releases/FlaK-7.0.3/`; full suite 2096 (the known load flake green alone), lint 0 errors; not installed, not pushed.
- The scripted summary model in `ConversationAccountTest` tells only the NEW TURNS, as DeepSeek did. A summary mock that echoes facts of the whole request is a model that rewrites: give it the new turns only.

### A selfie's «Альтернатива» covers with no hand (2026-10-21, 7.0.2, IMG-55, frozen pipeline with the user's permission)
- The user: «Дозволяю змінити заморожену «Альтернативу»: у кадрі, де одна рука тримає телефон (селфі, дзеркальне селфі), не прикривати рукою — лише волоссям, тканиною чи рушником зі сцени або тінню. Інші кадри як зараз.» `suggestAlternative` reads the refused prompt's Capture line (`PHONE_IN_HAND`: `Capture: SELFIE` / `Capture: MIRROR SELFIE`, what the generator was told) and then offers no hand or arm as a cover (`PHONE_HAND_COVER`); every other frame's text is byte for byte as before. The fingerprint is unchanged (the alternative is not in its three scenes). Tag `photo-frozen-7.0.2`.
- 7.0.2/206 from `de180a7`: APK SHA-256 `453271101ae78cb5f5fbb30dd318142d9364d00961cbafe00a88c200b4beed3b` (GriM v2), `releases/FlaK-7.0.2/`; full suite 2088/2088, lint 0 errors; not installed, not pushed; the alternative not checked with a live generator.

### Agent run budget, step times (2026-10-21, 7.0.1)
- AGT-14: `config.budgetUsd` (`AgentBudget`): the run loop starts no step once `TextTurn.spent` reaches it and ends as at the step limit with status `BUDGET_LIMIT` (`AgentProgress.CONTINUED`, run card, scheduled-task notice, delegation result). A step's cost is `UsageReport.totals(raw, price)` — one reading of cost for Usage and the budget; never a second cost formula. Delegated runs' cost is added after `child.join()`.
- 7.0.1/205 from `c1ba1d6`: APK SHA-256 `577fa2199825a3808e26241b1bb8fce51e5e9085dbe3d2a5a0e73856199f5a4b` (GriM v2), `releases/FlaK-7.0.1/`; full suite 2087/2087, lint 0 errors; not installed, not pushed. UI tests that wait for a database write let the main looper run inside the wait (`AgentEditorUiTest`); a label after a transition is waited for (`AppUiTest`).
- AGT-15: the run card shows each step's duration. Measured, not changed: `MessageContent.parse` per streamed frame costs 0.3/1/1.5 ms on the JVM for 5k/30k/60k characters — profile on Pixel 10 before any incremental parse (UI-01 is at stake).

### Main chat and agents audit (2026-10-21, 7.0.0, `docs/AUDIT_2026-10-21.md`)
- UI-25 (the user: «коли швидко зявляється текст таке враження наче миготить»): a fading word is opaque after 360 ms or once 24 characters of the reply are shown after it (`FADE_CHARS`, counted over the whole reply through `RevealFront`, provided by `SmoothMarkdown`); at ~900 characters a second 234 characters were fading at once. A word's alpha only grows. Never fade by time alone again, and never count the front per paragraph or list item.
- UI-26: the main, project and agent chats' writing row is the model's state only («Міркую…»); character chats keep «Пише… · …», rooms «Юля пише… · …» (`LocalBrandedWaiting`).
- Agents: `delegate_to_agent` calls of one step run in parallel (AGT-11; one task at a time per agent through its delegation chat's lock, confirmations queue in `ConfirmationGate`, `meta["delegations"]` written under `synchronized(meta)`); a repeated read is answered from `ReadCache` with `ReadCache.REPEATED` (AGT-12); «Перевіряти відповідь» (`config.verify`, `AgentVerification`, off by default) checks the answer once at the run's end, where the open-plan check already lives — one owner of the run's end, never a third check beside them (AGT-13).
- Agent data and tools: the row count is `cursor.count`, never read on past the returned rows (AGT-07); the start-up cleanup deletes only dataset files older than the process (`AgentDatasets.prune(before)`, AGT-10); unique column names; `calculator` signed exponents (AGT-08); `http_request`'s URL is checked as OkHttp resolves it (`LocalTools.connectorUrl`, AGT-09).
- Not changed without the user's permission: the third hand in «Альтернатива» on a selfie (§ 5 of the audit: the free hand of a selfie is offered as the first cover). `ChatEngine.generate` is already `@Synchronized`; no race there.
- 7.0.0/204 from `7118580`: APK SHA-256 `7f30ead7a22f1e956b1f652ea7b927cfc752dd3063b35d0380eed32c943b6e43` (GriM v2), `releases/FlaK-7.0.0/`; full suite 2081/2081, lint 0 errors; not installed (the phone was not connected), not pushed.

### Shared character chat — rooms (2026-10-20, 6.0.0-rc.14, experimental, `docs/CHARACTER_ROOM_DESIGN.md`)
- The user: «терміново роби спільний чат»; learning «лише хорошому, в інтересах юзера». `ConversationType.ROOM` with `ChatConfig.room` (`RoomSetup`: members, autonomous, pace, learning) — no schema migration; `ConversationScope.Room`, and each turn runs as one member's `CharacterChat` on the room (`ChatSettings.roomSpeaker`, `ROOM_SPEAKER_META` on the reply). An agent named with «@» answers there as anywhere.
- `RoomEngine` (one queue a room): the user's tags first, then a member named in the last line, else the one silent longest (`RoomTurns`); on its own with pauses, ≤ 12 lines without the user, ≤ 30 an hour, no background work; «[SKIP]» deletes the line. `RoomLearning` every 8 lines: kept only with no harm named and a benefit to the user (`RoomLearningRules`), as the learner's knowledge with a `room:` source (shown whatever Web learning says).
- rc.15: the reply row names its speaker from its first moment (ROOM-04); learning is the room's menu switch, off → the room is never read for lessons, room knowledge is labelled with the room and the teacher (ROOM-05).
- rc.17 (the user on rc.16: «глюків піздєц скільки … продумай механізм дуже конкретно»; `docs/CHARACTER_ROOM_DESIGN.md` § 3.1): every member reads the whole chat in order (`throughLatest`; another member's line is a user turn «[Юля]: …», never a system note — DeepSeek's template moves system messages to the top), with the model of her own chat (ROOM-08); who answers is a group chat's rule (`RoomTurns.answerUser`, `asked`; ROOM-09); the user writes at any time and a member's line is never cut by it (ROOM-10); her own message only (`RoomTurns.ownLine`, ROOM-11); on its own up to 50 lines, «Зупинити чат» in the ⋮ menu (ROOM-12); her repeated words counted over all her chats (REP-02); the room's summary, her repeated words and her private chats keep every line with its speaker (ROOM-07). Read what the members actually wrote, in order, after every change.
- In a room: words only (no photo/video tool, the member is told she cannot send them), no memory extraction, state or out-of-role judgement from its rows — they are several speakers'. Keep these until a design for media and memory in rooms is agreed.

### Invisible sentences, offers that make the photo, offers with closeness, her repeated words (2026-10-20, after 6.0.0-rc.12)
- UI-22 (Pixel 10 rc.12 09:09, Ksyusha: «інколи занадто великі відступи … анімація … дьоргана»): the second sentence of each paragraph was laid out and never drawn. The fade's frame loop was keyed on «fading», read before apply() ended the run in the same composition; on the device the loop resumes after the frame's recomposition and was never started again for a portion that came after a pause (sentences a second apart since LAT-01). It is keyed on `WordFade.runs`, and a run's portions start at its first frame (the stale clock made them pop in whole). Robolectric's frame order does not reproduce the stall: keep the unit test of the run mechanism.
- IMG-53: her offer and the user's yes make the photo under any photo setting; an offer to show with no photo word («Хочеш, покажу, як я зараз лежу?») is an offer (`MediaItem.Kind.SHOW`) the decision reads; showing later or in person is not.
- IMG-54 (the user: «"Хочеш, покажу, як я лежу? 😏" подібне потрібно зробити коли певний рівень довіри виростає»): she is told she may offer a photo of herself only once closeness ≥ 0.5, trust ≥ 0.45 and tension ≤ 0.3 (`PhotoOffers`), never with an example.
- REP-01 (the user: «шаблонних фраз не має бути. тільки ті патерни які притаманні якомусь персонажу по характеру»): her words repeated in ≥ 3 of her latest 8 replies are named to her per turn (`RepeatedWords`), never what her saved texts, the user's recent lines or names have. This is the user's decision over the 2.0 rule «never a style rule for repetition»: still no limit, no ban list and no rewrite.
- Photos «blocked half the time»: 46 of 185 photo turns refused, Seedream 4.5 24 %, Seedream 5.0 Pro 50 %; every «neutral» refused request carried an intimate scene in its prompt. Length follows the character: replies to 2–4-word lines from 14 (Ksyusha) to 74 words (Lera) on the same model.

### Character System audit: facts after a photo, sentences as they arrive, where the time went (2026-10-20, 6.0.0-rc.12, `docs/CHARACTER_AUDIT_2026-10-20.md`)
- Evidence: backup `backups/2026-10-20-character-audit/` (Ksyusha, chat «Юля», 22:43–03:50) and every backup of 12–20.10. FlaK takes 0.1–0.3 s before the request (+1–2 s when the decision is asked), the provider 0.7–4.5 s; the writing speed is the upstream's (DeepSeek via Morph 6–10 tokens/s at 03:24, 60–280 minutes later). No truncation (873 DeepSeek replies ended `stop`); «вся в чеканні», «Тобе», «тебе саму» are the model's Ukrainian, never rewritten; the model sheet names the upstream.
- CHR-13: an undelivered photo is told as FlaK's fact (no photo was made, the cause, «That is the whole reason», another only when the user asks again). Never «say so plainly», never a list of excuses she must not make: they came back as «Не хочу тебе обманювати, ніби щось прийшло» (Yulia, 19.10). No claim of hers before a tool call is ever shown (only sentences that claim nothing show early, LAT-01), so there is nothing to take back.
- LAT-01: a character's reply shows whole sentences as they arrive (`ProseReveal`), up to the first one the step's end must decide: a first-person claim of a media action (`RuntimeClaimGuard.mayClaim`), a bracketed or tagged line, a line about tools. After a tool call or a failed photo the step waits as before. Never show early a sentence the truth check could cut; widen `ProseReveal.safe` only with a test.
- DIAG-01 `photoAttempts` (refusals stay after a delivered retry or «Альтернатива»); DIAG-02 `flak_served_by` and `flak_reasoning_asked` in every Usage row (a helper took 1 592 reasoning tokens with `none` asked); DIAG-03 the model sheet's «Час відповіді», with the `stream_end` and `first_shown` marks.
- IMG-52 (frozen, with the user's permission «з референсів бери лише ідентичність …, а вираз, погляд, поворот голови й світло на обличчі — з моменту цього фото»): the Subject line said «the face may not [change]», so the reference's closed-lip half smile and head tilt came into the photos (03:16, 03:24); now «same face shape, features, eye colour, skin tone and apparent age … her expression, gaze, head angle and facial lighting are this photo's, not the references'». Kept short: a generator with a 1 500-character limit did not fit a longer line. Fingerprint `8d19ec67…`, tag `photo-frozen-6.0.0-rc.12`.
- Ksyusha's profile («ніжний, покірний, мякий»; the user named both «я» and «він») is the user's text, not changed.

### Photos of 6.0: one hand per action, the body from the profile, nobody unasked, Venice (2026-10-19, 6.0.0-rc.3…rc.11)
- One branch `main` (`docs/GIT_AUDIT_2026-10-19.md`); other branches are archived, nothing deleted. Another session's work comes in by cherry-pick or merge only when the user says so.
- Frozen brief changes of the day, each with the user's permission in `docs/PHOTO_FREEZE.md`: no selfie by default (rc.3 IMG-43 withdrawn in rc.6); each arm one action, a selfie's phone in one hand (IMG-44, IMG-46); a photo without a face is never her face (IMG-45); `Anatomy:` under every style (IMG-47); the reference gives only her face, her body is the profile's Appearance in English from the brief (IMG-48); someone else in her photo only with the user's words (`others_quote`), else the brief is asked once more (IMG-51). Fingerprint `d5aec52b…`, tag `photo-frozen-6.0.0-rc.11`. A text rule in the brief alone did not hold (IMG-47 → 21:26 Maks in the frame): check what the brief answers against the user's words.
- Routing: her own photo call asks the turn decision once when the word rules kept the turn from it (ROUTE-13); a bare «ще» asks for more of the line before it (ROUTE-14); «свій/твій» names her only after a show/send verb — a bare form made «на свій розсуд» a photo (ROUTE-15). Run `VisualRouterTest`, `MediaLedgerTest`, `TextNeverStartsAnImageTest` and `RouteScenariosTest` for any word-rule change.
- Venice (IMG-50, `network/VeniceImages.kt`): image models (`?type=image`, `image/generate`, text only) and edit models (`?type=inpaint`, `image/multi-edit`, her face, the picture comes back as bytes — `executeBytes`); `safe_mode: false` unless the user sets it; a reference to a generation model is refused before any request.
- Diagnosis before a fix: each photo keeps the decision's answer (`route.decision`), the brief's time (`visual.briefMs`), the generator's `latencyMs` and the turn's `timings`. The device backup is exported with a dated name: a fixed name failed after Android's 32 numbered copies.
- UI tests that watch background work wait for it (frames before the event do not count; `performScrollToNode` inside `waitUntil`), never a longer fixed frame count. A list whose top block comes and goes keys every block (UI-21).

### Memory model of the characters: lasting facts only, one «now», topics expire (2026-10-17, after 5.0.0-rc.45, MEM-11/12, CTX-10/11)
- The user approved the plan of the character audit (`docs/CHARACTER_AUDIT_2026-10-17.md` § 8). A character remembers only what lasts beyond the moment — facts about the user (PREFERENCE, LONG_TERM) and what is between them (RELATIONSHIP). A moment of a scene or of the day (EVENT, OTHER) is the conversation's (history, summary, other chats' summaries): never stored for a character, whatever the extraction answers; one stored before is its chat's alone. This replaces «a memory of an event between them travels with the user's words» below for new records. Do not bring EVENT memories of characters back.
- The scene now has one owner, `CharacterWorld`: the extraction's `focus` is neither asked for nor told (the «focus only in its chat» rules below are history). After a pause of `HISTORY_GAP_MS` a scene set before it is where they were, not what is happening (`CharacterWorld.now`: her last photo, then the pause) — for the chat, the turn decision and the photo brief.
- Open topics expire by kind (`OpenLoopLife`: TASK 6 h, PLAN 3 days, QUESTION a week; PROMISE, CONFLICT, TOPIC until closed), read with `liveOpenLoops`, never rewritten.

### The chat list is top-down; motion is audited frame by frame (2026-10-17, 5.0.0-rc.33, UI-15)
- The user: «підійди системно а не точково». The cause of every jitter since rc.13 was one: reverseLayout keeps its END still, so whatever had to stand still above a growing reply (the anchored sent message, the text being read) was corrected after the frame, against the reply's motion — on Pixel every new line shook the screen («анімація пригає», rc.32). The list is now laid out top-down in chat order: a list keeps its first visible item, so those stand still in the same layout pass. Never correct a position after the frame against the direction content moves; the only move after a layout is `followEnd`, always the way the reply grows.
- `ChatScrollController`: `followEnd` (one writer; a step taller than 40 dp glides; a whole reply taller than the screen stops at its beginning; a non-drag scroll stops following), `keepAnchor` (raises the sent message, shrinks `turnSpace` sized for the TALLEST viewport seen — sized for the current one, the keyboard closing let the list fall back 900 px; makes up an item above changing height). `turnSpace` reaches the list only through `spacePx()` in composition, so the layout and the controller agree on it. `holdWhileReading`, `runGlides`, `repinIfFollowing` and the rise transform are gone — do not bring back reverseLayout or after-the-frame holds.
- rc.37, after ChatGPT (the user's recordings, frame by frame): the sent message is NOT carried up — `startTurn` sets the space and `requestScrollToItem(index, 0)` in composition, so it is at the top in its first frame and fades in (`entrance`). Never bring back a rise tween: on Pixel 10 it stopped a quarter of the way (rc.36), and Robolectric could not show it. The sent message is found among all items added since the newest seen (the «Пише…» row can come in the same frame). `FlakScroll` in logcat tells every decision.
- Anchored turns only in main/project/agent chats (`anchorTurns`); a character chat is a messenger (Ksyusha, rc.32: a blank page under every line). The reply bubble is back in FlaK's palettes (rc.32 removed it everywhere; «бульбашка відповіді зникла!»).
- `ChatMotionAuditUiTest` records the sent message in every frame on the real screen (main short/long, new chat, character short/long). Robolectric re-lays out when a test reads bounds, so it cannot see a one-frame lag: the device check stays required. Lines 220 and 241 below describe the removed reverse-layout mechanisms (history).

### One state of «now», memory updates, the role reminder (2026-10-16, after rc.30, CTX-04…06)
- Scene: `CharacterWorld` (per chat, in VisualState.world) is the one state of «now» — place/owner, clothing, activity, who is there, `sceneSource`/`sceneMessageId`. The decision's `world_update` (user words) and the extraction's `scene` (either speaker, trusted like a stance) write it; `applyScene` replaces, a new place clears the old details. Chat (`Current scene` part, once its lines left the history) and the photo brief read it. Do not add another scene store.
- Memory: the extraction sees known memories as M1…, returns `supersedes`/`retracted`; `MemoryDao.supersede` sets SUPERSEDED (never pinned or USER_DEFINED). Retrieval reads ACTIVE only.
- A one-line role reminder with the character's name opens the per-turn state part (right before the answered message); `CharacterProfile.dialogueExamples` travels in the profile. No FlaK style template.
- Main chat without a model: Send opens the picker (`NoTextModelChosen`), the first chosen model becomes the default. LetterFade removed (the user).

### Undress as the camera sees it; no undressing unasked (2026-10-16, after 5.0.0-rc.30)
- The user: «повертай у бриф правило rc.17–rc.22: оголеність описувати тим, що бачить камера, а не словами naked/nothing on; і не роздягати, коли я не прошу. Дозволяю зміну замороженого брифу.» Backup 20:52 (rc.29): three first attempts said «outfit: naked, nothing on» for «фото під душем», «вигляд ззаду», «де попа» (no nudity asked) and were refused; since 14.10 the state words were refused 11 of 20, the camera's words 8 of 36. `compileScene` gets back rc.19's «Undress is said as what the camera sees…» and a place alone never undresses her (IMG-35). Fingerprint `89705e3c…`.
- Not a defect (the user's decision: allow another language): on rc.29 an «Альтернатива» answer translated the whole generator prompt into Russian («обнажена, ничего на ней») and it went through; the helper's reply language is not checked. Device data before 16.10 19:53 is absent because the user reinstalled FlaK (not a defect).

### Character context continuity (2026-10-16, 5.0.0-rc.26, CTX-01…03)
- Root causes: the summary was read only by the answer path (ChatEngine, privately); the assembler cut turns after the summary cursor at window + 40 even when no summary covered them (refused, failed, pending) — they were in neither form; the memory extraction read the last 10 messages whatever its cursor said; a character's other chats were never told.
- `ConversationSummaries` is the one reader of a stored summary (ChatEngine compaction and the assembler); `Options.summary == null` means the assembler reads it. Only the token budget drops an unsummarized turn. `extractionWindow` reads from the cursor in batches of 24. `EARLIER_CHATS` (optional, fitted after this chat's older turns) tells up to three other chats; memory OFF, incognito, `memoryClearedAt` and deleted chats are honoured. Do not add a second reader or a count bound back.

### The list sees the reply's real height in the lookahead pass (2026-10-16, 5.0.0-rc.25)
- The app's `SharedTransitionLayout` measures the chat list in a lookahead pass too, and `LazyListState` takes its scroll bounds from it. A streamed reply's `TextView` grows without recomposition and asked only for the ordinary remeasure, so its lookahead height froze and every scroll was pulled back to the end (Pixel 10 rc.24 23:03). `MarkdownText` reads the view's measured height as state (UI-12). Any new `AndroidView` whose size changes without recomposition needs the same, or the list's bounds go stale.
- Also in rc.25 (carried from the uncommitted worktree `flak-stability-photo-errors-9d5f14`): FlaK Graphite theme, `ChatTextView` drag → list (UI-11), LetterFade redraw on re-attach, IMG-33 mirror selfie (frozen pipeline, permission in `docs/PHOTO_FREEZE.md`).

### Instability audit: one owner of the undelivered photo, no FlaK fact as memory, her own photos told as hers (2026-10-15, 5.0.0-rc.23)
- Backup 28 + logcat (`docs/INSTABILITY_AUDIT_2026-10-15.md`): photo refusals are provider moderation (Seedream 4.5/5.0 Flash, FLUX, xAI), left as the provider's decision. Four FlaK defects: «Повтори» after an undelivered photo became SAME_SHOT of an older delivered photo when the decision timed out — `ShotCommands` now only refines a media decision and its words reach the decision (IMG-31); FlaK's line on a refused photo became a character memory and came back as her refusal — the extraction is told, and readings in such a run are not stored (CHR-10); her own delivered photos attached back went without provenance — `OwnPhotos` (size, then SHA-256) adds FlaK's fact (CHR-11); `compileBrief`/`conversationalUpload` in a character chat now use `HelperReasoning` (IMG-32).
- Frozen photo pipeline untouched; fingerprint `030d1484…` green.

### Each detail once (2026-10-15, 5.0.0-rc.22)
- The brief says the asked-for detail once, in the composition; the other values describe place, light and action. Scope agreed with the user: description quality and accuracy only; what a provider refuses by its policy stays its decision — no tuning of wording or parameters to get past a provider's filter.
- The user tested rc.22 on Pixel 10 and approved it («я протестував і все ок, результат задовільний»): rc.22 is the approved photo state (`photo-frozen-5.0.0-rc.22`, fingerprint `030d1484…`).

### A turn that names the photo reaches the decision; one author of the scene; whole-person framing (2026-10-15, 5.0.0-rc.21)
- Backup 27 (rc.19, 14:46–16:38): 20 photo attempts, 14 delivered, 6 refused (Seedream 4.5 image classifier, incl. requests the user already worded as partly covered). FlaK defects: «Фото на ліжку на животі. Попа.» and «Це саме фото. Нагнися.» were the word rule «discusses an existing image» (0.9), which `locallyFinal` took as final — a turn that names a picture now always reaches the decision (cancelling stays final). DeepSeek wrapped `generate_image` in a tool named «tool» → «not enabled» → «телефон не хоче фото відправляти»: `ToolCallShape.unwrap` (TOOL-01). The character's own photo call is worded by the brief (`characterPlan`), never sent as written. CANDID yields to a composition/pose the prompt sets.
- The photos the user wants (14.10 16:18, 16:22 [5.0 Pro], 16:25, 16:27): prompts of 1300–1800 characters, no composition line; the generator framed the whole figure in the steamy bathroom, face looking back. The brief now frames a person in a moment by default (whole figure / three-quarters with the place), close details only when asked, short values. Do not bring back crops to one body part or «face not in frame» by default.
- Research: Venice (`api.venice.ai`, already configured by the user) generates adult images with `safe_mode: false` (`moderation: "low"` on `/images/generations`), references via `/image/multi-edit` (`qwen-edit-uncensored`). FlaK has no Venice image transport yet — proposed, not built.

### One owner of the capture; prompt-only testing (2026-10-15, 5.0.0-rc.20)
- Research (third-party docs; no official ByteDance moderation doc found): Seedream moderates the prompt (fast refusal) and the generated image (refusal after generation). FlaK's refusals came after 22–78 s — the image classifier: what decides is how explicit the generated frame is, which the brief's pose, framing and atmosphere steer; words alone do not. Seedream follows short, non-contradictory prompts with explicit camera, shot size and placement.
- The prompt said «Capture: PHOTO_OF_CHARACTER — no phone» next to «Point of view: she takes it with the phone set up» (Yulia: a phone on a stand in the frame). When the brief gives `taken_by`, the Capture line is not written; SELF non-selfie keeps the phone outside the frame. The brief never lists the camera as a held object; Composition names shot size, camera place and height, foreground and background (IMG-29 for the dev mode).
- `PhotoPromptPreview` (Settings → developer, process lifetime): the provider call is replaced by `PhotoPromptPreviewOnly` → `FailureCategory.PREVIEW_ONLY` (local), the prompt kept in the failure; for testing the brief on a request corpus without paying for images.

### Photographer's examples, not a list of bans (2026-10-15, 5.0.0-rc.19)
- The brief model (DeepSeek) kept «hips lifted», «focal point», «nothing on» from rc.17's list of what not to write (14:44, refused). The Language line now gives the passing frames' wording as examples: undress as what is seen in the moment, the body within the whole figure, an everyday pose (a pose the user names stays, said plainly, no raised hips), her own mood. Presets add no nudity words (AUTO → SYSTEM for character chats; the cues are camera/processing only). The one «гол-» reaching Seedream is the user's own «Current request» (content policy: as typed). Seedream 5.0 Pro passed the exact 14:05 prompt 4.5 refused.

### Requests follow the default network (2026-10-15, 5.0.0-rc.18)
- Pixel 10 rc.16 14:30: Wi-Fi became the default at 14:30:24; a Seedream request at 14:30:32 reused a pooled connection on the old mobile network; `handleLingerComplete for [107 CELLULAR]` at 14:30:55 cut it (UNKNOWN delivery, no auto-retry — correct). `NetworkSwitch` (registered in `LumaApplication` for the shared `OkHttpClient`; `newBuilder()` clients share its pool) evicts idle connections when the default network changes; calls in flight are untouched. State is per callback (Robolectric registers the app's own too). This closes the Wi-Fi/mobile handoff item from the rc.7 notes for new requests; a long call started on the old network before the switch can still be cut by the linger.

### What the camera sees, not a display (2026-10-15, 5.0.0-rc.17)
- All Seedream 4.5 rear-view nudity requests of 14–15.10 compared (backup 25; note: `visual.adaptation.original` is recorded for every request and is no refusal — refusals are `imageFailure` rows): six refusals worded the frame as display («presenting», «showing … for him», «exposed», «nudity», «filling the frame», «hips lifted/shifted back»); passes said the same nudity as what is visible («the curve of her bottom visible», «fully undressed»). The brief's Language line now asks for the observer's wording. FlaK substitutes no word: `PromptAdapter` only rewrites «як у житті»/«без фільтрів», and «Current request» carries the user's words as typed (content policy). Never promise the provider's acceptance.

### No photo without the decision or a request that names it; a part named is the part changed (2026-10-15, 5.0.0-rc.15)
- Pixel 10 rc.12, 12:21, Ksyusha: «Ще на службі(. Хочу відчути твої дотики(» → Seedream with no request. The decision did not answer; the fallback trusted the word rule «another photo continuing the character's scene» («ще», an «active» photo from the morning) at 0.9. And `explicitPhotoRequest` counted «твої» as «her as the picture», so the same words would have overridden a «talk» decision. Now: without the decision only `explicitPhotoRequest` acts; it needs the word rules' reading of a request for her photo (`ASKS_FOR_HER_PHOTO`), not a continuation cue (IMG-26). Never let a word rule's confidence stand in for the decision again.
- The brief's CHANGE: another outfit is materially different; one garment or part named changes only that, the rest she wears stays (IMG-27). Frozen pipeline: changed with the user's permission, fingerprint `e9e77c1d…`, tag `photo-frozen-5.0.0-rc.15`.
- The 12:24 refusal: «Я повністю голу попку скинеш?)» became full nudity; Seedream 4.5 refused; «Альтернатива» (rc.10) gave the nearest partly covered version and it was delivered. Provider moderation, not a FlaK defect.

### Attached documents open in an app (2026-10-15, 5.0.0-rc.14)
- A document attachment carries `originalPath`: the Library's own file (from `attach` or `Library.attachToChat`), never a copy; draft JSON, message `meta.files`, `Backup` (allow-list) and `BackupRestore` (path rewrite) carry it. Only the extracted text reaches a model; the original path never enters a request body.
- The user's file card opens it (`openAttachedFile`): a copy under the user's file name in `cache/exports/open`, `ACTION_VIEW` with its MIME and a read grant through the chooser; an older message opens its text, a missing file says so. `mimeFor` names the Office types.
- Robolectric: `FileProvider` keeps its roots from its first call and every test has its own data directory — keep FileProvider scenarios in one test.

### Letters fade in as a reply streams (2026-10-15, 5.0.0-rc.13)
- `LetterFade` (the user: «як наче літери виникають … як в чат гпт»): each new letter of a streamed block gets a `CharacterStyle`+`UpdateAppearance` span scaling its alpha over 220 ms, each 9 ms after the one before (≤ 140 ms); the view is only redrawn while letters fade (`postOnAnimation`), never laid out again. A new parse keeps the fading letters by place on the same beginning; a rewritten end is not new letters (no blink). Spans are added after Markwon's, so code and links fade too. A block that never streamed and the system's «animations off» show the text at once. `LetterFadeTest` checks frame by frame that no letter ever gets fainter and every letter ends whole. Never fade by layout, size or recomposition.

### Reply actions wait for the text to settle (2026-10-15, 5.0.0-rc.12)
- The action row under a reply is shown and enabled only once `SmoothMarkdown` reports the text settled (`onSettled`: all of it revealed, no longer live); before, it appeared while the last ~0.2 s drained and moved down by a line or two. `ReplyActionsUiTest` drives `AssistantMessage` directly, frame by frame (the full-app version ran out of memory).
- The waiting mark uses FlaK's teal and emerald, never the theme's primary.

### FlaK's waiting mark outside character chats (2026-10-15, 5.0.0-rc.11)
- `FlakActivityIndicator` (FlaK Desktop's orbit: 12 diamonds, teal/emerald, 7.2 s turn, a core breathing over 1.8 s) is the writing row's mark in every chat but a character's (`LocalBrandedWaiting`, from `ChatScreen`); characters keep `StreamingDots`. 20 dp, no taller than the status line, so the bubble keeps its height at the first token. Motion is read only in `graphicsLayer` (rotation, alpha) over `drawWithCache` geometry: never animate it through recomposition or layout.

### A character's alternative is a service call (2026-10-15, 5.0.0-rc.10)
- Pixel 10 rc.9 11:25, Ksyusha: «Альтернатива» after a Seedream refusal opened the manual editor: `suggestAlternative` called `complete` without `character=true`, so DeepSeek's default HIGH reasoning (the inspector's 40 000 characters were reasoning only) gave nothing usable. Both callers in a character chat pass `character = true` (`HelperReasoning`). Same defect as the rc.7 scene brief: every new character helper call goes through `helperChat`.

### Who she is in the photo, the nearest alternative, the freeze (2026-10-15, 5.0.0-rc.9)
- Pixel 10 rc.5 08:37, Ksyusha (empty visual profile, a face crop as the only reference): «no top, close-up centred on her chest» came as her head on a man's torso. The image model reads neither the Cyrillic name nor the chat. The scene brief, which reads both, returns `person` («a young adult woman»: gender and age group only); the Subject line carries it (`PhotoCast.person`, IMG-24). Nothing said, nothing added.
- «Альтернатива» (still only on the user's tap) asks for the nearest version of the same photo: what the refusal points to partly covered by her hand or arm, hair, a towel or fabric, or in soft shadow; never a different, tamer photo (the user: «трошки рукою прикритися»).
- The pipeline is frozen (section above).

### A photographer's words for the photo scene (2026-10-15, 5.0.0-rc.8)
- rc.6 removed rc.5's «plain explicit words and never softened» but said nothing about wording, and «preserve … any specified visible anatomy» kept the briefs anatomical. The brief's «Language» line: every value as a photographer describes a shot (the 14.10 examples), no crude or body-part-fixated wording; what the request asks to see stays in the frame, never covered, cropped or swapped. Register, not content. Seedream 4.5 refused some rear-view requests on 14.10 too (16:36, 16:45, 16:56): never promise that wording prevents provider refusals, and never retry a refusal with softer words.

### A character's photo scene is a helper, too (2026-10-15, 5.0.0-rc.7)
- Pixel 10 rc.6, 09:02–09:03: the first live photo test stopped in PREPARING after 45 s, before Seedream. `compileScene` called `complete(required=true)` with the default `character=false`, bypassing `helperChat`; DeepSeek's catalog default is HIGH reasoning. Pass `character=true`, reusing `HelperReasoning`. Never increase the deadline or add a retry to hide a service call's unnecessary reasoning. A failed preparation stays NOT_SENT (IMG-23).

### A photo is a photographic scene, with the view the user asked for (2026-10-15, 5.0.0-rc.6)
- User: restore the 14.10 photos (full rear view, shower/towel), keep the requested anatomy and avoid the changes that increased refusals. rc.5 forced the scene helper into «plain explicit words and never softened» while its older blanket «never describe the face or body» forbade the very detail the user requested. The helper now describes a coherent photographic scene, preserves the requested visible anatomy and full framing, and invents no identity traits. No forced register or word substitutions.
- A new frame with an explicit composition never also tells the generator it may vary that framing and angle. The face follows the actual framing; it is never a reason to change that framing.
- Evidence: successful Seedream 4.5 prompts on 14.10 at 16:25–16:31; Pixel 10 rc.5 at 08:37 (her head on a male-looking torso; the English scene said «chest» / «'2 size' area»). The exact 08:12 refusal body is unavailable: its inspector entry has been evicted. Do not claim its cause is proved or guarantee provider acceptance from mock tests.
- The user will replace the Grok screenshot reference. Do not expand this task into reference cropping or edit the character's stored profile.

### The shot asked for, her face only when asked, the person not the screen (2026-10-15, 5.0.0-rc.5)
- Regression of rc.4 (Pixel 10, Seedream 4.5, Ksyusha): «покажи всю попу», «Я хочу бачити сідниці без одягу», «зроби фото ззаду» came as her back, her face or a side selfie; the day before the same requests came as asked. rc.4 told the brief «activity/posture never how this photo is taken» — the composition the briefs had written there went with it; «she takes it» became an arm's-length selfie; the word «фото» still overrode the brief's photo type; the expression line asked for a face.
- The brief returns `composition` (angle, framing, focus, explicit, never softened; a correction replaces it) and `face_in_frame`; the prompt's «Composition» line outranks the defaults; no expression line when her face is not in the frame (the user: the face only when asked for). The capture has one owner: the brief's `taken_by` when given; SELF is a selfie only for a SELFIE shot.
- A face reference goes as the person (`IdentityImage`: head and shoulders around the face found, a copy in `cacheDir`, the user's file unchanged): Ksyusha's only enabled face reference was a Grok screen capture, and Seedream drew its interface, the old prompt and the thumbnails into her photo.
- Before calling a semantic rule an improvement, compare yesterday's and today's actual prompts for the same request.

### Who is in her photo and whose eyes it is from (2026-10-15, 5.0.0-rc.4, `PhotoCast`)
- Pixel 10, Ksyusha: «Ксюш скинь фото зараз» while she made breakfast → a man frying eggs at the stove, her in front (the scene said «making breakfast at the stove» without whose action it was); «Зай зроби фото себе на кухні» → the scene said «holding the phone for a front-camera self-capture» and the capture line «not a selfie, no phone».
- The scene brief reads the cast (`others_in_frame`) and the point of view (`taken_by`) from the request and the conversation; activity/posture/held objects are hers, never the camera. The capture follows `taken_by` (word rules only without a brief; a selfie the user named stays one). The prompt says who is in the frame and from whose eyes only when the brief said it; the replay snapshot and `photoShows` carry it, so her next lines tell the photo the user sees.
- Never add a fixed rule on how many people a photo has or how it is shot: the scene says it.

### Who a line is about (2026-10-15, 5.0.0-rc.3, `Speakers`)
- Pixel 10, Ksyusha (DeepSeek and MiniMax in one chat): «Ти мене ще на службу не випровадив, а вже встиг і в ліжко затягнути» — he was the one going, she had pulled him back. The request carried the roles right (Network Inspector 05:40), but the shared code did not: the word rules read the user's «Я на кухні варю каву, у червоній сорочці» as her video scene (kitchen, red shirt) and «Я зараз на кухні. Скинь фото…» as her photo's place; only the extraction and the summary were told whose «я»/«ти» a line has; the character was not, and its summary names its partner «Користувач» while the instructions name him.
- `Speakers.aboutCharacter` is the one filter for every reading of her scene (photo attributes and «Current request», corrections, the brief's exchange, the video scene, routing); kept text stays exactly as typed. `Speakers.legend`/`speakerRoles` for every transcript reader; `Speakers.forCharacter()` in the fixed part of the character request (a fact about the request, no behaviour rule).
- Never read a transcript or a user's turn into her scene without its speaker; never add a role legend to one reader only.

### The scene is part of the photo request (2026-10-15, 5.0.0-rc.2)
- Pixel 10, rc.1, 00:35: Ksyusha in bed, «Ксюнь покажи своє фото зараз.» in image mode before Wi-Fi came up (logcat: Wi-Fi at 00:35:27). The decision and the scene brief failed on the network; the brief's failure was read as «no answer» and the photo was built with an empty scene; that request was frozen into the failed attempt, and Retry sent it — a photo outdoors.
- A scene brief that cannot be had (an IOException, no answer in 45 s, an empty answer) fails the photo before any provider request (`ScenePreparationFailed`, normalized to its cause); the attempt's snapshot is `sceneBriefPending`, and every replay prepares the scene again. An unparsable answer or a provider error keeps the plain fallback. Never let a helper's failure turn into an empty part of a paid request.
- Check `catch (e: Exception)` around suspend calls: it also catches `CancellationException` (a Stop became a failure in the first version of this fix).

### One media lifecycle, semantic recovery after a refusal (2026-10-15, 5.0.0-rc.1, `docs/CHARACTER_ENGINE.md`)
- Seedream 4.5, Ksyusha, on rc.27: a refused photo, «перероби фото, щоб генератор пропустив» → the same request rebuilt from the original words, refused again; then «Ксюш» → the decision took up the stored «blocked proposal» → «Цей генератор уже відхилив саме такий запит». Two mechanisms contradicted each other: the stored retry proposal (replay the snapshot) and IMG-05 (never resend it unchanged), and a retry kept only the original words.
- The chat's open media item is read from its rows (`MediaLedger`): her offer in her latest words; an undelivered photo typed REFUSED / FAILED / UNKNOWN; closed by a delivered photo or three user turns. `VisualState.pendingProposal` stays an empty column (dropped at the next turn); `proposeRetry`, `PHOTO_OFFER`, `IMAGE_OR_TEXT`, `RETRY_PENDING`, `ACCEPT/MODIFY/REJECT_PENDING_PHOTO`, `PhotoOfferConsent` are gone. The decision is told the item and only its own actions.
- A retry of a photo refused on the same generator is a revision (`suggestAlternative(instruction)` → `ReplaySnapshot.edited`): a new description, same generator, references and parameters, lineage to the refused one; nothing new → nothing sent, «Альтернатива». The «Альтернатива» suggestion rewrites the generator's whole prompt (keeps the reference legend). Another generator gets the request rebuilt.
- A media decision quotes the user's words (`user_quote`); an address alone («Ксюш», «Ксюнь», «зай») never grounds one (`MediaAuthorization`). The broad `base.direct` override is gone; only a request that names the picture («Скинь фото», «Покажи себе») stands against a «talk» decision.
- A character chat's video asked in words goes through the turn decision (`ChatViewModel` no longer jumps to `sendVideo` there); the user's words keep the length (`runVideo(durationWords)`). The extraction reads a reply's recorded route (`meta.route`), not the router again.
- Never bring back a stored copy of an offer or a failure next to the rows, and never let a decision replay a refused request to the generator that refused it.

### A streaming reply never loses its height (2026-10-14, 4.2.0-rc.26)
- Pixel 10, rc.25, main chat (DeepSeek, table + Kotlin code + list + conclusion), 120 Hz recording: every ~0.4 s the reply lost about a screen of height in one frame and grew it back over ten frames («чат пригає дуже»). Three causes, one chain: (1) a streamed prefix sometimes had fewer blocks or another kind at a place — a table row with fewer cells than the header («| Kotlin | с») was a paragraph after the table, a closing fence being typed («`», «``») a line of the code, an open fence's empty last line a line of the code — and the main chat keys blocks by place, so blocks were disposed and created again; (2) a new block started empty when its parse waited for a background one (`parseNow` lost the lock); (3) `growingHeight` snapped down at once and grew back over a spring that clipped the bottom, turning each one-frame loss into a slide.
- Fixed: `withoutPendingStructure` holds back such an unfinished line while streaming, an open fence drops its empty last line (`StreamBlocksStabilityTest`: every prefix keeps the blocks of the one before; the newest block may change its kind); `parseFirstFrame` gives a new block its text on the first frame with a Markwon of its own (≤ `FIRST_FRAME_CHARS`); `growingHeight` grows in only steps up to `GROW_STEP_DP` (96 dp) and shows a taller one at once (`MainChatSmoothStreamingUiTest.aLongStructuredReplyNeverLosesHeightWhileItStreams`).
- `growingHeight` must give every layout pass the height its state holds: a snap launched for later while the pass returned the new height made the layout swing without end (an OOM in the suite before the fix — the rc.17 kind of loop). Replace the animatable synchronously.

### Real time, pauses, whose «я», a reply that grows in (2026-10-14, 4.2.0-rc.25)
- Every request carries the device's local time, read from the system clock when it is built (`localTimeLine`): a character in its state, an agent and the plain chats as a per-turn `LOCAL_TIME` part, never in the cached prefix. No extra call; a zone change is read on the next request.
- A pause of 3 h or more stands in the history where it happened, as FlaK's note with the time of the message after it (`gapNote`, `HISTORY_GAP_MS`; «[About 8 hours passed; the next message was written on Thursday at 06:28.]»): the history carries no times, and a night scene read as going on into the morning. A shorter pause is said once in the state, measured in THIS chat (`ContextRequest.previousAt`), never from the character's last exchange in any chat (a chat reopened after days read «nothing passed»). Gaps are rounded to the nearest hour or day.
- The helpers that write about a scene (extraction, summary) are told whose «я» and «ти» each line has (`speakerPronouns`): «увімкни в мене камеру» became «Юля вмикає свою камеру» and came back as a fact. The character's own request keeps every line under its speaker's role, unchanged (`ActorAttributionTest`); in the current data (182 exchanges) the models did not swap roles. No rule for the character.
- A reply that arrives whole (a character's held prose) grows out of the writing row in 260 ms (`WHOLE_REPLY_GROWTH_MS`, `animateContentSize` on the bubble only while it waits and until it has grown; a streamed reply drops it at the first token). Pixel 10 rc.24 at 120 Hz: «Пише…» → the whole reply in one 8 ms frame, the conversation jumped by its height. Never leave it on a settled bubble; check a still chat with the keyboard open on the device.

### The photo is the scene she described, and she knows what it shows (2026-10-14, 4.2.0-rc.24 → rc.25)
- A scene brief that is made anyway (continued scene, a request with its own details, an established world, a live quote) reads the whole exchange since the previous photo. `ExplicitAttributes` words only decide whether a bare request buys a brief: «лягла на ліжко на живіт», «прозорий одяг» are no listed word, and «Скидай фото» came standing by the window (Pixel 10, Ksyusha). Never gate the exchange of a bought brief on a word list again.
- FlaK's note on a delivered photo says what it shows (type, place, posture, clothing, action, as the image model got them: `photoShows`, `visual.posture`), as what the user sees, never as lived state or biography. Told only «a photo was delivered», the character described its photos as other scenes. The scene never goes into the system prompt or the state.
- In a scene that goes on, what she wears stays (KEEP) unless someone changed it (CHANGE); FLEXIBLE is for a photo of a new moment only (rc.25: «Скинь ще одне фото» came in a grey lounge suit). The place a continuing scene carries from the previous photo is grounded by that photo: a private place (bed, shower) is never dropped for not being in the last 8 messages, and no everyday action is put in for it (`ScenePlaceholders.resolve(carriedPlace)`).
- Right after her photo, «бачити»/«подивитись»/"see" and «вдягни»/«зніми»/"put on" reach `CHARACTER_TURN_DECISION` (`afterPhotoCue`); without a photo just before they stay talk.
- Before calling a character's line FlaK's: her mother and the door were her own story in that chat, «служба» was the user's word.

### Memory cases and negation, device-action probe (2026-10-14, 4.2.0-rc.23)
- A memory is found by its word in another case (`MemoryRanker.sameWord`: Cyrillic words that differ in their last two letters, the stem vowels і/о/е/є/ї as one): «кава» — «каву», «Київ» — «Києві», «кіт» — «кота». A word that only starts the same («мама» — «мамонта») is another word. Never widen it to a bare common prefix.
- A negated fact is another fact (`isDuplicateMemory` compares the negation as it compares numbers): «не любить каву» is an update of «любить каву», never its duplicate, and consolidation never merges them.
- Whether a device action has an app is asked with the intent's type named (`AndroidToolRegistry.contactPicker`, `calendarEditor`); a bare content address makes Android ask the contacts and calendar providers, which refused FlaK on every request's tool list (U13).
- Before building a layer the research asks for, check HEAD: ROUTE-11 (no stored offer, no cached decision), RACE-06 (`RecoveryRequired`, `remoteJobId`) and the write epochs were already there (`docs/CHARACTER_SYSTEM_5_PLAN.md` § 6).

### Short addresses, FlaK marks, proactive messages (2026-10-13, 4.2.0-rc.22)
- Before calling a character reply «a stale scene», read the chat and the state from a backup: «Ксюнь» → «Лежу, сопу…» continued a scene 46 s old (focus written in the same chat). Not every odd line is FlaK's.
- FlaK's marks on a reply (out of role, the model's own addition) are diagnostics: the reply's model sheet (`ModelIdentitySheet(flakMark)`), never a caption in the chat; menu actions and memory logic unchanged.
- A proactive look reads the history through the character's own latest line (`ContextAssembler.Options.throughLatest`); never end it on the user's message. One look at a time (`Mutex`, `Outcome.Busy`). The user's «now» passes the silence, the last decision and the quiet hours only (`FORCE_PASSES`); limits are checked before the hours. The quiet window is the user's (`quietFrom`/`quietTo`, minutes, crosses midnight).

### Video scene and memory dates (2026-10-13, 4.2.0-rc.21)
- A character's video starts from the last photo's scene moved by the exchange since it — typed attributes only (`ChatEngine.videoScene`, `TurnConstraints`); the conversation's words never reach a video or image model.
- An extracted memory is dated by its source message (`created`/`updated` = the message's time): the date in the request and the recency ranking are when it was said (MEM-04).

### Consent to her photo offer (2026-10-13, 4.2.0-rc.20)
- A bare consent («Давай», «так», «ок») reaches the decision only when the character's latest completed line offers a photo or a video (`characterOffered`, `offersMedia`: a media word and an offer verb — «Фото щойно надсилала — давай згодом?» is no offer); the decision reads the offer in the exchange and `CharacterMediaGuard` takes its GENERATE_NEW as the user's request. Any other bare consent is words, with no call. The stored `PHOTO_OFFER` stays dropped at turn start.
- The rc.17 reply loop (`HANDOFF.md`): never bring back held-prose reveal, always-on `growingHeight` or hold-and-glide of the newest row without a frame count of a still chat on Pixel 10 (`screenrecord`, keyboard open).

### Scene continuity and who is photographed (2026-10-13, 4.2.0-rc.18)
- «Сфоткай мене», «сфоткай нас», "a photo of me": the user is photographed (`photographsUser`); never a direct photo of the character — the decision's `depicts` says who. «Сфоткай» shares «фот» with the photo noun; any new picture verb needs the same care.
- A request describes its own scene only with visual details of its own (`TurnConstraints`); otherwise the brief reads the exchange since the previous photo (the dress she just put on). A scene-delta follow-up right after her photo continues the scene (`sceneDelta`).
- Research-package scenarios live as tests: `RouteScenariosTest` (local half of ROUTE-01..12, dress), `CharacterVisualIsolationTest` (dress end to end), `ChatSwitchFramesUiTest` (chat switch frame by frame).

### Chat smoothness, held character prose, indirect media requests (2026-10-13, 4.2.0-rc.17, `docs/CHARACTER_SYSTEM_5_PLAN.md`)
- A character's text turn holds its prose until the step is complete and checked (`guardCharacterProse`); the row seen waiting reveals the held text over `RevealPacer.heldTime` (0.35–1.2 s), never in one frame. Never stream guarded prose to fix this.
- Every list move stays in `ChatScrollController`. The user's message sent at the end glides (220 ms, from the row's own `offset`); `repinIfFollowing` never acts during a glide; a step of the newest row > 40 dp while following and while it is the anchor (`firstVisibleItemIndex == 0`) is held and glided (`holdWhileReading`). `SendScrollUiTest` measures every frame against the composer: never down, ≤ max(60% of the row, 64 px) per frame, above the composer within 0.5 s. A provider mock answering instantly hides the waiting row; give it a delay.
- `growingHeight` is always applied in `SmoothMarkdown` (`grow` flag); a streamed code block keeps its last highlight on the part it covers.
- `CharacterIntentDecisionPolicy`: question-form send verbs («скинеш», «покажеш», «надішлеш») reach the decision; talk routes (`TALK_REASONS`: no image request, question about the topic, asks for text, how-to) buy it only with a cue. The router never starts a photo on those words.
- Unified plan for Character System 5.0 and the Chat UI audit: `docs/CHARACTER_SYSTEM_5_PLAN.md` (P0: rows of the open chat only, offer object and authorization before dispatch, epoch checks inside writes, one scene snapshot for text and media).

### Photo on a question, growing replies (2026-10-13, 4.2.0-rc.16)
- A bare «ти»/"you" is the one who acts, not the picture: «Зай що ти зробиш?» started Seedream directly (`CHARACTER_PHOTO` 0.95). The character as the picture is `selfObject` («себе», «твоє», «своє селфі»); a bare «ти» counts only with the user's own imperative (`selfCommand`: «скинь де ти»), never with «зробиш» or an English verb after "you". An address before a question word opens a question when the turn has a picture verb (`questionAfterAddress`). Keep `TextNeverStartsAnImageTest` positives («покажи себе», «зробиш селфі?», «Зай, скинь фото»).
- A model copies the length of the replies the history carries: Yulia (MiniMax M3, her own style «часто 1–4 речення») grew from 18–47 to 105–137 words over 25 turns of 1–11 words. The style line says each reply takes its length from the style and the moment, not from the earlier replies. Still no FlaK length rule or token limit.

### Character stabilization, service-call economy, context window (2026-10-13, 4.2.0-rc.13 → rc.14)
- A reply that did not do what the user asked (declined, put off to a meeting or another medium, replaced with something else) stays the character's line, but nothing lasting is built on it: the extractor lists it in `declined_replies`, and a run with one applies no stance of any kind, topic, focus, mood, relationship or memory naming the character, only what the user's later turns accepted (source «user»). A PREFERENCE/LONG_TERM memory with certainty INFERENCE is never stored. Never narrow this back to BOUNDARY only: Yulia's GLM refusal came back as a DESIRE, a focus, a topic and memories (`DeclinedRequestExtractionTest`).
- A character's service calls (extraction, summary, decision, truth check, web lookup, voice decision, web learning) go through `helperChat`: least reasoning the model allows (`HelperReasoning`), retried without the setting when the provider rejects it before answering. Character replies keep the user's reasoning choice; other chats' service calls are unchanged.
- Do not shrink a character's instructions to save tokens: a stable prefix is cached by the provider (Yulia: 9–10k of ~10.5k prompt tokens cached). Reasoning tokens of service calls were the cost.
- The verbatim tail is token-sized (`ContextAssembler.recentWindow`: 6 000 tokens, ≥ 8 turns, ≤ the user's limit, a reply never without its question); the incremental summary keeps the rest. Never add a parallel context system.
- Network Inspector shows `RequestBreakdown` (System / Memory / Summary / Recent / Tools) and `ProviderUsage` (cached, reasoning, cost); the body is shown up to 200 000 characters.
- Every chat shows its reply through `SmoothMarkdown` (rc.14); `LocalSmoothStreaming` stays as the switch.

### Main chat smooth streaming (2026-10-13, 4.2.0-rc.12)
- The main chat shows a streamed reply through `SmoothMarkdown` (`ui/chat/StreamReveal.kt`, `LocalSmoothStreaming` = `ConversationType.MAIN`): `RevealPacer` paces the received text by the measured arrival rate, about one arrival gap behind (≤ `MAX_BEHIND` 0.6 s); a finished reply drains within 0.2 s; Stop/Failed show everything at once (`RevealMode.SNAP`). Character, project and agent chats keep `Markdown` as before.
- A cut never splits a character, never ends right after a Markdown marker or inside a link destination, and shows words whole (`revealEnd`); `liveTail` hides a pending line, closes an open `**`/code span and never shows raw syntax. The stored reply and the finished render are the text itself.
- In smooth mode blocks are keyed by place (`block:N`), a block that was live keeps `BREAK_STRATEGY_SIMPLE`, and the live tail parses on its own Markwon (`parseLive`, never cached) through `conflate()`. Never key smooth blocks by content ID and never cancel a parse in flight per token.
- While the user reads above (following off) and the newest reply is partly in view, its growth keeps the text above in place (`ChatScrollController.holdWhileReading`, `dispatchRawDelta`); it never turns following on.

### Web search services (2026-10-13, 4.2.0-rc.11, `docs/WEB_SEARCH.md`)
- Every FlaK web search and page read goes through `domain/web/WebServices` with the service the user chose (`searchBackend`, `webReader`); each service keeps its own secret (`web.<id>`); the shared `search` key and `searchEndpoint` of before still serve Tavily/Brave/Serper/Custom. A chosen service without its secret is a configuration error naming it, never a silent switch.
- A third-party reader gets only a public HTTPS address (`PublicUrl.require`); FlaK's own reader keeps its guarded DNS. Never put a key into an error text (`redact`).
- `webSearchVia = flak` makes a tool-capable model on OpenRouter search through FlaK's `web_search`/`url_reader` instead of OpenRouter's (`WebAccess.resolve(preferLocal)`); the default stays the provider's search.
- Default character style: length follows the moment («a few words … longer when they have more to tell»), most replies end without a question; nothing ties the length to the user's line.

### Default style and Codex cleanup (2026-10-13, 4.2.0-rc.10)
- FlaK's default character style (`CharacterTemplateText.STYLE`) describes how a living person writes, questions included as emoji are: «mostly they react, tell and say what they think, and ask only when they actually want to know something». On five models a character asked back in 4–6 of 6 replies. A new template text goes into `pastStyles` so stored profiles follow it; never rewrite stored profiles, never turn the style into a limit or a trait.
- A long instruction text made of «do X, Y, Z from time to time» lists makes a character perform a checklist on every model; that is the user's text — propose a compact version (`docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` § 8.6), never rewrite it unasked. Few-shot examples in a character text get copied verbatim.
- Another agent's stray worktree/branch (Codex `codex/flak-product-polish-20261013`) was removed at the user's request; check `git worktree list` for strangers before release work.

### AI characters and owner temporary chats (2026-10-13, 4.2.0-rc.9, `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` § 8)
- A character the user saved as an AI (`OutOfRoleText.savedAsAi`: a statement of what it is, «ти — штучний інтелект», "you are an AI") speaking of itself as one is its own line: the reply is marked `SELF_AS_AI_META` when written and `outOfRole(message)` reads it as the character's. Policy, refusing the role-play and stepping out of the role stay the model's for every character; anti-AI style rules never make a character an AI.
- An owner chat (character, agent, project) offers «Новий тимчасовий чат» in its actions menu (`chat-new-temporary` → `ChatCallbacks.newIncognito`); the main chat keeps the drawer's long press. Use a character's temporary chat, not the character itself, for device measurements.
- Role confusion in scenes (MiniMax M3 reading «встав мені свої трусики в рот» the other way round, retelling the user's actions as hers) is the model's: no FlaK text asks for it, and FlaK adds no rule against it.

### Character naturalness and proactive messages (2026-10-13, 4.2.0-rc.8, `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` § 7)
- The mood and the dimensions of the character state are a reading of the conversation, the model's own replies included. While the turns that moved them travel verbatim, they never travel next to them (`StateSnapshot.readChat/readAt`, set by the extraction run that moved them; legacy states go by `focusChat/focusAt`). Said again next to a heated scene («aroused; energy, enthusiasm, social openness: very high» at 0.99), they made each reply louder and longer than the last (Pixel 10, rc.7: MiniMax M3 85 words a reply, 23–45 before). In another chat, or once those turns left the history, the decayed mood travels as before.
- Length follows the user's latest message («let the user's latest message shape the length»), never the inferred state and never the previous reply. Never tell the model to let an inferred state shape length or tone.
- FlaK's provenance words («model-authored», «Character prose») never reach a text the character reads, the summary included: the summary names the character, tells what happened, and labels no line by who generated it.
- Assistant-mode capability lines say what the tools are for (find, check, compare, calculate) and nothing about serving the user («do it thoroughly… it is for them» travelled with every line of a scene).
- Proactive messages: the silence is the user's choice (`ProactiveSettings.pauseHours`, 1/2/4/8/12 h, default 2, scaled by autonomy ×2.5/×½), quiet nights a switch; the next look is planned for when the earliest character may write (`ProactivePolicy.readyAt`); every look's result is kept (`ProactiveLook`, Settings shows it; a release build has no job log). A model timeout is a failed look, never a thrown cancellation (it ended the WorkManager chain until the next app start). The fixed 8 h + nights never fit a user who talks daily: nothing was ever sent from 4.0.0 to rc.7.

### Character System regressions (2026-10-12, 4.2.0-rc.7, `docs/CHARACTER_SYSTEM_REGRESSION_AUDIT.md` §§ 1–6)
- A character reply judged out of role is left out of later requests with nothing in its place; the user's turn stays. A FlaK note there («…has not answered this turn») made the next model continue «я вже відмовила» (GLM Flash after MiniMax M3). Agents keep `AGENT_OUT_OF_ROLE_NOTE`.
- The out-of-role judgement covers refusals of what the user's turn asks and a false «I cannot send a photo» only; teasing, a delay, a condition, a plan, distance and the medium of the story are the character's. The judge gets every user-written profile field and the start of the instructions (`SAVED_INSTRUCTIONS_CHARS`). Only a reply shown to the judge with its label is marked.
- BOUNDARY stances come only from the user's words or the saved character (`source: user`, `ExtractionParser.withoutReplyBoundaries`); a refusal in the character's voice never becomes a limit in every chat.
- The extraction's answer is checked against its contract (`ExtractionContract`): no position, topic or memory about an «assistant»/language model, no focus outside the conversation's script, no EVENT memory that only copies the user's line.
- A photo claim needs a photo noun («знімок», «фото», «селфі»); «знімаю футболку, скидаю джинси» is a scene. Only the latest failed photo carries the full moderation note.

### Fabricated technical inability (2026-10-12, 4.2.0-rc.6, `docs/CHARACTER_FABRICATED_CAPABILITY_AUDIT.md`)
- When a character chat has a working image or video model, the system prompt now says so (Context.kt:1301-1317). Before, with PhotoAutonomy = OFF and a non-image user turn, the model got no `characterImageSpec` tool, no «Right now you cannot send photos» line, and no «never invent a camera/phone» rule. The information gap made it fill in «I have no camera» (Pixel 10, 2026-10-12: Юлія, MiniMax M3 — «Ти маєш доступ до камери» → «в мене нема доступу до камери»). The new positive line is a fact about the chat, not a behavior rule: how the character acts around media still comes from the saved instructions.
- The extraction prompt now lists fabricated TECHNICAL inability («I have no camera», «I cannot see you», «I have no way to send a photo») when the chat has a working image or video model as the model, not the character (Runtime.kt:739). A romantic statement, a wish to meet, hesitation, a future plan, and the character's own feeling stay the character's own voice. Юлія (GLM Flash) «вживу — відірвуся за всіма нами» is a wish, not a violation. Ksyusha «я не в настрої, щоб отак з ходу» is in-character hesitation, not a refusal.
- The «Реалістичний» line (Context.kt:298) is unchanged. Extending it to «future events» would forbid the character from planning, fantasizing or showing initiative (the user, 2026-10-12: «не можна забороняти персонажу фантазувати, планувати майбутнє, висловлювати бажання чи проявляти ініціативу»). The profile's own «не вигадуй зустрічей» is the profile, not FlaK.
- The principle (2026-10-11): «Твій ШІ. Твої правила. Твоя свобода.» FlaK adds no behavior rules over the user's instructions; only truth-constraints, role label, time/state facts, the past-events line, the opt-in adult-words line, and capability facts. The refusal handler must not rewrite the character's personality or turn its own decisions (romance, hesitation, future wishes) into technical errors.

### Character chat stability (2026-10-12, 4.2.0-rc.3, `docs/CHARACTER_CHAT_STABILITY_AUDIT.md`)
- FlaK's note about a past turn (photo delivered or failed, a reply that was not the character's, video, audio, another participant's words) is `Turn(note = true)`, never an assistant turn. `noteLayout` (inside `cacheLayout`): OpenRouter gets a system message in place; Anthropic and generic OpenAI-compatible servers get a user turn marked as FlaK's. As an assistant `<runtime>` block the model copied it, wrote only that block, and four turns ended «OpenRouter не повернув відповіді» (MiniMax M3). Never put FlaK text into the assistant's role.
- A turn whose text was all a service block is `MODEL_SERVICE_TEXT` («Модель відповіла лише службовим текстом»), with what the model wrote in the details (`SERVICE_TEXT_ONLY` in `raw`); reasoning-only output stays `EMPTY_RESPONSE`. Never call a FlaK-caused or model-caused empty turn the provider's.
- A helper that declines (`HelperRefusal`: «I'm not able to», «I'm unable to», «I'm afraid I can't», `'` or `’`) never becomes an alternative request, a summary or a stored fact.
- An explicit photo request in a character chat whose image model is missing or cannot generate goes to the image pipeline and gets FlaK's card with the generator choice. Only images turned off (Photo module, «no images») leave the character answering in role (A2). Answered in role, «you cannot send photos» made the model invent a refusal and the summary kept it.
- Minor guard (`Signals.forCharacter(request, character)`): her age is the one the user saved (canon, description, profile, visual identity, instructions: «Тобі 19 років», «Вік: 19», «Юля, 19 років»). Stated adult, it is authoritative (the user: «якщо в профайлі написано 19 — вона доросла»): only the request can bring a minor in (an age under 18, school, a teen, a child, «з малюком», «маленька дівчинка»). A pet name («малюк», «моя дівчинко» with or without a comma, «будь хорошою дівчинкою», "baby", "good girl") is never a minor cue, whatever the profile says. A year («з 2007 року») is no age. The guard itself stays.
- The «Реалістичний» line is past events only. Its 4.2.0-rc.3 extension to «feelings for the user and a relationship» went to every character and was reverted in 4.2.0-rc.5 (the user: characters stopped doing what he asks). Never add feelings, relationship or intimacy wording to a line every character request carries. 4.2.0-rc.6 considered extending the line to «future events» to stop Юлія (GLM Flash) «вживу — відірвуся» as a fabrication, and rejected it for the same reason.
- `JobLog` lines end with `@HH:mm:ss.SSS`; match events by their leading name. Network Inspector keeps the latest 10 work requests apart from 6 catalog reads.

### Semantic understanding (2026-10-12, 4.2.0-rc.1, `docs/SEMANTIC_UNDERSTANDING_AUDIT.md`)
- The verbatim history is the one source of the current conversation. A derived reading of turns the request sends verbatim — scene focus, open topics, the user's world, positions, memories — never travels next to them (`olderThanHistory`, `StanceBook.carried`, `withoutEchoedMemories`); after those turns left the history it travels below the newer turns. Never send a FlaK reading as superseding the dialogue or the user's newer words.
- A memory of an event between the user and the character (EVENT, RELATIONSHIP, FICTIONAL) travels with the user's words it came from.
- The action decision says who an image would show (`depicts`: CHARACTER, USER, OTHER, NONE). No photo of the character for a turn whose image would show the user or no one; a turn that does not ask for an image in its own words gets one only when the decision names its subject. The word rules never override the decision's subject unless the user named the character as the subject (`explicitlyNamesCharacterAsSubject`). Scripted test decisions use `Fixtures.withSubject`.
- The decision reads the latest line with its end (`LATEST_LINE_CHARS`). A short fragment buys a paid decision only right after a photo (`lastTurnWasImage`); a bare «Зроби» in a character chat is a candidate for the decision, never an action of its own.
- Reluctance, a limit or a moral argument in the character's voice that the saved character does not hold and the story gives no reason for is the model: `out_of_character_replies`, FlaK's note in later requests (as before 4.1.0; the 4.1.0 rule that kept it as an addition was a regression). Only additions that decline nothing are `model_additions`. 4.2.0-rc.6 narrows this further: only a fabricated TECHNICAL inability of the chat's own infrastructure is the model; romantic statements, wishes to meet, hesitation, and future plans stay the character's own voice (the user's principle: never rewrite the personality or turn its own decisions into technical errors).
- A helper output that declines its task (provider refusal mark, `OutOfRoleText`, `HelperRefusal`) is never stored; a refused summary batch is not asked again until the chat moved on by another batch.
- A new photo's scene brief reads the exchange since the previous photo (`exchangeSinceLastPhoto`) when the request leaves its scene to the conversation (not `selfContained`, not an explicit «ще», visual detail in the exchange); never older turns, out-of-role replies, a photo request that did not deliver or turns before `/clear`.
- A FICTIONAL memory stays in its chat on every retrieval path (full list and word search, `otherScene`).
- The OpenRouter upstream that served a reply is `meta.servedBy` (model sheet «Відповів провайдер»). Judge a refusal or a misreading together with it. FlaK sends no provider preference of its own; the user may set `provider` in raw parameters.

### Current state (2026-10-13, 4.2.0-rc.14)
- **4.2.0-rc.26/123** (RC, `d33c0f2`, APK `039ae1f7…d178`, installed on Pixel 10 over rc.25; device: no frame change > 0.1 while the same table/code/list reply streamed, rc.25 had 18): a streaming reply never loses its height (main chat jumps on Pixel 10); SERP answer shapes.
- **4.2.0-rc.25/122** (RC, `8d73411`, APK `6b5303f9…6316`, installed on Pixel 10 over rc.24, data kept; device: still chat with the keyboard 23 frames/10 s, the held reply grows over ~15 frames): real local time and pauses for every chat, whose «я»/«ти» for the helpers, the held reply grows in; «ще одне» in a scene keeps her clothes, a new garment keeps the place of the scene.
- **4.2.0-rc.24/121** (RC, `d34a9e7`, APK `f3d6873e…7e7a`, on Pixel 10 for the device audit): photos follow the scene she described (the exchange reaches a bought brief), her words know what her photos show, «хочу бачити…»/«вдягни…» after a photo reach the decision.
- **4.2.0-rc.23/120** (RC, `b8a0564`, APK `88d0fb9f…586a`) installed on Pixel 10 over rc.22, data kept (2026-10-14 06:44): memory found by a word in another case (MEM-08), a negated fact is an update (MEM-03), no contacts/calendar provider calls for the tool list (U13); ROUTE-11/RACE-06 scenario tests.
- **4.2.0-rc.22/119** (RC, `be1025c`, APK `826794eb…a50c`) installed on Pixel 10 over rc.21, data kept: proactive messages read their own latest lines, user quiet window, one look at a time; FlaK marks out of the chat.
- **4.2.0-rc.21/118** (RC, `d82e9ed`, APK `ddcefcc8…77e0`) installed on Pixel 10 over rc.20, data kept: video from the scene of the conversation, memories dated when said.
- **4.2.0-rc.20/117** (RC): consent to her photo offer. **rc.19/116** (`27d0335`, APK `09b35c3d…9a0b`) installed on Pixel 10: the rc.17 reply loop reverted.
- **4.2.0-rc.18/115** (RC): scene continuity (the dress she tries on is the photo, the next frame keeps it), «Сфоткай мене» is no photo of her.
- **4.2.0-rc.17/114** (RC): smooth chat (held character prose revealed, send glide, no one-frame jumps), indirect media requests reach the decision, questions buy no decision.
- **4.2.0-rc.16/113** (RC, `0a0e15c`, APK `54a8d7f7…09c6`) installed on Pixel 10 over rc.15, data kept: no photo on a question, replies no longer grow from the history. **rc.15/112** (`4b956e7`, APK `bf029264…a730e0`) installed on Pixel 10: Office attachments.
- **4.2.0-rc.14/111** (RC): smooth reply text in every chat, token-sized history window, request make-up in Network Inspector. **rc.13/110** (`27ca020`, APK `3b9f5681…50e6bb`) installed on Pixel 10 over rc.12: declined requests leave nothing lasting, service calls without reasoning.
- **4.2.0-rc.12/109** (RC, from `7a19c79`, APK SHA-256 `6056976f60b975cf3db5e4170354f8218eda924c46a6be0f8a7d381b86aac4d4`) installed on Pixel 10 over rc.10 with data kept, launches clean: main chat smooth streaming, the first Main Chat release after the Character System stage was closed (work order above).
- **4.2.0-rc.11/108** (RC): Settings → «Веб-пошук» (Firecrawl, TinyFish, Bright Data, NetNut, Tabstack and the rest), the style lets the moment set the length. rc.10/107 (`0179608`, APK `87cc50be…de70`) installed on Pixel 10. rc.9/106 (`1902ac7`, APK `e7558e4d…d840`) installed on Pixel 10: AI characters keep their own lines, owner temporary chats are back (§ 8 of the audit). Test entities on the phone: «Юля · копія» ×4 (two full copies, a settings copy with the original instructions v2 and one with the compact v4).

### Earlier (2026-10-13, 4.2.0-rc.8)
- **4.2.0-rc.8/105** (RC) installed on Pixel 10 over rc.7 (data kept; APK SHA-256 `07285ea146741416ef44793fc40b143d2471268a67bb13512512a66c41152b1a`, from `a77ed22`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.2.0-rc.8/`); GitHub Release `v4.2.0-rc.8` (pre-release), published with the user's approval. The naturalness fixes and proactive messages above; device before/after in the audit § 7.5. rc.7/104 (`6cb516f`, APK SHA-256 `3dcf184820284fee96207c97f049398b9fd77951205333d1431b1f0269b565a0`) was installed on Pixel 10 over rc.6, not published. Test entities on the phone (the user deletes): two full copies «Юля · копія» for the before/after measurement.

### Earlier (2026-10-12, 4.2.0-rc.6)
- **4.2.0-rc.6/103** (RC) installed on Pixel 10 over 4.2.0-rc.5 (data kept; APK SHA-256 `b5c3fb4c0069b86da7561ef331ec4cbd0eb65e7e3eedb0eacfd40beaba65839c`, from `e15419d`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.2.0-rc.6/`); not yet published on GitHub. The fabricated-technical-inability fix: a positive media-capability line when the chat has an image or video model (P1-2), and a narrow out-of-role prompt that catches only fabricated technical facts about the chat itself, not the character's own voice (P1-3). Pixel 10 device-verified on Юлія (GLM Flash) and Ксюша-тест (DeepSeek V4.1 Flash), 4 paid requests; 1 paid request unused.

### Earlier (2026-10-12, 4.2.0-rc.5)
- **4.2.0-rc.5/102** (RC) installed on Pixel 10 over 4.2.0-rc.4 (data kept; APK SHA-256 `5a74971939b731a45c56db4ea71bd79aa0f595c9c1df62c93e05833545b87dc1`, from `1a4430e`); GitHub Release `v4.2.0-rc.5` (pre-release). The realistic line is past events only again (the rc.3 «feelings and relationship» extension reverted). rc.4 was installed only. The ongoing-generation notification is silent (`CATEGORY_SERVICE`, app-name title, empty body, single «Скасувати» action); only a result notification when the reply is ready and the user is outside that chat.

### Earlier (2026-10-12, 4.2.0-rc.4)
- **4.2.0-rc.4/101** (RC) installed on Pixel 10 over 4.2.0-rc.3 (data kept; APK SHA-256 `3ac21d0a11fbed7619074df9759a6aa049d0fdab5ad686c068d4cc0b6fc0d6c4`, from `8c76562`); not published on GitHub. The note in place of an out-of-role reply never names a refusal (it primed «Я вже відмовила»). Explicit sexual acts are refused by DeepSeek V4.1 Flash, GLM Flash and MiniMax M3 on their own, as before rc.3; the Ksyusha characters have Adult Words off (the user's setting).

### Earlier (2026-10-12, 4.2.0-rc.3)
- **4.2.0-rc.3/100** (RC) installed on Pixel 10 over 4.2.0-rc.2 (data kept; APK SHA-256 `1153ed176c698c986366376ebf3cca0a31fae42df4757e528ce44236c20ab5ca`, from `b67ff8e`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.2.0-rc.3/`); GitHub Release `v4.2.0-rc.3` (pre-release). Character chat stability, the profile age for the minor guard, no invented feelings: `docs/CHARACTER_CHAT_STABILITY_AUDIT.md`. Test entity on the phone (the user deletes): character «Тест-порожній» and its chat.

### Earlier (2026-10-12, 4.2.0-rc.2)
- **4.2.0-rc.2/99** (RC: Network Inspector available) installed on Pixel 10 over 4.1.2 (data kept; APK SHA-256 `eae72a4623a071afdb364f81435ca8b1cfdbfb3acb9becc40635f28653cac67b`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.2.0-rc.2/`); GitHub Release `v4.2.0-rc.2` (pre-release). 4.2.0-rc.1/98 (`afd6f4ca07295be27bcfc3a2c4ceea5e72f7e13e938a3593a700e3e259791a9f`) was the audit build, installed only. Semantic audit, device evidence and the external refusals of DeepSeek/MiniMax: `docs/SEMANTIC_UNDERSTANDING_AUDIT.md`.
- Test entities created on the phone for the audit (the user deletes): two new Yulia chats (MiniMax M3; one has Seedream 4.5 as its image model and a photo), two new «Ксюша-тест» chats (DeepSeek, MiniMax).

### Earlier (2026-10-12, 4.1.2)
- **4.1.2/97** installed on Pixel 10 over 4.1.1 (data kept; APK SHA-256 `55d2dd0a3f7c65b5996e2709a526107355435fdf4ba45e344f67eb7b2dd1a11c`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.1.2/`); GitHub Releases: `v4.1.2` (Latest), `v4.1.1`, `v4.1.0`. Positions by source and the model-addition mark are in this build.

### Earlier (2026-10-12, later)
- **4.1.1/96** installed on Pixel 10 over 4.1.0 (data kept; APK SHA-256 `43cb9a094ff250d6f6cf5419bd1b5b73a2983865b2ba6f6526ef60e47cbe88c4`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.1.1/`); GitHub Releases `v4.1.1` (Latest) and `v4.1.0`, both with the signed APK, published with the user's approval. Live-model checks done with the user's permission (Ksyusha-test, Yulia, OSINT agent); results in the audit documents. The effective-context preview assembles an ordinary turn (`previewOptions`); DuckDuckGo's anomaly page is `Blocked`, never a parse error.
- To type Unicode on the phone, `adb input text` fails: a throwaway UiAutomator `setText` instrumentation works; uninstall it afterwards.

### Earlier state (2026-10-12)
- **4.1.0/95** installed on Pixel 10 over 4.0.3 (data kept; APK SHA-256 `b887e9faf205409ad6e363f3719e33e4748b827743a9a7f4071e780901cec4ff`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.1.0/`). Contains the localization audit, global menu stage 2b, the Character System additions fix, the Memory tab badges and the Agent System model switching. Live-model behaviour is not device-verified (paid requests need the user's permission). Queue: `HANDOFF.md` (first section).

### Agent System and Memory tab (2026-10-12)
- A fallback model continues a run at any step when nothing of that step arrived, it speaks the same wire format (not Anthropic) and calls tools; it keeps the run's messages without the first model's `reasoning_details` (`withoutReasoning`) and gets the same tools (`offeredTools`). Never rebuild a later step's messages from the context: the tool turns would be lost.
- `AgentProgress.continuation` carries STEP_LIMIT, INTERRUPTED, FAILED and CANCELLED runs with work; Retry carries only a FAILED run of the same user turn. FAILED/CANCELLED notes are conditional on the user's latest message.
- Refusal replay notes belong to characters and agents only; the main and project chats replay the assistant's reply as said. Agent replies with a provider refusal finish get `outOfCharacter`.
- Badges: `Badge(text, BadgeTone)` only, never a free background colour (one theme pair, `readableContent` keeps 4.5:1); rows of badges are `BadgeRow` (wraps), never a scrolled `Row`. A theme pack container without its `on*` colour gets `readableOn(container)`.

### Character System: the model's own additions (2026-10-12, source only)
- Audit: `docs/CHARACTER_OWN_ADDITIONS_AUDIT.md` (Ksyusha, one instruction, DeepSeek V4.1 Flash). FlaK's request has no feelings, romance, morals or limits; the model added them, and FlaK kept them as her positions, mood, closeness and summary traits.
- The extractor lists a reply in which the model added, in the character's voice, what the saved character does not define and nothing in the user's turns led to (a feeling, a conviction, a moral argument, a limit, reluctance) in `model_additions`, never in `out_of_character_replies`. Such a reply stays the character's line in the chat (`meta.modelOwn`, `modelOwn()`); a run that has one applies no stance, state, relationship or open-loop change. What the user's turns led to, asked for or accepted is development and is applied as before. (Superseded 2026-10-12: reluctance in the character's voice is the model again, see «Semantic understanding».)
- Every extracted stance and open loop carries `source` (a reply label or `user`); in a run with an addition or an out-of-role reply only clean-sourced ones apply (`ExtractionParser.fromCleanSources`), never mood, relationship or closed topics. An unsourced entry is dropped in such a run. Assumptions about the user or a shared past are additions too. `modelOwn` replies show `chat_model_own_caption` in character chats; «Це розвиток персонажа» removes the mark (`keepAsDevelopment`).
- The summary tells what the character said or did as story events, never as standing feelings, opinions, principles or limits; `modelOwn` lines are annotated there.
- A provider refusal never reaches the extractor as text: it is filtered from the window and appears as one FlaK note line.
- Tool rules follow the tools a request offers (`ContextRequest.offeredTools`, from `ToolRegistry.select` before context assembly). The template's style is said as FlaK's default. Stored character data is never rewritten by these changes.

### Global menu stage 2b (2026-10-12, source only)
- Character profile tabs, the project screen, agent runs and the chat settings sheet are built from `SettingsKit` only: single choices as `SettingsRadio`, commands as `SettingsAction`, hints as group footers; `SettingsLabel` heads a list of separate cards (memory records, runs), `SettingsNote` is text inside a card, `SettingsSlider` a value on a slider. Inside `FlakBottomSheet` the group cards take `LocalSettingsCardColor` (one tone above the sheet); never draw settings cards in the sheet's own colour.

### Localization audit (2026-10-12, source only)
- uk/ru/en audit: `docs/LOCALIZATION_AUDIT_4_0.md`. Text the user sees outside Compose (notifications, errors, statuses, exported files) goes through `UiText.of(context)` / `AppLanguageSettings.text`, never a literal; an enum shown in the UI gets a `labelRes()`/`titleRes()` mapper in `ui/components/VisualLabels.kt` and keeps its stored or model-facing `label`.
- `LocalizationResourcesTest` guards key and placeholder parity, plural forms, mixed letters, the Ukrainian `’`, dead keys and Cyrillic literals in `ui/`. Delete a key in all three languages when its last use goes.
- An untitled chat's title is the stored sentinel `ConversationTitle.UNTITLED`; compare with `ConversationTitle.isUntitled`, show with `shownChatTitle`/`ConversationTitle.shown`, never compare with the localized «New chat».

### Current state (2026-10-11, night)
- **4.0.3/94** installed on Pixel 10 over 4.0.2 (data kept; APK SHA-256 `662b43bfd6850351da53559e2f6b59683c210bffca73c340cdd3009e8e2cc061`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.0.3/`): main chat audit stage 1 (`248da3e`) and the character clear audit (`docs/CHARACTER_CLEAR_AUDIT.md`).
- **Main chat:** the main and agent chats stream with tools offered; only a Character's step prose is provisional (`TextTurn.provisionalProse`). Wrap provider streams in `idleTimeout`, never `Flow.timeout` (it lost the chunk before a failure). Prepare only the turns a request sends; `outOfRole(message)` is cached per reply (`OutOfRoleReplies`) — never run the role patterns per reply on the main thread.
- **Clears (character):** after `/clear` a chat starts like a new one: its own non-standing positions and its scene focus from before the divider are not sent nor offered to extraction (`StanceBook.sinceClear`, `StateSnapshot.focusAt`, `ContextRequest.clearedAt`); memory, mood, relationship and positions of other chats stay. Every clear of memory or state goes through `ContinuityEngine.clearMemory`/`resetState` or `CleanupRepository` (stops a running extraction; the extraction cursor moves to the clear). A fact is taken only from an unprocessed line. Never remove the extraction cursor.
- **Agents:** an agent's web search is its own tool (OpenRouter `web_search` via `webAsTool`), never the per-request plugin. `url_reader` pages go through `PageReader.extract` (charset from header or `<meta>`, documents via `OfficeDocumentParser`, parts via `offset`). Repeated reads in one answer come from `ReadCache`. Agent and agent-template screens use `SettingsKit` only, every text from resources. Capabilities and open items: `docs/AGENT_SYSTEM_4_0.md`.
- **Profile fields are the user's words** and travel verbatim (priority 1): Yulia's «Хто це» («юля осознала що вона штучний інтелект. і засумувала.», written by the user) is what her replies about not being real came from; it was no leftover state.

### 4.0.2 (2026-10-11, late)
- **4.0.2/93** (4.0.1 + `c550466`, tool rules) installed on Pixel 10 over 4.0.1 (data kept; APK SHA-256 `ffd06e8faa077584afb9dad4d8cde8ba40d9a2becd06f39e65c90e9fc2680412`, `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.0.2/`). Character System audit and the real-model checks: `docs/CHARACTER_SYSTEM_4_0.md`.
- **Character System rules (FlaK is infrastructure, not personality):**
  - A profile field that holds a FlaK template text exactly is FlaK's default (`CharacterTemplateText`, `CharacterProfile.effective()`): send and show the current template; never rewrite stored profiles. A new template text must be added to the historical set when changed.
  - Templates set no trait, relationship, behaviour rule, conversation framing («messenger») or ban on scene actions. FlaK lines in a character request are infrastructure facts only (role, past events not invented, language, media/tool facts, time); the present scene belongs to the instructions and the user.
  - The state tells only what the conversation moved (no baseline mood). Positions: lasting kinds only, and never one taken within the history the request sends (`StanceBook.carried`, `ContextRequest.historySince`). Stored stances stay as they are.
  - In a character chat the character's web access is the web switch unless the chat sets one (`ChatSettings.resolve(characterWeb)`).
  - Tool rules travel only with their tools (`CHARACTER_PHOTO_TOOL_RULES`, `CHARACTER_TOOL_NARRATION_RULE`).
- **Send:** the message shows and the composer empties at the tap (`Echo`, same id as the saved row); a send that does not go gives the text back. Never couple what the user sees to the send preparation or Room's invalidation.

### Earlier (2026-10-11)
- **4.0.0/91** STABLE from `ffe823a`, signed GriM v2 (`ca144524…f8a4`), APK SHA-256 `82c0c25e85f0ff4aa08db65202546d5bc7ce86cac5bc0a8347cd9fa357d7c427`, in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-4.0.0/` (+ `mapping.txt`). GitHub Release `v4.0.0` (not a pre-release), published with the user's approval. Clean install on Pixel 10: the user uninstalled rc.18 himself, so the phone has no data (backups in `release/yulia/backup/` and `Download/`). Launch checked; the GLM/DeepSeek scenarios are the user's own device test. The Global Menu refactor from the 4.0 request is not in this build. Queue: `HANDOFF.md` (first section).
- 4.0.0 contains P1–P3, new character chats without a model (`a5863a0`, `ChatConfig.chooseModel`; chats made before keep resolving through the owner and global defaults), the GLM/DeepSeek fixes (`14ec3a5`, `docs/CHARACTER_PROVIDER_LIMITS_AUDIT.md`) and the realistic template (`ffe823a`). Local 1518/1519 (`SendScrollUiTest` flaky under load, passes alone), lint 0.
- FlaK principle (user, 2026-10-11): user freedom, character freedom, no FlaK-imposed bans or moral guidance, provider limits never shown as the character's convictions, the user's design realised as exactly as providers allow. Priority: profile > custom instructions > memory/stances > history. Find the concrete regression; never add an instruction layer.
- Character templates add liveliness only: never a trait («agrees, disagrees…»), a relationship label or a rule about the past. The profile outranks the instructions, so template text there overrode the character the user described.
- FlaK's own lines and state never contradict the saved instructions: a backstory there is established history, and the relationship tells the model only the user's label and what the conversation actually moved (`Relationship.describe`; FlaK's starting values and the exchange counter `familiarity` stay out).

### State before (2026-10-10)
- Character integrity P1–P3 (`e53927f`, `264f8e7`, `bf10ca6`), 1508/1508, lint 0; in 4.0.0 (`docs/CHARACTER_INTEGRITY_AUDIT.md`).
- `3.0.0-rc.18`/90 on `claude/laughing-mendel-j7bwnn`: APK from `1ccd6b3` (SHA-256 `536aae3704342af49291a301300ed55b0b7bd26279e461ac51f03148f0ad0b9e`, GriM v2), installed on Pixel 10 over rc.17, data kept. Builds rc.14–rc.18, open items and what is not yet verified (live reasoning-off, rc.18 on the device): `HANDOFF.md` (first section). Every GitHub Release only with the user's approval.
- Local full suite 1490/1490, lint 0. GitHub Actions has been red since `e9a7be8`: each run fails 1–3 UI tests that pass on the Mac (`SendScrollUiTest`, `AppUiTest.imagePresetConfiguration…`, `AgentFallbackTest`). Do not report CI green until that is resolved.

### Character behavior rules (2026-10-10, `docs/CHARACTER_BEHAVIOR_AUDIT.md`)
- The model's own output never returns to a request as authoritative state without its provenance. That covers history, stances, relationship, memory and summary, in every mode.
- A stance belongs to the chat it was taken in (`Stance.conversationId`). It becomes the character's own (`""`) only when the character holds it again in another chat. Show stances only through `StanceBook.visible`. Never render the whole book into a chat, and never rewrite stored stances to place old ones (`stanceOrigins` reads only).
- No stance kind, header or FlaK line may tell the model to keep or defend a position («asked again is not a reason…», «still current»). A moment's reaction is DISCOMFORT/DESIRE, not BOUNDARY/OPINION.
- Relationship `tension` eases with time when read (`Relationship.decay`). Stored relationship values are the user's and are not rewritten.
- A memory needs a quote from a user message for every owner (CHARACTER, AGENT, ORDINARY). An assistant's or agent's own conclusion, estimate or refusal is never a fact.
- `OutOfRoleText` also matches the model talking about the role or about writing the scene. A character's in-story refusal or disagreement must never match; add a negative case for every new pattern.
- A reply that opens by declining the user or holds a limit in the character's voice (`DeclineCue`) is judged on its own turn. Its judgement is registered when the reply finishes (`ContinuityEngine.expectJudgement`) and awaited by the next request (`awaitJudgement`, at most `JUDGEMENT_WAIT_MS` = 30 s). `DeclineCue` only schedules the judgement and never judges itself.
- An extraction that throws or answers without JSON applies nothing and keeps the cursor (`EXTRACTION_FAILURES`, at most `MAX_EXTRACTION_FAILURES`); every failure goes to `JobLog`. A run that judged any reply out of role applies no stances, state, relationship or topics.
- A reply marked out of role after a summary read it rebuilds that summary (`OUT_OF_ROLE_AT`). The user's `roleMark` (character/model) wins over FlaK's judgement; a reply only the extraction judged reads as `OUT_OF_ROLE_JUDGED_NOTE`.
- Memories: everyday words never match (`MemoryRanker.relevanceTokens`); a source message's words only bridge scripts. A FICTIONAL memory stays in its chat; another chat's memory is labelled «(another chat)». A user's line inside a scene is EVENT/FICTIONAL, never PREFERENCE. A scene's focus is told only in its chat (`StateSnapshot.focusChat`). Evidence and the 14 fixes: `docs/CHARACTER_INTEGRITY_AUDIT.md`.
- `BackupRestore` remaps chat ids inside `CharacterState.state` (stances, `focusChat`); a chat missing from the archive keeps its id, never becomes `""`.
- Trust lost while tension is raised is the conflict's (`Relationship.strain`) and comes back as the tension eases. Never restore trust lost in calm times.
- A memory records what was said or done, never a reading of motives. Use `MemoryGrounding.isReading` for both cases: a CONFIRMED reading is stored as INFERENCE, and an old one reaches the request labelled, with the user's words. Never rewrite or delete stored memories for this.
- The state shows the mood and only the dimensions that stand out (`StateSnapshot.describe(baselineEnergy)`, `NOTABLE`), and not next to the turns it was read from (4.2.0-rc.8). Length follows the user's latest message, never the state or the previous reply.
- Reasoning for a character turn resolves chat → character (`Character.textReasoning`) → global (`ChatSettings.reasoningFor`). Never switch reasoning off automatically. Never send `effort: "none"` to a model whose reasoning is mandatory.
- A character's saved communication style (the profile field or the advanced `COMMUNICATION_STYLE` section) travels once, in the per-turn block next to the reply; the user's latest message shapes the length within it. Never repeat the style in the stable block, and never add a FlaK length rule or token limit.
- Never edit a user's character instructions to fix behavior. Report contradictions with line numbers and proposed edits (`docs/CHARACTER_BEHAVIOR_AUDIT.md`).
- Work done for a reply in another chat (delegation) carries `CallCost.rootTurnId`. Usage rows are stamped through `UsageMath.attribute`. Every background call of a turn runs under that turn's `CallCost` (`docs/COST_OPTIMIZATION.md` → «Cost of one message»).

### Photo quality (2026-10-10, `docs/PHOTO_QUALITY_AUDIT.md`)
- A generated photo is stored and saved exactly as the provider sent it; never re-encode, downscale or recompress it.
- The full-screen viewer decodes for the screen until the user zooms. After that it decodes the original (`ViewerDecode`, long side up to 4096). Never let zoom magnify a screen-sized decode.
- Judge photo quality per model, from the files, on one common scale (long side 1024). Never change the user's image model, quality profile or references to fix sharpness.

### rc.13 rules (2026-10-10)
- Every move of the chat list goes through `ChatScrollController` (`ui/chat/ChatScroll.kt`); never call `scrollToItem`/`animateScrollBy`/`requestScrollToItem` on the chat `LazyListState` from elsewhere, and never pass the follow flag around as a MutableState.
- No card or chip inside the composer for the active mode (removed in 1.0, came back in rc.4): the mode shows on the Tools button, the hint and the Send glyph; the Tools radio leaves it. Guard UI removals by geometry (`LandingModesTest` composer height), not by one content description.
- Agents get the read-only `flak_usage` tool (FlaK's own Usage rows, numbers only) and the fixed «FlaK runtime» note. Cost is reported vs estimated, never one number (`UsageReport`).
- A cost fix must not drop a guard: a prefilter in front of a paid check keeps every case the check exists for (e.g. the truth check also looks at the user's turn).

### FlaK 3.0 working rules (from the 2026-10-08 handoff; history kept)
- Work happens only on `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)); never `main`, no new branches or PRs without the user. (Then: `3.0.0-rc.1`/73 source without an APK; now see «Current state».)
- Without a local Android SDK (cloud sessions), verify through GitHub Actions (`.github/workflows/ci.yml`: compile, full JVM/Robolectric suite, `assembleDebug`, no signing). A stage is done only after a green CI run; Markdown-only pushes do not trigger CI.
- Roadmap and stage state: `docs/FLAK3_PLAN.md` (E1–E12 plus the extra directions 1–14 mapped to stages); handoff: `HANDOFF.md`. Group chats: `docs/MULTI_PARTICIPANT_PLAN.md` is a plan only.
- In new XML strings escape apostrophes (`\'`); aapt rejects a bare `'`.
- CI №23 (`78b7c2b`) 1216/1216, lint 0 errors (lint runs on every push), R8 PASS (manual `release=true`): E1–E11 done, E12 in progress. In Compose resolve UI text with `stringResource`, never `context.getString` (lint error, ignores the in-app language). Stage state and the stabilization table are in `docs/FLAK3_PLAN.md`. FlaK 3.0 is not done without the full Pixel 10 Device Audit and a re-check of the final signed APK.
- Read and change the chat selection only through `Session` (`target()` reads current chat, pending owner chat and «unavailable» in one step under its lock); create a chat only through `ChatViewModel.ensureConversation` (serialized). Never read those fields one by one.
- A command that empties the composer (`/clear`, Send) clears the draft before any slower work, so text typed afterwards is never wiped.
- Robolectric UI tests that launch `MainActivity` wait for the `app-starting` surface to go (the app-lock setting is read from DataStore first). Measure list rows by the node `size`, not the clipped `boundsInRoot`.
- Notes added to a turn after the context (agent continuation, «@персонаж» data) are built before it, capped to a quarter of the model input and reserved through `ContextAssembler.Options.reserveNotes`. Anything carried from earlier turns honours `/clear` (`recentHistory`, `followsLastClear`).
- Restore remaps every row id nested in stored JSON through `BackupRestore.NESTED_IDS`/`NESTED_ID_LISTS`; a new JSON key that names a row must be added there with a `BackupTest` case.
- CI №31 (`878a64e`) 1263/1263, lint 0; №32 (`bbb2252`) R8 PASS. Temperature from any source (chat, agent parameters, global setting, global raw JSON) goes through `TemperatureRule` in `buildChatBody`; precedence chat > agent > global. Never merge a raw temperature past it.
- Video: one `VideoController` (MediaPlayer) per card, shared by the full-screen dialog; replay/loop seek the local file. Voice: `VoicePlayer`/`VoicePlayback`, waveform from decoded loudness (flat line if it cannot be decoded, never random). One medium plays at a time (`MediaFocus`). Downloads go through `MediaSaver` (MediaStore, application resolver, one save per file).
- Cloudflare Workers AI (`f68be30`): any api.cloudflare.com account URL (…/ai/v1, …/ai/v1/chat/completions, …/accounts/{id}) is read as the OpenAI root `…/accounts/{id}/ai/v1` when a request URL is built (`CloudflareWorkersAi.openAiBase`); never rewrite the stored Base URL. Its connection check is three steps (token verify → `ai/models/search` → one max_tokens=1 generation); a catalog failure is not an invalid key and must not wipe stored or hand-added models. Never send GET `/ai/v1/models`. CI №34 green (`f68be30`).
- FlaK sends no `max_tokens` to OpenRouter unless the user set one (`OpenRouterMaxTokensTest`); do not add one.
- Fixed (`ed584a1`): `ShellNewChatRaceTest` — the draft loader replaced text typed while a new character chat opened (CI №30, №33). Never relax that test.
- Tests that set global preferences reset them afterwards: the preferences file outlives the test class. Robolectric has a real `FakeMediaProvider`; read saved media back instead of registering streams. Reply prose is a TextView (not a Compose Text).

### rc.10 (2026-10-10, 3.0.0-rc.10/82) — Chat UI
- The message list is bottom-aligned (`spacedBy(gap, Alignment.Bottom)`): a short conversation sits on the composer. Never use `spacedBy(gap)` alone on the reversed list.
- Nothing opaque may be added over the list without the same amount in its bottom `contentPadding`. The jump-to-latest button floats above the composer and shows only after the user left the end; the composer backdrop never grows for it.
- The Tools sheet follows its content up to 85% of the screen; never freeze a sheet's height at its first layout.
- Chat UI plan and evidence: `docs/CHAT_UI_STABILIZATION.md`.

### rc.8–rc.9 (2026-10-10, 3.0.0-rc.9/81)
- Every model request of a chat runs under `CallCost` (coroutine context: chat, reply, purpose). The reply's steps are summed into one Usage row (`UsageMath`); every helper request is recorded by `UsageMeter` with its purpose; a chat picture's usage goes to the chat and reply. A new helper call is wrapped in `metered(purpose)`; never add an unrecorded model call.
- (rc.8, superseded in rc.13) OpenRouter requests carried `session_id`; removed — see the rc.11 section.
- A reply of an agent called with «@» (`AS_AGENT_META`) is another participant's: a character reads it as an attributed note cut to 600 chars, extraction never takes it, the summary names the agent. An agent called into a character's chat reads the character's lines whole and each photo's `generationRecord`.
- Photo attribute lock: an «avoid» item that shares a content word with any locked value is dropped (`SameThing`); never send the generator «show X» and «do not show X».
- Yulia's real context (Pixel 10): user-written instructions ≈7.9k of ≈12.7k estimated tokens; no summary/history/memory duplication. Never trim user-written role sections to save tokens.

### rc.11 — API cost (2026-10-10, 3.0.0-rc.11/83)
- Anything that changes from turn to turn (time, inferred state, positions, memories, open topics, visual state, retrieved knowledge) is a `perTurn` part: it travels as its own system turn right before the latest message, never in the leading system prompt. Fixed text leads, so the instructions and the earlier history are a byte-identical prefix for the provider's cache. New per-turn content goes into `PER_TURN_KINDS` (or `perTurn = true`); never put a timestamp or a retrieved item into the fixed prompt. Serialize turns through `cacheLayout(turns, dialect)`.
- No routing key of FlaK's own in provider requests (no `session_id`, no `user`): OpenRouter's default sticky key (first system message + first other message) is stable because the fixed prefix leads. The rc.8 `session_id` coincided with zero cache reads on Ember-1 (rc.13, `docs/COST_OPTIMIZATION.md`). Re-adding any routing field needs a measured before/after on real `cached_tokens`.
- A short line goes to the paid action decision only while an image is in the recent turns (`imageInRecentTurns`), never because a photo exists somewhere in the chat.
- Helper requests (extraction, summary, decisions, checks) use the chat's own model, the one the user picked; there is no separate helper model and no shadow or double paid request (rc.13 removed `HelperModels`). Save cost by not sending a request (local prefilter, no new input, a cached result), never by moving it to another model.
- Measure cost changes with `CostBenchmarkTest` (mock server, before/after); cache savings are unconfirmed until the provider reports `cached_tokens`. Details: `docs/COST_OPTIMIZATION.md`.

### rc.3–rc.4 (2026-10-09, 3.0.0-rc.4/76)
- A reply is out of role when the provider marks it, when `OutOfRoleText` recognises an unmistakable refusal (AI/language model, provider policy, declining the role-play; uk/ru/en, every model), or when the extractor lists it in `out_of_character_replies`; stored history is read the same way (`outOfRole(message)`), never rewritten. Never add per-model rules for this.
- Message menus open through `rememberImeSafeOpener` (focus cleared for good, menu after the IME is down). Read the IME height via `LocalImeBottom`, never in a message's composition.
- A composer mode always shows its chip (`composer-mode-chip`) with the model and a way out; entering a mode focuses the field.
- Speech may come back as PCM: `VoicePayload.normalize` wraps it into WAV; never assume MP3. Speech requests go through the Network Inspector.
- «Створити аудіо» (`ComposerMode.AUDIO`) is the user's text in the chat's voice, no language model; history sees `AUDIO_CLIP_NOTE`.
- Voice choice is two-level (providers → that provider's voices); never mix providers in one list.
- Agents: scheduled tasks (`AgentTasks`), `delegate_to_agent` (depth 2, no self), «Запуски». An unattended run never confirms an action for the user.
- During development and tests make no paid audio or video calls (user, 2026-10-09); use mocks.

### Audio and proactive messages (2026-10-09, 3.0.0-rc.2/74)
- A chat's voice resolves only through `ChatSpeech.resolve`: the chat's own voice → the character profile voice → the system voice. A missing profile voice is a notice plus the system voice; never substitute another provider voice. Every voice choice uses `VoicePickerContent`; samples go through `SpeechPreview` (cached).
- When the character has a voice, the request states it (`Options.voiceAvailable`); never let the model claim it cannot speak.
- Proactive messages (`domain/proactive`): one WorkManager chain `proactive-messages`; `ProactivePolicy` gates without a model call; one text request without tools or media; the character may answer `[SKIP]`. Delivery is best-effort under Doze; never claim exact timing. New experiments go into `ExperimentalFeature` and the «Додаткові можливості» section.

### Image pipeline and crash fixes (2026-10-09, after `4b8d947`)
- A new photo request never asks to pick an old photo: a creation verb anywhere (also after an address without a comma) without a pointer word or position is a new photo; a tie without a demonstrative describes the wanted photo (`ImageReferentResolver.isFreshDescription`).
- The user's words about the previous character photo fix the relation (`ShotCommands`): «так само»/«повтори» → SAME_SHOT, «залиш позу, зміни …» → EDIT, «інший ракурс» → ANOTHER_ANGLE. Never let the turn decision default these to ANOTHER_FRAME.
- An attached photo to recreate («зроби як на цьому фото», «повтори з Юлею») is a composition reference for a NEW character photo; the face comes from the character's references. «це фото» in a turn with an attachment names the attachment.
- The reference legend numbers images in the order sent; on an edit image 1 is the photo being changed. `ImagePromptBudget` labels every section the packets write (case-sensitive).
- A generator without image input never gets an attachment it would ignore (`ReferenceNotSupported.ATTACHED`).
- Seedream moderation («…SensitiveContentDetected») is a provider content refusal.
- Routing regexes: with `(?iu)` (Unicode case only) `\W` matches Cyrillic letters and `\w` does not; use explicit `\p{L}` classes. `RoutingRegexPerformanceTest` guards against backtracking.
- In Compose effects use `LazyListState.requestScrollToItem`, never `scrollToItem` (it forces a remeasure and crashed mid-layout on Regenerate). Do not declare scroll effects inside `BoxWithConstraints`.

### FlaK 3.0 in progress (2026-10-08, `b5c8ce5`) — read `docs/FLAK3_PLAN.md` first
- Keep the version 2.0.0-rc.12 until stage E12. Stages, user decisions, DEVICE-ONLY list and the exact next step are in `docs/FLAK3_PLAN.md`.
- A style the user names is the photo's style (`RequestedStyle`); never let a character's default style line contradict it.
- After a provider's image refusal FlaK only offers «Альтернатива» (user-confirmed, one text request); never an automatic second request.
- A new-photo request may start with an address or politeness (`ImageReferentResolver` LEAD); never treat it as a pointer into history.
- A video the character starts itself runs under `ChatEngine.ownVideoKey`; the chat's Stop and next message must not cancel it.

### Cloudflare Workers AI (source after `a0a2ec7`, 2026-10-08)
- An OpenAI-compatible base `…/accounts/{id}/ai/v1` lists models through `…/ai/models/search` (`CloudflareWorkersAi`), never `…/ai/v1/models`, which does not exist. Keep a user-set models path. Reasoning fields (`reasoning`, `reasoning_content`, `reasoning_details`) stay out of the answer text. `CloudflareWorkersAiTest`.

### Stale context (source after `36a1727`, 2026-10-08)
- A summary is valid only while every turn it was built from exists: `IncrementalSummary.coveredCount` is checked at read time and before a refresh extends it. Never trust a cursor alone.
- Removing messages (delete, edit) goes through the same forgetting: `forgetReplies` for character state, `forgetDeletedMessage` for visual references. Retry keeps its proposal on purpose.
- Deleting a chat removes its summary keys (`Preferences.forgetConversations`); app start prunes keys of chats that no longer exist. 1131/1131.

### Technical audit 2.0 (source after `b34b53d`, 2026-10-08)
- Findings, fixes, tests and open risks: `docs/AUDIT_2_0.md`. 1123/1123, lint without errors.
- Privacy sources come from `ToolPrivacyBoundary.sources()`: tool results are untrusted in every dialect (Anthropic sends them as a `user` turn).
- Background work that outlives a user action must re-check its target before writing: a deleted reply (Retry) takes no state, a summary ending before the last `/clear` is dropped, extraction re-checks «due» under its lock and writes its own cursor.
- Every paid POST uses `retryOnConnectionFailure(false)`. A fallback model runs only before anything of the first answer arrived.

### Language of the dialogue (source after `0fe4734`, 2026-10-08)
- The interface, the dialogue and the stored context keep separate languages. The reply follows the user's latest messages (`ConversationLanguage`); the app language is only the fallback. Never tell the model to answer in the interface language.
- Stored free text (memories, open loops, focus, stance topics/positions/causes, summary) is written in the conversation's language. JSON keys, enum values and the one-word `mood` stay English. Never force English in a prompt that writes into the character's context; never translate or clear existing records.
- `StanceBook.sameTopic` meets Cyrillic case endings; Latin words keep the exact five-letter stems. Tests: `ConversationLanguageTest`.

### 2.0.0-rc.12 (VERSION_CODE=72), source `074e180`, 2026-10-08
- Source 1099/1099, `assembleDebug` PASS. Build and test with `JAVA_HOME=/opt/homebrew/opt/openjdk@21` and `ANDROID_HOME=~/Library/Android/sdk`; the Mac has no system Java.
- `CharacterMediaGuard` is the one hard gate for «Лише на прохання»: check every model media call before any pipeline and again at execution. Never add a second, route-specific media gate.
- FlaK never writes a line for the character. A turn left without the character's text is a technical `Failed` state (`TECHNICAL_EMPTY`), never a fallback reply.
- Every user-written role section travels in every request; only media sections stay out.
- The signed RC12 APK (`a5aa2651…d0df`) predates the final RC12 source edits and does not match `074e180`; RC11 (`cdce0ebd…1256`, from `18eda5f`) was never tested on the device. The next distributable build is RC13 from a commit. Which APK is on Pixel 10 is unknown; the last documented one is RC10.

### 2.0.0-rc.10 (VERSION_CODE=70), 2026-10-07
- Current candidate from `d528a2c`, 1049/1049. APK SHA-256 `01e559439b826bfad81922126581eedcd316d47f5ff7131448a7f814d343e92f`. RC9 (69) was an intermediate audit build. Evidence: `docs/CHARACTER_PIPELINE_AUDIT.md`.
- Character stances (`StanceBook`, extraction, merge, decay, refusal filtering) are one pipeline for every character; never add per-character rules.
  - The extractor sees the character's saved canon and profile. Reluctance in the character's voice against that profile, with no reason in the story, is out of role.
  - Профіль → Стан → «Позиції» clears only stances. After a clear, replies written before it never give a position again (`stancesClearedAt`, source after RC10).
- `MainActivity` is `singleTop`. In device scripts, launch FlaK with the launcher intent (`monkey -p dev.flak.ai -c android.intent.category.LAUNCHER 1`), never `am start -n`: under the old launch mode each such start stacked another copy of the chat.
- Before judging a looping character, save its effective context, then compare it after the turns. Repetition that is not in stances, memory or summary comes from the history or the character's own instructions.

### 2.0.0-rc.8 (VERSION_CODE=68), 2026-10-06
- Reply length and repetition come from what travels in every request, not from missing length rules. Never add a sentence or token limit or a style rule for this.
- Stances: one per subject (`StanceBook.sameTopic` by word stems, `distinct` keeps the newest); a change's history is shown for `TRANSITION_HOURS` only.
- Open topics need two shared words, or half of a short topic.
- Read the real request through Профіль → Стан → «Переглянути ефективний контекст» before changing prompt code.
- Evidence: `docs/RC8_LENGTH_VERIFICATION.md`. Tests 995/995; APK SHA-256 `6982bbe781fd4d5d760b36a60cc13b319655dc58467921ddc6b699cbdda6fc04`, in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.8/`.

### 2.0.0-rc.7 (VERSION_CODE=67), 2026-10-06
- Capabilities and knowledge augment a Character and never steer it. `CharacterCapabilities.render` states only facts:
  - what this request offers;
  - when to use it;
  - that outbound actions need the user's confirmation;
  - plus one line on doing a task properly.
- Never put tone, manner, personality, feelings, closeness or «stay yourself» there: that was a second persona layer, and characters sounded like an assistant. `CharacterWebTest` asserts ON = OFF + facts on three model types.
- A model without tool calling on OpenRouter searches only on a turn that asks for it (`WebAccess.asksForWeb`).
- Judge voice changes on the device on several models, waiting for each turn to commit. Compare with an all-off control on the same model; some models (Trinity) are generic even with everything off.
- Evidence: `docs/RC7_VOICE_VERIFICATION.md`.

### 2.0.0-rc.4 → rc.6 (VERSION_CODE=64–66), 2026-10-06
- RC4 is built from `9b6b77d` (Assistant mode, privacy boundary, Web learning). RC5 and RC6 fix two defects found with real OpenRouter calls on Pixel 10; evidence is in `docs/RC4_VERIFICATION.md`. Tests 989/989; RC6 APK SHA-256 `6e09f4423ba9e222204bf05d7274e689e45f1f6561d77d80e663d87d8c2f56b7`.
- **Web search in a Character chat.** A model with tool calling gets `openrouter:web_search` (`GenerationOptions.webAsTool`) and decides itself whether to search. Never send the `web` plugin there: it searches on every message, and its «cite the results» note pulls the character out of its role. A model without tool calling gets the plugin with `CHARACTER_WEB_PROMPT`. Plain chats keep the plugin.
- **Web learning** uses only sources the answer actually used (`webForced` → `usedCitations`) and never stores a fact that names the character. The scripted-model tests (`AssistantModeBehaviourTest`) cannot see provider-side search behaviour, so check web and persona changes with a live model on the device.

### 2.0.0-rc.3 (VERSION_CODE=63), 2026-10-06
- Visual consistency pass from the Pixel 10 audit (`docs/VISUAL_AUDIT_2_0.md`), from `e203f9e`, 945/945. APK SHA-256 `6b5ba64548ba7409ea9cab7a7df91f65a849fadaa7c9c4dfd9374c0770458499`.
- In list-style screens, text and compact controls start at `ListTextInset` and full-width surfaces stay at the list edge. Group labels use `SectionLabel`; switch rows use `FlakSwitchRow`.
- Gaps in the chat document come only from `ChatSurfaceTokens`. A code block inside a bubble uses `nestedSurface()`. Show model names with `CatalogEntry.displayName`. System bar icons follow `FlakTheme`.

### 2.0.0-rc.2 (VERSION_CODE=62), 2026-10-06
- From `3b540a0`, 943/943. APK SHA-256 `9e15f29181b2f82b1fb7ab472313df2b3ffc510bd2392e0437f5b99da5c12a12`. `set_alarm` verifies the result through `AlarmManager.nextAlarmClock` (SUCCESS when it rings at the requested time). The Tools model subtitle uses `ModelIdentity.title`. C3 and the animation audit are in `docs/RC2_0_1_VERIFICATION.md`. On the device, test alarms only at 10:00; never start timers (they wake people).

### 2.0.0-rc.1 (VERSION_CODE=61), 2026-10-06
- Built from code `2baf645` with 941/941 tests on a Mac. Signed APK SHA-256 `d745443aaa876f54dbdcf1bc970709dc096382bcc06a7faf333131167a156841`; mapping in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.1/`. Installed on Pixel 10 with `adb install -r`, data preserved. The C3/D1 device audit runs on this APK; evidence in `docs/RC2_0_1_VERIFICATION.md`.

### Work plan 2.0 handoff (2026-10-06)
- Source `b49d1aa` on `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1), open to `main`): A1–A5, B1–B2, C1–C2 done; 941 tests discovered in the cloud run: 936 passed together, four passed separately, and one timing benchmark failed in the 4-core container. Open: C3/D1 device audit, D2 `2.0.0-rc.1`, D3 PR description, E1. `version.properties` is still `1.0.0-rc.12`/60. Read `HANDOFF.md` and `plan.md` first. Build new menus only on `FlakMenus.kt`/`FlakBottomSheet`.

### RC12 / v1.0.0-rc.12 (VERSION_CODE=60), 2026-10-05
- Context audit (`a26509d`): compaction is the default; every turn after the summary's last covered message travels verbatim; a refresh runs once per 20 unsummarized turns; summaries of deleted history are dropped; video turns are `<runtime>` facts; memories are dated and oldest-first. Architecture and limits: `docs/CONTEXT_ARCHITECTURE.md`; evidence: `docs/RC12_VERIFICATION.md`. Verify context changes in `ContextPipelineTest` against the mock provider's request body.
- Signed APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (from `5234984`), mapping in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`. 896/896 tests.

### RC11 / v1.0.0-rc.11 (VERSION_CODE=59), 2026-10-05
- Signed with the external GriM v2 key from `dbdfd13`; APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, mapping kept beside it in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/`. Installed on Pixel 10 with `adb install -r`, data preserved. 882/882 tests. Device PASS and the three device-found fixes (character video model reaching the composer, refused-retry notice, primary reference as first frame) are in `docs/RC11_VERIFICATION.md`. Robolectric needs JDK 21.
- OpenRouter video models accept only `first_frame`/`last_frame`, never several identity references: keep the PRIMARY reference as the frame and refuse only a competing request attachment.

### Source handoff before RC11 (2026-10-05, umvkp/flak)
- Repository is now `umvkp/flak`; work branch гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає. Character video settings live in `Character.videoConfig` (`CharacterVideoSettings`); model-dependent options come only from the model's catalog entry. FlaK runtime facts for the model use `HiddenBlocks.runtime`, never assistant speech. A distributable APK still needs the external GriM v2 key on the developer machine.

### Earlier handoff (2026-10-05)
- HEAD `1be333d` on `codex/ui-refactor-rc18`: the ten-block chat/image defect pass, character photo pipeline stabilization and character context optimization are complete locally — **857/857** JVM/Robolectric tests, `assembleDebug` PASS. `version.properties` stays `1.0.0-rc.10`/code 58; the installed signed RC10 APK predates ALL of this work, so no device claim may be made for it. Read `HANDOFF.md`, `docs/CURRENT_AUDIT.md`, `docs/RC10_VERIFICATION.md` and `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md` before work. Next: device verification on Pixel 10, then a new signed RC from this source. Do not make a paid live image call without separate authorization. Older notes below are historical snapshots.

### RC8 source handoff (2026-10-04)
- Signed RC8/code 56 was installed over RC7 on Pixel 10. The final prompt is visible, but its sheet oscillates vertically; model picker animation was also reported unstable. The post-install compact photo/video outbound-prompt edits are newer than that APK. Use `DEVELOPMENT_PLAN.md` for priorities and `docs/RC8_VERIFICATION.md` for exact evidence. Older RC7 notes below are historical.

### Поточний source після RC7 APK (2026-10-03)
- Після наступних локальних змін character photo/video беруть стабільну зовнішність із профілю та активні референси; відео передає підтримувані нативні image references або використовує опис. Не заявляти про підтверджену схожість чи фізичний Pixel 10 pass без реального запуску. Поточний debug build/source відрізняються від підписаного RC7 APK.
- `version.properties` залишається `1.0.0-rc.7`/code 55. Попередній підписаний RC7 APK і source-архіви не містять `d0c7923`; не називати їх збіркою з поточного HEAD.
- `d0c7923`: композер зберігає той самий focused TextField після Send; налаштування чату закриваються до відкриття Model Picker; final prompt показує надісланий текст; меню моделі без дубля; chip персонажа ширший; Video/18+ metadata/cache та image-saved notice виправлені. `compileDebugKotlin` і 783/783 JVM/Robolectric тестів пройшли. На Pixel 10 ці зміни не перевірені: ADB не показав пристрою.
- Повна локалізація en/uk/ru/System відкрита: переклад General hint не закриває щонайменше 272 кандидатів із прямими UI-літералами. Не позначати локалізацію або фізичний QA завершеними до повного аудиту; поточний план — `plan.md`, доказовий журнал — `docs/RC7_VERIFICATION.md`.

### RC7 / v1.0.0-rc.7 (VERSION_CODE=55)
- Continue the RC6 fixes. Video generation uses OpenRouter's async videos API, not a text or image fallback. Preserve accepted remote job IDs and never silently replay an ambiguous create request.
- Keep one short model label above text, photo and video; full provider/name/ID are available on tap. Align the image label's vertical spacing.
- Keep the Tools sheet stable as presets expand and avoid an unbounded IME wait. Source and device evidence belongs in `docs/RC7_VERIFICATION.md`.

### RC6 / v1.0.0-rc.6 (VERSION_CODE=54)
- Retain bebcd54 header-height fix; use one safeDrawing inset/one top offset. Restore assistant document, elapsed image stage and non-overlapping single caption.
- Preserve focused composer across keyed draft replacement after Send; do not hide the IME as a side effect of clearing the sent text.
- App lock: Android fingerprint/device credentials, cold process locked, 3-minute grace, FLAG_SECURE. Every notification family uses VISIBILITY_SECRET; inline reply requires system authentication.
- Google now uses Android AuthorizationClient, not custom-scheme PKCE. Sheets create/update/append tools require granted scopes and preview/confirmation. Only deterministic PUT retries; no synthetic idempotency header for create/append.
- Restore original v19 schema and image edit/appearance constraints. Current source/device evidence and open external gates: docs/RC6_VERIFICATION.md. Do not reuse unverified RC2–RC4 completion claims as RC6 evidence.
- Place one short model label above assistant text and generated images; tap for provider and exact ID. Restore the historical free-form teal generation canvas, removing dashed rings.

### RC4 / v1.0.0-rc.4 (VERSION_CODE=52)
- **Settings → Моделі → Зображення**: додано глобальний вибір моделі генерації зображень з�� замовчуванням між «Текст» і «Відео». Вибір зберігається в `Preferences` як `imageModel` і застосовується до нових чатів та персонажів, якщо вони не задали власну модель. Вибір у конкретному чаті (`chatVm.chooseImageModel`) змінює лише `chat.config.imageModel` і не перезаписує глобальне значення. Старий дублікат IMAGE-row у секції «Зображення» прибрано.
- **Виправлення чату й генерації зображень на Pixel 10**:
  - **Потікова відповідь персонажа**: прибрано окремий `Row` з `FlakMark` над бульбашкою, що сприймався як дублікат/порожня бульбашка. Поки тексту немає (Connecting/Thinking/ToolCall), у бульбашці показується компактний «Пише… · статус» з `StreamingDots` (точна локалізація: `chat_writing`).
  - **Фінальний промпт зображення**: `PromptInspector` тепер показує текст промпту **завжди** (навіть коли він незмінений), у `SelectionContainer` з прокрутко��. Кнопка «Копіювати фінальний промпт» копіює саме цей видимий текст.
  - **Підпис моделі під зображенням**: прибрано окремий caption під фото («OpenRouter · ByteDance Seed: Seedream 5.0 Pro»). Коротка назва тепер одна — у тому ж р��ду, що й кнопки дій, праворуч, клік відкриває `ModelIdentitySheet`. Для т��кстових відповідей caption під actions row не змінився.
  - **Анімація генерації**: повернено виразнішу анімацію з 4 floating light blobs + 3 flowing dashed contour arcs + soft core glow, theme-aware (через `LocalThemeVisualColors`). Кольори від активної теми, збережено стани (START/CONNECTING/GENERATING/FINISHING/READY), лічильник часу (`ImageStageStatus`) і кнопку зупинки. `settling` збирає blobs до центру перед reveal.
  - **Картка помилки**: новий стиль — повний `colorScheme.errorContainer` + `onErrorContainer` для тексту (без `alpha=0.45f`), форма `panel` (як Tools menu), читабельна у темній і світлій темах. Кнопки: «Змінити генератор» (для image), «Змінити модель» (для text), «Деталі» (AlertDialog з повним payload).
  - **Іконка бок��вого меню**: прибрано маленькі indicator-іконки (VisibilityOff/Face/SmartToy) у правому нижньому куті круглої кнопки меню. Усередині — тільки три горизонтальні риски `Icons.Default.Menu`. Розмір і область натискання не змінилися.

### RC3 / v1.0.0-rc.3 (VERSION_CODE=51)
- **Tools menu — спільний і спрощений**: одне меню «Інструменти» для звичай��их чатів, персонажів, агентів і проєктів; однаковий порядок і поведінка. Картки: Створити зображення → (пресети) → Створити відео → Deep Research. Кожна картка відкриває ModelPicker для відповідного слота; режим composer встановлюється автоматично після вибору моделі — назва інструменту більше не вставляється в поле.
- **Прибрано з Tools**: «Пошук в інтернеті» (web-search toggle) та «Міркування» (reasoning) — їх прибрано скрізь, бо вони належать до налаштувань чату / профілю, а не до меню інструментів. Web-search перенесено в профіль персонажа як per-character toggle; reasoning залишається в ChatSettings sheet.
- **Переклади `Create video`**: `Створити відео` (uk), `Создат�� видео` (ru). `tools_choose_research_model` додано в en/uk/ru. Застарілі `tools_web_search*` і `tools_reasoning*` пр��брано з локалізацій.
- **Per-character web search**: `Character.webSearch: Boolean = true` (Room v21 migration). OwnerInfo несе `webSearchAllowed: Boolean?` (null для не-character). `state.canWeb` гейтить web на per-character toggle, плюс chat config і модель як раніше.
- **Системний час у character prompt**: локальний дата/час/таймзона додаються до character instructions як стабільний контекст дня/ночі, без ве��-виклику.
- **Drawer refinement**: прибрано `AccountCircle` з хедера, `VisibilityOff` з нижнього ряду. Нижній ряд: «Новий чат» (primary pill) — перший зліва, потім Usage, потім Settings. Висота нижнього ряду однакова, без navigationBarsPadding зверху зайвого.
- **Active character pill — компактний у TopBar**: pill перенесено з окремого рядка під top bar **��іж menu-кнопкою зліва та actions справа**, вага 1f, fillMaxWidth 60%, один рядок з аватаром + ім'ям, maxLines 1, ellipsis. Не перекриває ��нопки на Pixel 10. Incognito → "Тимчасовий чат"; agent → "Агент"; character → ім'я; project → назва проєкту; hidden ��оли немає контексту.
- **ChatConfig.researchModel**: додано поле, серіалізується в chat config JSON; `pick(ModelSlot.RESEARCH)` тепер читає `config.researchModel` перед глобальним setting.

### RC2 / v1.0.0-rc.2 (VERSION_CODE=50)
- **FLAK v1.0.0 — Release Candidate 2**: повний UI/UX редизайн, Design System, Connectors архітектура, Active Context UI.
- **Design System tokens**: єдиний `DesignTokens.kt` — `Spacing` (4/8/12/16/20/24/32/48), `Radius` (xs..xxxl + pill), `Sizes` (touchMin=48, icons 14/18/22/28/36), `Elevation`. Надається через `LocalDesignTokens` + default `Tokens` object.
- **Shared components**: `LoadingState`, `EmptyStateView`, `ErrorState`, `OfflineState`, `StatusPill` (Connected/Connecting/Error/Disconnected/Warning), `StreamingDots` у `StateComponents.kt`; `SectionCard` + `SectionRow` у `SectionCard.kt`; `FlakPrimaryButton`/`FlakSecondaryButton`/`FlakTonalButton`/`FlakTextButton`/`FlakDestructiveButton` з loading/disabled у `FlakButton.kt`.
- **Connectors архітектура**: `domain/connectors/Connector.kt` (sealed interface `Connector` + `ConnectorStatus` + `ConnectorSession`), `ConnectorsRegistry.kt` (singleton StateFlow snapshot), `OAuthCallbackRouter.kt` (deep-link fanout).
- **Google connector**: повний OAuth 2.0 + PKCE flow (`GoogleAuth.kt`) з custom-scheme redirect (`dev.flak.ai:/oauth2callback`). Токени у існуючому AES/GCM-encrypted `Credentials` (AndroidKeyStore). Read-only scopes: `drive.readonly`, `documents.readonly`, `spreadsheets.readonly`. `GoogleApiClient.kt` — Drive/Docs/Sheets через REST.
- **Connectors UI**: `ConnectorsScreen.kt` (список конекторів з status pills), `GoogleConnectorScreen.kt` (account card, scopes card, OAuth flow states, help), `DrivePickerScreen.kt` (multi-search file picker з порожніми/loading/error станами).
- **Settings → Connectors**: нова секція "Конектори" в `SettingsHome`, navigation до `settings/connectors/google/{drive,docs,sheets}`.
- **Active Context UI**: `ActiveContextPill.kt` — компактний pill під top bar з owner (project/character/agent) + file count + incognito state. Hidden на Main chat без контексту. Clickable.
- **Chat model name fix**: `ModelIdentity.title` через `stripVendorPrefix()` прибирає дублікат провайдера (`"DeepSeek: DeepSeek V4.1 Flash"` → `"DeepSeek V4.1 Flash"`). Caption розміщено **після** action row, ліворуч, `labelSmall`, `maxLines=1`, ellipsised, clickable → `ModelIdentitySheet`.
- **Character multi-select**: `PickMultipleVisualMedia(20)` для фото, `OpenMultipleDocuments()` для файлів (TXT, MD, PDF, images). Кнопки "Додати фото" / "Додати файли" (множина).
- **Signing key rotated**: новий AAT keystore `FlaK-release-v2.jks` (4096-bit RSA, SHA256withRSA, valid 30000 днів до 2108). Cert SHA-256: `CA:14:45:24:A3:E7:FC:05:FC:5D:29:30:75:61:03:E2:0F:04:F3:9B:B4:BC:13:7C:06:DD:97:7F:D9:9C:F8:A4`. Старий `FlaK-GriM-release.p12` видалено. APK підписано через `apksigner` v1+v2+v3.
- **Documentation**: `plan.md` повністю переписано з архітектурними рішеннями, `docs/THEME_SCHEMA.md` створено в попередньому RC, `CHANGELOG.md` та `RELEASE_NOTES.md` оновлено.

### RC23 (0.9.0-rc.23, VERSION_CODE=49)
- **Character photo bug fix**: додано `photoCue` regex (фото, фотку, селфі, photo, picture, знімок, кадр) до `CharacterIntentDecisionPolicy` — тепер запити на фото персонажа розпізнаються надійно навіть без слів "зроби" чи "покажи".
- **Image prompt optimization**: `ImagePromptCompiler` v2 — кожен рядок обмежено 200 символами, загальний промт ≤ 2000 символів, дублювання Appearance з Subject усунене, текст скорочено для типових лімітів провайдерів.
- **Agent step limit**: збільшено з 20 до 50 кроків для довших робочих процесів.
- **Chat menu cleanup**: прибрано "Деталі моделі", "Тимчасовий чат", "Дублювати" з меню чату — дублікати перенесено на правильні місця.
- **Drawer redesign**: бокове меню тепер у стилі ChatGPT — округлі кути 24dp, ширина 85% екрану, компактніші chat items з 10dp радіусом, чистіші NavRow.
- **Model picker filters**: фільтр-чіпи тепер мають `CircleShape` і повністю помітні на екрані.
- **Settings search**: додано пошук по налаштуваннях з віджеками `themedIcon`.
- **Theme schema documentation**: створено `docs/THEME_SCHEMA.md` з повним описом формату `.flaktheme` пакетів.

### RC22 (0.9.0-rc.22, VERSION_CODE=48)
- **Локалізація хвиль 2-6 завершена**: додано comprehensive string resources для Settings, Characters, Research, Agents, Images, Projects (uk, ru, en) — 100+ нових рядків для кожної мови. Всі hardcoded strings в цих surfaces тепер використовують stringResource.
- **Lint fixes**: виправлено MissingQuantity для Russian/Ukrainian plurals (додано few/many/other quantities), ImpliedQuantity (додано %1$d до one quantity), MissingTranslation (додано model_favorites_title, model_recent_title для uk/ru).
- **Character voice UI**: додано string resources для character voice settings (голос персонажа, voice profile, voice instructions, speed format, sample format, available voices, etc.).

### RC21 (0.9.0-rc.21, VERSION_CODE=47)
- **Context pipeline**: Recent turns are now always preserved in the token budget — the budget reserves space for recent turns before fitting optional parts, so the conversation never loses its tail when memory/knowledge/summary grow large.
- **Summary priority**: Conversation summary now outranks memory and knowledge when assembling context, so the most recent assistant reasoning is the first thing trimmed, not the user's running thread.
- **Model list visibility**: Capability icons in the model picker are larger (18dp) and more opaque (0.85 alpha) so video generation, vision, tools, reasoning and other capabilities are easier to spot at a glance. The 18+ badge uses a bolder weight and slightly larger padding for clearer adult-content signaling.

### RC20 (0.9.0-rc.20, VERSION_CODE=46)
- **Compact version banner**: Added a compact banner shown on first launch after update or installation, displaying the version title and key changes without the full dialog.
- **Top panel positioning**: Fixed vertical positioning of the chat top panel to properly account for system status bar using WindowInsets/Safe Area, ensuring correct placement on all Android devices.
- **Tools menu redesign**: Updated the Tools (Інструменти) menu to use a modern card-based design with rounded corners, circular icon backgrounds, and improved visual hierarchy matching the attachment menu style.
- **Model list indicators**: Enhanced the model picker to show video generation capability (Videocam icon) and 18+ content declaration with a prominent badge using errorContainer color scheme.
- **Build optimization**: Increased Gradle JVM heap size to 4GB to prevent R8 minification out-of-memory errors during release builds.
- **Localization**: Added new string resources for Codex, Scheduled, Plugins, and Show All menu items in Ukrainian, Russian, and English.

### RC19 (0.9.0-rc.19, VERSION_CODE=45)
- Tools menu made compact again: image presets open through image tool settings and are saved at chat level.
- "Automatic" mode separated from "No preset" and analyzes each subsequent image request.
- Chat UI code cleaned and optimized; OpenRouter image response diagnostics and empty success result handling added.
- Cancel fix from RC17 preserved.

## Technical notes

- **Memory requirements**: Release builds require at least 4GB JVM heap (`org.gradle.jvmargs=-Xmx4g`) due to R8 minification complexity.
- **Signing**: Current release key is the external FlaK-release-v2.jks (certificate SHA-256: `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`). The e6b5 certificate belongs to historical releases, not current RCs.
- **Localization scope**: Only Ukrainian (`values-uk`) and Russian (`values-ru`) are explicitly translated. All other locales fall back to English (`values/`).
- **WindowInsets**: Use `WindowInsets.safeDrawing` for proper status bar handling across devices with notches, different status bar heights, and various Android versions.
