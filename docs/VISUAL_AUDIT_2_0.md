# Visual audit: FlaK 2.0 on Pixel 10 (2026-10-06)

The audit covered screens, menus, sheets, Settings, chat formatting and animations, in the dark and light themes. All fixes were verified on the phone, first on intermediate audit builds and then on the signed **2.0.0-rc.3** APK.

This is a visual stage only. It does not close the functional audit D1 (`docs/DEVICE_AUDIT_2_0.md`).

## Build

- **Source:** commit `e203f9e` on `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)).
- **Version:** `2.0.0-rc.3`, versionCode 63.
- **APK:** `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.3/FlaK-2.0.0-rc.3-release.apk`
  - SHA-256 `6b5ba64548ba7409ea9cab7a7df91f65a849fadaa7c9c4dfd9374c0770458499`.
  - `apksigner`: Verifies, V2 scheme, GriM v2 certificate `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`.
  - `aapt`: versionCode `63`, versionName `2.0.0-rc.3`.
- **R8 mapping:** SHA-256 `de1d6341870459b0acba32a3449a97915f7ffe799ea929f89167e82d13d48a4b`, stored next to the APK with `SHA256SUMS.txt`.
- **Tests:** full JVM/Robolectric suite **945/945**. `WhatsNewDialogTest` was added after the build; it is a test file only and passes.
- **Install on Pixel 10 `58051FDCR006GM`:**
  - `adb install -r` over RC2; `firstInstallTime` 2026-10-03 is unchanged.
  - The on-device hash matches.
  - Cold start is clean. «Що нового у 2.0.0-rc.3» opens at its first item.

## Rules that now hold everywhere

These rules use existing components and tokens. No new visual language was introduced.

- **Chat document rhythm.** Every gap between blocks comes from `ChatSurfaceTokens`: `documentBlockGap` is 8 dp and `documentSectionGap` is 20 dp. Markdown parts that a model writes without blank lines are still separate blocks:
  - a heading;
  - a paragraph followed by a list;
  - a switch from a bulleted to a numbered list;
  - a quote.

  Before this fix, Markwon put a full empty line (about 28 dp) between such parts. A heading then sat farther from its own text than from the previous section.
- **Nested surface.** A fenced code block inside a bubble uses `ChatSurfaceTokens.nestedSurface()` (`surfaceContainerLowest`). Before, it shared the bubble's `surfaceContainerHigh` and was invisible.
- **Assistant bubble** uses the shared rules it had bypassed:
  - width from `assistantBubbleWidth()`: content-sized, up to 88%;
  - the theme's `messageBubble` radius;
  - padding from `ChatSurfaceTokens`;
  - colour from `LocalAssistantBubbleColors`. The built-in palettes keep `surfaceContainerHigh`. Imported themes can now set the colour and radius, which the theme schema already promised.
- **One left edge in list-style screens** (`ListTextInset`, 16 dp, the start of a `ListItem`'s text):
  - text and compact controls (labels, hints, chips, buttons, radio buttons, sliders) start on this line;
  - full-width surfaces (cards, text fields, segmented rows) stay on the list edge, and their own padding puts their text on the same line;
  - group labels are only `SectionLabel`;
  - on/off rows are only `FlakSwitchRow`;
  - Settings section rows and «Очищення» use `SettingsTileRow`, where the tile, text and chevron are vertically centred. Material `ListItem` pinned them to the top as soon as a description wrapped.
- **System bars follow FlaK's theme.** `FlakTheme` sets the colour of the status and navigation bar icons. `SystemBarStyle.auto` in `MainActivity` follows the system night mode, so light FlaK on a dark phone showed white icons on white.
- **Model names.** `CatalogEntry.displayName` (`ModelIdentity.title`) is used everywhere a model name is shown, so a vendor is never doubled («DeepSeek V4.1 Flash», not «DeepSeek: DeepSeek V4.1 Flash»).

## Problems found and fixed

| # | Where | Steps to reproduce | Root cause | Fix | Re-checked on the phone |
| --- | --- | --- | --- | --- | --- |
| 1 | Chat, Markdown | Ask for a reply with `# heading`, a paragraph and lists without blank lines | `proseBlocks` split only at blank lines, and Markwon inserted an empty line inside a block | Split at headings, list starts, list-type switches and quotes (`MessageContentTest` +2) | Dark and light |
| 2 | Chat, code block | Any fenced code in a reply | Same colour as the bubble | `nestedSurface()` | Dark (dark well) and light (white well), header with language and copy, horizontal scroll |
| 3 | Chat, assistant bubble | A short reply such as «Готово…» | Fixed `fillMaxWidth(0.9f)`, 22 dp radius and 16/12 padding instead of tokens | Shared width, shape and colour rules | Short and long replies |
| 4 | Settings (all sections), character and agent editors | Compare the left edge of hints and labels with the rows | Hints, chips, buttons and labels sat on the list edge, rows 16 dp in | `ListTextInset`, `SectionLabel`, `FlakSwitchRow` | All Settings sections, character tabs Профіль/Фото/Стан/Голос, agent editor |
| 5 | Settings home, «Очищення» | A row whose description wraps («Провайдери», «Моделі», «Чат») | `ListItem` aligns the leading and trailing parts to the top for three-line items | `SettingsTileRow`, all parts centred | Yes |
| 6 | Light theme, every screen | Set Тема → Світла on a phone in system dark mode | Bar icon colour came from the system night mode | `FlakTheme` sets the bar appearance | Yes; dark theme then restored |
| 7 | Tools sheet, attachment sheet, model notices, character video tab | Pick DeepSeek V4.1 Flash | Raw `info.name` used | `CatalogEntry.displayName` | Tools and attachment sheet |
| 8 | Settings → Провайдери | Open the provider card | Hard-coded English «Test connection» | `settings_provider_test` in uk/ru/en | Yes |
| 9 | Character → Стан | Open the «Час» card | The English model-facing `describeGap` («about 1 hours») was shown to the user | `DateUtils.getRelativeTimeSpanString` («1 годину тому») | Yes |
| 10 | Використання | 411 dp phone | Chips in a plain `Row` were squeezed, and «За проєктом» wrapped to two lines | Horizontally scrollable chip rows, one line each | Yes |

## Animations and transitions

Measured with `dumpsys gfxinfo` and frame-by-frame `screenrecord`, both in this audit and in the RC2 audit (`docs/RC2_0_1_VERIFICATION.md`).

| Scenario | Janky frames | Result |
| --- | --- | --- |
| Drawer, ⋮ menu, Tools, attach sheet | 0–1.3% | PASS |
| Tools with the keyboard open (×4) | 1.7% | PASS. The keyboard hides and the sheet rises in 0.1–0.2 s. |
| Model picker fling | 0.28% | PASS |
| Rapid repeated taps | 2.1% | PASS. One sheet or menu opens. |
| Library tabs and scroll | 1.2% | PASS |
| Long chat fling (scroll only) | 0.08% | PASS |
| Streaming answer and Markdown answer (×3 recorded) | 0.29% | PASS. No flicker or layout jump; the list stays put after completion. |
| Back between states; «Що нового» dialog (×2) | n/a | PASS. Opens at the first item. |

Two anomalies were seen once and did not reproduce in three controlled repeats or in tests:
- the code block scrolled sideways by itself;
- the list jumped to the start of the answer;
- the «Що нового» dialog opened scrolled to its end.

During the audit someone was physically using the phone; a messenger notification was opened mid-recording. These anomalies are therefore recorded as external touches, not defects. `WhatsNewDialogTest` guards the dialog case.

## Screenshots (Pixel 10)

- Chat formatting:
  - before: [dark](screenshots/visual-2.0/chat-format-before-dark.png);
  - after: [dark](screenshots/visual-2.0/chat-format-after-dark.png), [light](screenshots/visual-2.0/chat-format-after-light.png);
  - [table and code horizontal scroll](screenshots/visual-2.0/chat-table-code-scroll.png);
  - [short content-sized reply](screenshots/visual-2.0/chat-short-bubble.png).
- Settings → Чат: [before](screenshots/visual-2.0/settings-chat-before.png), [after](screenshots/visual-2.0/settings-chat-after.png).
- Settings home: [before](screenshots/visual-2.0/settings-home-before.png), [after](screenshots/visual-2.0/settings-home-after.png).
- Light-theme status bar: [before](screenshots/visual-2.0/statusbar-light-before.png), [after](screenshots/visual-2.0/statusbar-light-after.png).
- Character → Голос: [before](screenshots/visual-2.0/character-voice-before.png), [after](screenshots/visual-2.0/character-voice-after.png).

## Checked

- **Dark theme:**
  - drawer;
  - Settings home and all 15 sections;
  - chat ⋮ menu, message menu, Tools, attach sheet, chat settings sheet, model picker;
  - character list and all tabs of a test character: Профіль, Інструкції, Канон, Пам’ять, Зовнішність, Фото, Відео, Стан, Чати, Голос;
  - agents list and the editor of a test agent;
  - Projects (empty), Images, Library, Deep Research list, Використання;
  - «Що нового».
- **Light theme:** Appearance, Settings home, Settings → Чат, drawer, chat formatting, Tools, character Профіль.
- **Chat text:**
  - plain and streaming text;
  - headings, bold, italic, strikethrough, link and inline code;
  - nested bulleted and numbered lists, quote;
  - wide table (one horizontal viewport);
  - fenced code (one container, header with language and copy, horizontal scroll);
  - long messages, composer with long input, scroll behaviour during generation.
- **Test chats only.** The user's personal chat was only scrolled for frame timing; nothing was sent there.

## Not checked

- **Photo and video generation animation.** The user's Photo module is off and settings were not changed; video is paid and not authorized.
- **Rotation between loading and result.** It needs a change of the system rotation setting.
- **Text selection handles** in a long-press drag across several blocks. Copy works through the message actions; native multi-block selection was not exercised.
- **Project detail tabs, research detail, Connectors → Google screens, image studio editor.** Lists only; no data to open.
- **Dynamic colours on** with the light theme.
- **Imported themes.** None are installed; covered by `MessageBubbleThemeTest`.

## Device notes

- The app theme was switched to Світла for the light checks and restored to Темна.
- A diagnostic build named `2.0.0-rc.4` (code 63, never committed) was installed once to re-open «Що нового». The signed RC3 was then reinstalled; its hash on the device matches the release.
- Temporary screen recordings were removed from the phone. Nine older `flak-*.mp4` files from earlier sessions were left untouched.
