# Тестування

**Стан передачі 2026-10-04:** для Google Docs `GoogleSheetsApiTest` пройшов **5/5** (MockWebServer). Повний suite поточного HEAD — **812/812 PASS**, 0 failures/errors/skips; окремий `:app:lintDebug` — 0 errors, 992 warnings, 2 hints; `:app:assembleDebug` PASS. Pixel smoke ще потрібно провести; попередні числа нижче стосуються старіших зрізів source. На Pixel 10 встановлено старий підписаний RC7/code 55. Див. `HANDOFF.md` і `plan.md`.

Поточний source-стан `1.0.0-rc.7` після `d0c7923`: `:app:compileDebugKotlin` успішно, `:app:testDebugUnitTest` — **783 тести, 0 failures/errors** (JDK 21, offline). Є попередження Android SDK XML schema й annotation processor, не нові помилки Kotlin у зміненому коді. Ці тести не підтверджують фактичну IME-анімацію, плавність Model Picker, live-провайдерів або dark/light QA на Pixel 10; пристрій був відсутній в ADB. Раніше підписаний RC7 APK не включає ці source-виправлення. Деталі — `docs/RC7_VERIFICATION.md`.

Запускайте Gradle з JDK 21: Robolectric для API 36 не запускається на JDK 17. Ціль Java/Kotlin застосунку залишається 17.

```
./gradlew :app:testDebugUnitTest          # JVM + Robolectric (Room, Compose UI, HTTPS MockWebServer)
./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true   # + скріншоти в app/build/screens
./gradlew :app:lintDebug
./gradlew :app:assembleRelease
python3 tools/apk_regex_check.py app/build/outputs/apk/release/app-release.apk   # регулярки через ICU4C (як на Android)
python3 tools/icu_literals.py            # усі regex-літерали з вихідників через ICU4C
```

| Набір | Що перевіряє |
|---|---|
| `ProtocolTest`, `ChatProtocolTest` | Нормалізація провайдерів, SSE, маскування ключів, Markdown-блоки. |
| `ContextIsolationTest` | Реальні HTTP-тіла запитів: жоден секрет не перетікає між типами чатів. |
| `CharacterEngineTest`, `CharacterSuiteTest` | Стан, пам’ять після довгої розмови, канон, фото персонажа, повтор після збою. |
| `VisualRouterTest` | Матриця фраз: текст vs зображення, продовження, редагування, фото персонажа, RAW як стиль. |
| `VisualEngineTest` | Через рушій і HTTPS: identity lock, сцена з розмови, логотип із контексту, відсутність витоку між чатами, відсутня модель зображень. |
| `ResearchEngineTest` | Deep Research на фейкових пошуку/сторінках/моделі: дублікати, першоджерела, вигадані цитати, суперечності, невалідні цитати. |
| `ResearchToolsTest` | Інструменти дослідження агента в межах чату/проєкту. |
| `CleanupTest` | Кожна дія «Очистки» видаляє лише свій клас сутностей; канон, інструкції, ключі лишаються. |
| `MigrationTest` | Міграції зі схем 1, 4, 5, 6 до поточної (v9) на експортованих схемах Room. |
| `BackupTest`, `OwnersTest`, `AndroidActionsTest` | Резервні копії, дублювання/експорт власників, дії на пристрої. |
| `AppUiTest` | Compose UI: чат, моделі, проєкти, агенти, персонажі, зображення, налаштування (зокрема «Адаптація запиту» й «Точність генерації»), композер не перекриває відповідь, «Міркую…» замість «Підключення…» під час очікування першого токена, клавіатура (IME-інсети), стабільна ширина чипа моделі, очистка. |
| `RegexDumpTest` | Лише сумісні з Android прапорці regex; дамп для перевірки через ICU. |
| `MultimodalPayloadTest` | Зображення завжди image-частини (Gemini-compat, Anthropic), 10 зображень у порядку, справжній MIME за байтами, зменшення великих, файли як текстові частини, модель без vision → відмова, референси персонажа. |
| `NetworkFailureTest` | DNS-збій під час генерації зображення → одна помилка категорії «немає з’єднання» (операція — зображення); Retry на місці після відновлення мережі; недоступний хост зображень у виклику інструмента завершує хід однією помилкою; Stop під час Retry. |
| `BackgroundExecutionTest` | Один запит = один `GenerationJob`; foreground-сервіс і постійне сповіщення з «Скасувати»; у фоні рівно одне сповіщення (успіх або причина збою) з переходом у правильний чат; у foreground — жодного; відмова в дозволі; скасування зі сповіщення; відновлення після смерті процесу; автоповтор при короткій втраті мережі та його межа. |
| `StreamingStateTest` | Стан відповіді через реальні рушій, OkHttp і SSE на HTTPS MockWebServer: модель думає до першого токена → «Thinking», а не «Connecting»; заголовки лише з першим токеном; keep-alive коментарі — активність, не текст; шматок і пауза — текст видно одразу; 10 однакових запитів — однакова послідовність станів і поступовий текст; чат персонажа — та сама машина станів; таймінги в `meta.timings`. |
| `PromptFidelityTest` | Явні атрибути з останнього запиту (одяг/колір/рукави, сцена, світло, кадр, предмети, «замість…»), режими референсу, пріоритети lock (запит > референс > збережена сцена), Off/Safe/Strong, консервативні сигнали віку, правило однієї повторної спроби. |
| `ReferenceFidelityTest` | Регресії A–D через рушій і HTTPS (фото кухні → кухня, денне світло, майка, чашка; майка замість светра; диван → кухня; чашка лишається), фото користувача йде моделі зображень, старі деталі — у «Do not show»; відмова провайдера → одна чіткіша спроба для явно дорослого суб’єкта; Off і без явного дорослого — без переписування й повтору; друга відмова — одна картка; референс у звичайному чаті. |
| `CharacterFilesTest` | Референсні файли персонажа: тип за байтами, назва/розмір, відмова з поясненням, заміна/видалення; текст як довідковий контекст після інструкцій, фото як image-частини; документи не стають фото-референсами. |

Життєвий цикл Android у тестах моделюється Robolectric (`ActivityScenario.moveToState(CREATED)` = Home, shadow `NotificationManager`, `PendingIntent`, `Robolectric.buildService`, прямий виклик `reconcileInterrupted()` = новий процес). Мережеві збої — детерміновано через резолвер тестового HTTPS-клієнта (`TestServer.networkDown`, `downHosts`, `lookupFailures`), з повідомленням як на Android («Unable to resolve host …»).

Не автоматизовано (потрібен реальний пристрій): фонова матриця B1–B13, Macrobenchmark / Baseline Profile, плавність анімації, TalkBack, шрифт 200 %, реальна клавіатура (у тестах — IME-інсети), MediaStore на пристрої, реальні провайдери (Gemini, відмови модерації, що саме малює модель зображень). Див. `docs/QA_CHECKLIST.md`.
