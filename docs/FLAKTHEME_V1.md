# FlaK Theme package v1

A `.flaktheme` is a local ZIP document containing **data only**. It is separate from Character import and uses a different parser and storage. Themes cannot add screens, navigation, callbacks, provider settings, executable code, arbitrary SVG, fonts, images, URLs, or permissions. FlaK owns all functional UI.

## Package layout

`manifest.json` is required. Optional files are `colors.json`, `typography.json`, `shapes.json`, `metrics.json`, `motion.json`, `icons/slots.json`, and `preview/swatch.json`. Directories `icons/` and `preview/` are allowed; other files are rejected. The optional `preview/swatch.json` contains only color values. All JSON is UTF-8.

Minimal example (put `manifest.json` in a ZIP and name it `sample.flaktheme`):

```json
{
  "format": "FlaK Theme",
  "schemaVersion": 1,
  "id": "example.quiet-dark",
  "name": "Quiet Dark",
  "author": "Example",
  "version": "1.0",
  "description": "A restrained dark theme",
  "themeMode": "dark",
  "capabilities": []
}
```

`id` is a stable lowercase dotted identifier: 2–4 segments, each beginning with a letter and then letters, digits, or hyphens (maximum 40 characters per segment). `themeMode` is `dark`, `light`, or `adaptive`. `capabilities` lists each supplied token file, using `colors`, `typography`, `shapes`, `metrics`, `motion`, or `icons`. Every declared file must exist, and supplied token files must be declared. `preview/swatch.json` needs no capability. Unknown manifest fields are ignored; unsupported schema versions are rejected.

## Supported tokens

| File | Tokens | Values |
| --- | --- | --- |
| `colors.json` | `background`, `onBackground`, `surface`, `onSurface`, `surfaceLowest`, `surfaceVariant`, `surfaceContainer`, `surfaceElevated`, `surfaceLow`, `surfaceHighest`, `primary`, `onPrimary`, `primaryContainer`, `onPrimaryContainer`, `secondary`, `onSecondary`, `secondaryContainer`, `onSecondaryContainer`, `tertiary`, `onTertiary`, `tertiaryContainer`, `onTertiaryContainer`, `border`, `borderSubtle`, `userMessage`, `assistantMessage`, `textPrimary`, `textSecondary`, `textMuted`, `destructive`, `onError`, `errorContainer`, `onErrorContainer`, `success`, `warning`, `selected`, `disabled`, `mediaBackground`, `mediaChrome`, `mediaText`, `generationBackground`, `generationAccent`, `noticeBackground`, `noticeText` | `#RRGGBB`; text must maintain safe contrast against affected surfaces |
| `typography.json` | `body`, `bodySmall`, `label`, `title`, `headline`, `code` | object with `sizeSp` (10–24, headline to 32), `lineHeightSp` (size to 1.8×size), `weight` (400/500/600/700) |
| `shapes.json` | `card`, `button`, `input`, `sheet`, `messageBubble`, `chip`, `row`, `media`, `notice`, `compact`, `thumbnail`, `panel`, `micro` | radius in dp, 0–32 |
| `metrics.json` | `cardPaddingDp`, `sectionSpacingDp`, `messagePaddingDp`, `rowHeightDp`, `iconSizeDp`, `elevationDp` | bounded dp values: 8–20, 4–16, 6–18, 40–72, 16–32, 0–8 respectively |
| `motion.json` | `preset` | `standard`, `calm`, or `none`; device reduced-motion always wins |
| `icons/slots.json` | `send`, `stop`, `attach`, `menu`, `back`, `settings`, `copy`, `retry`, `readAloud`, `delete`, `character`, `image`, `model`, `search`, `close`, `more` | one of `arrowUp`, `send`, `stop`, `stopCircle`, `add`, `attachFile`, `menu`, `arrowBack`, `settings`, `contentCopy`, `refresh`, `volumeUp`, `delete`, `face`, `image`, `smartToy`, `search`, `close`, `moreVert`, `autoAwesome` |
| `preview/swatch.json` | `background`, `surface`, `primary`, `userMessage` | `#RRGGBB` |

The renderer applies Material color and typography roles throughout the app, with separate semantic roles for chat bubbles, the media viewer, image generation, and transient notices. A few bounded shape and metric roles style those components; further fixed measurements remain app-owned for legibility and touch safety. Missing optional tokens use FlaK defaults. Icon names select from curated vectors shipped with FlaK. Each slot has a narrower semantic allowlist in `ThemePackage.glyphsForSlot`: for example, STOP accepts only `stop` or `stopCircle`, not `send`. Icon slots do not control whether an action exists or which callback it calls. FlaK keeps touch target sizes and layout ownership.

Example `colors.json` for a dark theme:

```json
{"background":"#101716","surface":"#101716","primary":"#82D5C8","textPrimary":"#F1F5F3"}
```

## Make your own theme

Create a new directory with these three UTF-8 files. The ID must be unique among themes you have already imported.

`manifest.json`:

```json
{"format":"FlaK Theme","schemaVersion":1,"id":"example.quiet-mint","name":"Quiet Mint","author":"Your name","version":"1.0","description":"Soft dark mint colors","themeMode":"dark","capabilities":["colors","motion"]}
```

`colors.json`:

```json
{"background":"#101716","surface":"#101716","primary":"#82D5C8","textPrimary":"#F1F5F3"}
```

`motion.json`:

```json
{"preset":"calm"}
```

Run `zip -j Quiet-Mint.flaktheme manifest.json colors.json motion.json` from that directory, then import the file through Settings → Appearance → Themes. Keep every JSON file at the ZIP root, except `icons/slots.json` and `preview/swatch.json`. For more controls, add a token file from the table above and list its capability in `manifest.json`. The app validates the entire package before installing it; invalid packages do not replace the active theme.

## Import and recovery

Settings → Appearance → Themes opens Android's document picker. FlaK copies the selected document into temporary storage, checks it, and atomically writes one normalized internal record per theme ID. The original document may then be moved or deleted. Imported themes stay in the Appearance list until removed, including after process restart and ordinary app upgrades. Import does not select the theme automatically.

Importing an existing ID with changed version or content offers replacement. The replacement is fully validated before its atomic write; a failed update preserves the prior record. The same version and content is a no-op. Deleting the selected imported theme first selects built-in Default. Default and FlaK Mint cannot be deleted. If a selected imported theme is missing or corrupt at startup, FlaK uses Default and repairs the stored selection. Existing RC9 `palette=Default` and `palette=Mint` values remain valid without migration or resetting other preferences.

Safety limits: ZIP ≤512 KiB, each JSON entry ≤64 KiB, total expanded content ≤256 KiB, ≤12 files, ≤32 installed themes. Path traversal, absolute paths, duplicate files, unsupported assets, bad UTF-8/JSON, invalid values, and unsafe contrast reject the whole import. No ZIP entry is extracted to an arbitrary filesystem path. Runtime rendering reads only normalized records, never original ZIP files or document URIs.
