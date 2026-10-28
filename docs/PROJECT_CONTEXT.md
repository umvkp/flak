# FlaK — project context (entry point for a new session)

Written 2026-10-23 (updated 2026-10-27) from the repository, its documents, the git history and the previous Claude session's transcript. It points to the documents that hold the details; it does not repeat `AGENTS.md`.

## What FlaK is

A native Android BYOK AI platform (package `dev.flak.ai`): the main chat, AI characters (memory, state, photos, video, voice, proactive messages, shared rooms), AI agents (tools, datasets, Deep Research, OSINT, Telegram, Google), projects, image and video generation. Providers: OpenRouter, OpenAI-compatible, Anthropic, Venice, Cloudflare Workers AI and custom endpoints. A separate desktop app (FlaK-Desktop, Swift) lives in another repository.

## How it is built

- One Gradle module `app`; Kotlin, Jetpack Compose (BOM 2026.06.01), Hilt 2.57.2, Room 2.8.5 (schema v28, 35 entities), DataStore, WorkManager, OkHttp 4.12, Markwon 4.6.2, core-splashscreen 1.2.0. compileSdk/targetSdk 37, minSdk 29. JDK 21.
- Code: `data` (18 files), `network` (5), `domain` (118 files, ~32k lines: character, visual, context, research, agent, android, background, proactive, connectors, room, adult, theme, web, osint), `ui` (61 files, ~23k lines; chat is 23 files).
- Architecture and flows: `docs/ARCHITECTURE.md`; context assembly: `docs/CONTEXT_ARCHITECTURE.md`; the character turn chain and its owners: `docs/CHARACTER_ENGINE.md`; agents: `docs/AGENT_SYSTEM_4_0.md`, `docs/AGENT_AUDIT_2026-10-19.md`; rooms: `docs/CHARACTER_ROOM_DESIGN.md`; themes: `docs/THEME_GUIDE.md`, `docs/THEME_SCHEMA.md`.
- Model choice: `ModelResolver` (`domain/context/Scope.kt`) is the one owner; the chat screen and its requests use the same rules (MODEL-01).
- Regression barrier: `docs/BEHAVIOR_CONTRACTS.md` (each contract names its test). The frozen photo pipeline: `docs/PHOTO_FREEZE.md` (`MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText`).

## Where the work stands (2026-10-28)

- Latest: 8.1.14/247, GitHub Release `v8.1.14` (Latest), installed on Pixel 10 over 8.1.13 (data kept). Full suite 2325 (3 skipped), lint 0 errors. Branch `claude/flak-context-recovery-64b3a4`; `main` is 8.1.13 until the user merges.
- 8.1.14 (2026-10-28): a realistic character's light «not yet» with no will or orders (CHR-18, live A/B), «Альтернатива» says her arms once and her face asked for is a close-up (IMG-79/80, frozen pipeline with the user's permission, tag `photo-frozen-8.1.14`).
- 8.1.13/246: GitHub Release `v8.1.13` (it also carries 8.1.7–8.1.12, never released alone). Full suite 2321 (3 skipped), lint 0 errors. `main` has 8.1.13 and the repository hygiene (umvkp/flak#4, umvkp/flak#3, then umvkp/flak#11 by fast-forward).
- 8.1.13 (2026-10-27): the photo route reads the conversation, not words (ROUTE-20: «Фото класне киць» made two photos), photos off are answered in words (PHOTO-OFF-01), «Альтернатива» streams with one editable field (ALT-01), a new realistic character has a will of its own (CHR-17). Open: «his t-shirt» in the frozen brief's examples (needs the user's permission).
- 8.1.10–8.1.12: a following reply eased in and at a steady pace (UI-40), a code block apart from the page (MD-12), a lone backtick run never streams a paragraph as code (MD-13).
- 8.1.7–8.1.9: files as ChatGPT draws them (FILE-08), file metadata cleaned before it leaves FlaK (META-01, `docs/METADATA.md`), Kirk's report once (AGT-18), table column rules (MD-11), a readable XLSX (XLSX-01).
- 8.1.0–8.1.6: ChatGPT's text size and accent themes (UI-32…37), the chat's whole history (HIST-01/02), real files (FILE-02…07), Markdown safety and links (MD-02…10), the last two days verbatim (CTX-17).
- 8.0.10–8.0.14 (2026-10-24/25): the character photo pipeline — the prompt half as long (IMG-66), one scene brief and «Модель для опису фото» (IMG-67), the alternative by dressed or not (IMG-68), FLUX without negations (IMG-69), JPEG references for OpenAI (IMG-70), nobody unasked in her pose (IMG-71: a dog), no «phone snapshot» (IMG-72: a smartphone frame). Frozen pipeline tag `photo-frozen-8.0.14`. `docs/AUDIT_2026-10-23.md` §§ 14–16.
- 8.0.0–8.0.9 (2026-10-23/24): the new identity (BRAND-01), the user's video (VIDEO-01/02), voice messages (VOICE-01/02), the previous session's UI-28/PRO-01/IMG-61/UI-29 and AGT-06 brought into `main`, compact menus (UI-31), Google's «not registered» named (GOOGLE-01), her look with field names (IMG-63), standing requests every turn (MEM-16), swearing never a repeated word (REP-05), repeated phrases named whole and the language's words never (REP-06), the character list continues her chat (CHAT-03), the brief in the camera's words (IMG-64), «Альтернатива» rewrites the wardrobe line (IMG-65), cleanup warnings with counts (CLEAN-01), «так» to her photo question (ROUTE-18). Audits of the two days: `docs/AUDIT_2026-10-23.md` §§ 1–13.
- Roadmap blocks: `DEVELOPMENT_PLAN.md`; release history: `HANDOFF.md`, `CHANGELOG.md`.

## Open work (confirmed in code or in the user's requests)

1. Google: the Android OAuth client for `dev.flak.ai` with the release SHA-1 in Google Cloud — the user's setup (`docs/AUDIT_2026-10-23.md` § 3).
2. One paid test generation left of the user's five: the IMG-71/72 fix and GPT Image 2 with references (IMG-70) are not checked live.
3. REP-06 live A/B: prepared (`tools/rep_ab.py`, `app/build/rep-ab/`, ≤ $0.05), the user runs it with his key.
4. UI-30 (a stored-whole character paragraph lost a line): not reproduced on the device; needs the time and a screenshot when it repeats.
5. Photos of a bare bottom are refused by Seedream's image classifier (4.5 and 5.0 Pro) — the provider's rule; Venice needs its own provider and key (§ 13).
6. Agents: block E (a Linux server for agents) and private Telegram (MTProto) are not built; live checks are open.
7. Realtime voice calls are not built. GitHub Actions is blocked by billing.

## Working rules that matter most

`AGENTS.md` (systemic method, frozen photo pipeline, content policy, signing) and the memory files. Reply in Ukrainian. Push, GitHub releases and paid live requests need the user's word. Never edit the user's character instructions; propose edits instead. Check the phone's foreground app before adb UI steps.

Build: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=/Users/grim/Library/Android/sdk ./gradlew :app:testDebugUnitTest`. Release: source `/Users/grim/.config/flak/signing/signing.env`, then `:app:assembleRelease`; certificate `ca144524…f8a4`.

## What could not be recovered

- Exact live-model behaviour after 8.0.14, which needs paid requests.
- Why Ksyusha's stored memories emptied 21–22.10: three full cleanups in the backups (§ 10); which button was pressed is not recorded.
