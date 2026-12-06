<p align="center">
  <img src="docs/brand/flak-logo-horizontal.svg" alt="FlaK" width="320">
</p>

<p align="center">
  <strong>A privacy-first native Android AI client that runs directly on your own provider API keys.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?logo=android&logoColor=white" alt="Android 10+">
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.2">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/Privacy-BYOK%20%7C%20Zero%20Servers-0F172A" alt="Privacy First">
</p>

> **A more powerful web version — focused on autonomous agent workflows, minimal restrictions, and OSINT capabilities — is currently in development. Follow this account ([github.com/umvkp](https://github.com/umvkp)) for updates.**

---

## Why FlaK?

**FlaK** is built for users who want full control over their AI tools, privacy, and spending:

- **Secure by Design (BYOK):** Requests go directly from your Android device to your chosen AI provider. There is no intermediary FlaK server, no telemetry, and no cloud account — your keys and conversations never leave your device.
- **Automatic File Metadata Stripping:** Before any photo, video, audio file, or document (PDF, DOCX, XLSX, PPTX, ODT, RTF) is sent to a model or shared, FlaK strips EXIF/GPS location, device identifiers, author names, and timestamps from a clean copy — leaving your original file untouched.
- **Transparent Cost & Usage Tracking:** See exact token usage and real-time cost **per reply**, **per chat**, and across providers, plus a built-in **Network Inspector** to audit every outgoing request.
- **Advanced Character System:** Deeply customizable characters with persistent long-term memory, per-chat state & continuity, reference-consistent photo generation, short video clips, and voice replies.
- **Experimental Features:** Early-access capabilities including multi-character shared rooms, autonomous multi-step agents, Deep Research, and custom `.flaktheme` packages.

The interface supports **English**, **Ukrainian**, and **Russian** (with automatic fallback to English for other system locales).

---

## Key Features

### Chat & Multimodal
- Clean, distraction-free streaming replies with full Markdown support (tables, syntax-highlighted code blocks with one-tap copy, LaTeX math, task lists, blockquotes).
- Multimodal attachments: images, documents, video, and voice messages.
- Full-text chat history search, export, and encrypted local backup & restore.

### Advanced Characters
- Saved character profiles, custom instructions, long-term memory (including favorite-outfit preferences), conversation summaries, and per-chat state tracking.
- Synchronized character reality across text, time of day, and delivered photos (`SHARED_WORLD` place/outfit sync, explicit-request gates for file creation and web lookups, and non-denial grounding).
- Reference-based photo generation, short videos, and voice replies.

### Cost Control & Diagnostics
- Per-reply and per-chat cost and token breakdowns.
- Configurable step and spending budgets for autonomous runs.
- Built-in **Network Inspector** showing exact request payloads.

### Projects & File Generation
- **Projects:** Group chats with shared instructions and reference files; relevant context is automatically retrieved per request.
- **File Generation:** Create, validate, and preview DOCX, PDF, RTF, HTML, XLSX, CSV/TSV, JSON, XML, YAML, and plain-text files directly from replies.

### Images, Video & Integrations
- Image and video generation/editing with reference images, outfit/pose try-on background isolation, style presets, prompt inspection, English-enforced prompt revision on provider refusals, and repeat-refusal guards (`IMG-05`).
- Optional Google Drive/Docs/Sheets integration (via your own OAuth client) and confirmation-gated Android device actions (alarms, calendar, contacts, camera).

### Experimental Features
- **Multi-Character Rooms:** Shared conversations with multiple characters interacting together.
- **Autonomous Agents:** Tool-augmented runs (web search & reading, project files, datasets, calculator, HTTP requests), task delegation, and scheduled runs.
- **Deep Research:** Multi-step planning, web search, synthesis, and cited report generation.
- **Custom Themes:** Built-in light, dark, and accent themes, plus importable `.flaktheme` packages.

---

## Security & Privacy

- **Encrypted Credentials:** API keys and connector tokens are stored encrypted via `AndroidKeyStore` and never written to logs, backups, or diagnostics.
- **Automatic Metadata Cleaning:** Strips GPS, EXIF, device info, author, and timestamps before files leave the device. Files that cannot be safely cleaned (such as signed documents) require explicit user confirmation.
- **App Lock & Screen Protection:** Biometric or device-credential lock with `FLAG_SECURE` to block screenshots and hide app previews from Recents.
- **Untrusted Input Isolation:** Tool outputs and fetched web pages cannot escalate permissions (`ToolPrivacyBoundary`).

To report a security issue, see [SECURITY.md](SECURITY.md).

---

## Supported Providers

Configure any provider in **Settings → Providers** with your own API key:

- OpenRouter
- OpenAI
- Anthropic
- Google Gemini
- Venice AI
- xAI
- Mistral
- Groq
- Any OpenAI-compatible endpoint (self-hosted gateways, Cloudflare Workers AI, etc.)

---

## Architecture

FlaK is a single-module Gradle project (`app`) organized into clean layers:

| Package | Responsibility |
|---|---|
| `data/` | Room database & migrations, DataStore preferences, AndroidKeyStore credentials, backup & restore |
| `network/` | Provider clients (OpenAI-compatible, Anthropic, OpenRouter), SSE streaming, media generation, SSRF guard |
| `domain/context/` | Scoped context assembly (main chat, project, agent, character, or room) |
| `domain/` | `ChatEngine` pipeline (routing → context → stream → tools → persistence), usage & diagnostics |
| `domain/visual/`, `domain/photo/`, `domain/character/` | Image routing, shot prompt assembly, reference fidelity, character memory & state |
| `domain/proactive/`, `domain/room/`, `domain/voice/` | Scheduled proactive messages, multi-character rooms, and voice replies |
| `domain/agent/`, `domain/research/` | Agent execution, delegation, scheduled tasks, Deep Research |
| `domain/files/` | Document & spreadsheet generation, validation, and storage |
| `ui/` | Jetpack Compose Material 3 screens and components |

Generation runs in an application-scoped coroutine backed by a foreground service so replies continue reliably in the background.

---

## Building from Source

### Requirements
- **JDK 21**
- **Android SDK** with platform **API 37** (minimum supported Android version: API 29 / Android 10)

### Build & Test

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk

# Debug APK
./gradlew :app:assembleDebug

# Unit & Robolectric tests
./gradlew :app:testDebugUnitTest

# Android Lint
./gradlew :app:lintDebug
```

### Signed Release Build

Release builds require an external keystore configured via environment variables:

```bash
export FLAK_KEYSTORE=/path/to/release.jks
export FLAK_KEYSTORE_PASSWORD=...
export FLAK_KEY_ALIAS=...
export FLAK_KEY_PASSWORD=...

./gradlew :app:assembleRelease
```

The app version and version code are managed in [`version.properties`](version.properties).

## Installation

Signed APKs are published on [GitHub Releases](https://github.com/umvkp/flak/releases). To update an existing installation while keeping your data:

```bash
adb install -r FlaK-<version>.apk
```

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for branch, commit, and testing guidelines.

## License

All rights reserved.

**FlaK is independently developed by an enthusiast. If you share, reference, or build upon ideas from this project, linking back to the original repository ([github.com/umvkp/flak](https://github.com/umvkp/flak)) is greatly appreciated.**
