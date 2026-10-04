# Поточна передача — RC10 і наступний поетапний defect pass (2026-10-04)

**Починати тут:** гілка `codex/ui-refactor-rc18`; після отримання цього коміту перевірити `git status`, HEAD, `DEVELOPMENT_PLAN.md`, `plan.md`, `docs/RC10_VERIFICATION.md` та `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`. Історію чатів, персонажів і дані Pixel 10 не очищати. Підписувач зберігається поза репозиторієм. Не запускати платний live image call для наступного defect pass.

## Перевірений стан

- RC10/code58 зібрано з зовнішнім GriM V2 ключем; APK SHA-256 `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`, cert SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`. `adb install -r` на Pixel 10 `58051FDCR006GM` успішний, старий чат/фото Юлії видно. APK лежить в `app/build/outputs/apk/release/FlaK-1.0.0-rc.10-release.apk` і є локальним build artifact, не файлом Git.
- RC10 до останньої source-only IME-зміни: повний JVM/Robolectric 825/825; release build + `lintVitalRelease` PASS. Pixel smoke: запуск, Юлія й global chat без витоку плашки, налаштування, image save notice, фінальний prompt sheet з клавіатури. 20 циклів IME→sheet на проміжному підписаному білді з тією самою UI-зміною — коректний кінцевий стан. Разовий порожній кадр після дуже швидкого Back/menu не відтворився у повторних переходах; root cause невідомий.
- Поточний source включає наступний перший етап: прибрано shell-wide empty-space tap focus clear, додано `emptyChatTapKeepsComposerFocusAndDraft`; повний JVM/Robolectric прогін **826/826**, 0 failures/errors/skips. **Ця остання зміна ще не входить у встановлений signed APK**, тому її фізичний PASS не заявляти.

## Наступна робота, чітко по черзі

1. Завершити block 1 IME/focus фізично: порожній тап не закриває клавіатуру; Back/IME hide закривають. Після цього перейти до block 2. Усі 10 блоків, обмеження й точні критерії — `docs/CHAT_IMAGE_DEFECTS_REQUEST.md` та `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`. Не змішувати IME та image-request зміни.
2. Block 2 — chips Image/Deep Research тільки якщо відповідні зовнішні контролі вже є. Block 3 — спочатку відрізнити завислий label від реальної повільної підготовки; локальні timestamps, без платного API. Blocks 4–9 — request state, модель, pending-photo, prompt leak, transient scene, bounded context. Для непідтвердженого root cause ставити UNCONFIRMED, для відсутнього required control — BLOCKED.
3. Після завершення цих блоків: їхні цільові тести, повний suite, debug build і окрема device-верифікація. Потім новий signed APK з чинного commit та `adb install -r`; не видавати старий RC10 APK за відповідний поточному source.
4. Окремо з RC10 залишаються: live provider-generated photo offer/acceptance, live поведінка персонажа на закритій темі, ширші acceptance criteria `DEVELOPMENT_PLAN.md`, Google picker/OAuth, повна локалізація. Не позначати їх DONE за unit tests.

## Де докази

- `docs/RC9_VERIFICATION.md`: same-photo edit, компактні media payloads і попередні sheet tests.
- `docs/RC10_VERIFICATION.md`: exact build/signature/hash, 826 тестів і Pixel 10 smoke, межа source/APK.
- `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`: нова поетапна черга; 114+ секунд на “Завантажую референси...” — user observation, локальна причина й таймінги ще UNMEASURED.
- Приватні записи екрана лишаються поза Git; не копіювати їх у source archive.

## Історичні передачі

# FlaK RC-12 — попередній device-test source

- Версія `0.9.0-rc.12` / `versionCode 37`. Повний JVM/Robolectric прогін **668/668**; `lintDebug`: **0 помилок, 70 попереджень, 2 підказки**. Перевірити на телефоні STOP під час тексту й фото, повторний запуск і запис `PROCESS_EXIT`, компактні notices з відкритою клавіатурою, image timing у різних провайдерів. **DEVICE FAIL** для STOP і затримки фото не закривати автотестами. APK і source ZIP мають походити з одного фінального Git-коміту й мати постійний GriM release-підпис.

# FlaK RC-11 — попередній device-test source

- Версія `0.9.0-rc.11` / `versionCode 36`. У цьому source: надійніше image lineage/retry; явний Character image intent не перекидається в пошук медіа; уточнення має структурований стан, а невдалий image intent можна повторити/продовжити; нова launcher-іконка; підказка й повернення до вимкнених дій Character; inline reply/read у сповіщенні; гортання фото поточного чату; обмежений імпорт Character. Схема `.flaktheme`: `docs/FLAKTHEME_V1.md`. APK і ZIP треба перевіряти за фінальним SHA/комітом.
- **OPEN:** проактивні текстові повідомлення Character й відеогенерація ще не реалізовані, бо потребують окремих background/message і async video job шляхів. Годинник Android не підтверджує, що будильник збережений. **DEVICE RETEST REQUIRED** для імпорту, STOP, сповіщень, image fidelity, viewport, анімації, T2 й решти відкритих device пунктів.

# FlaK RC-10 — device-test системи тем

- Версія `0.9.0-rc.10` / `versionCode 35`: локальний імпорт `.flaktheme` v1, постійна бібліотека тем, атомарне оновлення, Default/Mint fallback. Universal Release APK для тестування тем на пристрої; підпис — той самий GriM release-сертифікат. Схема: `docs/FLAKTHEME_V1.md`.
- Source verification: 645/645 JVM/Robolectric тестів; після захисту вибору/видалення теми — цільові тести PASS; `lintDebug`: 0 errors, 52 warnings, 2 hints. **DEVICE RETEST REQUIRED** для системи тем і всіх відкритих RC9 пунктів. Задача автономного фото окрема й до цього APK не входить.

# FlaK RC-9 — device-test відновленого UI

- Візуальну систему повернуто до Git `931bbac`: фірмові кольори FlaK, історичний Mint (`#032B23` для user bubble), іконки, drawer, верхні панелі, composer, Settings, Character/Agent/Research/Images, компактні дії й Material 3 sheets. RC-7/RC-8 нейтральний редизайн відхилено. Поточний pager у Library/ModelPicker, `GenerationFlow`, Read Aloud, деталі image failure, reduced motion і функціональні RC-8 виправлення залишено.
- Версія `0.9.0-rc.9` / `versionCode 34`: попередня RC-8 APK не містить цього відновлення. RC-9 — окремий Universal Release APK з постійним GriM-підписом для перевірки UI перед будь-якими новими виправленнями.
- Source verification: `compileDebugKotlin` PASS; 621 JVM/Robolectric тест, 0 failures/errors/skips; `lintDebug` PASS (0 errors, 52 warnings, 2 hints). Один повний прогін до корекції застарілого guard-тесту мав 2 failures: очікування старого `Failed` стану й одиничний UI timeout, що окремо пройшов; фінальний повний прогін зелений.
- **DEVICE FAIL / RETEST REQUIRED:** імпорт Character — окреме відкрите дослідження; Grok prompt limit/provider behavior, RAW/photo claim → Retry → наступний context turn, STOP, notification, T2, viewport/IME, анімація та візуальна відповідність — потрібні тести на телефоні. Source verification не є device PASS.

# FlaK RC-8 — попередній device-test стан

- Авторитетне джерело: Git `codex/flak-continue`, `0.9.0-rc.8` / `versionCode 33`. Universal Release APK і source ZIP походять з одного фінального коміту; підпис — незмінний GriM release-сертифікат.
- Source fixes: Character runtime-claim guard більше не стирає всю відповідь і не кидає `IllegalStateException` для обговорення наявного фото; контекст після Retry має обмежений час і діагностику етапу; Grok Imagine Image 2.0 отримує промпт із модельним бюджетом, без втрати поточного запиту чи image refs.
- **DEVICE FAIL / RETEST REQUIRED:** фізичний тест «Це ж фото raw» → Retry → «Цей що в ліжку)» і короткого Character image continuation через Grok Imagine Image 2.0; окремо візуальна якість, STOP, T2, сповіщення та плавність UI. RC-8 не вважати прийнятим без device retest.

# FlaK RC-7 — попередній device-test стан

- Авторитетне джерело: Git `codex/flak-continue`, `0.9.0-rc.7` / `versionCode 32`. Universal Release APK і source ZIP мають походити з того самого фінального коміту; підпис — незмінний GriM release-сертифікат.
- Джерельний UI pass: централізована нейтральна палітра, drawer/верхні панелі, чат і дії, composer, аркуші, Settings/Images/Library, переходи й органічний generation canvas. Порівняти на телефоні з 20 наданими ChatGPT-референсами: головний чат, меню, Settings, Images, attachment/tools/model picker, Бібліотека, Character, діалоги, «Що нового», анімація/viewport/IME.
- Image adaptation: зберегти дорослий фотозадум і референси; `Enhanced` — максимум одна коригувальна спроба тільки після справжньої відмови провайдера, з окремим відображенням відмови та зміни. Проактивне фото — одна спроба. Перевірити з реальним провайдером без обіцянки гарантованого результату.
- **DEVICE FAIL / RETEST REQUIRED:** пристрій не підключений; source тести не підтверджують дизайн, відсутність мікрофризів, якість/ідентичність фото, поведінку провайдера, STOP, сповіщення або час T2 на телефоні. Не називати RC-7 прийнятим без device retest.

# FlaK RC-6 — попередній device-test стан

- Авторитетний стан — фінальний коміт Git `codex/flak-continue`, `0.9.0-rc.6` / `versionCode 31`. RC-6 зберігає GriM release-підпис RC-4/RC-5. APK і source ZIP збираються з одного коміту; точні шляхи й SHA-256 — у звіті пакування.
- **DEVICE FAIL / RETEST REQUIRED:** перевірити на телефоні коротке продовження фото персонажа (ракурс, поза, одяг, місце, вираз), reference transport між провайдерами, STOP/пізні callback, реальні provider errors, foreground/background сповіщення, час T2, viewport/IME/attachment sheet, п’ятиетапний canvas та reveal. Автотести й Lint не є пристроєвим PASS.
- Джерельний hardening: семантичний `GENERATE_NEW`/`EDIT_EXISTING`/`RETRY_PENDING` до Character prose; успішно доставлена image history на рівні розмови; attached edit base має пріоритет над старим фото; provider payload вимагає потрібні референси; внутрішні face refs не стають user uploads. CHAT→IMAGE має окремий child job, retry — новий execution ID, interrupted/empty/invalid image завершуються failure. Додано T2 підетапи для наступного device log. Старі компільовані prompts у наданому експорті мають `role=user`, але джерело їх створення не підтверджене; production тест доводить, що поточний compiler не записує їх як conversation turns.
- Матриця на телефоні: (1) успішне фото → коротка візуальна зміна → IMAGE; (2) нова сцена після blocked фото → без replay старого prompt; (3) старе/прикріплене фото як base → правильний результат; (4) switch text/image provider та restart → успішна lineage збережена; (5) STOP direct/tool/retry → нуль активних job/сповіщень; (6) фон → один result notification, відкритий чат → без дубля; (7) T2 та плавність canvas/viewport. Фіксувати log і скриншот при відхиленні.
- Фінальна source перевірка: 598 JVM/Robolectric тестів, 0 failures/errors/skips; `lintDebug` — 0 errors, 52 warnings, 2 hints (переважно версії залежностей/API style). Фізичний device pass відсутній.

# FlaK RC-5 — попередній device-test стан

- Авторитетний стан — Git `codex/flak-continue`, `0.9.0-rc.5` / `versionCode 30`. Це окремий APK для перевірки після підтвердженого DEVICE FAIL у RC-4; source ZIP і повний release pass у цій задачі не виконуються.
- RC-4 decision point: `MultimodalIntentRouter` класифікував коротку візуальну зміну без image-лексики як `TEXT_RESPONSE`; `ChatEngine.run()` передав її Character text model, яка вигадала failure і сцену. Поточний код приймає структуроване рішення в `VisualEngine.route()` до текстового ходу; невизначений результат завершується локальним уточненням. Успішне фото й поточний запит є підставою сцени, а пізніша Character prose після фото нею не стає.
- **DEVICE FAIL / RETEST REQUIRED:** повторити на телефоні «З попою» та перефразування про ракурс, позу, композицію, одяг, місце і вираз; окремо перевірити звичайне текстове продовження та справжній provider failure. Автотести — лише перевірка джерела.
- APK підписується тією самою GriM release-ідентичністю, що RC-4, з більшим `versionCode`; старі RC-4 файли й коміти не перезаписувати.

# FlaK RC-4 — історична передача

- Авторитетне джерело: цей Git-репозиторій, гілка `codex/flak-continue`; версія `0.9.0-rc.4`, `versionCode 29`. Історію Git не переписувати. Старі архіви — лише довідкові матеріали.
- RC-4 збирається як одна Universal APK із фінального коміту. Source ZIP створюється з того самого коміту через `git archive`; у ZIP немає `.git`, build output, `local.properties`, ключів або локальних кешів.
- Перевірено в коді й фокусних тестах: спільний контекст при model switch; окремі генерація, редагування та локальний пошук успішного зображення; вибір старого primary/supporting фото; скасування активної/очікуваної фотодії; стан локального редагування при уточненні об’єкта; обмеження платних викликів; Library → чат-джерело; збереження Character; фонові сповіщення; drawer/action UI; п’ятиетапний generation canvas і reveal фактичного результату.
- DEVICE RETEST REQUIRED: впізнавана ідентичність і геометрія селфі; перемикання моделі та STOP із пізніми callback; плавність viewport, IME, аркушів, динамічної картки й reveal; reduced motion; системні сповіщення; очищення Temp Chat після перезапуску. Автотести не замінюють ці перевірки.
- Фінальна перевірка: 553 JVM/Robolectric тести, 0 падінь, 0 пропусків; `lintDebug` — 0 errors, 27 warnings, 2 hints. Попередні прогони знайшли й допомогли виправити регресію image referent та асинхронні гонки тестового UI; ці прогони не є фінальним PASS.
- Починаючи з RC-4, постійна release-ідентичність FlaK — GriM (`flak-grim-release`, сертифікат SHA-256 `E6B51B05623D36EA0F26AD578C33CF7B9274B426B33624CE85C52C7CF4314F7B`). Для всіх наступних RC/stable випусків використовувати той самий ключ. Keystore й облікові дані зберігаються лише поза Git; Gradle отримує їх через `FLAK_KEYSTORE*`. Перехід зі старих підписів — свідоме перезаснування лінії релізів, тож старі встановлення не оновлюються цією APK; перед видаленням збережіть дані.
- Фінальний стан тестів, підпису, хешів і артефактів фіксується в результаті пакування цього коміту; зміни після нього потребують нової версії та нових артефактів.
