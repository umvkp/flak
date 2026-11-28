<p align="center">
  <img src="docs/brand/flak-logo-horizontal.svg" alt="FlaK" width="320">
</p>

<p align="center">
  <strong>A native Android AI client that runs directly on your own provider API keys.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?logo=android&logoColor=white" alt="Android 10+">
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.2">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
</p>

> **A more powerful web version — focused on autonomous agent workflows, minimal restrictions, and OSINT capabilities — is currently in development. Follow this account ([github.com/umvkp](https://github.com/umvkp)) for updates.**

---

## Overview

**FlaK** is a native Android client for language, image, and video AI models using a Bring Your Own Key (BYOK) architecture. Every request goes directly from your device to the provider you choose — there is no intermediary server, and all API keys, settings, and conversations stay locally on your device.

The interface supports **English**, **Ukrainian**, and **Russian** (with automatic fallback to English for other system locales).

## Key Features

- **Chat & Streaming**
  - Clean, distraction-free streaming replies with full Markdown rendering (tables, syntax-highlighted code blocks with one-tap copy, LaTeX math, task lists, blockquotes).
  - Multimodal attachments: images, documents, video, and voice messages.
  - Built-in chat history search and export.
- **Projects** — Group conversations with shared instructions and reference files; relevant file context is automatically retrieved per request.
- **Characters** — Customizable profiles, long-term memory, per-chat state, reference-based image generation, short video clips, voice replies, and multi-character rooms.
- **Autonomous Agents** — Tool-augmented runs (web search and reading, project files, datasets, calculator, HTTP requests), task delegation, scheduled runs, and configurable step/cost budgets.
- **Deep Research** — Multi-step planning, web search, reading, synthesis, and cited report generation.
- **Images & Video** — Generation and editing with reference images, style presets, prompt inspection, and automatic prompt revision on provider refusals.
- **File Generation** — Create and validate DOCX, PDF, RTF, HTML, XLSX, CSV/TSV, JSON, XML, YAML, and plain-text files directly from chat replies.
- **Device & Cloud Integrations** — Optional Google Drive/Docs/Sheets support (via your own OAuth client) and confirmation-gated Android device actions (alarms, calendar, contacts, camera).
- **Themes & Diagnostics** — Built-in light, dark, and accent themes, custom `.flaktheme` packages, Network Inspector, per-reply usage/cost tracking, and encrypted local backup & restore.

## Supported Providers

Add any provider in **Settings → Providers** with your own API key:

- OpenRouter
- OpenAI
- Anthropic
- Google Gemini
- Venice AI
- xAI
- Mistral
- Groq
- Any OpenAI-compatible endpoint (self-hosted gateways, Cloudflare Workers AI, etc.)

## Architecture

FlaK is a single-module Gradle project (`app`) structured in clean layers:

| Package | Responsibility |
|---|---|
| `data/` | Room database & migrations, DataStore preferences, AndroidKeyStore credentials, backup & restore |
| `network/` | Provider clients (OpenAI-compatible, Anthropic, OpenRouter), SSE streaming, media generation, SSRF guard |
| `domain/context/` | Scoped context assembly (main chat, project, agent, character, or room) |
| `domain/` | `ChatEngine` pipeline (routing → context → stream → tools → persistence), usage & diagnostics |
| `domain/visual/`, `domain/character/` | Image routing, prompt building, character memory & state |
| `domain/agent/`, `domain/research/` | Agent execution, delegation, scheduled tasks, Deep Research |
| `domain/files/` | Document & spreadsheet generation, validation, and storage |
| `ui/` | Jetpack Compose Material 3 screens and components |

Generation runs in an application-scoped coroutine backed by a foreground service so responses continue reliably in the background.

## Security & Privacy

- **Encrypted Credentials:** Provider API keys and connector tokens are encrypted with `AndroidKeyStore` and never written to logs, backups, or diagnostics.
- **App Lock:** Biometric or device-credential lock with `FLAG_SECURE` to hide app content from Recents and screenshots.
- **Metadata Stripping:** Before sharing or sending files to a model, FlaK strips EXIF/location, device info, author, and timestamps from a temporary copy (images, audio, video, Office, OpenDocument, PDF, and RTF).
- **Untrusted Input Isolation:** Tool outputs and fetched web pages cannot escalate permissions (`ToolPrivacyBoundary`).

To report a security issue, please see [SECURITY.md](SECURITY.md).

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

FlaK is independently developed by an enthusiast. If you share, reference, or build upon ideas from this project, linking back to the original repository ([github.com/umvkp/flak](https://github.com/umvkp/flak)) is greatly appreciated.
