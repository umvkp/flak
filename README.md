# FlaK

Native Android BYOK AI client: chats, characters, agents, projects, image generation, Deep Research, Markdown, attachments and configurable providers. English is the fallback; Ukrainian and Russian are explicitly localized.

## Current candidate and handoff — 2026-10-06

**Latest source (not in any APK):** Після RC12 (лише source, у жодному APK; `version.properties` — `1.0.0-rc.12`/60): робочий план 2.0 — A1–A3 персонаж завжди в ролі, медіа-маршрутизація детермінована й блокується вимкненими модулями, короткі «так/давай» підтверджують медіа лише після власного запиту користувача (`0da99a5`, `1fc3407`); A4 нормалізація відповідей reasoning-моделей OpenRouter (`91699d0`); A5 confirmation pipeline device actions (`af4f132`); B1 «Модель чату» першим пунктом в «Інструментах» (`948d286`); C1–C2 єдина дизайн-система меню `FlakMenus.kt` (`2baf645`); retrieval для follow-up і budget-aware контекст (`2c9fe2b`). Повний прогін на цьому коді (`b49d1aa`, хмарне середовище): 941 тест, кодових дефектів немає (4 тести, нестабільні під навантаженням, окремо проходять; таймінговий бенчмарк падає лише в 4-ядерному контейнері). Відкрито: C3/D1 device-аудит на Pixel 10, D2 FlaK `2.0.0-rc.1` (підпис GriM v2), D3 оновити [PR #1](https://github.com/umvkp/flak/pull/1), E1 фінальна звірка — `plan.md`, `HANDOFF.md`.

**RC12 (signed, device-checked):** RC12 (`1.0.0-rc.12`/code 60, 2026-10-05): глобальний аудит контексту (`a26509d`). Типовою стала compaction (`SUMMARY_PLUS_RECENT`) без розриву між summary й сирою історією та з оновленням раз на 20 ходів; summary видаленої історії відкидається; зупинені відповіді й службові блоки не підсумовуються; відео стали runtime-фактами в історії; спогади датовані й упорядковані; відповідь після поточного запиту не ставиться перед ним. 896/896 тестів (`ContextPipelineTest` перевіряє тіло запиту mock-провайдера). Підписаний APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (з `5234984`, GriM v2, mapping поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`), встановлено `adb install -r`. Pixel 10: summary з'являється з 2-го ходу, у сталому стані 0 відкинутих повідомлень, персонаж знає про надіслане відео, новий чат не бачить історії/summary іншого. Архітектура — `docs/CONTEXT_ARCHITECTURE.md`, докази — `docs/RC12_VERIFICATION.md`.

**RC11 (signed, device-checked, 2026-10-05):** Підписаний RC11 (`1.0.0-rc.11`/code 59) зібрано з `dbdfd13` зовнішнім ключем GriM v2 (APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, cert `ca144524…f8a4`, mapping збережено поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/`) і встановлено на Pixel 10 через `adb install -r` без очищення даних. Повний прогін **882/882**. Device PASS: Stop під час фото (до відправки → Cancelled; після → RecoveryRequired без крашу), retry після Stop, «Змінити генератор» → новий генератор, без `[FlaK…]` у новій репліці, вкладка «Відео», пряме відео персонажа 5 с (Wan 2.7). Під час перевірки знайдено й виправлено три дефекти: відеомодель профілю не доходила до композера; «Повторити» на картці RecoveryRequired мовчало; персонаж із кількома референсами не міг отримати відео на жодній моделі OpenRouter (усі лише `first_frame`). Деталі — `docs/RC11_VERIFICATION.md`.

**Earlier source note (now in RC11):** гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає. Details: [current audit](docs/CURRENT_AUDIT.md), [changelog](CHANGELOG.md). The installed RC10 crashed with a native SIGSEGV in ART while resuming `ChatEngine.run` (DEX analysis of the installed APK); the installed APK's SHA-256 is `3de775542f6223c8c365305fd65cd4ea0b91a45699babc1d08f959a6260be0ba`, not the hash recorded below.

The signed `1.0.0-rc.10` / code 58 APK (SHA-256 `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`) remains the last installed build on Pixel 10. **All newer work is source-only** (HEAD `1be333d`): the ordered ten-block chat/image defect pass, character photo pipeline stabilization (descriptive photo requests no longer die with ReferentNotFound; policy holds are decisions the model sees; autonomous photos do not read conversational text as an image reference; honest `PhotoPolicyHold` error taxonomy) and character context optimization (media sections excluded from chat context, relevance-gated situational sections, stable system-prefix for provider prefix caching — a short turn measured ≈1841 → 672 tokens). The current source suite passes **857/857** JVM/Robolectric tests and `assembleDebug` succeeds. No new signed APK has been built; device and live-provider verification of this work are open. Exact scope: [current audit](docs/CURRENT_AUDIT.md), [RC10 verification](docs/RC10_VERIFICATION.md), [staged defect handoff](docs/CHAT_IMAGE_DEFECTS_HANDOFF.md).

**Source/APK boundary:** the installed RC10 APK predates every change above. Build and verify a new signed candidate before distributing it. Broad localization, external-provider behavior and whole-app privacy review remain open.

The [canonical roadmap](DEVELOPMENT_PLAN.md) governs project priorities. [Release checklist](plan.md) and [handoff](HANDOFF.md) record verified state and next actions. Historic RC9/RC8 results remain in their verification notes. Broad localization, external-provider behavior and whole-app privacy review remain open.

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
