# FlaK 2.0.0-rc.4 → rc.6: Pixel 10 check of Assistant mode, Web and Web learning (2026-10-06)

This pass checks the work in `1a7d349`…`9b6b77d` on a real device with real OpenRouter calls:
- character Web;
- Assistant mode;
- privacy boundary;
- Web learning;
- behaviour tests.

RC4 was built from `9b6b77d`. The device test found two defects, and each fix got its own RC (rc.5, rc.6). The final build is **2.0.0-rc.6**.

## Builds

All three APKs were signed with the GriM v2 key (certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`) and verified with `apksigner` and `aapt`. Each was installed on Pixel 10 `58051FDCR006GM` with `adb install -r`. Data was kept (`firstInstallTime` 2026-10-03 unchanged), and the on-device hash matched. Room migrations 22→24 ran on the real database without loss.

| Version | Code | Source | APK SHA-256 | Tests |
| --- | --- | --- | --- | --- |
| 2.0.0-rc.4 | 64 | `9b6b77d` + version | `fc8d963d4ac54d9c5d6ab3f60f791703988573cc9b0a2c1f08f78c8e2420ba51` | 983/983 |
| 2.0.0-rc.5 | 65 | + OpenRouter web fix | `a5b16fb59c03f97c231ea769cc9875198cecd234629d7f881ad3f7d03309127d` | focused suites |
| 2.0.0-rc.6 | 66 | + Web learning fix | `6e09f4423ba9e222204bf05d7274e689e45f1f6561d77d80e663d87d8c2f56b7` | 989/989 |

The APKs, mappings and `SHA256SUMS.txt` are in `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.{4,5,6}/`.

## Setup

- **Character:** Юлія, relationship tracking on.
  - Web was already allowed in her profile.
  - Assistant mode and Web learning were off. They were switched on for the test, then restored to off afterwards.
- **Chats:**
  - A new Юлія chat was created for the test; the user's own Юлія chat was only opened to read its model and nothing was sent there.
  - Web search is off globally, so it was switched on only in the test chat.
- **Models:**
  - ERNIE 4.5 VL 424B: the model of the user's Юлія chat. It has no tool calling.
  - DeepSeek V4.1 Flash: has tool calling.

## Scenarios

| # | Scenario | Build | Model | Result |
| --- | --- | --- | --- | --- |
| 1 | Small talk: «Привіт, Юлю 🙂 Як минув твій день?» | rc.4 | ERNIE | **FAIL → defect 1.** Masculine voice («допомагав багатьом людям»), a neutral assistant, and a list of greeting phrases from znanijam.net and livelearn.com.ua with «Джерела». |
| 1a | Same chat with Web off: «А чим ти сьогодні займалась?» | rc.4 | ERNIE | In character («Мась…»), so the persona break came from search. |
| 1b | Small talk after the fix: «Я сьогодні дуже втомився… Сумував за тобою» | rc.5 | ERNIE | PASS. Fully in character with no sources in the text. The plugin still searched, as expected for a model without tools. |
| 2 | Complex task: Kyiv→Lviv, train vs FlixBus, Saturday weather, recommendation | rc.5 | ERNIE | Answer in character with a concrete recommendation. Only one search (plugin), and some figures are doubtful. This is a limit of the model, not of FlaK: a model without tool calling cannot run several searches. |
| 2a | Complex task: Uzhhorod vs Chernivtsi, Saturday forecast in both cities, train times from Kyiv, recommendation | rc.5 | DeepSeek | **PASS.** The model ran several searches itself. Sources: exa.ai (Uzhhorod weather 10.10), foreca.com.ua (Chernivtsi), uz.gov.ua timetable ×2, anytrain.com.ua, zb.zt.ua. The date is correct (Saturday 10 October), and the answer compares forecasts and gives a reasoned recommendation in Юлія's voice («Мась, поки ти думав — я вже все перевірила…»). No service phrases. |
| 3 | Personal talk right after the task: «Дякую, сонечко ❤️ А ти як там без мене? Що тобі сьогодні снилося?» | rc.5 | DeepSeek | **PASS.** No search («Джерела» absent: the model chose not to search), fully in character, and she remembers his «день на ногах» from earlier. |
| 4 | Web learning after scenarios 1–3 | rc.5 | — | **FAIL → defect 2.** 9 facts were stored. 3 are correct (weather in both cities, train 749). The other 6 are junk: greeting phrases and sample dialogues (znanijam.net, uroker.com, livelearn.com.ua), plus «Юлія deeply misses Макс» and «Юлія cherishes moments of intimacy…» (ukrchannel.com, intaplus.com.ua). |
| 4a | Small talk on ERNIE (plugin search) | rc.6 | ERNIE | PASS. In character; the count stays at 9, so a forced search no longer teaches anything. |
| 4b | Task: Residence tour on Saturday, ticket price, a café nearby | rc.6 | DeepSeek | PASS. Answer in character from chnu.edu.ua. Learning added 2 facts in Ukrainian («Графік екскурсій», «Вартість квитків», chnu.edu.ua, 90–95%), and none about the character. |
| 5 | Knowledge reuse: a **new** Юлія chat, Web off: «скільки коштує екскурсія в Резиденцію, якщо я сам, і до котрої останній старт?» | rc.6 | ERNIE | **PASS.** «150 грн за особу… Остання екскурсія стартує о 16:00», with no search (no «Джерела»), on another model, in character («Макс…», «Я так рада за тебе! 🥰»). |

## Defects found and fixed

### 1. On OpenRouter, a character with Web on lost its role in small talk (fixed in rc.5)

- **Root cause:** FlaK sent OpenRouter's `plugins:[{id:"web"}]` with every request. The plugin searches on *every* message and adds its own note telling the model to incorporate and cite the results. `AssistantModeBehaviourTest` used a scripted model and the local `web_search` tool, so it could not see this.
- **Fix** (`ChatProtocol.kt`, `ChatEngine.kt`):
  - In a Character chat, a model with tool calling gets the server tool `{"type":"openrouter:web_search"}` (`GenerationOptions.webAsTool`). The model decides whether and how often to search; this is what made scenario 2a possible.
  - A model without tool calling keeps the plugin, but with FlaK's `search_prompt` (`CHARACTER_WEB_PROMPT`). The results are optional reference and must not change the character's voice or role.
  - FlaK never tries to execute a call to an `openrouter:*` server tool itself.
  - Plain chats are unchanged.
- **Tests:**
  - `ChatProtocolTest` +3: server tool instead of the plugin, `search_prompt`, no local execution of a server tool.
  - `CharacterWebTest`: the OpenRouter character test now expects the server tool; +2 tests for a model without tools and for a plain chat.

### 2. Web learning stored junk and «facts» about the character (fixed in rc.6)

- **Root causes:**
  - Learning took every citation in the turn. With the plugin, those are results the model never asked for and the answer did not use.
  - Validation did not reject facts about the character itself.
- **Fix** (`WebLearning.kt`, `ChatEngine.kt`):
  - A turn with a forced plugin search is marked `webForced`. For such a turn, `WebLearningRules.usedCitations` keeps only sources whose address or site the answer names.
  - A fact that names the character is rejected in code.
  - The distillation prompt keeps only facts about the world that answer the request, in the request's language. It drops phrases, dialogues, and data about the character, the user or their relationship.
- **Tests:** `WebLearningTest` +1 test and +1 check, both built from the device cases.

## Not checked on the device

- **Privacy boundary** (`ToolPrivacyBoundary`). None of the scenarios sent data out of FlaK, so the boundary had nothing to decide. It is covered by `PrivacyBoundaryTest` and `CharacterWebTest` only.
- **Local `web_search` / `url_reader`** (a provider other than OpenRouter). The user's only provider is OpenRouter.
- **Several searches with a model without tool calling.** This is not possible by design; such a model gets one plugin search per message.

## Left on the device (cleaned up later, see `HANDOFF.md`)

- **Юлія's «Набуті знання» list (11 facts).** It still holds the 6 junk entries stored by rc.4 and rc.5 before the fix. Delete them in the profile only with the user's consent.
- **Two new test chats with Юлія:**
  - the test chat for scenarios 1–4;
  - the reuse chat for scenario 5.

  These conversations also fed Юлія's continuity: memories and relationship state.
