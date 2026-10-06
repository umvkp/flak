# Поточний стан — FlaK 2.0.0-RC-7 (2026-10-06)

- `version.properties`: `2.0.0-rc.7` / 67. Повний прогін 992/992. APK SHA-256 `1b56aa7f2d767bd9bee12ba991a2f55961263a0fcfacffd5fe36a87ca7e804b3`, GriM v2. Встановлено на Pixel 10 поверх даних.
- Режим асистента й веб-навчання тепер лише доповнюють персонажа: ON = OFF + факти про можливості + релевантні знання. Блок `## Capabilities` не може містити вказівок про голос, тон, характер, почуття чи стосунки; це перевіряє `CharacterWebTest`.
  - Модель без tool calling на OpenRouter шукає лише на репліку, яка про це просить.
  - Перевірка на Pixel 10 (ERNIE, DeepSeek, Trinity): `docs/RC7_VOICE_VERIFICATION.md`.
- Тестові дані:
  - персонаж «Юлія (тест)» з 12 тестовими чатами (копія Юлії для перевірки голосу);
  - тестові дані з RC4–RC6 (нижче).

  Прибирати лише за згодою користувача. У самої Юлії режим асистента й веб-навчання вимкнені, як було.

# Попередній стан — FlaK 2.0.0-RC-6 (2026-10-06)

- `version.properties`: `2.0.0-rc.6` / 66. Повний прогін 989/989. APK `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.6/`, SHA-256 `6e09f4423ba9e222204bf05d7274e689e45f1f6561d77d80e663d87d8c2f56b7`, GriM v2. Встановлено на Pixel 10 поверх даних (міграції Room 22→24 пройшли).
- Device-перевірка Web, режиму асистента й веб-навчання на Юлії з реальними викликами OpenRouter: `docs/RC4_VERIFICATION.md`. Сценарії: звичайна розмова, складна задача з кількома пошуками, особиста розмова, веб-навчання, повторне використання знання.
  - Знайдено й виправлено два дефекти: RC5 — плагін OpenRouter `web` виводив персонажа з ролі; RC6 — веб-навчання зберігало сміття.
  - У чаті персонажа модель з tool calling шукає через `openrouter:web_search` (`webAsTool`); модель без tool calling отримує плагін із `CHARACTER_WEB_PROMPT`.
  - Межа приватності на пристрої не перевірялася: у сценаріях не було вихідних даних.
- Тестові дані: два нові тестові чати з Юлією; 6 зайвих записів у її «Набутих знаннях», збережених до виправлення. Видаляти лише за згодою користувача. Режим асистента й веб-навчання в профілі Юлії повернуто у вимкнений стан, як було до тесту.

# Попередній стан — FlaK 2.0.0-RC-3 (2026-10-06)

- `version.properties`: `2.0.0-rc.3` / 63, код `e203f9e`. Повний прогін тестів 945/945.
- APK: `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.3/`, SHA-256 `6b5ba64548ba7409ea9cab7a7df91f65a849fadaa7c9c4dfd9374c0770458499`. Встановлено на Pixel 10 поверх даних.
- Візуальний аудит: `docs/VISUAL_AUDIT_2_0.md`. Правила, яких слід дотримуватися:
  - текст і компактні елементи керування стоять на `ListTextInset`;
  - підписи груп — лише `SectionLabel`;
  - рядки з перемикачем — лише `FlakSwitchRow`;
  - вкладені поверхні в бульбашці — `ChatSurfaceTokens.nestedSurface()`;
  - назва моделі — `CatalogEntry.displayName`;
  - Markdown-блоки ділить `proseBlocks`.
- Виконано: A1–A5, B1–B2, C1–C3, D2 (RC1→RC3), візуальний аудит. Відкрито: D1 (функціональний аудит: розділи, перелічені в `docs/DEVICE_AUDIT_2_0.md`), D3 (назва й опис PR #1), E1.
- Тестові дані на Pixel 10: персонаж «Тест Аудит», агент «Тест Агент», тестові чати, будильник на 10:00 (можливо, два). Прибирати лише за згодою користувача. Тестувати device actions лише будильником на 10:00, таймери не запускати.

# Попередній стан — FlaK 2.0.0-RC-2 (2026-10-06)

- `version.properties`: `2.0.0-rc.2` / 62. Код `3b540a0`. Повний прогін тестів 943/943.
- APK: `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.2/`, SHA-256 `9e15f29181b2f82b1fb7ab472313df2b3ffc510bd2392e0437f5b99da5c12a12`. Встановлено на Pixel 10 поверх даних.
- C3 і аудит анімацій виконано (`docs/RC2_0_1_VERIFICATION.md`). Відкрито: D1 (решта аудиту), D3 (опис PR), E1.
- Будильники й таймери тестувати лише будильником на 10:00 (вимога користувача: таймери будять людей). Тестові дані на пристрої: персонаж «Тест Аудит», агент «Тест Агент», будильник 10:00.

# Попередній стан — FlaK 2.0.0-RC-1 (2026-10-06)

- `version.properties`: `2.0.0-rc.1` / 61. Код — `2baf645` + документація. Повний прогін на Mac (JDK 21): **941/941**.
- Підписаний APK (GriM v2): `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-2.0.0-rc.1/`, SHA-256 `d745443aaa876f54dbdcf1bc970709dc096382bcc06a7faf333131167a156841`, mapping і `SHA256SUMS.txt` поруч. Встановлено на Pixel 10 через `adb install -r`, дані збережено. Деталі в `docs/RC2_0_1_VERIFICATION.md`.
- Далі: C3 і D1 (device-аудит) на цьому APK → виправлення (за потреби 2.0.0-rc.2) → назва й опис PR #1 (D3) → E1.

# Попередня передача — робочий план 2.0 (код `2baf645`, документація до `b49d1aa`, 2026-10-06)

> **Оновлення 2026-10-06 (хмарне середовище):** E1-частково виконано — повний прогін на `532d13a` (код `2baf645`): 941 тест, 936 PASS у загальному прогоні (`ChatBranchTest.aTypedCancellation…` і три `AppUiTest` нестабільні під навантаженням 4-ядерного контейнера й окремо проходять; `ImageSpeedBenchmarkTest` падає лише там). Повністю зелений прогін ще потрібен. D3 більше не блокується відсутністю `gh`: [PR #1](https://github.com/umvkp/flak/pull/1) `claude/laughing-mendel-j7bwnn` → `main` уже відкритий; після D2 оновити його назву й опис. Гілка `claude/rc11-release-device-check-4db31f` лишилась на `2baf645` (без документаційних комітів `532d13a`, `b49d1aa` і пізніших) — робоча гілка `claude/laughing-mendel-j7bwnn`. Наступне — C3, D1, D2 на Mac з Pixel 10 і ключем GriM v2.

**Починати тут.**
- Репозиторій `umvkp/flak`, робоча гілка **`claude/laughing-mendel-j7bwnn`**. Гілка `claude/rc11-release-device-check-4db31f` вказує на `2baf645` (той самий код, без пізніших документаційних комітів).
- База — `origin/main` `509f555`.
- Код-стан: коміт **`2baf64590a4d183b0e0b7ee9460b881007a48a9c`** (цей handoff — лише документація поверх нього).
- Робочий план із чекбоксами — `plan.md` → «Робочий план (2026-10-05)». Виконувати послідовно; спершу весь код, а device-аудит один раз наприкінці (вимога користувача).

## Що зроблено (від RC12 `5234984` до `2baf645`)

| Коміт | Що |
| --- | --- |
| `76b80b7` | Документація архітектури контексту (`docs/CONTEXT_ARCHITECTURE.md`) і `docs/RC12_VERIFICATION.md`. |
| `2c9fe2b`, `ea79c15` | Retrieval пам'яті та файлів проєкту для коротких follow-up (`retrievalQuery`). Budget-aware `TokenBudget.fit`: текст поточного запиту завжди повний, великі вкладення стають релевантними уривками (`DocumentExcerpt`), 4 останні ходи більше не додаються примусово. |
| `f212400` | Виправлення частини device-аудиту: зайвий параметр у чернетці студії зображень; відео з Бібліотеки → системний програвач; a11y виділення в Бібліотеці; аватар персонажа та іконка проєкту в пілюлі; plurals «чат»; нейтральне «%s на зв’язку» для персонажа; Compose-тест «18+». |
| `0da99a5` | **A1–A3.** Персонаж завжди в ролі, без технічних уточнень. Голі follow-up («так/давай/ок/добре/зай/скидай») підтверджують медіа лише як відповідь на власний свіжий запит користувача. Пропозиція персонажа ніколи не стає pending. При вимкненому «Фото» немає media routing і визначення моделі. Недоступний генератор → відповідь у ролі замість картки провайдера чи моделі. |
| `91699d0` | **A4.** Нормалізація відповідей reasoning-моделей OpenRouter (Trinity Large Thinking): content parts, `message` поряд із порожнім `delta`, відповідь після `</think>`; reasoning не показується. |
| `af4f132` | **A5.** Confirmation pipeline device actions: `PENDING` до рішення, `CANCELLED` лише після явного «Скасувати», помилка показу UI — внутрішня помилка, модель отримує нейтральний факт (`ActionResult.forModel`); локалізовані статуси; sheet закривається лише кнопками. |
| `1fc3407` | Персонаж отримує лише мінімальну capability «зараз не можеш надіслати фото/відео»; device-результати A2–A5. |
| `948d286` | **B1.** «Модель чату» першим пунктом в «Інструментах» (наявний per-chat вибір текстової моделі). |
| `2baf645` | **C1–C2.** Єдина дизайн-система меню `ui/components/FlakMenus.kt` (`FlakDropdownMenu`, `FlakMenuItem`, `FlakMenuDivider`, `FlakSheetTitle`, `FlakSheetRow`, `FlakMenuTokens`). Усі 18 sheets → `FlakBottomSheet`, усі 18 dropdown → `FlakDropdownMenu`. Меню ⋮ і повідомлень згруповано, небезпечні дії окремо, активний стан видно. |

## Тести та збірки

- Повний JVM/Robolectric набір на `1fc3407`: **939/939**. Після C1–C2 (до останнього нового тесту): **940/940**. `ChatSurfaceRc6Test` на `2baf645`: 12/12. На `532d13a` (той самий код) повний хмарний прогін виявив 941 тест: 936 PASS у загальному прогоні, чотири нестабільні тести пройшли окремо, таймінговий бенчмарк у 4-ядерному контейнері падає. Це часткова перевірка E1, не повністю зелений прогін; деталі в `plan.md`.
- Команда: `export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home && ./gradlew --no-daemon :app:testDebugUnitTest --continue`. Robolectric `sdk=36` потребує **JDK 21**; `local.properties`: `sdk.dir=/Users/grim/Library/Android/sdk`.
- Release: `source ~/.config/flak/signing/signing.env && ./gradlew --no-daemon :app:assembleRelease` (ключ GriM v2, cert `ca144524…f8a4`). Перевірка: `build-tools/37.0.0/apksigner verify --print-certs` (потрібен JDK у PATH), `aapt dump badging`.
- `version.properties`: досі `1.0.0-rc.12` / 60. Останній розповсюджуваний APK — RC12 з `5234984` (SHA-256 `20476295…b81d3`). На Pixel 10 зараз стоять проміжні audit-збірки з HEAD із тим самим versionCode 60; вони не для розповсюдження.

## Що лишилось (по порядку, деталі в `plan.md`)

1. ~~**E1-частково:** повний прогін тестів на `2baf645`~~ — виконано 2026-10-06: 941 тест, кодових дефектів немає (див. оновлення вгорі).
2. **C3:** device — повний цикл device actions для звичайного чату, Персонажа й Агента (request → confirmation → confirm/cancel → execution → result) і візуальна перевірка нових меню.
3. **D1:** завершити `docs/DEVICE_AUDIT_2_0.md` (зараз пройдено cold start, drawer, пошук, «Зображення», Бібліотеку, «Проєкти» й частину «Персонажів»). Решта: вкладки персонажа «Зовнішність», «Фото», «Відео», «Стан», «Чати», «Голос»; створення та імпорт персонажа; «Агенти»; Deep Research; усі розділи «Налаштувань»; «Використання»; «Конектори»; меню, інструменти, вкладення й голос у чаті; сповіщення; app lock. Кожен пункт повинен мати статус PASS / FIXED / BLOCKED / NOT APPLICABLE.
4. **D2:** FlaK **2.0 RC1** (`2.0.0-rc.1`, новий versionCode > 60) — тести, release build, підпис, SHA-256, повне оновлення документації — лише якщо після D1 немає критичних проблем.
5. **D3:** PR у `main` уже відкритий — [PR #1](https://github.com/umvkp/flak/pull/1) (перевірено 2026-10-06 через GitHub). Після D2 оновити назву й опис під 2.0 RC1.
6. **E1:** фінальна звірка плану.

## Важливі рішення (не ламати)

- Контекст: compaction за замовчуванням; без розриву між summary й сирою історією. Retrieval для follow-up — лише вхід пошуку, не текст для моделі. Див. `docs/CONTEXT_ARCHITECTURE.md`.
- Персонаж: не виходить з ролі; media routing і блокування — детерміновано в коді. Моделі передається лише capability «може/не може зараз надіслати фото/відео», без провайдерів, модулів чи помилок. Ці стани не маскувати промптами.
- Голий follow-up підтверджує медіа лише тоді, коли попередній хід користувача явно просив медіа і запит ще чекає (blocked proposal, rejected photo, недоставлений запит користувача). Автономні фото — окрема opt-in можливість персонажа.
- Device actions: модель не імітує підтвердження; «готово» — лише після фактичного результату tool. Логи `ACTION_CONFIRMATION_REQUESTED/CONFIRMED/DECLINED/UNAVAILABLE/TIMEOUT`.
- «18+» у списку моделей — лише за явними metadata (`adult`/`nsfw`/`is_nsfw`/`content_rating`/`tags`). OpenRouter такої ознаки не публікує (є тільки `top_provider.is_moderated`, і це не заява про 18+).
- Меню: нові меню й sheets будувати лише на `FlakMenus.kt` / `FlakBottomSheet`.

## Відомі обмеження

- Лексичний пошук по файлах проєкту без embeddings не знаходить англійський файл за українським запитом.
- Back із чату закриває застосунок, бо чат — кореневий екран; так само після пошуку, Бібліотеки і «Чат у проєкті».
- Модель персонажа може сама вигадати пояснення (наприклад, «камера не працює»). Це поведінка моделі; маршрутизація при цьому детермінована й без медіа-запитів.
- Борг локалізації: ≥272 захардкоджених UI-рядків (наприклад, «63 символів» у файлах проєкту).
- A3 на пристрої перевірено лише з вимкненим «Фото»: користувач не дозволив перемикати його налаштування модулів.

## Стан пристрою (Pixel 10 `58051FDCR006GM`) — не змінювати без дозволу

- **Налаштування користувача:** «Аудіо» вимкнено, «Фото» вимкнено, «Відео» увімкнено. Модулі не перемикати. Глобальна модель зображень — «Не вибрано».
- **Що лишилося після тестів:**
  - **системний будильник на 06:00** (з тесту A5);
  - персонаж-копія «Юлія · копія»;
  - кілька тестових чатів із Юлією;
  - тестовий проєкт видалено;
  - дві копії фото в `Pictures/FlaK`;
  - `Download/audit-notes.md` і `Download/FlaK-Аудит FlaK · копія.zip`.

  Прибирати лише за згодою користувача.
- Основний довгий чат «Юлія» — приватна розмова користувача; тестові повідомлення туди не надсилати.
- Для кирилиці через adb: ADB Keyboard (`am broadcast -p com.android.adbkeyboard -a ADB_INPUT_B64`); після тесту повернути Gboard. Платні live-виклики — мінімально.

# Попередня передача — RC12, аудит контексту (2026-10-05)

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
