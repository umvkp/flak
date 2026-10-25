> Поточний стан (2026-10-25): FlaK `8.0.14`/230 з `48ab0fd9` — на Pixel 10, в `origin/main` і GitHub Release `v8.0.14`; повний набір 2217, lint 0 — `HANDOFF.md`, `DEVELOPMENT_PLAN.md`, `docs/AUDIT_2026-10-23.md`. Нижче — історичні знімки.

> Стан 2026-10-22: FlaK `7.0.9`/213 зібрано (`762bded`, не встановлено); на Pixel 10 і в `origin/main` — `7.0.8`/212 — `HANDOFF.md`, `docs/AUDIT_2026-10-21.md` (§ 9–12). Нижче — історичні знімки.

> Поточний стан (2026-10-11): FlaK `4.0.0`/91 з `ffe823a`, GitHub Release `v4.0.0`, встановлено на Pixel 10 — `HANDOFF.md`.

> Стан 2026-10-09: `3.0.0-rc.7`/79 на `claude/laughing-mendel-j7bwnn`: APK з `2f5278b` (SHA-256 `a3127b0885e91ddfb363333118a2936ead0f0573fee8fc5bc8cdf5adee54859c`, GriM v2), встановлено на Pixel 10, GitHub Release `v3.0.0-rc.7` (pre-release); CI №58 (`b674c35`): 1381/1381, lint 0.

> Історичний знімок стану версії 0.3.0. Актуальний стан — source `2.0.0-rc.12` (`074e180`; останній перевірений на пристрої — `2.0.0-rc.10`), розбіжність із раніше зібраним APK та відкриті перевірки описано в `README.md`, `plan.md`, `docs/VISUAL_AUDIT_2_0.md` і `docs/RC2_0_1_VERIFICATION.md`. Нижчі твердження про непідписаний debug APK та відсутність Pixel-перевірок стосуються лише версії 0.3.0.

# Стан FlaK 0.3.0

Дата підготовки: 23 вересня 2026. Застосунок названо FlaK; package dev.flak.ai; використано надану іконку без генеративного редагування.

## Реалізовано в коді

- Compose/Material 3, світла/темна/системна тема, dynamic colors, edge-to-edge, Android back integration, drawer, model sheets, composer з IME padding.
- BYOK, encrypted keys/custom headers, connection test, custom HTTPS endpoints, org/project headers; dynamic model catalog/cache, favorites, recents, independent text/image/research selections, manual capabilities.
- Streaming OpenAI-compatible/Anthropic, SSE, multimodal messages, usage metadata, errors/refusals, redacted diagnostics. Історія Room; drafts із вкладеннями; stop, retry/regenerate, branch/edit branch, duplicate, delete, rename, pin, exports.
- Markdown, code highlighting/copy, tables, links, LaTeX через Markwon; порційне збереження stream. Context FULL/LAST_N/TOKEN_WINDOW/SUMMARY_PLUS_RECENT, summary генерується обраною моделлю з додатковим API-запитом і зберігається локально.
- Окрема image generation, raw параметри, OpenRouter reference input, base64/HTTPS result, дискові файли, gallery, fullscreen paging/pinch zoom, save/share, edit prompt, reuse reference/send to vision chat.
- Проєкти з інструкціями, файлами, FTS retrieval і типовими моделями; агенти з tool loop, max steps, fallback і parameters.
- Research: план, редагування, багато пошуків, читання HTTPS сторінок, дедуплікація, порівняння джерел, додаткові пошуки, проміжні висновки, синтез, citations, збереження progress, cancel/resume через WorkManager.
- Global search у повідомленнях, файлах, проєктах, агентах, звітах; export Markdown/JSON/ZIP; Usage за періодом із сирими token/cost даними провайдера.
- Room schema migrations, unit/instrumentation/UI tests, installable debug APK.

Ці пункти описують наявні шляхи виконання. Вони не означають, що кожен шлях перевірено на всіх API-провайдерах.

## Межі першої версії

- Немає live end-to-end запитів із користувацькими платними ключами: ключі не були надані. Автоматизовані API-тести використовують контрольовані відповіді мережевого шару в test source; production-код не генерує fake responses.
- Немає випробування на фізичному Pixel 10, 120 Hz benchmarks, тривалого battery/thermal test, перевірки всіх OEM/Android 10–16, сертифікованого TalkBack audit та повної матриці rotation/process-death/cancel для кожного екрана.
- Native Gemini image generation/editing, multipart OpenAI edits, provider-native web search, embeddings, довільний HTTP connector/structured-output/file-reader/image-generation як agent tools, голосовий ввід не реалізовані.
- Розширені параметри переважно вводяться JSON; schema не перетворюється на повний набір типізованих UI-контролів. Метадані capabilities залежать від API; неповні каталоги потребують ручної конфігурації. Немає фонового розкладу оновлення каталогів.
- Проєкти мають вкладки огляду, чатів, файлів і агентів, повне дублювання пов’язаних чатів/агентів/документів та ZIP-експорт із вкладеннями. Avatar/color, окрема research model/memory і прив’язка research sessions до проєкту ще не реалізовані. Вихідні office-файли не архівуються — експортується їхній проіндексований текст. Імпорт project ZIP ще не реалізовано.
- Research не обходить граф усіх посилань сторінки рекурсивно. Token budget — оцінка за символами, не точний токенізатор/фінансовий ліміт. Не можна гарантувати семантичну правильність цитат моделі. Фонова робота підпорядковується обмеженням WorkManager/Android.
- Usage не має повної агрегації за проєктом; time-to-first-token видно для кожної відповіді в «Деталі» → «Етапи запиту», але не агрегується. Немає вигаданих цін за відсутності даних провайдера.
- History поки не має Paging; великі історії/backup/summary потребують додаткової оптимізації пам'яті. Ліміт вкладення 20 MB, HTTPS downloaded image 32 MB, web page 2 MB. Це технічні межі, не контентні фільтри.
- PDF OCR немає; XLSX extraction не відновлює всі числа/формули/структуру workbook. Backup export і додавальний import реалізовані; імпорт не застосовує збережені settings та image draft і не переносить API-ключі. Підтримується лише schema 4. Не всі UI рядки винесено в ресурси локалізації.
- Image prompt, parameters і references тепер зберігаються атомарно в DataStore; Chat drafts із вкладеннями — в Room. Збереження image draft перевірено повторним створенням сховища та паралельними оновленнями полів. Повний UI process-kill сценарій потребує додаткового тесту.
- Полірування motion не охоплює всі requested shared-element transitions. Цільові 60/120 FPS не заявляються як виміряний результат.
- APK debug; release signing, distribution, dependency/security review і production rollout не виконувалися.

## Практична перевірка на Pixel

Після встановлення додайте власний API key. Перевірте завантаження каталогу, text/vision stream, stop/retry і мережевий обрив, image generation з підтримуваною моделлю, source-backed research із search key. Потім перевірте великі чати, keyboard/back, великі шрифти, TalkBack, rotation/process recreation та scrolling на 120 Hz. Лише після цих перевірок і усунення виявлених дефектів варто розглядати production-реліз.
