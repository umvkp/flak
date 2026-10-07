# Тестування

**Поточний стан (2026-10-07, `2.0.0-rc.10`):** повний JVM/Robolectric suite — **1049/1049** (JDK 21). Нові тести:
- RC10:
  - `RefusalContinuityTest`: відмова голосом персонажа проти профілю; очищені позиції не повертаються;
  - `AppUiTest`: `oneOpenChatIsOneBackStepForPlainCharacterAndAgentChats`, `clearingACharactersPositionsKeepsEverythingElse`, `clearWebLearningAsksFirstAndKeepsEverythingElse`;
  - `CleanupTest.clearWebLearningRemovesOnlyLearnedKnowledge`.
- Після RC10 (лише source, 1050/1050): `RefusalContinuityTest.aClearedPositionIsNotRebornFromARepliesItShapedBeforeTheClear`.
- Раніше (RC8, 995/995): `CharacterContinuityTest` +2 про перефразовані позиції, `ContextIsolationTest.anOpenLoopDoesNotComeBackOnOneEverydayWord`.

Нові набори 2.0:
- `CharacterWebTest`: ON = OFF + факти на трьох типах моделей, Web тільки на запит для моделі без tool calling, серверний `openrouter:web_search`;
- `AssistantModeBehaviourTest`;
- `PrivacyBoundaryTest`;
- `WebLearningTest`;
- `LearnedKnowledgeUiTest`;
- `ChatProtocolTest` (server tool, `search_prompt`);
- `MigrationTest` 22→24.

Скриптовані моделі не бачать поведінки пошуку на боці провайдера, тож зміни Web і голосу перевіряйте ще й на пристрої (`docs/RC4_VERIFICATION.md`, `docs/RC7_VOICE_VERIFICATION.md`). Попередній стан — `2.0.0-rc.3`, 945/945.

Історичний стан нижче.

**Стан передачі 2026-10-05 (HEAD `1be333d`):** повний JVM/Robolectric suite — **857/857 PASS**, 0 failures/errors/skips; `:app:assembleDebug` PASS. Нові набори: `CharacterPipelineStabilizationTest` (12 сценаріїв photo-offer/автономного шляху/таксономії/ізоляції/оптимізації контексту), fieldSource-тести в `ImageReferentResolverTest`, оновлені stop/retry-тести в `BackgroundExecutionTest`/`AppUiTest`. Встановлений підписаний RC10 APK передує цій роботі; device- і live-перевірки відкриті. Див. `HANDOFF.md`, `plan.md`, `docs/CURRENT_AUDIT.md`.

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
| `CharacterEngineTest`, `CharacterSuiteTest` | Стан, пам’ять після довгої розмови, канон, фото персонажа, повтор після збою, policy-hold як рішення для моделі. |
| `CharacterPipelineStabilizationTest` | Photo-offer матриця (так/давай/парафраз/відмова/сторонній хід/fallback при недоступній класифікації), автономне фото без user-text reference resolution, missing/explicit reference, таксономія помилок (PHOTO_POLICY/EmptyResponse/CONTENT_POLICY), ізоляція чатів, оптимізація контексту з заміром токенів. |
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
