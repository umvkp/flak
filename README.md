<p align="center">
  <img src="docs/brand/flak-logo-horizontal.svg" alt="FlaK" width="320">
</p>

<p align="center">
  A native Android AI client that runs on your own provider keys.
</p>

---

## About

FlaK is a native Android app for language, image and video models, used through your own API keys (BYOK). Requests go from the phone straight to the provider you chose: there is no FlaK server in between. Your keys and conversations stay on the device.

The interface is available in English, Ukrainian and Russian. Any other system language falls back to English.

## Features

- **Main chat**
  - Replies stream onto the page without bubbles.
  - Markdown: tables, code with highlighting and copy, LaTeX, task lists, quotes, links.
  - Attachments: images, documents, video and voice messages.
  - The chat can read and search its own history and export it to a file.
- **Projects** — chats that share the project's files and instructions; each request gets the relevant parts of the files.
- **Characters**
  - Saved profiles and instructions, long-term memory, a conversation summary and a per-chat state.
  - Photos built from the character's own reference images, short videos and voice replies.
  - Experimental shared rooms with several characters.
- **Agents**
  - Tools: web search and reading, project files, datasets, public Telegram channels, a calculator and HTTP requests.
  - Can delegate to other agents and run scheduled tasks.
  - A step and cost budget, and an optional check of the agent's own answer.
- **Deep Research** — plan, search, read, analyse, then a cited report.
- **Images and video**
  - Generation and editing with reference images and style presets.
  - The prompt that was sent can be inspected.
  - After a provider refusal, «Альтернатива» suggests a revised prompt.
- **Files**
  - Models create DOCX, PDF, RTF, HTML, XLSX, CSV/TSV, JSON, XML, YAML and plain text.
  - Each file is checked before it is stored, then shown under the reply as a card to open, save or share.
  - A spreadsheet has a bordered, wrapping grid and a frozen header with a filter.
- **Web search** — you choose the search and page-reading services.
- **Google** — Drive, Docs and Sheets.
  - Reading is always available.
  - Writing to Sheets needs your confirmation after a preview.
  - It needs an Android OAuth client in Google Cloud.
- **Device actions** — alarms, calendar, contacts, camera and more. Each action needs your confirmation.
- **Themes** — built-in light, dark and accent themes, plus your own theme packs (`.flaktheme`).
- **Insight** — Network Inspector shows each request as it was sent; usage and cost are shown per chat and per reply.
- **Backup** — backup and restore.

## Screenshots

<p align="center">
  <img src="docs/screenshots/chat-text-specimen-dark.png" alt="A reply with headings, lists, a quote, a table and a code block" width="280">
  &nbsp;&nbsp;
  <img src="docs/screenshots/settings-file-metadata-dark.png" alt="Settings: the file metadata switches" width="280">
</p>

| Screenshot | What it shows |
|---|---|
| Left | A main-chat reply with headings, lists, a quote, a table and a code block, rendered from a test fixture. |
| Right | Settings → Privacy → File metadata on a Pixel 10 (8.1.9). |

Both use the dark theme.

## Architecture

FlaK is a single Gradle module, `app`. Its layers:

| Package | Responsibility |
|---|---|
| `data/` | Room entities and DAOs, migrations, DataStore preferences, AndroidKeyStore credentials, backup and restore |
| `network/` | Provider clients (OpenAI-compatible, Anthropic, OpenRouter), SSE streaming, image and video generation, Venice images, SSRF guard |
| `domain/context/` | The request's scope (main, project, agent, character or room). Context is built from that scope only. The model resolves chat → owner → project → global |
| `domain/` | `ChatEngine` builds one reply: routing → context → stream → tools → save. Also tools, usage and diagnostics |
| `domain/visual/`, `domain/character/` | Image routing and prompts, the character photo pipeline, character state and memory |
| `domain/agent/`, `domain/research/` | Agent runs, delegation and tasks; Deep Research |
| `domain/files/` | Creating, validating and storing files |
| `ui/` | Jetpack Compose screens and shared components |

Generation runs in an application-scope coroutine under a foreground service. A reply therefore keeps going after you leave the screen. Details:
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [docs/CONTEXT_ARCHITECTURE.md](docs/CONTEXT_ARCHITECTURE.md)
- [docs/CHARACTER_ENGINE.md](docs/CHARACTER_ENGINE.md)

## Stack

- **Language and UI:** Kotlin 2.2, Jetpack Compose (Material 3).
- **App libraries:** Hilt, Room, DataStore, WorkManager.
- **Networking and content:** OkHttp 4.12, Coil, Markwon 4.6, jsoup.
- **Tests:** JUnit 4, Robolectric, Compose UI tests, MockWebServer, Roborazzi screenshots.

## Requirements

- **To run:** Android 10 (API 29) or later. The app targets API 37.
- **To build:** JDK 21 and an Android SDK with platform 37. The wrapper provides Gradle 8.13.

## Install

Signed APKs are attached to [GitHub Releases](https://github.com/umvkp/flak/releases). To update, install the new APK over the installed one; your data is kept:

```bash
adb install -r FlaK-<version>.apk
```

Never uninstall the app or clear its data in order to update.

## Build

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug
```

A release build is signed only when these signing variables point to a keystore outside the repository:
- `FLAK_KEYSTORE`
- `FLAK_KEYSTORE_PASSWORD`
- `FLAK_KEY_ALIAS`
- `FLAK_KEY_PASSWORD`

Without them, the build falls back to the debug key, and that APK **must not be distributed**. R8 needs at least 4 GiB of heap; `gradle.properties` sets this.

```bash
./gradlew :app:assembleRelease
```

The version name and version code come only from [`version.properties`](version.properties).

## Provider setup

To add a provider, open **Settings → Providers**, pick one and paste its API key. Built-in presets:
- OpenRouter
- OpenAI
- Google Gemini
- Anthropic
- xAI
- Mistral
- Groq
- any OpenAI-compatible server, e.g. Cloudflare Workers AI or a self-hosted gateway

Image and video models are chosen per chat or as global defaults in **Settings → Models**. Keys are stored encrypted with AndroidKeyStore. FlaK never writes them to logs, backups or diagnostics.

## Project structure

```
app/
  src/main/java/dev/flak/ai/   source: data, domain, network, ui
  src/main/res/                resources; values-uk and values-ru translations
  src/test/                    JVM, Robolectric and Compose UI tests
  src/androidTest/             device tests
  schemas/                     Room schema history
docs/                          architecture, contracts, audits — see docs/README.md
tools/                         helper scripts: brand assets, regex and link checks
version.properties             version and version code
```

## Testing

```bash
./gradlew :app:testDebugUnitTest     # JVM + Robolectric + Compose UI
./gradlew :app:lintDebug             # Android lint; errors fail the build
./gradlew :app:recordRoborazziDebug  # screenshots into app/build/screens
```

Run Gradle with JDK 21: Robolectric does not start on JDK 17.

Behaviour changes follow [docs/BEHAVIOR_CONTRACTS.md](docs/BEHAVIOR_CONTRACTS.md):
1. Reproduce the defect.
2. Write a test that fails because of it.
3. Make the smallest change that fixes the cause.

More in [docs/TESTING.md](docs/TESTING.md).

## Security and privacy

- **Keys and tokens:** provider keys and connector tokens are encrypted with AndroidKeyStore.
- **App lock:** fingerprint or the device credential. While the lock is on, `FLAG_SECURE` hides FlaK from Recents and from screenshots.
- **Notifications:** hidden on the lock screen.
- **Untrusted input:** tool results and web pages cannot widen what a request may do (`ToolPrivacyBoundary`).
- **File metadata:**
  - Before a file goes to a model or is shared, FlaK removes from a copy of it the location, device, author, dates and hidden fields. The user's own file is not changed.
  - Covered: photos, video and audio, and Office, OpenDocument, PDF and RTF documents.
  - A file FlaK cannot clean, such as a signed document, is not sent without the user's decision.
  - Details: [docs/METADATA.md](docs/METADATA.md).
- **Content:** FlaK adds no content filter of its own ([docs/CONTENT_POLICY.md](docs/CONTENT_POLICY.md)). It keeps its child-safety, privacy and spending guards.

To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Status

| | Version | Tests | Lint |
|---|---|---|---|
| Latest GitHub Release | **8.1.14** (code 247) | 2325 (3 skipped) | 0 errors |
| Source | **8.1.14** (code 247) | 2325 (3 skipped) | 0 errors |

8.1.14 is installed on a Pixel 10 over 8.1.13; its new behaviour has not yet been checked there. Release 8.1.13 also carries 8.1.7–8.1.12, which were not released on their own. Each version is described in [CHANGELOG.md](CHANGELOG.md) and [RELEASE_NOTES.md](RELEASE_NOTES.md).

GitHub Actions is not running at the moment because of the account's billing. Checks run locally before every release.

## Roadmap

The canonical roadmap is [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md). The work order:
1. **Main chat** — features, UI, streaming, Markdown, stability.
2. **Agent system.**

The character system is stable: it changes only for a confirmed regression.

## License

No license has been chosen yet. All rights are reserved by the author until one is added.
