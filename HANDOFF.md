# Поточна передача — RC8 Pixel test (2026-10-04)

**Свіжий стан:** `DEVELOPMENT_PLAN.md` — канонічна дорожня карта; перед роботою звірити її блок. Підписаний RC8/code 56 встановлено на Pixel 10 поверх RC7 без очищення даних. Панель final prompt тепер показує текст, але без дотику постійно стрибає по вертикалі; користувач спостерігає подібне у Model Picker. На екрані виявлено 15 305 символів промпта, з них 12 645 — повний JSON візуального профілю. Нові source-зміни будують короткий пакет для фото, виключають bio/canon/chat з video appearance та мають фокусні тести; **вони ще не в установленому RC8 APK**. Потрібні full tests, фактична перевірка outbound body, нова підписана збірка й device retest. Деталі у `docs/RC8_VERIFICATION.md`. Приватне відео пристрою лежить тільки у `/tmp/flak-ui-glitch.mp4`, не додавати його в Git.

Новіша робота: Pixel 10 підключений, стара встановлена версія RC7/code 55. Генерація зображення завершилася. Користувач повідомив про невидимий/«порожній» фінальний промпт під фото; старий RC7 UI dump містить великий текст, але на скриншоті його не видно. Поточний source має оновлений `PromptInspectorPanel`; його треба перевірити після інсталяції. `version.properties` піднято до RC8/code 56, release notes і `docs/RC8_VERIFICATION.md` підготовлено. Наступний крок — підписана release-збірка чинним ключем, перевірка сертифіката, `adb install -r`, фізичне відтворення, виправлення при потребі. Не очищати дані й не видаляти пакет.

## Прочитати спочатку

Поточна гілка `codex/ui-refactor-rc18` містить source-зміни після раніше підписаного RC7. Новий реліз ще **не** зібраний, не встановлений і не перевірений. `version.properties` лишається RC7/code 55. Нова інструкція користувача дозволяє завершити роботу до підписаного релізу; старе обмеження «не збирати release» нижче є історичним і не керує наступним етапом.

Pixel 10 `58051FDCR006GM` знову підключений через ADB, пакет `dev.flak.ai` на ньому — RC7/code 55. Під час останнього огляду в чаті Юлії тривала генерація зображення. Її не переривали й APK не встановлювали. Перед будь-яким перезапуском перевірити, що ця робота закінчилася; не видаляти застосунок і не очищати дані.

Свіже точкове виправлення: `GoogleApiClient.readDoc` тепер читає реальну вкладену структуру Google Docs (`paragraph.elements[].textRun`), таблиці та валідний ID. Новий `GoogleSheetsApiTest` із MockWebServer пройшов **5/5**, 0 failures/errors; живий OAuth не виконувався. Повний JVM/Robolectric прогін для HEAD: **812/812 PASS**, 0 failures/errors/skips. `:app:lintDebug` окремо: **0 errors, 992 warnings, 2 hints**; `:app:assembleDebug` PASS. Спільний Gradle-виклик тестів із lint натрапив на гонку тимчасового Hilt-файлу; окремі запуски успішні.

Загальний прогін спершу виявив гонку чернетки при новому чаті персонажа. `ChatViewModel.loadDraft` більше не перезаписує новий ввід після асинхронного читання; відкладене збереження чернетки звіряє покоління вибраного чату. `Session` не відновлює старий чат поверх уже зробленого явного вибору. Додано тест швидкого перемикання A → B. `Markdown.kt` використовує правильну для Lint константу переносу рядків без зміни її значення. Детальна черга — верхній розділ `plan.md`.

Під час аудиту виявлено незавершений picker Google Drive/Docs/Sheets: натискання файлу в маршрутах `Shell.kt` просто повертається назад, без вкладення чи відкриття файлу. Не плутати цей невирішений UX із виправленим парсером Docs. Також відкриті повна локалізація, фізична перевірка Markdown/IME/анімацій та релізна збірка з існуючим зовнішнім ключем. Статус — **NOT READY**, доки новий підписаний APK не пройде реальний Pixel smoke.

## Нові source-only зміни після підписаного RC7

Пріоритетний character-reference pipeline: фото бере сталі риси з профілю та всі активні референси або явно повідомляє про ліміт моделі; відео використовує той самий профіль, надсилає нативні `input_references`/`frame_images` лише за підтримки маршруту й зберігає фактичний prompt для перегляду/копіювання. У роботі також assistant bubble, єдині semantic notices, стабільність Tools та video player. Перевірити `docs/RC7_VERIFICATION.md` і поточний коміт перед продовженням. Pixel 10 не видно в ADB; не називати фізичний або платний provider pass виконаним. Не збирати release і не змінювати `version.properties` у цьому source-only завданні.

- Актуальний стан: `plan.md`, `docs/RC7_VERIFICATION.md` та `docs/CURRENT_AUDIT.md`. Підписаний RC7 APK і попередні source-архіви передують source-виправленням `d0c7923`; не видавайте їх за збірку з поточного HEAD. `version.properties` досі має RC7/code 55. Для поточних виправлень новий APK не зібрано й не встановлено.
- `d0c7923`: стабільне поле Send без заміни IME connection, послідовний перехід Chat Settings → Model Picker, читабельний фактичний фінальний image prompt, чисте меню `⋮`, ширша плашка персонажа, Video/18+ metadata/cache, оформлене й локалізоване image-saved notice. `ec8899f`: задокументовано межі перевірки й відкритий аудит локалізації.
- Останній source-прогін: `compileDebugKotlin` успішно; **783/783 JVM/Robolectric тестів**. `adb devices -l` порожній; реальну IME, анімацію пікера, теми й навігацію на Pixel 10 не підтверджено. Не видаляйте пакет/дані заради такої перевірки.
- Наступні завдання: фізичний retest на Pixel 10 після підключення; повний аудит hardcoded user-visible strings із ресурсами en/uk/ru, форматами/plurals і перемиканням System/ручної мови. Початковий пошук дав щонайменше 272 кандидати, тож один перекладений General hint не закриває завдання. Перед новим релізом збільшити `versionCode` за фактичним `version.properties`, зібрати й перевірити підписаний APK та нові архіви без ключів.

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
