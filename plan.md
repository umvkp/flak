# FlaK — поточна черга та перевірений стан (2026-10-04)

Канонічні пріоритети всього проєкту — `DEVELOPMENT_PLAN.md`. Цей файл веде поточний релізний чекліст; старі розділи нижче є історією, а не новими задачами. Гілка `codex/ui-refactor-rc18`; підписаний RC10/code58 встановлений на Pixel 10 поверх RC9 без очищення даних. Поточний source має одну пізнішу IME/focus зміну, якої **немає** в установленому APK. Докази — `docs/RC10_VERIFICATION.md`.

## Наступний поетапний defect pass — пріоритет користувача

- [x] Block 1, source/test: прибрано `Shell.kt` empty-space tap → `clearFocus`; `emptyChatTapKeepsComposerFocusAndDraft` PASS. Повний suite після цього: **826/826**, 0 failures/errors/skips.
- [ ] Block 1, device: перевірити порожній тап, системний Back та IME hide на Pixel 10. До фізичної перевірки не ставити device PASS.
- [ ] Blocks 2–9: mode chips, stuck-progress-vs-preparation, authoritative request state, selected model after failure, photo continuation, internal prompt leak, transient scene/outfit, compact context. Виконувати **саме в такому порядку** за `docs/CHAT_IMAGE_DEFECTS_REQUEST.md` і `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`; без live paid image call. Для 114+ секунд “Завантажую референси...” причина й локальний час ще UNMEASURED.
- [ ] Block 10: цільові тести, повний suite, debug build, фізична перевірка device-багів. Після того — новий signed APK, що відповідає новому source commit, і `adb install -r`.

## RC10 — зроблено і межі перевірки

- [x] Деїктика «це саме фото, але…» — device edit PASS (`docs/RC9_VERIFICATION.md`).
- [x] Компактний notice збереженого фото — перевірено на Pixel 10, включно з фінальним RC10 APK.
- [x] Pending photo offer у source: accept/modify/reject/unrelated, зміна сцени/одягу в outbound; тести PASS. **Live provider offer→accept не перевірено**.
- [x] Закрита тема: сторонні open loops/unpinned memories не потрапляють до фактичного final request; character instructions не змінені, новий user turn зберігає порядок навіть зі старими future timestamps. **Live поведінка моделі не перевірена**.
- [x] IME→prompt sheet: прибрано автоскрол на кожному remeasure, sheet відкривається після фактичного закриття клавіатури. 20 циклів на Pixel 10 у проміжному білді та фінальний RC10 smoke без завислого sheet; природний рух чату при закритті IME видно.
- [x] Signed RC10/code58: release build + lintVital PASS; GriM V2 cert і APK SHA-256 перевірені; `adb install -r` успішний; history/photos видно; global/character/settings/save/prompt smoke зроблено (`docs/RC10_VERIFICATION.md`).
- [ ] Разовий порожній кадр після швидкого settings Back/menu: повторні контрольовані переходи не відтворили; root cause UNCONFIRMED, стежити під час нових device-перевірок.
- [ ] Перед будь-яким новим релізом перебудувати APK: встановлений RC10 **передує** останньому source-only empty-tap виправленню.

## Архів релізних чеклістів (не поточна черга)

## RC8 Pixel test — 2026-10-04 (історичне: superseded by RC9)

- [ ] `version.properties` піднято до `1.0.0-rc.8` / code 56 для тестового кандидата. Зібрати з чинним зовнішнім release-ключем, перевірити підпис/хеш і встановити поверх RC7 без очищення даних.
- [ ] Відтворити на встановленому RC8 «порожній промпт під фото», перевірити фактичний текст, колір, відкриття панелі та копіювання. На старому RC7 UI dump містив довгий текст, який візуально був чорним/невидимим; поточний source використовує іншу панель, тому потрібен реальний повторний тест.
- [ ] Пройти чат, персонажа, клавіатуру, Markdown, навігацію й основні теми на Pixel; результати зберігати в `docs/RC8_VERIFICATION.md`. Не називати кандидат готовим, поки ці сценарії не пройдено.

## Передача 2026-10-04 — поточний HEAD після локальної правки Google Docs

- [x] Pixel 10 `58051FDCR006GM` знову видно через ADB; на ньому встановлено **попередній підписаний** `1.0.0-rc.7` / code 55. Поточний вихідний код на телефон не встановлювали. На момент перевірки в чаті Юлії виконувалася генерація зображення; її не переривали.
- [x] Виправлено читання Google Docs: API повертає `body.content[].paragraph.elements[].textRun.content`, а код шукав `textRun` на рівні `content[]`. Додано збирання абзаців і клітинок таблиці, перевірку ID та MockWebServer тест. Фокусний `GoogleSheetsApiTest`: **5/5 PASS**. Живий Google OAuth/Docs не перевірено.
- [x] Повний JVM/Robolectric прогін для поточного HEAD: **812/812 PASS**, 0 failures/errors/skips. Окремий `:app:lintDebug`: **0 errors, 992 warnings, 2 hints**; `:app:assembleDebug` PASS. Debug APK — лише для локальної перевірки, не реліз.
- [x] Загальний прогін виявив гонку чернетки: пізній `loadDraft()` міг стерти набраний текст, а відкладене збереження могло записати чернетку попереднього чату в новий. Захистили відновлення та збереження версією вибору чату; додали regression test для швидкого перемикання. Запізнілий restore старого `Session.current` більше не скасовує явний вибір нового чату.
- [ ] У Google Drive/Docs/Sheets picker вибір файлу досі тільки закриває екран (`Shell.kt`, маршрути `settings/connectors/google/*`). Потрібно визначити й реалізувати безпечну дію вибору в контексті активного чату; не прикріплювати до випадкового чату. Пошук Drive також не екранує апостроф у запиті. Не вважати цей UX завершеним.
- [ ] На Pixel перевірити поточний source після **підписаної** збірки: чат/персонаж, IME, Markdown, анімації, settings, світлу/темну тему, Google за наявності OAuth. Перш ніж оновлювати застосунок, дочекатися завершення активної генерації. Встановлювати тільки поверх даних (`adb install -r`); не очищати дані й не видаляти пакет.
- [ ] Залишається повний аудит локалізації нижче. Після стабілізації підняти RC/code, зібрати APK існуючим зовнішнім release-ключем, перевірити сертифікат і точний APK на Pixel. Поточний RC7 **не є** артефактом із новими source-змінами.

## Текст чату та інструкції моделі — source follow-up 2026-10-04

- [x] Звірити надані ChatGPT-скріншоти як референс для типографіки, списків, цитат, коду та таблиць; змінити тільки текстовий шар FlaK. Збережений знімок: `docs/screenshots/chat-text-specimen-dark.png`.
- [x] Компактні H1–H6 без зайвої лінії, рівніша висота рядка й відступи розділів, багаторядкові/вільні списки без скидання нумерації під час streaming. Повний JVM/Robolectric прогін: 810/810; debug APK зібрано.
- [x] Знайти й описати кодові джерела behavioral instructions, включно з системним контекстом, tool descriptions/results і допоміжними модельними викликами: `docs/PROMPT_PIPELINE_AUDIT.md`. Дані й інструкції персонажів не змінювалися.
- [ ] Порівняти на Pixel 10 фактичні довгі plain-text/Markdown відповіді, selection після прокрутки, потоковий рендер, широкий код/таблицю та IME; телефон не був у ADB. Live final provider request і поведінку моделі на закритій темі цей source-аудит не підтверджує.

## Поточний пріоритет: стабільність персонажів (після RC7 APK)

- Аудит підтвердив: дія «Новий чат» у панелі чату губила owner; асинхронне створення залишало старий чат активним до завершення lookup. Створення owner-чату тепер має pending gate, а відсутній owner не перетворюється тихо на звичайний чат.
- Історичні memory, summary, inferred state та open loops у prompt явно позначені як контекст, що може застаріти. Новіші слова користувача та збережені інструкції персонажа мають перевагу; самі записи не змінюються.
- Фінальний source-прогін після цього уточнення: **806 тестів, 0 помилок**, debug APK зібрано; live provider і Pixel 10 залишаються зовнішніми перевірками.
- Збережені інструкції персонажа лишаються незмінними та required у кожному context assembly. Із загального runtime-підказування прибрано hardcoded personality/relationship/style приписи; правило мови персонажа має пріоритет над мовою застосунку. Вимкнені дії пристрою більше не рекламуються моделі. Явно вибрана, але недоступна модель не підміняється глобальною.
- Перевірити на реальному провайдері довгу розмову й реакцію на закриту тему. Локальний mock HTTP перевіряє склад фактичного запиту, але не гарантує, як конкретна модель відповість. Якщо діалог виходить за обране користувачем вікно LAST_N_MESSAGES, старі репліки за цим режимом не передаються; SUMMARY_PLUS_RECENT зберігає їх лише в підсумку.
- Для вимкнених PHOTO/VIDEO сховати категорії вибору моделей у налаштуваннях і пікері; тестувати збережену конфігурацію після повторного відкриття. Pixel 10, живий провайдер і плавність IME/анімацій залишаються фізичними перевірками.
- Після цього source-аудиту `:app:testDebugUnitTest :app:assembleDebug` пройшли: **805 тестів, 0 помилок**. Підписаний RC7 та `version.properties` не змінено.

## Character references (після RC7 APK)

- Фото й відео мають брати сталу зовнішність із профілю персонажа, не вважати ім’я описом. Активні image references мають доходити до payload через підтримуваний маршрут; несумісність моделі не повинна тихо прибирати потрібні референси.
- Локальні video references тепер валідуються до стану SENDING; пошкоджений файл не створює помилковий стан невизначеного віддаленого завдання. Фокусні тести підтвердили відсутність POST для такого файлу та збереження recovery gate для неоднозначної відповіді сервера.
- Вікно «Фінальний промпт» показує фактичний текст запиту; діагностика payload зазначає модель, модальність, кількість референсів, додану зовнішність і спосіб передачі без ключів та байтів зображень.
- Попередній локальний прогін цієї роботи: 795 JVM/Robolectric тестів без помилок, debug APK зібрано. Новий повний прогін після character-перевірок зафіксований у `docs/RC7_VERIFICATION.md`. Жива схожість фото/відео, Pixel 10 та 20 циклів анімацій залишаються відкритими, доки телефон відсутній в ADB; жоден новий release APK не створювати для цієї source-only роботи.

Поточний код містить виправлення `d0c7923`, документальне уточнення `ec8899f` і поточну версію `1.0.0-rc.7` / code `55`. Після початкового підписаного RC7 APK виправлено Send/composer, перехід Chat Settings → Model Picker, фінальний промпт, меню `⋮`, плашку персонажа, метадані Video/18+ та сповіщення про збережене фото. Ці зміни перевірено компіляцією і 783 JVM/Robolectric тестами без помилок. Нового release APK або вихідних архівів із ними немає; на Pixel 10 їх не перевірено, бо пристрій не видно через ADB. Деталі й межі попереднього артефакту — `docs/RC7_VERIFICATION.md`.

## Повний аудит локалізації — відкрито

Перевірити весь застосунок на видимі тексти Kotlin/Compose поза ресурсами Android. Екран «Загальні» вже показав змішані українську й англійську при вибраній English. Охопити всі екрани, діалоги, панелі, меню, сповіщення, помилки, підказки, кнопки, початкове налаштування та системні повідомлення, зокрема Chat, Model Picker, Projects, Agents, фото й відео. Зберегти однакові ключі в англійському `values/`, українському `values-uk/` та російському `values-ru/` з правильними plurals і форматними аргументами. System має брати мову пристрою; ручний вибір — одразу перемикати весь UI. Не перекладати бренди, назви моделей, технічні ID та вміст користувача/ШІ. Додати автоматичну перевірку ключів і прямих видимих рядків; пройти основні екрани кожною мовою, виконати компіляцію й тести. Не змінювати дизайн або сторонню логіку. У фінальному звіті явно назвати всі рядки, що лишилися поза локалізацією; переклад лише «Загальних» не закриває це завдання.

Початковий аудит 2026-10-03 знайшов 272 прямих шаблони UI-літералів у Kotlin, зокрема неперекладені сповіщення в Characters і Research. Три каталоги ресурсів наразі мають однакові набори ключів, але це не доводить повноту локалізації. `settings_general_about_hint` локалізовано в `d0c7923`; загальний аудит залишається відкритим.

Version: `1.0.0-rc.7`, code `55`. RC7 continues the RC6 source without clearing user data. The intended Pixel 10 target is `58051FDCR006GM`.

## RC7 scope

- One short model label above text, image and video. The image label has extra top spacing; tapping the label opens full provider, catalog name and ID.
- OpenRouter text-to-video route: dedicated model catalog, asynchronous create/poll/content endpoints, saved local MP4, playback, stop/resume of a known remote job. An ambiguous create response is never replayed automatically. Initial duration is the shortest offered; 720p is preferred when supported.
- Shared Tools sheet keeps a stable height when presets expand. Opening it after the keyboard is hidden has a bounded wait.
- Попередні focused/full тести та підписану збірку, а також нові перевірки вихідного коду окремо від фізичної перевірки, зафіксовано в `docs/RC7_VERIFICATION.md`.

## Gates still requiring real external state

- Pixel 10 must be visible through ADB before installing and inspecting RC7. Do not claim a physical pass from Robolectric screenshots.
- Live video generation costs provider credits; fixture tests validate the route but not provider output quality. Live Google consent/Sheets, biometric unlock, lockscreen notifications and the keyboard transition still need appropriate on-device/account checks.

## Previous candidate

# FlaK RC6 — verified work and remaining gates

Version: `1.0.0-rc.6`, code `54`; installed on Pixel 10 over RC5/code 53 without clearing data. The blocking header-height fix `bebcd54` is retained, not reverted.

## Source changes and focused tests

- Header: no fillMaxHeight child; one safeDrawing top inset and one 12dp offset. Character pill hides stale owners and opens the active profile, not Google settings.
- Assistant: full-width selectable document, one writing indicator, reserved action row. Show one short model label above text/image, tap for full provider and ID. Image: restored free-form teal canvas, theme-aware error card, visible/copyable final prompt even unchanged.
- Tools: shared image/video/research slot pickers; presets remain chat-scoped. Settings: global image model, localized General, actual 44dp search.
- Security: fingerprint/system-code lock, cold-start fail closed, 3-minute grace, FLAG_SECURE; secret notifications for every family and authenticated reply.
- Google: supported Android AuthorizationClient; Sheets create/update/append tools with granted-scope checks, preview/confirm, RAW, bounded input and only idempotent update retry. No synthetic Idempotency-Key or silent POST replay.
- Migrations: historical v19 schema restored; 19→21 preserves history. Image compiler no longer discards appearance/edit guardrails to shorten prompts.

## Open verification gates

- Source tests are not physical-device passes. Track final Pixel 10 screenshots/checks in `docs/RC6_VERIFICATION.md`.
- Final general JVM suite: 773 tests, 0 failures. The intermediate 771/42 run exposed source regressions and obsolete test assumptions, all addressed before the clean rerun.
- Live Google consent and a real Sheet create/fill require the correct Cloud Android client/API/consent setup and account authorization. Until that succeeds, this gate remains open.
- A biometric success, cancellation, cold start, <3-minute return, ≥3-minute return and Recents need physical verification with the device owner.
- No paid generation is needed for UI fixture tests; live image/video/provider fidelity is not claimed by those tests.
- Video has a dedicated OpenRouter request, persisted job/result and local chat renderer. Live provider output and device playback still need verification.
- The user-recorded Tools sheet glitch while the keyboard changes height still needs a physical-device reproduction/fix.

## Release procedure

External-key release build, signature/version verification, `adb install -r` preserving data and basic launch/navigation checks are complete; exact evidence is in `docs/RC6_VERIFICATION.md`. Source tar/zip and Git commit are prepared as handoff artifacts. Do not mark external or untested gates complete.
