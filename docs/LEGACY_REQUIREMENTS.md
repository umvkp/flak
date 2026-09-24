# FlaK --- Legacy Requirements Recovery (#16--#33)

> Відновлено 2026-09-24 для Claude Code.
>
> Мета цього файлу --- дати достатній контекст для аудиту старих задач
> із `TASKS.md`, не вигадуючи відсутні вимоги.
>
> **Правило:** цей файл доповнює `TASKS.md`, `CHANGELOG.md` і
> `README.md`, але не замінює їх. Поточний код і пізніші вимоги мають
> пріоритет над старішими формулюваннями.

## Як використовувати

Для кожної задачі нижче:

1.  Зістав вимогу з поточним кодом, тестами, `TASKS.md`, `CHANGELOG.md`
    і `README.md`.
2.  Не переписуй уже правильну реалізацію лише тому, що старий prompt
    формулював її інакше.
3.  Якщо новіша вимога навмисно змінила стару --- дотримуйся новішої.
4.  Не став `DONE` лише за наявність коду: перевір end-to-end шлях і
    релевантні тести.
5.  Те, що потребує реального Android-пристрою, позначай
    `NEEDS_DEVICE_VERIFICATION` / `PENDING`, а не вигадуй PASS.
6.  Якщо конкретного acceptance criterion тут немає і його неможливо
    довести з репозиторію --- познач `UNRESOLVED_REQUIREMENT`, а не
    домислюй.
7.  Після аудиту оновлюй `TASKS.md`; суттєві фактичні зміни продукту ---
    `CHANGELOG.md`; актуальні можливості --- `README.md`.

------------------------------------------------------------------------

## #16 --- Повний аудит і Master Task Ledger

### Відновлена вимога

Провести повний аудит усіх раніше поставлених задач і поточного
репозиторію. Побудувати/підтримувати єдиний ledger зі статусами на
кшталт:

-   DONE
-   PARTIAL / PARTIALLY_DONE
-   TODO / NOT_STARTED
-   IN_PROGRESS
-   BLOCKED
-   UNAUDITED / UNCLEAR
-   NEEDS_DEVICE_VERIFICATION

Для кожної задачі мати фактичні докази реалізації та тестування. Не
вважати `DONE` достовірним лише через старий звіт.

Пізніший real-device evidence має пріоритет над старим статусом: якщо на
телефоні баг відтворився, `DONE` потрібно знизити до `PARTIAL`/`FAILED`.

Не втрачати старі задачі при появі нових пріоритетів. Нові задачі
додаються в ledger, а не замінюють попередні.

### Acceptance

-   усі відомі задачі присутні в `TASKS.md`;
-   статус відповідає реальному стану коду;
-   окремо видно automated-test evidence і device verification;
-   старі `UNAUDITED` задачі звірені по черзі;
-   немає false-DONE.

------------------------------------------------------------------------

## #17 --- Початкова специфікація застосунку

### Відновлено частково

FlaK --- нативний Android AI-клієнт (Kotlin + Jetpack Compose + Material
3) зі своїми API-ключами/BYOK.

Відомий функціональний напрямок початкової специфікації:

-   основний AI-чат;
-   різні AI providers/models;
-   streaming;
-   Markdown;
-   multimodal messages;
-   image generation;
-   Characters;
-   Agents;
-   Projects;
-   Deep Research;
-   локальне збереження даних;
-   налаштування моделей/provider;
-   Android-native UX.

### Не відновлено

Повний оригінальний prompt `f655b3f3` у доступному контексті відсутній.

**Не вважати цей розділ повною специфікацією.** Зіставити з поточним
`README.md`, історією commits і тестами. Невідомі критерії позначити
`UNRESOLVED_REQUIREMENT`.

------------------------------------------------------------------------

## #18 --- Projects / Agents

### Відновлена архітектурна вимога

Projects, Agents, Characters і звичайний Main Chat повинні бути окремими
контекстними сутностями, без випадкового витоку контексту між ними.

Відомі вимоги:

-   `MAIN / PROJECT / AGENT / CHARACTER` context isolation;
-   Projects мають власні instructions, knowledge/files, chats і agents;
-   Agents мають власні instructions/configuration/tools/model settings;
-   Character memory/canon/state не повинні автоматично змішуватися з
    Agent/Project context;
-   persistent storage через Room із коректними migrations;
-   memory / knowledge / canon / state мають мати зрозуміле призначення;
-   token/context budgeting;
-   multi-step Agent runs;
-   tools доступні лише коли дозволені конкретному agent;
-   model configuration повинна реально доходити до provider request;
-   Context Inspector / diagnostics мають дозволяти зрозуміти, який
    контекст використано, без витоку secrets;
-   UI має чітко показувати, де користувач: main chat, project, agent чи
    character.

### Acceptance

Перевірити isolation тестами: інформація з одного scope не повинна
самовільно потрапляти в інший.

------------------------------------------------------------------------

## #19 --- Character Realism Engine

### Відновлена вимога

Персонаж має бути не просто system prompt, а persistent stateful
character.

Ключові складові:

-   високопріоритетні Custom Instructions;
-   canon / stable facts;
-   memory;
-   character state;
-   open loops / незакриті теми;
-   temporal continuity;
-   state-driven behavior;
-   послідовність між повідомленнями;
-   не скидати характер і стан до generic assistant після кожного turn;
-   model switch не повинен втрачати character identity/context;
-   персонаж може мати власну позицію, наміри, межі, уподобання та
    невизначеність;
-   не генерувати автоматичну згоду/підлаштування;
-   anti-repetition / anti-assistant-drift;
-   не вигадувати біографічні факти лише для заповнення контексту;
-   persistence після restart.

### Visual / photo continuity

Character image generation повинна:

-   використовувати canonical character references;
-   зберігати visual identity;
-   відрізняти identity reference від scene/style/outfit reference;
-   підтримувати visual continuity без перетворення кожного generated
    image на нову identity;
-   компілювати image prompt із поточного запиту + релевантного
    character/scene context;
-   уникати повторення однакових поз/кадрів без причини;
-   обирати image provider/model відповідно до capabilities;
-   не втрачати identity при image generation.

### Regression focus

Особливо перевірити model switching: generic assistant reply або втрата
character context означає, що задача не закрита.

------------------------------------------------------------------------

## #20 --- Deep Research Engine

### Відновлена вимога

Deep Research --- не один LLM prompt, а багатокроковий research
pipeline:

**plan → search → fetch/read → extract → analyze → verify → report**

Відомі вимоги:

-   planning перед дослідженням, коли це доречно;
-   кілька search/read кроків;
-   deduplication джерел;
-   follow primary sources;
-   не зупинятися на mirror/secondary source, якщо доступний primary
    document;
-   citations повинні відповідати фактичному джерелу;
-   contradiction handling;
-   citation repair/verification;
-   bounded multi-step execution;
-   progress/state;
-   Deep Research може працювати через WorkManager;
-   recovery/reconciliation після process death;
-   research result/report persistence;
-   agent tools `start_research`, `check_research_status`,
    `read_research_report` мають бути scoped до дозволеного
    conversation/project;
-   не заявляти external research, якщо search фактично не відбувся.

### Web pipeline

Пізніша вимога: built-in DuckDuckGo без API key + Search → Fetch →
Extract. Search result сам по собі не дорівнює fetched/read source.

SSRF protection повинна застосовуватися до URL fetching і redirects.

------------------------------------------------------------------------

## #21 --- UI/UX Gemini-рівня, продуктивність, Android actions

### Відновлено частково

Мета --- polished native Android UX без відчуття прототипу.

Відомі напрямки:

-   responsive Compose UI;
-   стабільний chat rendering;
-   плавний streaming;
-   мінімум зайвих recompositions;
-   stable list keys/content types;
-   Markdown rendering/cache;
-   коректний keyboard/IME;
-   Android-native actions;
-   зрозумілі loading/error states;
-   long-running operations не повинні прив'язуватися лише до screen
    lifecycle;
-   продуктивність довгих чатів;
-   нормальна робота на реальному телефоні, не тільки Robolectric.

### Не відновлено

Повний початковий UX prompt `4ce8f703` відсутній. Не вигадувати
pixel-perfect критерії, яких немає в репозиторії/історії.

------------------------------------------------------------------------

## #22 --- Адаптивний UI для всіх екранів

### Відновлена вимога

Перевірити не лише головний чат, а всі основні screens/sheets/dialogs на
різних Android dimensions та font scale.

Фокус:

-   маленькі телефони;
-   великі телефони;
-   portrait;
-   keyboard open/closed;
-   довгі model/provider/file names;
-   великі системні шрифти;
-   bottom sheets;
-   Save/Apply controls не ховаються під IME;
-   content не обрізається;
-   scroll owner зрозумілий;
-   немає layout jumps при dynamic content.

Не лікувати адаптивність великими hardcoded spacers.

------------------------------------------------------------------------

## #23 --- Фінальний UI/UX аудит, версіонування, документація

### Відновлена вимога

Після функціональних змін підтримувати узгодженими:

-   version source;
-   About;
-   Diagnostics;
-   release notes / changelog;
-   README;
-   APK naming;
-   build metadata;
-   commit/build info.

Версія не повинна бути вручну розкидана по UI; має бути єдине джерело.

README описує лише реально реалізовані можливості.

CHANGELOG відображає фактичні зміни.

Diagnostics не повинна показувати API keys, auth tokens, prompts або
file contents.

### Відомий поточний пункт аудиту

Перевірити узгодженість версії між `version.properties`, README,
CHANGELOG і фактичним APK.

------------------------------------------------------------------------

## #24 --- Critical UX/UI/Image/Research remediation

### Відновлено частково

Це була комплексна remediation-задача після фактичних багів/скріншотів.

Перевірити щонайменше:

-   chat/composer layout;
-   image-generation UX;
-   image error handling;
-   research UX/progress/report;
-   provider/model attribution;
-   actionable error cards;
-   retry semantics;
-   UI не повинен приховувати root cause;
-   одна root cause → одна error card;
-   не показувати raw exception як primary user-facing message.

Повний оригінальний prompt `8345e600` не відновлено; використовувати
commit history/tests для конкретизації.

------------------------------------------------------------------------

## #25 --- Контекстний мультимодальний чат / Image Intent

### Відновлена вимога

Image generation має працювати природно з чату без обов'язкового
окремого image mode.

Intent router враховує:

-   current user message;
-   conversation type;
-   active/generated image;
-   visual topic;
-   attachments;
-   character context.

Підтримати natural-language flows:

-   «намалюй...»;
-   «зроби фото...»;
-   «ще одне»;
-   «з іншого ракурсу»;
-   «зроби фон світлішим»;
-   редагування/продовження поточного image context.

Conversation-scoped visual context і generation snapshot мають
переживати restart.

Character chat photo request означає фото цього character; identity
береться з canonical character references.

Attached image у multimodal request має йти як image input, а не
перетворюватися на текст.

Intent routing не повинно випадково запускати image generation для
фрази, яка лише встановлює reference (наприклад «оце твоє фото»).

------------------------------------------------------------------------

## #26 --- Dropdown / Model Picker

### Відновлена вимога

Model picker має бути стабільним під час scroll і background
catalog/status updates.

Відомі критерії:

-   не має «стрибка» bottom sheet при досягненні низу списку;
-   leftover scroll/fling не повинен рухати sheet;
-   порядок/geometry списку не повинні несподівано змінюватися, поки
    picker відкритий;
-   favorites/recent/catalog refresh не повинні переставляти рядки під
    пальцем;
-   capability icons;
-   availability state;
-   quick filters;
-   image-generation capability і vision capability --- різні;
-   довгі model names повинні бути доступні повністю;
-   exact model id має бути доступний користувачу;
-   picker повинен працювати на малих екранах і при font scaling.

------------------------------------------------------------------------

## #27 --- Глибоке доведення якості

### Відновлено частково

Це quality-hardening pass, а не одна feature.

Відомий принцип:

-   пройти end-to-end paths;
-   знайти false-DONE;
-   додати regression tests для знайдених багів;
-   перевірити persistence/migrations;
-   перевірити provider adapters;
-   перевірити error classification;
-   перевірити UI state machines;
-   не покладатися лише на happy path;
-   відрізняти unit-test proof від real-device proof;
-   не ламати вже працюючі features великим refactor.

Повний prompt `5fe77a24` не відновлено.

------------------------------------------------------------------------

## #28 --- Додаткові баги зі скріншотів

### Відновлено частково

Це набір screenshot-driven bugs. Частина з них пізніше отримала окремі
задачі.

Відомі/пов'язані проблеми, які треба звірити:

-   composer перекриває відповідь;
-   довга відповідь/action bar не догортається;
-   model picker jump;
-   keyboard/IME перекриває controls;
-   неправильний model name/header;
-   raw JSON у file chips;
-   дубль error cards;
-   image/reference drift;
-   streaming/status mismatch;
-   STOP/model-switch issue;
-   `/clear` надсилається моделі замість локального очищення;
-   generic character reply після model switch.

Не вважати цей список повним без старих screenshot attachments.

------------------------------------------------------------------------

## #29 --- Background Execution + Notifications

### Відновлена вимога

Кожен generation request --- persistent `GenerationJob`.

Відомий дизайн:

-   application-scoped engine, не screen-scoped;
-   `dataSync` foreground service для user-started generation;
-   ongoing notification під час background execution;
-   Cancel action;
-   text/image generation може продовжуватися при Home/screen
    off/перемиканні app, у межах Android platform constraints;
-   completed attempt → відповідне notification;
-   tapping notification відкриває правильний chat/result;
-   foreground app не спамить системними completion notifications;
-   process death reconciliation;
-   unfinished job після dead process не висить RUNNING назавжди;
-   якщо remote API не має resumable job id, не вигадувати resume:
    показати interrupted + Retry;
-   retry створює коректний новий attempt/run без дублювання;
-   controlled retry для pre-send network failures;
-   debug lifecycle logging без secrets/content;
-   notifications grouped sensibly, не одна безконтрольна купа на кожну
    AI-відповідь.

### Device verification

Home, screen off, lock, Wi-Fi↔LTE, notification tap, permission denied,
process kill мають бути окремо перевірені на телефоні.

------------------------------------------------------------------------

## #30 --- Анімація генерації зображення

### Відновлена вимога

Під час image generation показувати окремий generation
canvas/placeholder, який не спричиняє layout jumps.

Відомий дизайн:

-   велике квадратне animated field;
-   mint/teal visual language FlaK;
-   Canvas-based rendering;
-   не робити recomposition на кожен frame;
-   reduced-motion variant;
-   показувати лише реальні stages;
-   не вигадувати fake percentages;
-   result cross-fade/settle у той самий layout;
-   generated/attached image зберігає aspect ratio;
-   final bounds відомі до завантаження pixels настільки, наскільки це
    можливо;
-   Stop/cancel має коректно прибрати active generation state.

------------------------------------------------------------------------

## #31 --- Connection / Streaming State

### Відновлена вимога

Єдина response state machine:

`Preparing → Connecting → Thinking → Streaming → Completed`

з можливими:

`ToolRunning / Failed / Cancelled`.

Вимоги:

-   «Підключення...» лише поки реально встановлюється/відправляється
    request;
-   після встановлення connection/request sent і до першого text token
    --- «Міркую...»;
-   перший displayable chunk показується одразу;
-   trailing chunk не повинен чекати наступного chunk або completion;
-   keep-alive/non-text events не повинні помилково переводити UI у
    Streaming;
-   persisted streaming throttle не має губити останній chunk;
-   request timings повинні відрізняти local prep, network, first
    provider event, first text token і completion;
-   provider, який сам віддає відповідь великими chunks, не можна
    «виправити» на стороні FlaK вигаданим streaming.

------------------------------------------------------------------------

## #32 --- Image Reference Fidelity / Prompt Adaptation

### Відновлена вимога

Attached reference photo + image request повинні реально впливати на
generated image request.

Priority відомих visual instructions:

1.  latest explicit user request;
2.  attached reference;
3.  explicit outfit/scene/pose/framing;
4.  character identity;
5.  style;
6.  conversation flavour;
7.  enhancement.

Відомі вимоги:

-   reference може задавати outfit, scene, framing, lighting, pose,
    props;
-   character identity береться з canonical character references;
-   user reference не повинен випадково замінити face identity
    character;
-   stale scene attributes не повинні повертатися всупереч latest
    explicit request;
-   attribute lock для explicit current attributes;
-   vision-capable chat model може створити `REFERENCE_BRIEF`, але
    reference image все одно має йти image model, якщо pipeline це
    підтримує;
-   prompt adaptation має режими Off / Safe / Strong (назви в
    актуальному UI можуть бути локалізовані);
-   explicit attributes не можна довільно змінювати adaptation'ом;
-   Original / Adapted / Final provider prompt мають бути inspectable
    там, де це передбачено продуктом;
-   image prompt adaptation не повинна змінювати звичайні chat messages.

### Важлива пізніша зміна

Стару поведінку «після content-policy refusal зробити одне автоматичне
clearer rephrasing» **скасовано новішою вимогою**.

Поточне правило:

-   provider content-policy refusal = terminal для цього compiled
    request;
-   без автоматичного rephrasing;
-   без provider hopping для обходу;
-   без repeated tool call у тому самому turn.

Пізніша вимога має пріоритет.

------------------------------------------------------------------------

## #33 --- Наступні UX / Product Features

### Частково відновлений перелік

З пізнішої реалізації відомо, що цей пакет включав/призвів до таких
product features:

-   About;
-   update checker;
-   Diagnostics;
-   pinned chats;
-   temporary/incognito chats;
-   per-chat settings;
-   Character Reference Manager;
-   model capability matrix/details;
-   Prompt Inspector;
-   versioned APK filenames.

### Відомі invariants

**Temporary chat** - не входить у звичайну
history/search/gallery/backups; - не пише long-term memory/character
state/shared scene; - cleanup після закриття / наступного start після
process death; - не pin/branch/duplicate, якщо це відповідає поточній
реалізації.

**Per-chat settings** - chat override має пріоритет над global; - reset
→ global; - model/image
model/web/reasoning/tools/instructions/memory/reference selection
повинні реально впливати на request pipeline.

**Reference Manager** - multiple tags; - enabled; - order; - notes; -
default set; - identity references мають пріоритет перед
outfit/pose/style/scene.

**Capabilities** - Text; - Vision/image input; - Image generation; -
Image editing; - Files; - Tools; - Reasoning; - Audio input/output; -
Realtime voice; - Video input/generation.

`Unknown` не показувати як `Unsupported`.

**Prompt Inspector** - Original; - Adaptation; - Final provider
prompt; - reference counts/kinds; - copy final prompt; - без
keys/auth/image bytes.

### Не відновлено

Повний оригінальний prompt `f3380555` відсутній. Аудитувати цей пункт
через current implementation/tests/changelog і позначити невідомі
критерії окремо.

------------------------------------------------------------------------

# Cross-cutting requirements, які мають пріоритет під час аудиту

## 1. Реальний пристрій важливіший за старий DONE

Якщо automated tests зелені, але користувач відтворив баг на телефоні
--- задача не DONE.

## 2. UI order ≠ database order ≠ LLM history order

`reverseLayout` або інша UI-техніка не повинна перевертати semantic
history, що надсилається моделі.

## 3. STOP означає реальне cancellation

UI flag недостатній. Cancellation має пройти до coroutine/provider
HTTP/SSE request і не дозволити late chunks/state resurrection.

## 4. Character identity reference має реально дійти до provider

Reference у Room/diagnostics недостатній. Для identity-required
generation потрібен compatible route і фактичний reference transport.
Якщо compatible route немає --- explicit error, не випадкова інша
людина.

## 5. Image model parameters capability-aware

Не надсилати глобальні unsupported defaults на кшталт `resolution=2K`.
Capability залежить від model + provider route.

## 6. NEW SCENE ≠ CONTINUE SCENE

Новий neutral image request не повинен успадковувати irrelevant старий
scene/adult/blocked prompt. Canonical identity при цьому зберігається.

## 7. Provider moderation не обходити

Не rephrase/provider-hop для обходу policy. Виправляти лише помилки
власного prompt/context compilation.

## 8. Search ≠ Fetch

Search result не вважати прочитаним source. Research pipeline має
розрізняти discovery та actual fetch/extraction.

## 9. Process death

Не намагатися заборонити Android killing. Persist + reconcile. Якщо
remote job неможливо resume --- terminal interrupted state + Retry.

## 10. Performance

Не заявляти «прискорено» без вимірювання. Відділяти FlaK overhead від
provider latency.

------------------------------------------------------------------------

# Порядок аудиту

Після поточних пріоритетних задач:

1.  #16 --- завершити ledger reconciliation.
2.  #17--#33 --- пройти по черзі.
3.  Для кожної:
    -   знайти відповідні commits/classes/tests;
    -   зіставити з цим файлом + `TASKS.md` + `CHANGELOG.md` +
        `README.md`;
    -   виправити фактичні gaps;
    -   запустити релевантні tests;
    -   оновити status у `TASKS.md`.
4.  Не блокувати весь backlog через один `UNRESOLVED_REQUIREMENT`:
    зафіксувати його і перейти до наступного перевірюваного пункту.
5.  Не просити користувача повторно надавати вимоги, які вже є в
    repository documents.
6.  Якщо бракує саме оригінального acceptance criterion і його неможливо
    відновити --- чітко записати це в ledger.

# Provenance / межі відновлення

Цей файл реконструйований із доступного Master Task Ledger,
CHANGELOG/README та збереженого контексту попередніх FlaK-сесій.

Найкраще відновлені блоки: - #16; - #18; - #19; - #20; - #25; - #26; -
#29; - #30; - #31; - #32.

Частково відновлені: - #17; - #21; - #22; - #23; - #24; - #27; - #28; -
#33.

Для частково відновлених блоків Claude Code НЕ повинен вигадувати
відсутні деталі.
