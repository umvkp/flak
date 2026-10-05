# Поточний аудит FlaK — 2026-10-05 (HEAD `1be333d`)

## Стан після Stop/Cancel, відео персонажів і рефакторингу `ChatEngine.run` — 2026-10-05

Уся робота нижче — лише вихідний код у `umvkp/flak`, гілка `claude/laughing-mendel-j7bwnn` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`. `version.properties` лишається `1.0.0-rc.10`/code 58; нового підписаного APK немає (ключ GriM v2 доступний лише на машині розробника). Device- і live-перевірки відкриті.

- **Stop/Cancel і `imagePhase` race** (`2a31f63`, `5b177ba`): фаза, якої запит досяг, записується до класифікації Stop; Stop після відправки — `Failed`/`RecoveryRequired` і на першій спробі, і на retry (сліпий повтор заблоковано). Регресія `NetworkFailureTest.stopMarkedBeforeThePhaseWriteStillClassifiesASentImageRequestAsAmbiguous`.
- **`ChatEngine.run` розбито на фази** (`275a96c`): 65 430 → 2 628 байт JVM-байткоду (метод був за 105 байт до ліміту JVM); поведінка не змінювалась. Native SIGSEGV RC10 (2026-10-05 10:00:54) за DEX встановленого APK стався в інтерпретаторі ART під час відновлення `ChatEngine.run`; точна першопричина без `libart.so`/tombstone не встановлена, зв'язок зі Stop не доведено. Встановлений APK має SHA-256 `3de77554…260be0ba`, а не задокументований `50c23f82…`.
- **Тривалість відео** (`13f8367`, `7955172`): «20 секунд/20 сек/20с/20 seconds» передається параметром `duration` у `POST /videos`, значення — з `supported_durations` каталогу `/videos/models`; непідтримувана тривалість → найближча з повідомленням користувачу.
- **Retry після зміни генератора** (`9012baa`): явний вибір («Змінити генератор»/«Використати») → оригінальний генератор, якщо доступний (для старих записів — із замороженого payload) → поточний сумісний з повідомленням про заміну; заморожений payload відтворюється лише на своєму генераторі.
- **Витік службового контексту** (`c075587`): факти FlaK про фото (`[FlaK delivered a successful photo…]`) йдуть моделі в типізованому каналі `HiddenBlocks.runtime`, а не як мова персонажа; повтор моделлю відокремлюється до показу/збереження.
- **Відео для персонажів**: вкладка «Відео» в профілі (увімкнення, модель із реальних відеомоделей каталогу, тривалість/якість/формат лише з можливостей моделі, референси, власна ініціатива); `Character.videoConfig` (Room v22, міграція 21→22 з дефолтами `{}`); прямі запити («зроби/скинь/надішли відео», «відео на 20 секунд»), явна тривалість > дефолт профілю > найкоротша; мінімальний video prompt (ідентичність, зовнішність, поточна сцена, референси — без чату); інструмент `send_character_video` лише за дозволу власної ініціативи, відео приходить окремим повідомленням після відповіді; вимкнене відео не доходить до провайдера. Тести `CharacterVideoTest` (9), міграція 21→22.
- Повний JVM/Robolectric прогін: **880 тестів, 877 PASS**; `ImageSpeedBenchmarkTest.preparationCallsRunTogetherBeforeTheImageRequest` стабільно падає на 4-ядерному хмарному контейнері (таймінговий бенчмарк, падав і до цих змін), два `AppUiTest` нестабільні під навантаженням і проходять окремо.

## Стан після стабілізації photo pipeline і оптимізації контексту

Гілка `codex/ui-refactor-rc18`, HEAD `1be333d` («Stabilize character photo pipeline and optimize context»), робоче дерево чисте. `version.properties`: `1.0.0-rc.10`/code 58 — не змінено; встановлений підписаний RC10 APK **передує всій роботі нижче**. Повний JVM/Robolectric прогін: **857/857 PASS**, 0 failures/errors/skips; `:app:assembleDebug` PASS.

Зроблено локально (уся робота після RC10 APK, у порядку):

1. **Порожній тап** більше не скидає фокус композера (`Shell.kt`); regression `AppUiTest.emptyChatTapKeepsComposerFocusAndDraft`.
2. **10-блоковий defect pass** — статус кожного блоку в `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md` (mode chips, таймінги підготовки, request state, model selection, photo continuation, prompt leak, transient outfit, компактний контекст). Блок 3: причину 114+ секунд не відтворено; локальні таймінги знято, провайдер не вимірювався (платно). Блок 7: межа «промпт не потрапляє в текст повідомлення» перевірена regression-тестом; device root cause UNCONFIRMED.
3. **Два photo-фікси попередньої сесії**: описовий запит («Тепер романтичне фото в білизні») більше не падає `ReferentNotFound` до провайдера; policy-hold (`not_sent`) досягає моделі як рішення замість `EmptyResponse` з фальшивою технічною історією.
4. **Стабілізація photo pipeline** (`CharacterPipelineStabilizationTest`, 12 сценаріїв): `PhotoOfferConsent` fallback (semantic decision недоступна + живий офер → коротка згода виконує офер); автономне фото резолвить референси без тексту розмови, capture — з tool args; fieldSource scoring fallback; transport-ліміти → `ReferenceTransportFailed`; `ErrorKind.PhotoPolicyHold`/`FailureCategory.PHOTO_POLICY` з чесною причиною і без Retry; таксономія закріплена тестами (EmptyResponse/CONTENT_POLICY/PHOTO_POLICY не змішувались).
5. **Оптимізація контексту персонажа**: media-секції геть із chat-контексту; core завжди, довгі ситуативні — за релевантністю (≤240 символів завжди); «Local time» в state-частині → стабільний префікс (provider prefix caching). Замір: короткий хід ≈1841 → 672 токенів (−64%). Телеметрія: `ContextReport.sections`+`historyTokens`, `PHOTO_OFFER_*`, `AUTONOMOUS_PHOTO_HELD`.

Відкриті гейти: device-верифікація всього вище на Pixel 10 (пристрій був заблокований keyguard під час останньої спроби), новий підписаний RC, live provider offer/acceptance і поведінка на закритій темі, фактичний ефект prefix caching, повна локалізація (≥272 кандидатів), Google picker/OAuth.

## Передача 2026-10-04 (історична)

Pixel 10 `58051FDCR006GM` знову видно через ADB; встановлений пакет має **старий** RC7/code 55, а поточний source на пристрій не встановлювали. На момент огляду в чаті персонажа була активна генерація, тому перезапуску й оновлення не робили. `GoogleApiClient.readDoc` виправлено для реальної вкладеної структури Google Docs і таблиць. Гонку чернетки при швидкій зміні чату закрито після невдалого першого загального прогону. Фінальні перевірки HEAD: **812/812 JVM/Robolectric PASS**, `lintDebug` 0 errors, `assembleDebug` PASS. Живий Google OAuth/Docs не перевірено. Silent no-op у picker Google Drive/Docs/Sheets, повна локалізація, device QA і наступний підписаний RC залишаються відкритими. Актуальна черга — [plan.md](../plan.md), умови передачі — [HANDOFF.md](../HANDOFF.md).

## Новіший source-only зріз — 2026-10-04

Текстовий Markdown-рендерер уточнено за наданими скріншотами без зміни бульбашок, composer або навігації: [знімок](screenshots/chat-text-specimen-dark.png). Усе, що додає модельні behavioral instructions до запитів, нанесено на [карту](PROMPT_PIPELINE_AUDIT.md); це аналіз коду, не перехоплення живого запиту. Повний JVM/Robolectric прогін **810/810 PASS**, `assembleDebug` PASS. Pixel 10 не видно в ADB, тому інсталяцію, живий рендер і закриту тему на пристрої не підтверджено. Release APK та `version.properties` не змінено.

Поточна версія з `version.properties`: `1.0.0-rc.7`, code `55`. Раніше підписаний APK і source-архіви RC7 не містять пізніших комітів `d0c7923` та `ec8899f`. Для нового source пройшли `compileDebugKotlin` і **783/783** JVM/Robolectric тестів; реальний Pixel 10 відсутній у `adb devices -l`. Немає нового APK, інсталяції чи фізичних скриншотів для цих правок. Повний доказовий журнал: [RC7_VERIFICATION.md](RC7_VERIFICATION.md).

Виправлено у вихідному коді: повторне створення композера після Send; одночасні переходи Chat Settings/Model Picker; невидимий або непрокручуваний final prompt; дубль пункту моделі в чаті; вузький chip персонажа; частину втраченої Video/18+ metadata та застарілий video catalog; стандартний вигляд сповіщення про збережене фото. Реальна IME без миготіння, рух пікера, dark/light та робота з провайдерами потребують пристроєвої перевірки.

Локалізацію всього застосунку не завершено. General hint перенесено до трьох ресурсних наборів, але початковий пошук виявив щонайменше 272 можливі прямі UI-літерали. Потрібні повна інвентаризація, переклад, перевірка форматів/plurals, автоматичний контроль ключів і проходження основних екранів для English/Українська/Русский/System. Деталі — [план](../plan.md).

## Історичний аудит RC6

Історичний source/device gate: [RC6_VERIFICATION.md](RC6_VERIFICATION.md). Для того зрізу версія була 1.0.0-rc.6/code 54. RC5/code 53 і виправлення bebcd54 підтверджені; пізніші зміни мають окрему перевірку.

Фінальний загальний JVM-прогін RC6 source: **773 тести, 0 невдалих**. Проміжний прогін 771/42 допоміг виявити source-регресії й застарілі тестові очікування; їх виправлено перед чистим повтором. Live OAuth і фізична автентифікація не підміняються цими результатами.

Нижче — історичний аудит RC18; його числа та сертифікат не описують поточний RC6.

# Історичний аудит FlaK RC-18 — 2026-10-02

## RC-18: source на той момент

| Напрям | Зроблено | Що лишається |
| --- | --- | --- |
| Cancel у PREPARING | Fix RC17, матриця гонок і точні lifecycle logs збережені; доведений RC16 ART abort був `JobCancellationException` на fatal path | Один patched Pixel 10 smoke пройшов раніше; RC18 і всі фази на телефоні ще не перевірені |
| Chat UI/UX | Темний header: окреме коло + спільна capsule, порожній центр; документний assistant, bubble користувача, fenced code одним surface, таблиці з одним горизонтальним viewport, composer та action row. Прибрано мертву логіку старого selector; обмежено Markdown cache за розміром, прискорено складання chat items. Актуальні Robolectric screenshots: `docs/screenshots/rc18_chat_dark.png`, `docs/screenshots/rc18_tools_presets_collapsed.png`, `docs/screenshots/rc18_tools_presets_expanded.png` | Усі референсні стани side-by-side на фізичному Pixel 10 не перевірені; повну 1:1 відповідність не стверджуємо. Особливо лишаються selection після scroll/recycling, IME, streaming, motion і точна типографіка |
| Image Presets | Tools row компактний; picker single-choice. Chat-scoped selected mode зберігається через success/failure/retry, AUTO окремий від SYSTEM і щоразу компілює новий request; manual не auto-resolve. Тести перевіряють UI та персистентний backend state | Реальний cross-provider image QA і viewport picker на Pixel 10 ще потрібні; семантичний AUTO є правилами за наміром, а не LLM-оцінювачем |
| Image response | OpenRouter legacy path нормалізовано на `/images`; збираємо sanitized status, content type, request ID, schema, image count; порожній 2xx/parse error/provider failure розрізняються | [Документація OpenRouter Image API](https://openrouter.ai/docs/guides/overview/multimodal/image-generation) описує для Seedream синхронний `data[].b64_json` і не публікує pending-only result endpoint. Тому не вигадуємо poll або повторний платний POST; якщо такий payload з'явиться, він явно діагностується як unsupported capability |
| Мова | System locale resolver і default AI response language: `uk`, `ru`, і English для всіх інших; нові Tools/Settings labels локалізовані. YULIA отримала вузьку перевірку природної української без зміни характеру | Багато старих UI-літералів залишаються українськими; повний англомовний fallback у всьому застосунку не виконано |

Повний JVM/Robolectric прогін: **753/753 PASS**, 0 failures/errors/skips; `lintDebug` завершився успішно. Новий UI-тест фактично перевіряє preset в двох послідовних provider requests. `aapt` підтвердив `dev.flak.ai`, `versionCode 44`, `0.9.0-rc.18`, target API 37. `apksigner` підтвердив постійний GriM release-сертифікат SHA-256 `e6b51b05623d36ea0f26ad578c33cf7b9274b426b33624ce85c52c7cf4314f7b`. Це перевірки source/APK, а не Pixel 10 проходження.

## Історичний аудит RC-17

Це стан **поточного source**, а не заднім числом змінені результати старих APK. Історичні розділи `TASKS.md`, `CHANGELOG.md` і `RELEASE_NOTES.md` описують тодішні збірки. `version.properties` є джерелом версії. Pixel 10 раніше підключався через ADB; один patched RC-16 Cancel у PREPARING успішно перевірено. Новий RC-17 повністю на пристрої не перевірено: зараз `adb devices` не показує телефон.

## RC-17: що зроблено і що лишається недоведеним

| Напрям | Source-стан | Межа підтвердження |
| --- | --- | --- |
| Cancel image PREPARING | Виправлено доведений ART abort із pending `JobCancellationException`; terminal write, cleanup, active count та пізні callbacks захищені. Є тести для PREPARING, одразу після start, active provider, double tap, completion/failure races, recovery | Один patched RC-16 signed Release smoke на Pixel 10 підтвердив `CANCELLED` і живий PID. Усі фази на RC-17 ще не перевірені на пристрої |
| Chat surface | Плаваючий header без зарезервованого topBar; assistant document, user bubble, компактні дії, темний фон, композер, модель у меню/діях FlaK. Парсинг у стабільні блоки; справжні горизонтальні таблиці; fenced code одним rounded surface, foreground-only syntax, raw Copy. Є UI/renderer тести й Robolectric-скріни `app/build/screens/09_chat_dark.png`, `60_wide_table_dark.png` | Усі 21 референсні стани не відтворено side-by-side на телефоні. Native selection після виходу обох handles із LazyColumn та gesture/IME поведінка на Pixel 10 залишаються непідтвердженими. Точне 1:1 не стверджується |
| Image Presets | SYSTEM/INHERIT/CUSTOM, п'ять намірів, global/chat/request selector, structured intent, два transport adapters, capability checks і targeted logs | Немає реального cross-provider image QA; metadata registry не гарантує всі властивості кожного генератора; немає автоматичного semantic image evaluator |
| Incremental summary | Source і регресійні тести для оновлення довгого контексту | Результат живої моделі й поведінка після тривалого використання на телефоні ще не перевірені |

Поточний повний JVM/Robolectric suite: **739/739 PASS**, 0 failures/errors/skips. `lintDebug`: **0 errors, 78 warnings, 2 hints**; `git diff --check` чистий. Signed `assembleRelease` проходить із 6 GiB heap для R8 (стандартні 2,5 GiB дали `OutOfMemoryError` у minifier). `aapt` підтвердив `dev.flak.ai`, `versionCode 43`, `0.9.0-rc.17`, target API 37; `apksigner` — release-сертифікат GriM SHA-256 `e6b51b05623d36ea0f26ad578c33cf7b9274b426b33624ce85c52c7cf4314f7b`. Це source/build-перевірка, не повний device gate. Старі числа нижче стосуються відповідного попереднього зрізу source й APK.

## Історичний аудит за 1 жовтня (застарілий зріз, збережено як історію)

> **Увага.** Цей розділ описує робоче дерево станом на 1 жовтня, коли `HEAD` був `c401e49`, а виправлення P0 Cancel, chat surface, incremental summary та IMAGE PRESETS ще були незакомічені у гілці `codex/flak-chat-surface`. Відтоді ці зміни закомічено (`4682c7a`, `b0d0522`) у гілці `codex/ui-refactor-rc18`; «поточним source» нижче слід читати як «source на 1 жовтня». Для фактичного стану дивіться верхній розділ. Результати старих APK тут не змінювалися.

На той момент п'ять commit-ів завершувалися `c401e49` (12:53 за Києвом); пізніші виправлення були лише в робочому дереві. Таблиця нижче стосується того робочого дерева; старі цифри тестів і SHA стосуються конкретного раніше зібраного APK.

| Напрям | Фактичний стан | Що ще не доведено / не зроблено |
| --- | --- | --- |
| P0 Cancel image edit у PREPARING | Знайдено native ART `SIGABRT` з pending `JobCancellationException`, внесено вузьке виправлення, regression matrix і цільові lifecycle logs. Patched Release на Pixel 10 скасував job у PREPARING без смерті процесу | Лише один підтверджений device smoke у цій фазі; active provider, double tap, гонки completion/failure та тривала робота на пристрої не перевірені |
| Chat UI/UX за 21 скріном | У source: assistant як документ, user bubble, Markdown/code, action row, floating composer, scroll/selection state; header отримав круглу кнопку меню і pill для дій. Є Compose regression tests | **Не досягнуто повного візуального parity**: немає актуальної порівняльної серії скрінів FlaK з усіма наданими станами; типографіка, відступи, top overlay, table/code overflow, selection після scroll, streaming, jump-to-bottom, меню, IME та drawer не пройшли повний Pixel 10 QA. Header досі резервує висоту й містить FlaK model selector, тому геометрія відрізняється від референсу |
| IMAGE PRESETS | Є явні `INHERIT/SYSTEM/CUSTOM`, п'ять комбінованих preset-ів, canonical intent, compiler, global/chat/per-request state, selector у трьох місцях, відображення успадкованого preset у composer, різні короткі runtime-пакети для Images API і multimodal chat, діагностичні події й unit tests | **Частково**: не доведено семантичну рівність на різних реальних генераторах, якість вихідного кадру, повне capability/reference-role покриття й видимість selector на Pixel 10. Поточний adapter використовує два transport-сімейства та metadata моделі, а не тонке налаштування кожного генератора |
| Incremental summary | Нова incremental state/schema й тести в робочому дереві | Повний end-to-end та device regression ще не підтверджені; старі summary треба перевірити на сумісність без втрати контексту |
| Інші RC-16 зміни | Character image-intent fallback та захист від повторного text POST закомічені й source-тестовані; один Character text smoke пройшов на Pixel 10 | Довгий image STOP, background/lock/network switch, Voice і плавність UI залишаються device pending |

Під час повторного повного тестування новий блок IMAGE PRESETS виявив UI-регресію: чинна «Точність генерації» опинилася поза видимою частиною Settings; після перенесення блока вниз ізольований `AppUiTest.imageSettingsOfferAdaptationAndFidelityModes` проходить. Фінальний повний JVM/Robolectric suite після всіх перелічених source-правок: **729/729 PASS**, 0 failures/errors/skips; `git diff --check` чистий. Це перевірка source, не актуальний device visual gate і не signed Release збірка з усіма незакоміченими правками.

| Вимога | Source / перевірка | Статус |
| --- | --- | --- |
| P0 Cancel під час image PREPARING | Production RC-16 build 42: logcat підтвердив native `SIGABRT` ART з pending `JobCancellationException` у мінімізованому `ChatEngine.run`. Direct image cancellation тепер завершується контрольованим cancelled-result; terminal write, cleanup та повторний Cancel захищені від гонок. Деталі у `TASKS.md` | 721 JVM/Robolectric tests PASS; patched signed Release **Pixel 10 DEVICE PASS** для Cancel саме у PREPARING; інші фази device pending |
| STOP, процес живий, два text/image цикли | `ChatEngine`, `GenerationRuntime`; два цикли на Pixel 10 для **попереднього** RC-15 source зафіксовані в `TASKS.md` | Старий smoke PASS; **нова збірка DEVICE RETEST REQUIRED**. STOP довгого фото не перевірений |
| Character chat: optional image-intent decision | На Pixel 10 два видимі Timeout: `RESOLVE_IMAGE_INTENT` займав весь 45-секундний context budget, тому звичайна відповідь не починалась. `VisualEngine.route` тепер обмежує допоміжне рішення окремо й на збій повертає локальний text/image intent без прихованого retry | DEVICE FAIL підтверджено на попередній RC-15 APK; після оновлення один Character text turn пройшов: fallback о 12:13:17, context ready о 12:13:18, `JOB_COMPLETED` о 12:13:20. Ширший retest потрібен |
| Швидкість звичайного Character ходу | На Pixel 10 допоміжна класифікація тривала 10,2 с при 0,3 с власне context build. `CharacterIntentDecisionPolicy` тепер пропускає її для очевидної звичайної розмови; короткі візуальні дельти після фото й контекстні прохання її зберігають | Source regression PASS; RC-16 device latency RETEST REQUIRED |
| Захист текстового POST від подвійного списання | `ProviderClient.chat` вимикає internal OkHttp replay; `requestHeadersStart` відмічає момент, після якого HTTP-статус сервера невідомий. `ChatEngine` повторює pre-send transport лише в обмеженому network retry і не робить agent fallback на післянадсилальний transport failure | Source regression PASS; реальна мережна втрата на RC-16 DEVICE RETEST REQUIRED |
| Send із першого тапу | `Composer.kt`, UI regression tests; один успішний перший тап із IME на Pixel 10 | Source PASS; ширший device retest |
| Окремі CHAT та IMAGE маршрути, чистий новий Character prompt | `ModelResolver`, `Visual`, `ImageService`, тести; один Character фото-запит DeepSeek→Seedream на Pixel 10 | Source PASS; один device smoke PASS, не гарантія всіх моделей |
| Голос як attachment того самого message ID; вибір голосу, Preview, playback/save | `MessageVoice`, Character Voice UI, metadata/adapter/tests | Source PASS; чутність, рестарт, повний цикл **DEVICE RETEST REQUIRED** |
| Глобальні Аудіо/Фото/Відео gates | `Preferences`, Settings, route gates/tests; Фото OFF перевірено раз на Pixel 10 | Source PASS; рестарт/інші модулі device pending |
| Реальні image phases й elapsed | `ImageTrace`, `GenerationJob`, `GenerationCanvas`, phase tests | Source PASS; індикатор і STOP у довгій фазі device pending |
| Background image і коротка мережна втрата | `ImageService` повторює **лише безсумнівно ненадісланий** той самий `ImageRequest` через Android connectivity callback; OkHttp не робить прихованого повтору image POST. Надісланий/невідомий POST → `RECOVERY_REQUIRED`, кнопка Retry блокує ризик другого списання. Для безпечного ручного Retry зберігається точний provider payload, не лише scene snapshot | Source PASS для захисту від дубля; lifecycle/network **DEVICE RETEST REQUIRED**. Без remote job ID не можна повернути результат синхронного запиту після process death |
| Виконання після переходу у фон | `ChatEngine` має application-scoped coroutine; `MainActivity.onStop()` запускає `GenerationService` лише якщо є активна генерація, плюс 15-хвилинний CPU WakeLock. При поверненні/STOP service і сповіщення прибираються | Source PASS, **DEVICE RETEST REQUIRED**. Android вимагає notification для FGS; заборона старту FGS або process kill усе ще можливі. Remote synchronous image job без ID не можна відновити після смерті процесу |
| Тема для generation animation | `GenerationCanvas` бере фон/акцент із `LocalThemeVisualColors`, додаткові кольори з `MaterialTheme`; інші Material progress controls успадковують theme | Source PASS; миттєвість і контраст на телефоні pending |
| Наданий production icon pack | Launcher/adaptive mipmap, background/foreground/monochrome ресурси **байт у байт збігаються** з ZIP. `FlakMark` використовує їх у branding UI; сповіщення тепер використовують pack monochrome замість `ic_luma` | Source PASS; видимість/вигляд сповіщень device pending |
| Усі action icons із ZIP | У ZIP немає семантичних navigation/composer/action/settings/model/error glyphs; лише branding/launcher/iOS | **BLOCKED BY ASSETS**: Material/theme icons залишені, бо однозначних замін немає; нові glyphs не вигадувалися |
| Drawer, viewer, Mint, Model Picker, Character UI та інші попередні вимоги | Реалізації й UI/source-тести з попередніх RC, історія в `TASKS.md` | Source present; плавність, theme coverage, IME/gesture/notifications **DEVICE RETEST REQUIRED** |
| Full video generation і проактивні Character повідомлення | У поточному циклі явно відкладені | **POST-RC** |
| Дійсне підтвердження встановленого Android alarm | Системний Clock intent не повертає надійного persisted-result | **BLOCKED BY PLATFORM CONTRACT**; не називати підтвердженим |

## Icon pack audit

`/Users/grim/Desktop/FLAK/FlaK-Production-Icon-Pack-v1.zip` містить Android adaptive foreground/background/monochrome, mipmap за density, Play Store/brand/iOS art. Усі Android PNG/XML launcher ресурси в `app/src/main/res` збігаються побайтово з ZIP. `values/colors.xml` має ту саму `ic_launcher_background` plus додаткові кольори застосунку. Старий `ic_luma.xml` ресурс залишився в дереві, але видимі notification small icons переключені на `ic_launcher_monochrome`. `FlakMark` показує canonical foreground/background у drawer/About/branding. Material icons для дій лишились, бо цей pack не містить відповідних assets. Іконки Character аватарів беруться з даних персонажів, а не з brand pack.

## Network contract і межі

- `NOT_SENT`: помилка до `requestHeadersStart`; можна обмежено повторити **той самий** request після перевірки Android network. Дві затримки максимум. Явна кнопка Retry користується збереженим provider payload (prompt, refs/roles, params, raw, provider/model), навіть якщо подальший контекст чату змінився.
- `UNKNOWN`: HTTP headers почалися або image-output CHAT transport не дає достатнього доказу; жодного автоматичного платного POST. `RECOVERY_REQUIRED` зберігається в job, у failure metadata лишаються `remoteRequestState`, `transportFailure`, `requestId`.
- `PROVIDER_RESPONSE`: реальна HTTP відповідь; помилка провайдера відділена від transport. Існуюча явна адаптація prompt на відмову за довжиною — окремий механізм, не мережевий retry.
- `COMPLETED`: відповідь генератора вже отримана. Якщо після цього зірвався download локального артефакту, новий POST також не робиться автоматично.
- OpenRouter image route у цьому коді є синхронним; remote job ID/status polling для нього відсутні. Додаток не може обіцяти відновлення вже прийнятого запиту після process death.

## Верифікація (історична, зріз 1 жовтня)

Тодішній JVM/Robolectric suite робочого дерева: **729/729 PASS**, 0 failures/errors/skips. Попередній `lintDebug`: 0 errors, 65 warnings, 2 hints; після найновіших змін його не запускали. Signed `assembleRelease` PASS стосувався попереднього P0-виправлення до IMAGE PRESETS та UI-правок; SHA-256 того APK `a6a213e25c89ddac77d99926ac8f53e0cad18499791ad54db7df6c45e299fcf6`. `apksigner` підтвердив V2 GriM cert SHA-256 `e6b51b05623d36ea0f26ad578c33cf7b9274b426b33624ce85c52c7cf4314f7b`; `aapt` підтвердив `dev.flak.ai`, `0.9.0-rc.16`, code 42. Patched APK встановлено через `adb install -r` на Pixel 10 без очищення даних. У новому тестовому чаті OpenRouter / Seedream 4.5 скасовано редагування тестового зображення після `IMAGE_PHASE PREPARING`: лог показав `CANCEL_CLICKED`, `CANCEL_REQUESTED`, `CANCEL_SIGNAL_SENT`, `IMAGE_PREPARATION_CANCELLED`, один `RESOURCE_CLEANUP`, один `JOB_CANCELLED`, `ACTIVE_CHANGED ... active=0`; PID лишився `26992`, `AndroidRuntime`/`libc`/`DEBUG` не показали abort. Це один точний device smoke для P0, не повний gate інших фаз і сценаріїв. Попередній Character text smoke — один фактичний RC-15 прогін на Pixel 10; він не підтверджує інші мережеві або візуальні сценарії.
