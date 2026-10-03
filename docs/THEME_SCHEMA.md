# FlaK Theme Schema (v1)

This document describes how to create custom themes for FlaK. Themes are packaged as `.flaktheme` files (ZIP archives containing JSON manifests).

## Quick Start

1. Create a folder with your theme files
2. Add `manifest.json` (required) and optional capability files
3. ZIP the folder and rename to `.flaktheme`
4. Import via Settings → Appearance → Import theme

## Package Structure

```
my-theme.flaktheme (ZIP)
├── manifest.json          (required)
├── colors.json            (optional, requires "colors" capability)
├── typography.json        (optional, requires "typography" capability)
├── shapes.json            (optional, requires "shapes" capability)
├── metrics.json           (optional, requires "metrics" capability)
├── motion.json            (optional, requires "motion" capability)
├── icons/slots.json       (optional, requires "icons" capability)
└── preview/swatch.json    (optional)
```

## manifest.json

```json
{
  "format": "FlaK Theme",
  "schemaVersion": 1,
  "id": "mytheme.dark",
  "name": "My Theme",
  "author": "Your Name",
  "version": "1.0.0",
  "description": "A beautiful dark theme",
  "themeMode": "dark",
  "capabilities": ["colors", "typography", "shapes"]
}
```

### Field Constraints

| Field | Type | Required | Constraints |
|-------|------|----------|-------------|
| `format` | string | yes | Must be `"FlaK Theme"` |
| `schemaVersion` | int | yes | Must be `1` |
| `id` | string | yes | Pattern: `[a-z][a-z0-9-]{0,39}(\.[a-z][a-z0-9-]{0,39}){1,3}` (e.g., `vendor.theme-name`). Cannot be `default` or `mint`. |
| `name` | string | yes | Max 80 chars |
| `author` | string | no | Max 80 chars |
| `version` | string | yes | Max 32 chars |
| `description` | string | no | Max 300 chars |
| `themeMode` | string | yes | `"dark"`, `"light"`, or `"adaptive"` |
| `capabilities` | array | no | Subset of: `colors`, `typography`, `shapes`, `metrics`, `motion`, `icons` |

## colors.json

Defines the color palette. All colors must be 6-digit hex (`#RRGGBB`).

**Available roles:**
- Core surfaces: `background`, `surface`, `surfaceVariant`, `surfaceElevated`, `surfaceLow`, `surfaceLowest`, `surfaceHighest`, `surfaceContainer`
- Brand: `primary`, `secondary`, `tertiary`, `onPrimary`, `primaryContainer`, `onPrimaryContainer`, `onSecondary`, `secondaryContainer`, `onSecondaryContainer`, `onTertiary`, `tertiaryContainer`, `onTertiaryContainer`
- Text: `textPrimary`, `textSecondary`, `textMuted`
- Borders: `border`, `borderSubtle`
- Messages: `userMessage`, `assistantMessage`
- States: `selected`, `disabled`, `destructive`, `success`, `warning`
- Media: `mediaBackground`, `mediaChrome`, `mediaText`
- Generation: `generationBackground`, `generationAccent`
- Notice: `noticeBackground`, `noticeText`
- Error: `onError`, `errorContainer`, `onErrorContainer`
- Surfaces: `onBackground`, `onSurface`

**Contrast Requirements (WCAG):**
- `textPrimary` vs `background`/`surface`/`surfaceElevated`/`assistantMessage`: ≥ 4.5
- `textSecondary` vs `surface`/`assistantMessage`: ≥ 3.0
- `mediaText` vs `mediaChrome`: ≥ 4.5
- `noticeText` vs `noticeBackground`: ≥ 4.5

**Example:**
```json
{
  "background": "#0E1514",
  "surface": "#171D1C",
  "surfaceVariant": "#1E2524",
  "surfaceElevated": "#232B2A",
  "primary": "#4FB393",
  "onPrimary": "#FFFFFF",
  "textPrimary": "#DEE4E1",
  "textSecondary": "#BEC9C6",
  "border": "#3F4947",
  "userMessage": "#4FB393",
  "assistantMessage": "#232B2A"
}
```

## typography.json

Defines text styles. Each role is an object with `sizeSp`, `lineHeightSp`, and `weight`.

**Available roles:** `body`, `bodySmall`, `label`, `title`, `headline`, `code`

**Constraints:**
- `sizeSp`: 10-32 (headline max 32, others max 24)
- `lineHeightSp`: must be ≥ sizeSp, max 1.8× sizeSp
- `weight`: 400, 500, 600, or 700

**Example:**
```json
{
  "body": { "sizeSp": 15, "lineHeightSp": 22, "weight": 400 },
  "bodySmall": { "sizeSp": 13, "lineHeightSp": 18, "weight": 400 },
  "label": { "sizeSp": 12, "lineHeightSp": 16, "weight": 500 },
  "title": { "sizeSp": 18, "lineHeightSp": 24, "weight": 600 },
  "headline": { "sizeSp": 24, "lineHeightSp": 32, "weight": 700 },
  "code": { "sizeSp": 14, "lineHeightSp": 20, "weight": 400 }
}
```

## shapes.json

Defines corner radii (in dp). All values: 0-32.

**Available roles:** `card`, `button`, `input`, `sheet`, `messageBubble`, `chip`, `row`, `media`, `notice`, `compact`, `thumbnail`, `panel`, `micro`

**Example:**
```json
{
  "card": 16,
  "button": 12,
  "input": 10,
  "sheet": 20,
  "messageBubble": 18,
  "chip": 8,
  "row": 10,
  "media": 12,
  "notice": 12,
  "compact": 8,
  "thumbnail": 8,
  "panel": 16,
  "micro": 6
}
```

## metrics.json

Defines spacing and sizing tokens. Each has a specific range:

| Key | Range (dp) |
|-----|-----------|
| `cardPaddingDp` | 8-20 |
| `sectionSpacingDp` | 4-16 |
| `messagePaddingDp` | 6-18 |
| `rowHeightDp` | 40-72 |
| `iconSizeDp` | 16-32 |
| `elevationDp` | 0-8 |

**Example:**
```json
{
  "cardPaddingDp": 16,
  "sectionSpacingDp": 12,
  "messagePaddingDp": 12,
  "rowHeightDp": 56,
  "iconSizeDp": 24,
  "elevationDp": 2
}
```

## motion.json

Defines animation preset. Must contain exactly one field: `preset`.

**Available values:** `standard`, `calm`, `none`

**Example:**
```json
{
  "preset": "calm"
}
```

## icons/slots.json

Maps UI slots to Material icon names. This allows you to customize which icon appears for specific actions.

**Available slots and allowed glyphs:**

| Slot | Allowed Glyphs |
|------|---------------|
| `send` | `arrowUp`, `send` |
| `stop` | `stop`, `stopCircle` |
| `attach` | `add`, `attachFile` |
| `menu` | `menu` |
| `back` | `arrowBack` |
| `settings` | `settings` |
| `copy` | `contentCopy` |
| `retry` | `refresh` |
| `readAloud` | `volumeUp` |
| `delete` | `delete` |
| `character` | `face` |
| `image` | `image`, `autoAwesome` |
| `model` | `smartToy` |
| `search` | `search` |
| `close` | `close` |
| `more` | `moreVert` |

**Example:**
```json
{
  "send": "send",
  "stop": "stop",
  "delete": "delete"
}
```

## preview/swatch.json

Defines preview colors shown in the theme picker. All values must be 6-digit hex.

**Available keys:** `background`, `surface`, `primary`, `userMessage`

**Example:**
```json
{
  "background": "#0E1514",
  "surface": "#171D1C",
  "primary": "#4FB393",
  "userMessage": "#4FB393"
}
```

## Validation Rules

- Package size: max 512 KB
- Unpacked size: max 256 KB total, max 64 KB per file
- Max 12 files per package
- Max 32 themes installed
- All file paths must be safe (no `..`, no absolute paths, no backslashes)
- Only allowed files: `manifest.json` + optional capability files
- JSON must be valid UTF-8

## Build Script Example

```bash
#!/bin/bash
# build-theme.sh
THEME_NAME="my-theme"
THEME_DIR="./$THEME_NAME"

# Validate JSON
for f in $THEME_DIR/*.json; do
  python -m json.tool < "$f" > /dev/null || { echo "Invalid JSON: $f"; exit 1; }
done

# Create ZIP
cd $THEME_DIR
zip -r "../$THEME_NAME.flaktheme" ./*
cd ..
echo "Built $THEME_NAME.flaktheme"
```

## Complete Example

**Folder structure:**
```
ocean-dark/
├── manifest.json
├── colors.json
├── typography.json
├── shapes.json
├── metrics.json
└── motion.json
```

**manifest.json:**
```json
{
  "format": "FlaK Theme",
  "schemaVersion": 1,
  "id": "ocean.dark",
  "name": "Ocean Dark",
  "author": "FlaK Community",
  "version": "1.0.0",
  "description": "Deep ocean blues with teal accents",
  "themeMode": "dark",
  "capabilities": ["colors", "typography", "shapes", "metrics", "motion"]
}
```

**colors.json:**
```json
{
  "background": "#0A1929",
  "surface": "#0F2236",
  "surfaceElevated": "#142B43",
  "primary": "#4ECDC4",
  "onPrimary": "#FFFFFF",
  "textPrimary": "#E0F2F1",
  "textSecondary": "#A8C5C2",
  "border": "#1E3A52",
  "userMessage": "#4ECDC4",
  "assistantMessage": "#142B43"
}
```

**Build:**
```bash
cd ocean-dark && zip -r ../ocean-dark.flaktheme ./*
```

## Tips

1. **Start with a working theme**: Copy `Default` or `Mint` as a baseline
2. **Test contrast**: Use WebAIM Contrast Checker before submitting
3. **Minimal themes**: You only need `manifest.json` + `colors.json` to create a valid theme
4. **Adaptive themes**: Use `themeMode: "adaptive"` to support both light and dark
5. **Performance**: Smaller packages load faster

## Troubleshooting

- **"Невалідний ID теми"**: Check the `id` field matches the pattern
- **"Недостатній контраст"**: Increase contrast between text and background colors
- **"Невідома capability"**: Check the `capabilities` array in manifest matches actual files
- **"Файл теми не заявлений"**: Add the file's capability to the manifest's `capabilities` array
