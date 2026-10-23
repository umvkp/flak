# FlaK — project context (entry point for a new session)

Written 2026-10-23 from the repository, its documents, the git history and the previous Claude session's transcript. It points to the documents that hold the details; it does not repeat `AGENTS.md`.

## What FlaK is

A native Android BYOK AI platform (package `dev.flak.ai`): the main chat, AI characters (memory, state, photos, video, voice, proactive messages, shared rooms), AI agents (tools, datasets, Deep Research, OSINT, Telegram, Google), projects, image and video generation. Providers: OpenRouter, OpenAI-compatible, Anthropic, Venice, Cloudflare Workers AI and custom endpoints. A separate desktop app (FlaK-Desktop, Swift) lives in another repository.

## How it is built

- One Gradle module `app`; Kotlin, Jetpack Compose (BOM 2026.06.01), Hilt 2.57.2, Room 2.8.5 (schema v28, 35 entities), DataStore, WorkManager, OkHttp 4.12, Markwon 4.6.2, core-splashscreen 1.2.0. compileSdk/targetSdk 37, minSdk 29. JDK 21.
- Code: `data` (18 files), `network` (5), `domain` (118 files, ~32k lines: character, visual, context, research, agent, android, background, proactive, connectors, room, adult, theme, web, osint), `ui` (61 files, ~23k lines; chat is 23 files).
- Architecture and flows: `docs/ARCHITECTURE.md`; context assembly: `docs/CONTEXT_ARCHITECTURE.md`; the character turn chain and its owners: `docs/CHARACTER_ENGINE.md`; agents: `docs/AGENT_SYSTEM_4_0.md`, `docs/AGENT_AUDIT_2026-10-19.md`; rooms: `docs/CHARACTER_ROOM_DESIGN.md`; themes: `docs/THEME_GUIDE.md`, `docs/THEME_SCHEMA.md`.
- Model choice: `ModelResolver` (`domain/context/Scope.kt`) is the one owner; the chat screen and its requests use the same rules (MODEL-01).
- Regression barrier: `docs/BEHAVIOR_CONTRACTS.md` (each contract names its test). The frozen photo pipeline: `docs/PHOTO_FREEZE.md` (`MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText`).

## Where the work stands (2026-10-23)

- Released: 7.0.11/215 on `main` and `origin/main`, installed on Pixel 10. Full suite at `e558ab95`: 2160/2160 (2026-10-23).
- The previous session stopped on 2026-10-22 at the weekly limit. Two of its commits are on `claude/chat-text-flickering-a4b7a1`, not in `main`: UI-28 + PRO-01 (`d9003bd7`), IMG-61 + UI-29 (`b1b42ff4`).
- AGT-06 (investigation graph, agent block B) is on `claude/jovial-lalande-7b5a40`, not in `main`.
- Roadmap blocks 1–13: `DEVELOPMENT_PLAN.md`; release history: `HANDOFF.md`, `CHANGELOG.md`; the days' audits: `docs/AUDIT_2026-10-21.md` §§ 1–15.

## Open work (confirmed in code or in the user's requests)

1. Character system audit (the user's prompt of 2026-10-22 16:24): coldness, lecturing, the recurring coffee/T-shirt/hug motifs, weak memory, DeepSeek vs MiniMax. It was only diagnosed, with motif counts per character per day. Ksyusha's memories went from 77 to 0 across the backups of 2026-10-21 and 2026-10-22, and the cause is not established.
2. Video from the user: the gallery picker is images only, the attach path rejects binaries, and no request part carries a video. `Capability.VIDEO_INPUT` is only a label.
3. Voice: dictation (system recognizer), read-aloud, character voice messages. There are no user voice messages, no realtime calls and no `RECORD_AUDIO`.
4. Model choice: `sendResearch` falls back to the text model when the chat's research model is unusable, while the screen shows none.
5. Agents: block E (a Linux server for agents) is not built; private Telegram (MTProto) is not built; live checks are open.
6. New brand identity (the rune «FK» mark, black and white): adaptive, monochrome and themed icons, splash screen and logos in the UI.
7. Device and live checks listed in `DEVELOPMENT_PLAN.md` → «Open work»; GitHub Actions is blocked by billing.

## Working rules that matter most

`AGENTS.md` (systemic method, frozen photo pipeline, content policy, signing) and the memory files. Reply in Ukrainian. Push, GitHub releases and paid live requests need the user's word. Never edit the user's character instructions; propose edits instead. Check the phone's foreground app before adb UI steps.

Build: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=/Users/grim/Library/Android/sdk ./gradlew :app:testDebugUnitTest`. Release: source `/Users/grim/.config/flak/signing/signing.env`, then `:app:assembleRelease`; certificate `ca144524…f8a4`.

## What could not be recovered

- Exact live-model behaviour after 7.0.11, which needs paid requests.
- Why Ksyusha's stored memories emptied: the user may have cleared them, or a code path did.
- The branding references exist only as chat images, not as files in the repository.
