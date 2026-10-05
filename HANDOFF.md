# Поточна передача — RC12, аудит контексту (2026-10-05)

**Починати тут:** `umvkp/flak`, гілка `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)). RC12 (`1.0.0-rc.12`/code 60, 2026-10-05): глобальний аудит контексту (`a26509d`). Типовою стала compaction (`SUMMARY_PLUS_RECENT`) без розриву між summary й сирою історією та з оновленням раз на 20 ходів; summary видаленої історії відкидається; зупинені відповіді й службові блоки не підсумовуються; відео стали runtime-фактами в історії; спогади датовані й упорядковані; відповідь після поточного запиту не ставиться перед ним. 896/896 тестів (`ContextPipelineTest` перевіряє тіло запиту mock-провайдера). Підписаний APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (з `5234984`, GriM v2, mapping поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`), встановлено `adb install -r`. Pixel 10: summary з'являється з 2-го ходу, у сталому стані 0 відкинутих повідомлень, персонаж знає про надіслане відео, новий чат не бачить історії/summary іншого. Архітектура — `docs/CONTEXT_ARCHITECTURE.md`, докази — `docs/RC12_VERIFICATION.md`.

**Після RC12 (лише source, не в APK):** retrieval пам'яті/файлів проєкту для коротких follow-up через попередній хід (`retrievalQuery`) і budget-aware `TokenBudget.fit` (поточний запит повний, великі файли — релевантні уривки, без примусових 4 ходів). 907/907. Потребує нового підписаного RC і device-перевірки: follow-up «а чому?» з пам'яттю, великий файл на моделі з малим вікном.

## Наступна робота

1. Device: довгі Project/Agent чати, compaction після редагування, суперечливі спогади (покрито тестами, не відтворено live).
2. Відомі обмеження контексту (`docs/CONTEXT_ARCHITECTURE.md` → Known limits): 4 останні ходи можуть перевищити бюджет через великий документ; релевантність пам'яті/знань — лише за текстом поточного запиту; немає явної заміни спогаду.
3. Відкрите з RC11 (`docs/RC11_VERIFICATION.md`): Stop живого відео, автономне/вимкнене відео на пристрої.
4. Гейти поза RC: локалізація, Google picker/OAuth, outbound-privacy.

# Попередня передача — RC11 зібрано й перевірено на Pixel 10 (2026-10-05)

**Починати тут:** `umvkp/flak`, гілка `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)). Підписаний RC11 (`1.0.0-rc.11`/code 59) зібрано з `dbdfd13` зовнішнім ключем GriM v2 (APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, cert `ca144524…f8a4`, mapping збережено поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.11/`) і встановлено на Pixel 10 через `adb install -r` без очищення даних. Повний прогін **882/882**. Device PASS: Stop під час фото (до відправки → Cancelled; після → RecoveryRequired без крашу), retry після Stop, «Змінити генератор» → новий генератор, без `[FlaK…]` у новій репліці, вкладка «Відео», пряме відео персонажа 5 с (Wan 2.7). Під час перевірки знайдено й виправлено три дефекти: відеомодель профілю не доходила до композера; «Повторити» на картці RecoveryRequired мовчало; персонаж із кількома референсами не міг отримати відео на жодній моделі OpenRouter (усі лише `first_frame`). Деталі — `docs/RC11_VERIFICATION.md`.

## Наступна робота, чітко по черзі

1. Відкрите з RC11 (`docs/RC11_VERIFICATION.md`): Stop живого відео після submit, відео з власної ініціативи та вимкнене відео на пристрої; успішний шлях «Змінити генератор» з реальної provider-error картки.
2. Якщо native SIGSEGV повториться — tombstone (`dumpsys dropbox --print data_app_native_crash` / `adb bugreport`) + `FlaK-1.0.0-rc.11-mapping.txt`.
3. Дрібні спостереження без дефекту для користувача: 400 при submit відео пишеться як `RECOVERY_REQUIRED`; деталі відео-помилки кажуть «Операція: Відповідь».
4. Гейти поза RC: повна локалізація, Google picker/OAuth, outbound-privacy інвентаризація (`DEVELOPMENT_PLAN.md`).

Тести Robolectric (`sdk=36`) потребують JDK 21 (`/opt/homebrew/opt/openjdk@21`); під JDK 17 усі Robolectric-класи падають на створенні sandbox.

# Попередня передача — Stop/Cancel, відео персонажів, umvkp/flak (2026-10-05)

**Починати тут:** репозиторій `umvkp/flak`, гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає.

## Наступна робота, чітко по черзі

1. На машині розробника: зібрати підписаний RC11 (code 59) з цієї гілки зовнішнім ключем GriM v2, зберегти `mapping.txt` разом з APK, перевірити `apksigner`/`aapt`/SHA-256, встановити `adb install -r` без очищення даних.
2. Pixel 10: Stop під час фото/відео (без крашу, правильний статус), retry після зміни генератора, відсутність `[FlaK …]` у репліках, відео персонажа (пряме, тривалість, вимкнене, власна ініціатива), вкладка «Відео».
3. Якщо native SIGSEGV повториться — tombstone (`dumpsys dropbox --print data_app_native_crash` / `adb bugreport`) + `mapping.txt` цієї збірки.
4. Live (платно, лише з дозволу): реальне відео персонажа.

# Попередня передача — source після стабілізації photo pipeline (2026-10-05)

**Починати тут:** гілка `codex/ui-refactor-rc18`, HEAD `1be333d` («Stabilize character photo pipeline and optimize context»), робоче дерево чисте. Перевірити `git status`, HEAD, `DEVELOPMENT_PLAN.md`, `plan.md`, `docs/CURRENT_AUDIT.md`, `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`. Історію чатів, персонажів і дані Pixel 10 не очищати. Підписувач зберігається поза репозиторієм (`/Users/grim/.config/flak/signing/`). Платний live image call — лише з окремого дозволу.

## Перевірений стан (локально)

- Повний JVM/Robolectric прогін: **857 тестів, 0 failures/errors/skips**; `:app:assembleDebug` PASS. `version.properties` — `1.0.0-rc.10`/code 58, не змінено; нового підписаного APK немає.
- Встановлений на Pixel 10 підписаний RC10/code58 (APK SHA-256 `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`, cert `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`) **передує всій поточній source-роботі**: порожній тап, 10-блоковий defect pass, два photo-фікси попередньої сесії (ReferentNotFound на описових запитах; policy-hold ≠ EmptyResponse), стабілізація photo pipeline й оптимізація контексту. Жодну з цих змін не заявляти device-перевіреною.
- Зроблено локально (деталі — `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`, `docs/CURRENT_AUDIT.md`, `plan.md`): 10 блоків defect pass; стабілізація photo pipeline (offer fallback `PhotoOfferConsent`, автономне фото без user-text reference resolution, fieldSource scoring, transport-ліміти → `ReferenceTransportFailed`, `ErrorKind.PhotoPolicyHold` + `FailureCategory.PHOTO_POLICY` без поради повторити); оптимізація контексту (media-секції геть із chat-контексту, core/retrieved split за релевантністю, «Local time» в state-частині для стабільного префікса; замір короткого ходу ≈1841 → 672 токени); телеметрія (`ContextReport.sections`+`historyTokens`, `PHOTO_OFFER_*`, `AUTONOMOUS_PHOTO_HELD`).
- Технічні рішення, які не ламати: semantic decision лишається основним механізмом accept/modify/reject оферу (hardcoded список — тільки fallback при недоступній моделі); moderation-відмова провайдера — `CONTENT_POLICY`, не внутрішній баг; auto-rephrase після блоку заборонено тестовим контрактом; жодного довільного token cap у контексті не введено.

## Наступна робота, чітко по черзі

1. Device-верифікація на Pixel 10 `58051FDCR006GM` (останній раз був заблокований keyguard — розблокувати пальцем): порожній тап/Back/IME; Stop після надсилання (RecoveryRequired, без другого списання); photo offer → «давай» → фото; автономне фото під час звичайної розмови; картка PHOTO_POLICY з чесною причиною; довгий/короткий контекст. Результати — у новий `docs/RC11_VERIFICATION.md` або оновлений `docs/RC10_VERIFICATION.md`.
2. Після device-верифікації: підняти `version.properties` (RC11/code 59), зібрати підписаний APK зовнішнім ключем, перевірити `apksigner`/`aapt`/SHA-256, встановити `adb install -r` без очищення даних.
3. Live-гейти (окремо, з дозволу): provider-generated offer → acceptance; поведінка моделі на закритій темі; фактичний ефект prefix caching за usage-метриками.
4. Відкриті поза цим циклом: повна локалізація (≥272 кандидатів), Google picker/OAuth, ширша outbound-privacy інвентаризація (`DEVELOPMENT_PLAN.md`, блоки 2–3).

## Де докази

- `docs/RC10_VERIFICATION.md`: exact build/signature/hash, 826 тестів і Pixel 10 smoke **перед** поточною роботою; розділ про пізніші source-зміни.
- `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`: статус кожного з 10 блоків (локально DONE, device відкритий).
- `docs/CURRENT_AUDIT.md`: поточний source-стан після `1be333d`.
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
