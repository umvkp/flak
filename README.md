# FlaK

Native Android BYOK AI client: chats, characters, agents, projects, image generation, Deep Research, Markdown, attachments and configurable providers. English is the fallback; Ukrainian and Russian are explicitly localized.

## Current test candidate: 1.0.0-rc.8 (code 56)

RC8 is being prepared for an in-place Pixel 10 test. Its build, signature, install and device results are tracked in [RC8 verification](docs/RC8_VERIFICATION.md). The previously installed candidate was RC7/code 55.

**Handoff update (2026-10-04):** Pixel 10 is connected again (`58051FDCR006GM`) and still has the older signed RC7 installed. Current source has not been installed. Source fixes cover Google Docs text extraction, a chat draft/new-chat race and a Lint constant. The full JVM/Robolectric suite passed **812/812**, standalone `lintDebug` reported **0 errors**, and `assembleDebug` passed. Device smoke and the next signed RC remain open. The Google file picker still closes on selection without using the file. See [handoff](HANDOFF.md) and [plan](plan.md) before resuming. Do not interrupt an active image generation or clear app data to update.

Source-only follow-up (2026-10-04): chat text now uses more compact heading sizes, no automatic H1 underline, theme typography for plain text, and clearer spacing between Markdown sections. Loose multiline lists retain their numbering while streaming. The [text specimen](docs/screenshots/chat-text-specimen-dark.png) was rendered at mobile width and checked against the supplied ChatGPT screenshots. A [prompt instruction map](docs/PROMPT_PIPELINE_AUDIT.md) records every model-visible instruction layer found in source without changing character data. The full JVM/Robolectric suite passed **810/810**, and a debug APK built; Pixel 10 was absent from ADB, so physical typography, selection and keyboard checks remain open. No release version or signed candidate changed.

`version.properties` is the version source of truth. The RC5 blocking header-height bug was fixed in `bebcd54`; RC6 removes duplicate top spacing, restores the unbubbled assistant document, and adds app-lock/notification privacy and Google Sheets write tooling.

RC7 extends the short model label to video, adjusts spacing above images, and adds an OpenRouter text-to-video route with persisted jobs and local MP4 playback. The Tools sheet keeps a stable height while presets expand.

The current source also contains post-candidate chat fixes (`d0c7923`): the composer stays mounted after Send, Chat Settings closes before the Model Picker opens, the final image prompt is readable and scrollable, the duplicate model menu item is gone, the character chip uses the available width, and video/adult catalog metadata and the image-saved notice are handled more consistently. These changes are **not in the previously signed RC7 APK**. The latest source passed `compileDebugKotlin` and 783 JVM/Robolectric tests; Pixel 10 was absent from ADB, so keyboard and animation behavior still need a physical check. No new release APK or source archive was made for these patches.

Current source work after that snapshot adds character appearance and active-reference transport for photo/video, a full prompt inspector for media turns, a content-sized assistant bubble, compact semantic notices, and local video playback. The signed RC7 APK and its source archives do not include this work. The exact verification result is in `docs/RC7_VERIFICATION.md`; Pixel 10 and live provider identity matching remain open.

Localization is incomplete. The General settings hint was moved to English/Ukrainian/Russian resources, but an initial scan found at least 272 direct UI text/literal patterns across the app. Full extraction, translation-key/format checks and language-by-language verification remain open in [the plan](plan.md); matching resource key counts alone do not establish coverage.

**Verification is not implied by this feature list.** See [RC7 verification](docs/RC7_VERIFICATION.md) for current source tests, physical Pixel 10 checks and open gates; [RC6 verification](docs/RC6_VERIFICATION.md) records the previous installed candidate. Historical notes that called Google PKCE/custom-scheme authorization working were not supported by an end-to-end test.

## Build

- JDK 21; Android SDK 37; min API 29, target API 37.
- Set `JAVA_HOME` and `ANDROID_HOME` for your environment.
- Debug/source tests: `./gradlew :app:testDebugUnitTest`.
- Release: load the external signing environment, then `./gradlew :app:assembleRelease`. R8 needs at least 4 GiB heap.
- Release signing requires `FLAK_KEYSTORE`, `FLAK_KEYSTORE_PASSWORD`, `FLAK_KEY_ALIAS`, `FLAK_KEY_PASSWORD`. Keep these outside the repository. A build produced without those variables uses the local debug fallback and **must not be distributed**.
- Verify the output with `apksigner verify --verbose --print-certs` and `aapt dump badging`. The current release certificate SHA-256 is `CA:14:45:24:A3:E7:FC:05:FC:5D:29:30:75:61:03:E2:0F:04:F3:9B:B4:BC:13:7C:06:DD:97:7F:D9:9C:F8:A4`.
- Install updates with `adb install -r`; do not uninstall or clear data to fix a UI problem.

## Security and data

Provider credentials and connector tokens are encrypted with the existing AndroidKeyStore-backed credentials store. App lock uses Android fingerprint/device credentials, with a 3-minute background grace interval and a locked cold process. When enabled, FLAG_SECURE protects Recents and screenshots. Every FlaK notification family uses VISIBILITY_SECRET on the system lockscreen; inline reply requests authentication. Android notification permissions and user system policies still apply.

## Google

Android AuthorizationClient (Google Play services) manages consent and token reacquisition. The former browser custom-scheme redirect is retired. Drive/Docs scopes are read access; Sheets uses `spreadsheets` scope for user-confirmed create/update/append. Tool writes show a preview and require confirmation; cell values use RAW, and only deterministic PUT updates may retry. Create and append do not retry uncertain POSTs.

Provision an Android OAuth client for `dev.flak.ai` and the release certificate SHA-1 `67:63:A1:FC:5C:02:3C:E2:07:4A:F1:B6:71:56:FB:E6:E4:96:CC:D5`; enable APIs and configure consent/test accounts in Google Cloud. Do not paste a Web client ID into Android or ship a client secret. Until live authorization and an actual Sheet write succeed, Google functionality remains externally unverified.

## Release sources

Source archives contain intended source/documentation, not `.git`, Gradle caches/builds, APKs, signing material, credentials, local configuration or device-private files. Keep the three latest verified release sets only after validating the replacement archive and APK.

See [changelog](CHANGELOG.md), [release notes](RELEASE_NOTES.md), [current audit](docs/CURRENT_AUDIT.md), [architecture](docs/ARCHITECTURE.md), [theme schema](docs/THEME_SCHEMA.md), and [plan](plan.md).
