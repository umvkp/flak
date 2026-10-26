> The repository README before 2026-10-26: a log of each release's state, kept as it was. Links are rewritten for this folder. The current README is [../../README.md](../../README.md).

# FlaK

Native Android BYOK AI client: chats, characters, agents, projects, image generation, Deep Research, Markdown, attachments and configurable providers. English is the fallback; Ukrainian and Russian are explicitly localized.

## Current state — 2026-10-24

**FlaK 8.0.14** (code 230) on `main` (pushed to `origin/main` on 2026-10-25), built from `48ab0fd9`: APK SHA-256 `e9d62f184e1eb7fadf5c8a0a7f69a799b4c2c9d0207d62adb2333e68cf6c5e4e` (GriM v2), GitHub Release [`v8.0.14`](https://github.com/umvkp/flak/releases/tag/v8.0.14) and `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-8.0.14/`; installed on Pixel 10 (data kept). 8.0.14: nobody unasked in her photo (a dog came from «holding Max»), no smartphone frame (IMG-71/72); 8.0.13: OpenAI generators get references as JPEG (IMG-70); 8.0.12: the photo-description model from a failed photo's card; 8.0.11: the character photo pipeline refactor — one scene brief, a photo-description model, honest status, the alternative by dressed or not, a prompt per generator (IMG-67…69); 8.0.10: her photo prompt half the length (IMG-66). 8.0: the new «FK» identity (logo, icon, splash), the user's video in the chat (frames for a model that sees only images), voice messages recorded in the composer (the recording to a model that hears audio, its recognised words to any other; one bubble as in Telegram), compact menus everywhere, a character list that continues her chat, standing requests (swearing) in every turn, her repeated phrases named whole while the language's words never are, «Альтернатива» without contradicting lines, a photo brief in the camera's words, clear cleanup warnings, «так» to her photo offer (`docs/AUDIT_2026-10-23.md`). Full suite 2217, lint 0. Roadmap: `DEVELOPMENT_PLAN.md`; handoff: `HANDOFF.md`; changes: `CHANGELOG.md`; behaviour contracts: `docs/BEHAVIOR_CONTRACTS.md`; the frozen photo pipeline: `docs/PHOTO_FREEZE.md`.

Earlier: **FlaK 7.0.8** (code 212) on `main` (pushed to `origin/main` on 2026-10-22), built from `3d878ed`: APK SHA-256 `7be94a436be48377498a19912ae96b35a648297875882d5cf2c8f554ee87734a` (GriM v2), in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-7.0.8/`; installed on Pixel 10 (2026-10-21 23:45, data kept). 7.0: the main chat's fast text without shimmer and «Міркую…» without «Пише…», agents working in parallel with an optional answer check and a money budget, agent files of any size read in parts, public Telegram channels with monitoring, Deep Research checked against 30 sources, a selfie's «Альтернатива» without a third hand, the conversation summary as an account, memory without her words or a scene's moments, a person character who stays one, a room's Retry and members (`docs/AUDIT_2026-10-21.md`). Roadmap: `DEVELOPMENT_PLAN.md`; handoff: `HANDOFF.md`; changes: `CHANGELOG.md`; behaviour contracts: `docs/BEHAVIOR_CONTRACTS.md`; the frozen photo pipeline: `docs/PHOTO_FREEZE.md`.

## Earlier — 2026-10-14

**FlaK 4.2.0-rc.25** (code 122) on `claude/laughing-mendel-j7bwnn`: APK from `8d73411` (SHA-256 `6b5303f93f4724c54a0806a6a940eee3de8e79e0c8355a81fc12d5c470576316`, GriM v2), installed on Pixel 10. The latest published GitHub Release is the pre-release [`v4.2.0-rc.8`](https://github.com/umvkp/flak/releases/tag/v4.2.0-rc.8); the last stable one is `v4.0.0`. Local suite 1757, lint 0. GitHub Actions has not run since 2026-10-13 (account billing). Changes: `CHANGELOG.md`; open work: `DEVELOPMENT_PLAN.md` → «Open work»; queue: `HANDOFF.md`.

## Earlier — 2026-10-11

**FlaK 4.0.0** (code 91) on `claude/laughing-mendel-j7bwnn`: APK from `ffe823a` (SHA-256 `82c0c25e85f0ff4aa08db65202546d5bc7ce86cac5bc0a8347cd9fa357d7c427`, GriM v2), published as GitHub Release [`v4.0.0`](https://github.com/umvkp/flak/releases/tag/v4.0.0) and installed on Pixel 10 (clean install). Character integrity, model choice in new character chats, GLM/DeepSeek fixes and a neutral realistic template: `CHANGELOG.md`, `docs/CHARACTER_INTEGRITY_AUDIT.md`, `docs/CHARACTER_PROVIDER_LIMITS_AUDIT.md`. Local suite 1518/1519 (`SendScrollUiTest` flaky under load), lint 0; CI red on 1–3 UI tests. Queue: `HANDOFF.md`.

## (History) State — 2026-10-10

`3.0.0-rc.18`/90 on `claude/laughing-mendel-j7bwnn`: APK from `1ccd6b3` (SHA-256 `536aae3704342af49291a301300ed55b0b7bd26279e461ac51f03148f0ad0b9e`, GriM v2), installed on Pixel 10. The last published GitHub Release is `v3.0.0-rc.7` (pre-release). Local suite 1490/1490, lint 0; CI red on 1–3 UI tests (see `HANDOFF.md`). See `HANDOFF.md` and `docs/FLAK3_PLAN.md`.

## (History) Candidate and handoff — 2026-10-08

**Current source:** `074e180` on `claude/laughing-mendel-j7bwnn`, `version.properties` 2.0.0-rc.12 / code 72, 1099/1099 tests, `assembleDebug` PASS. Signed RC11 (71) and RC12 (72) APKs exist but are not device-verified, and the RC12 APK predates the final source; the next distributable build is RC13 from a commit. Device audit deferred (Pixel 10 not connected). Details: `HANDOFF.md`, `CHANGELOG.md`.

**Last device-verified candidate (signed, installed on Pixel 10):** FlaK **2.0.0-rc.10** (`version.properties` `2.0.0-rc.10` / code 70, 2026-10-07). APK SHA-256 `01e559439b826bfad81922126581eedcd316d47f5ff7131448a7f814d343e92f` (source `d528a2c`), GriM v2, in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.10/`. Full JVM/Robolectric suite 1049/1049. Character Pipeline audit and device evidence: `docs/CHARACTER_PIPELINE_AUDIT.md`. After RC10, source only (1050/1050), not yet in any APK: a cleared position is not re-derived from replies written before the clear.
- RC1 (code 61) contains the 2.0 work plan A1–C2.
- RC2 (code 62) fixes the alarm verification found by the C3 device-action check (`docs/RC2_0_1_VERIFICATION.md`).
- RC3 (code 63) is the visual consistency pass (`docs/VISUAL_AUDIT_2_0.md`).
- RC4–RC6 (codes 64–66): character Web, Assistant mode, privacy boundary and Web learning, with two fixes from the Pixel 10 check (`docs/RC4_VERIFICATION.md`).
- RC7 (code 67): Assistant mode and Web learning only add capabilities and knowledge; the character's voice is unchanged (`docs/RC7_VOICE_VERIFICATION.md`).
- RC8 (code 68): natural reply length; reworded stances travel once and open topics need a real match (`docs/RC8_LENGTH_VERIFICATION.md`).
- RC9 (code 69, intermediate audit build): Character Pipeline audit. Web lookup is decided by meaning, a restated position no longer renews itself, the character stays in role after a model refusal, and Adult Words is added.
- RC10 (code 70, last device-verified candidate):
  - A model's reluctance in the character's voice no longer becomes the character's position.
  - Профіль → Стан → «Позиції» shows the positions and can clear them.
  - Налаштування → Очищення → «Очистити Web Learning».
  - A single `MainActivity` instance, so Back no longer walks through copies of the same chat.
- Open: D1 functional device audit (`docs/DEVICE_AUDIT_2_0.md`), D3 PR #1 title/description, E1 final reconciliation. See `plan.md` and `HANDOFF.md`.

**2.0 work plan (now in RC1–RC3):** A1–A3 персонаж завжди в ролі, медіа-маршрутизація детермінована й блокується вимкненими модулями, короткі «так/давай» підтверджують медіа лише після власного запиту користувача (`0da99a5`, `1fc3407`); A4 нормалізація відповідей reasoning-моделей OpenRouter (`91699d0`); A5 confirmation pipeline device actions (`af4f132`); B1 «Модель чату» першим пунктом в «Інструментах» (`948d286`); C1–C2 єдина дизайн-система меню `FlakMenus.kt` (`2baf645`); retrieval для follow-up і budget-aware контекст (`2c9fe2b`). Повний хмарний прогін на цьому коді (`b49d1aa`): 941 тест, 936 PASS у загальному прогоні; чотири тести пройшли окремо, таймінговий бенчмарк падає в 4-ядерному контейнері. Пізніше на Mac: 941/941 (RC1), 943/943 (RC2), 945/945 (RC3).

**RC12 (signed, device-checked):** RC12 (`1.0.0-rc.12`/code 60, 2026-10-05): глобальний аудит контексту (`a26509d`). Типовою стала compaction (`SUMMARY_PLUS_RECENT`) без розриву між summary й сирою історією та з оновленням раз на 20 ходів; summary видаленої історії відкидається; зупинені відповіді й службові блоки не підсумовуються; відео стали runtime-фактами в історії; спогади датовані й упорядковані; відповідь після поточного запиту не ставиться перед ним. 896/896 тестів (`ContextPipelineTest` перевіряє тіло запиту mock-провайдера). Підписаний APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (з `5234984`, GriM v2, mapping поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`), встановлено `adb install -r`. Pixel 10: summary з'являється з 2-го ходу, у сталому стані 0 відкинутих повідомлень, персонаж знає про надіслане відео, новий чат не бачить історії/summary іншого. Архітектура — `docs/CONTEXT_ARCHITECTURE.md`, докази — `docs/RC12_VERIFICATION.md`.

**RC11 (signed, device-checked, 2026-10-05):** Підписаний RC11 (`1.0.0-rc.11`/code 59) зібрано з `dbdfd13` зовнішнім ключем GriM v2 (APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, cert `ca144524…f8a4`, mapping збережено поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/`) і встановлено на Pixel 10 через `adb install -r` без очищення даних. Повний прогін **882/882**. Device PASS: Stop під час фото (до відправки → Cancelled; після → RecoveryRequired без крашу), retry після Stop, «Змінити генератор» → новий генератор, без `[FlaK…]` у новій репліці, вкладка «Відео», пряме відео персонажа 5 с (Wan 2.7). Під час перевірки знайдено й виправлено три дефекти: відеомодель профілю не доходила до композера; «Повторити» на картці RecoveryRequired мовчало; персонаж із кількома референсами не міг отримати відео на жодній моделі OpenRouter (усі лише `first_frame`). Деталі — `docs/RC11_VERIFICATION.md`.

**Earlier source note (now in RC11):** гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає. Details: [current audit](../../docs/CURRENT_AUDIT.md), [changelog](../../CHANGELOG.md). The installed RC10 crashed with a native SIGSEGV in ART while resuming `ChatEngine.run` (DEX analysis of the installed APK); the installed APK's SHA-256 is `3de775542f6223c8c365305fd65cd4ea0b91a45699babc1d08f959a6260be0ba`, not the hash recorded below.

Historical RC10 source notes are retained in [current audit](../../docs/CURRENT_AUDIT.md). The latest signed APK is 2.0.0-rc.10.

The [canonical roadmap](../../DEVELOPMENT_PLAN.md) governs project priorities. [Release checklist](../../plan.md) and [handoff](../../HANDOFF.md) record verified state and next actions. Historic RC9/RC8 results remain in their verification notes. Broad localization, external-provider behavior and whole-app privacy review remain open.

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

See [changelog](../../CHANGELOG.md), [release notes](../../RELEASE_NOTES.md), [current audit](../../docs/CURRENT_AUDIT.md), [architecture](../../docs/ARCHITECTURE.md), [theme schema](../../docs/THEME_SCHEMA.md), and [plan](../../plan.md).
