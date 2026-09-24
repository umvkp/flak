# FlaK — Master Task Ledger

Стан на 2026-09-24: dev.10 перевірено на пристрої (2 FAIL, #34–#35), виправлення у dev.11.

Джерела: усі вкладення з чату (40 файлів) і поточний стан репозиторію.

Статуси:
- **DONE** — є код і автотести. Перевірка на пристрої при цьому ще може бути не зроблена.
- **PARTIAL** — вимогу виконано не повністю.
- **TODO** — не почато.
- **UNAUDITED** — стара велика задача, реалізована в попередніх збірках (коміти 0.9.0-dev.2…dev.7), але ще не звірена з вимогами по кожному пункту.

Позначка «Пристрій»:
- **PENDING** — ти ще не перевіряв на телефоні;
- **FAIL** — на телефоні баг відтворився;
- **PASS** — на телефоні підтверджено.

## Real-device FAIL на dev.10 (2026-09-24, мають пріоритет)

| # | Баг | Статус | Пристрій | Root cause / виправлення |
|---|---|---|---|---|
| 34 | Deep Research показує «додайте ключ пошуку (Tavily, Brave або Serper)», DuckDuckGo без ключа не працює як default | DONE (у коді dev.11) | FAIL на dev.10 → PENDING на dev.11 | Два корені. (1) Deep Research, чат і агенти вважали пошук доступним лише з API-ключем. У чаті через це для tool-моделей вимикався «Веб» (`webSearch=false`, пошук не запускався), а в Deep Research висів хибний банер. (2) `searchBackend=Tavily`, збережений старою версією, без ключа кидав «Configure a search API key» замість DDG. Тепер `effectiveSearchBackend()` — одне правило для рушія досліджень, інструмента `web_search` і всіх екранів: API-бекенд без ключа працює через DuckDuckGo, екрани більше не блокують пошук. Замість банера інформаційна примітка «Для Tavily немає ключа, тому пошук іде через DuckDuckGo». Живий html.duckduckgo.com з UA FlaK: HTTP 200, 10 результатів; сторінку збережено як фікстуру (`DuckDuckGoParserTest.parsesTheLiveResultsPageCapturedToday`). Тести `DuckDuckGoIntegrationTest.apiBackendWithoutAKeyFallsBackToDuckDuckGo`, `researchSearchWithAKeylessApiBackendRunsOnDuckDuckGo` замінили два старі тести, що закріплювали саме цей баг |
| 35 | «згенеруй цю саму дівчину але світле волосся на кухні» → інша людина, промпт «girl. Setting: kitchen. Appearance: light hair.» | DONE (у коді dev.11) | FAIL на dev.10 → PENDING на dev.11 | Два корені. (1) Роутер не знав «цю саму / того самого / цього ж / її ж / його ж / те саме, але», тож запит ішов як нова генерація без попереднього фото. (2) Навіть для розпізнаного follow-up, якщо маршрут «не приймав зображення», референс мовчки відкидався. Тепер «та сама» = follow-up, і попереднє зображення йде в image-запит як `input_references` (перевірено точні байти) з вказівкою «Keep the same person as in the reference image». Якщо маршрут не приймає вхідне фото (за `referenceInput()`) або в чаті немає попереднього фото — нічого не генерується, картка «Ця модель не може взяти попереднє фото за основу» + «Використати <сумісна модель>». Тести `VisualRouterTest.sameSubjectFollowUpsContinueThePreviousImage`, `ImageRoutingTest.t10_…`, `t10b_…` |

## Device verification backlog (відкрито, чекає перевірки на телефоні)

Автотести зелені, але на пристрої ще не підтверджено. Real-device FAIL будь-якого з пунктів знижує відповідну задачу до PARTIAL/FAIL.

| Перевірка | Задачі | Стан |
|---|---|---|
| STOP під час генерації, особливо після зміни вибраної моделі | #4, #10 | PENDING (FAIL до фіксу) |
| Контекст, ідентичність і повтори персонажа після зміни текстової моделі | #8, #19, #28 | FAIL (generic-відповідь), потрібен приклад «Деталі» |
| `/clear`: роздільник, модель не бачить попереднього | #9 | PENDING |
| Скрол довгих і стрімінгових відповідей + action bar + IME | #1, #28 | PENDING |
| Повні назви та ID моделей на 320–430 dp і з великим шрифтом | #2, #26 | PENDING |
| Process death / Force Stop + Retry без phantom run і дублів | #5, #29 | PARTIAL PASS («Генерацію перервано»), Retry PENDING |
| Фон + сповіщення + Cancel (Home, екран, блокування, Wi-Fi↔LTE, дотик) | #29 | PENDING |
| Реальний TTFT тексту і час генерації фото | #6, #7 | PENDING |
| Маршрутизація reference-capable моделей / несумісна image-модель | #3a, #35 | PENDING |
| Deep Research і «Веб» у чаті через DuckDuckGo без ключа | #20, #34 | PENDING (FAIL на dev.10) |
| «Та сама» людина у follow-up фото | #25, #35 | PENDING (FAIL на dev.10) |

## Пріоритетний список (твій порядок від 11:54)

| # | Задача | Статус | Пристрій | Що лишилось |
|---|---|---|---|---|
| 1 | Скрол: відповідь і action bar догортаються над composer (ff78b5e9, 50598d9f, 75c6f186) | DONE | PENDING | Перевірка на пристрої, особливо на великому code block |
| 2 | Повні назви моделей (4933c274) | DONE | PENDING | Перевірка на 320–430 dp і з великим шрифтом |
| 3a | Identity-routing: референс не губиться, несумісна модель дає явну помилку (be1f5cc6, 198ae46b) | DONE | FAIL (до фіксу) | Додано вибір сумісної моделі одним тапом: картка «Ця модель не підтримує референс-фото персонажа» пропонує «Використати <модель>». Це image-модель з каталогу з підтримкою референсів: спершу опублікована підтримка, потім поточний провайдер, потім нещодавно використані. Тап робить її моделлю зображень цього чату й повторює той самий запит в тій самій картці (`ImageRoutingTest.t2b_…`). Тихої автопідміни навмисно немає: модель лишається явним вибором (якщо потрібна саме автоматична, скажи). Чи модель справді тримає обличчя — перевірити на пристрої |
| 3b | Непідтримувані параметри «2K» (fec368f0) | DONE | PENDING | — |
| 3c | Старий контекст у новому image-запиті, атрибуція модерації (60c16403) | DONE | PENDING | Звичайний (не персонажний) шлях генерації досі бачить до 14 повідомлень, це задумана фіча |
| 3d | «оце твоє фото» → FACE-референс | DONE | PENDING | — |
| 4 | STOP зникає після зміни моделі під час генерації (834cd9b0, be1f5cc6) | PARTIAL | FAIL (до фіксу) | Виправлено: стан STOP тепер береться лише з реєстру завдань рушія (той самий, що скасовує), реєструється до старту, не залежить від перезапису рядка чату. Тести: `NetworkFailureTest.activeStateFollowsTheJobRegistryAndSurvivesAModelSwitch` (на старому коді падає), `AppUiTest.switchingModelDuringGenerationKeepsStopAndStopStillCancels`. Сам сценарій з телефона в Robolectric не відтворився (UI-тест проходить і на старому коді), тому потрібна перевірка на пристрої; у debug-логах `adb logcat -s FlaK/Job` тепер є `ACTIVE_CHANGED start/end` |
| 5 | Відновлення після process death / force stop (9caf0a23, c34bf920) | PARTIAL | PASS (скрін «Генерацію перервано») | Текст c34bf920 у репозиторії відсутній, тому звірено з інваріантами з коду й CHANGELOG. Автотестами покрито: (1) немає нескінченного лоадера; (2) нічого не надсилається автоматично; (3) частковий текст лишається; (4) job → INTERRUPTED, без сповіщення; (5) Retry зображення: та сама картка, той самий job, attempt+1; (6) Retry тексту з UI замінює перервану відповідь, без дубля user-повідомлення й без другої відповіді, рівно 1 запит (`AppUiTest.interruptedTextAnswerRetriesInPlaceWithoutDuplicates`, новий); (7) другий тап під час Retry ігнорується; (8) Stop під час Retry → «зупинено», можна повторити знову; (9) після відновлення кнопка «Надіслати», а не STOP. Лишилось: звірити з точним списком c34bf920 (надішли його текст) |
| 6 | Швидкість першого токена: телеметрія T0–T7, bottlenecks, reuse OkHttp, timeouts, UI-стадії (9acfd8d3) | PARTIAL | PENDING | Зроблено: T0 (натискання) … T7 (перший текст/міркування) у `RequestTrace.ttft()`, найповільніший етап, у деталях повідомлення («Час до першого токена … від натискання», «Найповільніший етап») і в logcat `FlaK/Job TTFT`. Знайдено й прибрано bottleneck: у SUMMARY_PLUS_RECENT перед кожною відповіддю в довгому чаті йшов повний блокуючий запит на summary; тепер чекаємо лише перше summary чату, далі оновлення йде у фоні. OkHttp: один singleton-клієнт, `newBuilder()` ділить пул з'єднань і dispatcher, тож reuse вже є (без змін). Таймаути (connect 30 с, read 180 с, call 15 хв) переглянуто, лишились як є. UI-стадії (Готую контекст → Підключення → Міркую → текст) вже були. Не зроблено: попереднє прогрівання з'єднання, реальні заміри на пристрої |
| 7 | Швидкість генерації фото | DONE | PENDING | Кеш і паралелізм були. Додано контрольований бенчмарк before/after `ImageSpeedBenchmarkTest` (звіт у `app/build/reports/benchmark-image.txt`). Robolectric, провайдер замінено фіксованою затримкою 800 мс: підготовка до image-запиту 979 мс замість ≥1707 мс послідовно; кодування референсу 3000×3000: 348 мс холодне, 0 мс з кешу. Заміри на реальному пристрої й провайдері не робились |

## Інші відкриті задачі

| # | Задача | Статус | Що лишилось |
|---|---|---|---|
| 8 | Контекст і повтори персонажа після зміни моделі; generic-відповідь gemini (a6efc531) | PARTIAL | Зроблено trace реального тіла запиту після зміни моделі для OpenRouter, OpenAI-сумісного (пресет Gemini) та Anthropic (`ModelSwitchContextTest`): system prompt персонажа доставляється один раз і першим (Anthropic — полем `system`), історія від попередньої моделі повна й по порядку, поточне повідомлення останнє й без дубля, питаємо нову модель. Усе проходить без змін у коді, тобто збирання запиту не є причиною. Лишилось: поведінка живої моделі. Потрібен приклад з пристрою («Деталі» відповіді: модель, контекст, стадії) або доступ до ключа, щоб відтворити |
| 9 | Команда `/clear` має очищати контекст чату (скрін 10:48) | DONE | `/clear` і `/очистити` більше не йдуть моделі. У чаті з'являється роздільник «Контекст очищено», історія лишається на екрані, але все до роздільника не потрапляє ні в контекст відповіді, ні в summary, ні у фото-пайплайн (фільтр у `recentHistory`, без міграції БД). Довготривала пам'ять агента чи персонажа не стирається: це не контекст чату. Тест `AppUiTest.clearCommandResetsTheChatContextWithoutSendingIt`. На пристрої не перевірено |
| 10 | STOP / cancellation загалом (51cadf66) | DONE | Стан STOP: один реєстр завдань (див. #4). Автотестами покрито Stop на кожному етапі: підготовка контексту (очікування першого summary, `NetworkFailureTest.stopWhilePreparingContext…`, новий: запит на відповідь так і не йде), очікування першого токена й стрімінг (`AppUiTest.waitingAndStreaming…`), генерація зображення (`AppUiTest.stoppingImageGeneration…`), Retry зображення, «Скасувати» зі сповіщення, зміна моделі під час генерації. На пристрої не перевірено (разом з #4) |
| 11 | DuckDuckGo без ключа (676f4f31) | PARTIAL (FAIL на пристрої dev.10, виправлено в #34) | Фікстури зроблені вручну. На пристрої не перевірено |
| 12 | Capability gate генерації зображень для агента (a37f6f81) | DONE | — |
| 13 | Групування сповіщень (b3a2f22e) | DONE | MessagingStyle не використано. На пристрої не перевірено |
| 14 | Послідовність стану персонажа, anti-assistant drift (eae6d5f7) | DONE | Поведінку живої моделі не перевірено |
| 15 | «Романтична взаємність за замовчуванням» (04fb30fe) | DECLINED | Замінено задачею #14 за твоїм уточненням |
| 16 | Повний аудит і ledger (672ecfa5) | DONE | Старі задачі #17–#33 звірено з `docs/LEGACY_REQUIREMENTS.md` (таблиця нижче). Автотести й пристрій — окремими колонками. False-DONE, знайдені в README, виправлено |

## Старі задачі #17–#33 — аудит 2026-09-24

Звірено з `docs/LEGACY_REQUIREMENTS.md` (відновлені вимоги), кодом і тестами. Повний прогін: 320/320 зелені (Robolectric/JUnit). «Пристрій»: PENDING = ти не перевіряв, NEEDS_DEVICE = без телефона не довести.

| # | Задача | Статус | Автотести (докази) | Пристрій | Прогалини / UNRESOLVED_REQUIREMENT |
|---|---|---|---|---|---|
| 17 | Початкова специфікація (f655b3f3) | DONE для відомих напрямів | Усі 13 відомих напрямів (чат, провайдери, стрімінг, Markdown, мультимодальність, зображення, персонажі, агенти, проєкти, Deep Research, локальні дані, налаштування моделей, native UX) реалізовані й покриті тестами з рядків нижче | PENDING | UNRESOLVED_REQUIREMENT: повний текст f655b3f3 не відновлено, інші критерії невідомі |
| 18 | Projects / Agents (56d64040) | DONE | `ContextIsolationTest` (9: ізоляція всіх типів, агенти не бачать одне одного, персонажі не ділять пам'ять, модель: розмова → власник → глобальна, звіт контексту), `OwnersTest` (8), `ResearchToolsTest`, `AndroidActionsTest` (інструменти лише дозволені), `MigrationTest` (5), `ChatLifecycleTest.eachChatSendsItsOwnSettings…` (налаштування доходять до запиту), `ProtocolTest.tokenWindowDoesNotOverflow` | PENDING | — |
| 19 | Character Realism Engine (8009c94a) | PARTIAL | `CharacterContinuityTest` (9: позиції, межі не знижуються, без автозгоди, anti-drift за формою), `CharacterEngineTest` (16), `CharacterSuiteTest` (пам'ять і канон переживають 100 повідомлень і рестарт), `ModelSwitchContextTest` (3, контекст після зміни моделі), фото: `ImageRoutingTest`, `VisualEngineTest`, `CharacterIdentityReferenceTest` | FAIL (generic-відповідь після зміни моделі, див. #8) | За вимогою generic-відповідь після зміни моделі означає «не закрито». Запит зібрано правильно, потрібен приклад з пристрою. «Не вигадувати біографію» перевірено лише непрямо (канон і інструкції дослівно) |
| 20 | Deep Research Engine (8aff1e78) | PARTIAL (FAIL на пристрої dev.10, див. #34) | `ResearchEngineTest` (source-first pipeline з перевіреним звітом, план чекає підтвердження, виключені домени, пауза), `ResearchRecoveryTest` (3), `ResearchToolsTest` (скоуп), `DuckDuckGo*Test` (24, search ≠ fetch: `fetchOutcomeDeterminesProvenanceReadVsFailed`), `SsrfTest` (7, включно з редиректами). У коді: `FIND_PRIMARY_SOURCE`, пошук суперечностей, `verify(quote)` | PENDING | — |
| 21 | UI/UX Gemini-рівня, продуктивність, Android actions (4ce8f703) | PARTIAL | `AndroidActionsTest` (8), стабільні ключі/типи списку, кеш Markdown (`Markdown.kt` LruCache), `StreamingStateTest`, `AppUiTest.acceptanceLongChat…` | NEEDS_DEVICE | Плавність і продуктивність на реальному телефоні не виміряні. UNRESOLVED_REQUIREMENT: повний текст 4ce8f703 не відновлено |
| 22 | Адаптивний UI для всіх екранів (b8d54965) | PARTIAL | `ModelNameUiTest` (7, 320 dp і шрифт ×2), `ModelPickerStabilityTest`, `AppUiTest` (клавіатура, композер, код-блок, чіп моделі) | NEEDS_DEVICE | Автотестами покрито лише чат, заголовок, пікер і композер. Інші екрани (налаштування, профіль персонажа, проєкти, sheets з полями) на малих екранах, з великим шрифтом і відкритою клавіатурою не перевірено |
| 23 | Фінальний аудит, версіонування, документація (040319cf) | DONE | Єдине джерело `version.properties` → `BuildConfig`, About і Diagnostics (`AppUiTest.aboutShowsTheBuildVersion…`), `ProductFeaturesTest.everyReleaseHasNotesAndAChangelogEntry…`, ім'я APK `FlaK-<версія>-<тип>.apk` (перевірено збіркою dev.10), діагностика без секретів (`ChatLifecycleTest.diagnostics…`) | — | Виправлено під час аудиту: README показував 0.9.0-dev.7 і неправильний шаблон імені APK, а також містив дві застарілі заяви (повторна спроба після відмови модерації; модель у головному чаті змінює типову) |
| 24 | Critical UX/UI/Image/Research remediation (8345e600) | DONE для відомих критеріїв | Одна причина = одна картка: `NetworkFailureTest`, `AppUiTest.imageNetworkFailureShowsOneCompactCard…`, `ReferenceFidelityTest.aRefusalIsOneFailureWithOneRequest`. Сирий виняток не буває основним текстом (`dnsFailure…`). Атрибуція провайдера (`t5_moderationIsTerminalAndAttributedToXai`), Retry на місці | PENDING | UNRESOLVED_REQUIREMENT: повний текст 8345e600 не відновлено |
| 25 | Контекстний мультимодальний чат / Image intent (aceaf108) | PARTIAL (FAIL на пристрої dev.10, див. #35) | `VisualRouterTest` (12: без режиму, «ще одне», ракурс, фон, ordinal), `VisualEngineTest` (9), `ImageRoutingTest.t9_identityStatement…DoesNotGenerate` («оце твоє фото» не генерує), `MultimodalPayloadTest` (7: фото йде як зображення), стан сцени в Room | PENDING | — |
| 26 | Dropdown / Model Picker (6d227bc9) | DONE | `AppUiTest.modelPickerDoesNotJumpAtTheBottom…`, `ModelPickerStabilityTest.bottomRowStaysPut`, `ModelNameUiTest` (повні ID, 320 dp, шрифт ×2), `ModelAvailabilityTest.imageGenerationIsNotVision`, фільтри `PickerFilter`, `AppUiTest.modelDetailsListCapabilities…` | PENDING | — |
| 27 | Глибоке доведення якості (5fe77a24) | PARTIAL (процесна задача) | Цей аудит: знайдено й виправлено false-DONE у README, застарілий тест міток, реальний bug у телеметрії TTFT (під час розробки), бере STOP із запізненням (#4) | — | UNRESOLVED_REQUIREMENT: повний текст 5fe77a24 не відновлено. Робота безперервна |
| 28 | Баги зі скріншотів (c49cc9ea) | PARTIAL | Композер і action bar: `composerNeverCoversTheLastMessage`, `completedMessageWithLargeCodeBlock…`. Стрибок пікера: вище. Клавіатура: `withTheKeyboardOpen…`. Назва моделі: `ModelNameUiTest`. Чіпи файлів структуровані (`FileRef`). Одна картка помилки: вище. Референс: `ImageRoutingTest`. Статус стріму: `StreamingStateTest`. STOP: #4. `/clear`: #9 | FAIL: STOP (#4) і generic-відповідь (#8) відтворені до фіксу | Відкриті: generic-відповідь після зміни моделі (#8); STOP (#4) чекає перевірки на пристрої. Без старих скріншотів список неповний |
| 29 | Background execution + notifications (08f0a603) | DONE | `BackgroundExecutionTest` (14: persistent job, сервіс із Cancel, одне сповіщення, дотик відкриває чат, foreground без сповіщень, групування, відмова в дозволі, process death → interrupted, retry з backoff), `AppUiTest.interruptedTextAnswer…` | PARTIAL PASS («Генерацію перервано» на скріні). Решта: Home, вимкнений екран, блокування, Wi-Fi↔LTE, дотик по сповіщенню — PENDING | — |
| 30 | Анімація генерації зображення (bb165222) | DONE | `GenerationCanvas`: один Canvas, годинник читається лише у фазі малювання (без рекомпозиції), reduced-motion, лише реальні стадії без відсотків. `AppUiTest.imageGenerationCanvas…`, `stoppingImageGenerationFolds…` | NEEDS_DEVICE (плавність) | — |
| 31 | Connection / streaming state (f99c115d) | DONE | `StreamingStateTest` (6: «Міркую…» замість «Підключення…», keep-alive не вмикає Streaming, хвостовий chunk не чекає), `AppUiTest.waitingForTheFirstTokenShowsThinking…`, `RequestTraceTest` (етапи до першого токена) | PENDING | Реальний Gemini не перевірено (у README) |
| 32 | Image reference fidelity / adaptation (893f9967, fd082325, a3f45ebd) | DONE (з пізнішою зміною) | `PromptFidelityTest` (10), `ReferenceFidelityTest` (9: відмова остаточна, без переформулювання), `ImageRoutingTest.t5b` (без повторного виклику), `AppUiTest.promptInspector…` | PENDING | Правило «одна повторна спроба після відмови» скасоване за новішою вимогою, у коді його немає |
| 33 | Наступні UX/product features (f3380555) | DONE для відомих інваріантів | `ChatLifecycleTest` (8: тимчасовий чат не потрапляє в пам'ять, галерею, пошук і бекап; очищення при старті; налаштування чату доходять до запиту; перевірка оновлень), `ProductFeaturesTest` (11: можливості з Unknown ≠ Unsupported, prompt inspector, теги й пріоритет референсів), `AppUiTest` (pinned, тимчасовий чат, Reference Manager, About, «Що нового») | PENDING | UNRESOLVED_REQUIREMENT: повний текст f3380555 не відновлено |

## Відомі падіння тестів

| Тест | Тип |
|---|---|
| `ChatLifecycleTest.photosUseTheChatsSelectionIdentityFirstAndNeverTurnIntoReferences` | ВИПРАВЛЕНО: тест чекав стару мітку. Схема міток dev.9 (`IDENTITY_PRIMARY_FACE` першою) навмисна, її вже перевіряє `ImageRoutingTest.t1`, тому оновлено очікування. Повний прогін: 315/316 зелені, єдиним падінням був саме цей тест |
| `AppUiTest` — окремі тести під навантаженням повного прогону | Нестабільні (FLAKY). Окремо проходять |

## Підсумок

| Статус | Кількість |
|---|---|
| Усього позицій (з підпунктами 3a–3d і #34–#35) | 38 |
| DONE (за автотестами; перевірка на пристрої окремо) | 25 |
| PARTIAL (зокрема через real-device FAIL) | 12 |
| TODO | 0 |
| DECLINED | 1 |

Real-device FAIL мають пріоритет над DONE за автотестами. Відкриті перевірки на телефоні — у розділі «Device verification backlog».
