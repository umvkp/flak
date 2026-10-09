# FlaK — архітектура

Один Gradle-модуль `app`, Kotlin + Jetpack Compose, Hilt, Room (поточна схема v25), DataStore, WorkManager, OkHttp. Source — `2.0.0-rc.12`/code 72 (останній перевірений на Pixel 10 APK — `2.0.0-rc.10`/70); технічний аудит — `docs/AUDIT_2_0.md`. `MainActivity` — `singleTop`, єдиний екземпляр. Позиції персонажа (`StanceBook`, `ContinuityEngine`) — спільний конвеєр для всіх персонажів (`docs/CHARACTER_PIPELINE_AUDIT.md`). Можливості персонажа (`CharacterCapabilities`, `WebAccess`, `ToolPrivacyBoundary`) і веб-знання (`CharacterKnowledge`, `CharacterWebLearning`) лише доповнюють персонажа: блок можливостей містить тільки факти, а не вказівки щодо голосу чи стосунків (`docs/RC7_VOICE_VERIFICATION.md`). Архітектуру контексту описано в `docs/CONTEXT_ARCHITECTURE.md`. Спільні UI-правила: меню й панелі — `ui/components/FlakMenus.kt` і `FlakBottomSheet`; лівий край екранів-списків — `ListTextInset`, `SectionLabel`, `FlakSwitchRow` (`ui/components/Components.kt`); геометрія чату — `ChatSurfaceTokens`.

## Шари

| Пакет | Відповідальність |
|---|---|
| `data/` | Room-сутності й DAO (`LumaDao`, `CharacterDao`, `MemoryDao`, `RunDao`, `VisualDao`, `ResearchDao`), міграції 1→24, DataStore `Preferences`, Keystore `Credentials`, резервні копії (`Backup`, `BackupRestore`). |
| `network/` | `ProviderClient`: нормалізація OpenAI-сумісних, Anthropic і OpenRouter API, SSE, генерація/редагування зображень, маскування секретів у діагностиці. |
| `domain/context/` | `ConversationResolver` → `ConversationScope` (Main / Project / Agent / Character / Orphaned) за типом і власником чату; `ContextAssembler` будує запит лише з даних цього scope; `ModelResolver`: чат → власник → проєкт → глобально. Контекст персонажа розділений на секції: media-секції (PHOTO_BEHAVIOR/VISUAL_IDENTITY/IMAGE_STYLE/IMAGE_RULES) ніколи не входять у chat-хід (photo pipeline читає їх з entity), незмінне persona-ядро завжди присутнє, довгі ситуативні секції підтягуються за релевантністю до ходу (`PartKind.CHARACTER_RELEVANT`, короткі ≤240 символів — завжди). «Local time» живе в state-частині, тож префікс системного промпта стабільний між ходами (provider automatic prefix caching). `ContextReport` несе внесок токенів по категоріях (`sections`) і `historyTokens`. |
| `domain/ChatEngine` | Одна відповідь: scope → мультимодальна маршрутизація → контекст → стрім провайдера → цикл інструментів → збереження → фонова безперервність. `RequestTrace` — таймінги етапів і переходи станів однієї відповіді. Прямий image-хід класифікує policy-hold (`not_sent`) як `ErrorKind.PhotoPolicyHold` з чесною причиною, а не як EmptyResponse; автономний tool-виклик передає hold моделі як результат рішення (`AUTONOMOUS_PHOTO_HELD` у телеметрії). |
| `domain/visual/` | `MultimodalIntentRouter` (текст vs зображення, з урахуванням контексту чату й прикріплених фото), `VisualEngine` (бриф із розмови, `VisualContext`, референти, знімки `VisualSnapshot`), `ImagePromptCompiler`; `Fidelity.kt` — `ExplicitAttributes`, `ReferenceModes`, `ReferenceBrief`, `AttributeLock` (джерела USER > REFERENCE > STORED, «не показувати»), `FidelityMode`; `Adaptation.kt` — `PromptAdapter` (Off/Safe/Strong, одна чіткіша спроба після відмови) і `Signals`; `Generate.kt` — `generateAdapted` і debug-журнал `FlaK/Image`. Резолвер референтів: описовий запит без збігів — це бажане НОВЕ фото (не вказівник), демонстративні вказівники фейлять голосно; fieldSource падає на token-scoring перед помилкою. Автономне фото (tool-виклик під час звичайного текстового ходу) резолвить референси без тексту користувача. `PhotoOfferConsent` — обмежений fallback згоди на живий офер, тільки коли semantic decision недоступна. Телеметрія стану оферу: `PHOTO_OFFER_STORED/CONSUMED/REJECTED/EXPIRED`. |
| `domain/character/` | Персонажі: стан, пам’ять, безперервність, `CharacterPhotos` (identity lock за канонічними референсами, сцена на рівні чату), перевірка якості. Transport-ліміти референсів кидають `ReferenceTransportFailed` («Референс не передано»), а не «зображення не знайдено». |
| `domain/research/` | Deep Research: `ResearchEngine` (PLAN→QUERIES→SEARCH→READ→ANALYZE→GAPS→SYNTH→VALIDATE з чекпойнтом), web fetcher із SSRF-захистом, перевірка цитат, `ResearchTools` для агентів. |
| `domain/android/` | Дії на пристрої з валідацією аргументів і підтвердженням; чесні статуси (виконано / відкрито UI / відмовлено). |
| `ui/` | Compose-екрани; `adaptive/` — класи розмірів вікна, двопанельні макети, ширини читабельних колонок. |

Після початкового RC7: композер зберігає той самий `BasicTextField` після Send; Chat Settings ховається до відкриття Model Picker; фінальний image prompt показує фактично надісланий текст у прокручуваній області. Каталог моделей нормалізує додаткові Video/18+ метадані, а застарілий video cache оновлюється один раз. `AppLanguageSettings` задає явний вибір en/uk/ru або системну мову, проте повний перенос видимих текстів у ресурси ще відкритий.

## Ізоляція контексту

Контекст запиту визначається лише `ConversationScope`. Проєкт не бачить чужих файлів; агент і персонаж — лише свою пам’ять, канон і проєкт; візуальний контекст і сцена персонажа прив’язані до конкретного чату (`VisualState`, каскадне видалення з чатом). Інструменти Deep Research для агента бачать лише дослідження свого чату або свого проєкту.

## Мультимодальний потік

```
повідомлення → ConversationScope → MultimodalIntentRouter
  ├─ TEXT → текстова модель (+ інструмент generate_image / generate_character_image)
  └─ впевнений запит на зображення → VisualEngine
       ├─ звичайне: бриф із розмови → VisualContext (PRESERVE + CHANGE) → модель зображень
       └─ персонаж: сцена чату → CharacterPhotos (identity: лише власні референси; попередній кадр — тільки сцена)
  → повідомлення з зображенням + VisualSnapshot + оновлений VisualState
```

Точність за референсом і адаптація запиту:

```
останній запит ─ ExplicitAttributes (одяг/колір, сцена, світло, кадр, предмети, «замість…» → avoid)
прикріплене фото ─ ReferenceModes (identity/outfit/scene/pose/style) ─ ReferenceBrief (vision-модель, без опису обличчя)
збережена сцена чату ─ StoredScene
  → AttributeLock.build: USER > REFERENCE > STORED; настрій → лише вираз обличчя; застарілі деталі → «Do not show»
  → промпт (CharacterPhotos / VisualEngine) + фото користувача як референс з легендою
  → generateAdapted: PromptAdapter.adapt(mode) → провайдер
       └─ відмова за правилами провайдера → PromptAdapter.afterBlock (≤ 1 раз, лише неоднозначне слово стилю,
          «чуттєве» — лише для явно дорослого, ніколи для можливого неповнолітнього чи explicit) → провайдер → інакше одна картка
```

## Стан відповіді

```
Preparing → Connecting (callStart … connectionAcquired; «Надсилаю вкладення…» для великих тіл)
          → Thinking (запит надіслано, чекаємо перший токен; reasoning-події теж тут)
          → Streaming (перший текстовий токен; запис у Room: перший шматок одразу, далі ≤ 1/50 мс з обов’язковим хвостовим записом)
          → Completed | ToolRunning → … | Failed | Cancelled
```

Етапи транспорту приходять із OkHttp `EventListener` (`NetworkStages`) як `StreamEvent.Network`; перший байт тіла — із SSE-читача. `RequestTrace` зберігає таймінги в `meta.timings` і переходи в `meta.states`.

## Фонове виконання

```
дія користувача (FlaK видимий)
  → ChatEngine.generate: GenerationJob (Room) + RunningJob → GenerationRuntime.begin → startForegroundService(GenerationService, dataSync)
  → запит живе в application-scope корутині рушія (не ViewModel/Activity/Composable); UI лише спостерігає Message + GenerationJob
  → стани: QUEUED → CONNECTING → (WAITING_NETWORK ↺ 2/5/10 с) → GENERATING → COMPLETED | FAILED | CANCELLED
  → finishJob: FlaK видимий → лише стан у чаті; у фоні → одне сповіщення (Notifications.RESULTS) → MainActivity(OPEN_CHAT) → Session.openAt(chat, message)
  → немає активних завдань → сервіс знімає foreground і зупиняється
новий процес → reconcileInterrupted(): незавершені завдання старого процесу → INTERRUPTED («Генерацію перервано» + Повторити), без повторного надсилання
```

Для синхронної генерації зображення запит до провайдера може бути одним довгим HTTP-запитом без ID віддаленого завдання; автоматичний повтор після смерті процесу міг би двічі створити платну генерацію. Відео має окремий асинхронний OpenRouter create/poll/content шлях: відомий remote job ID можна опитувати знову, але неоднозначний create не повторюється автоматично. Deep Research має чекпойнти й відновлюється з WorkManager.

### Ініціативні повідомлення (експериментально)

`ProactiveScheduler` тримає одну унікальну роботу `proactive-messages` (WorkManager, `NetworkType.CONNECTED`, затримка 40–110 хв); кожен `ProactiveWorker` робить один `ProactiveMessenger.runOnce` і ставить наступну, поки функція активна. `LumaApplication` синхронізує розклад на старті; налаштування — при кожній зміні. `ProactivePolicy` (без моделі) відсіює: тихі години, ліміти, паузу за автономністю, «нещодавно вирішував». Далі один текстовий запит персонажа; `[SKIP]` — нічого. Пам'ять і стан цей хід не пише.

Обмеження без сервера: Doze, App Standby buckets і примусова зупинка застосунку відкладають або зупиняють WorkManager; точний час і гарантована доставка потребують push (FCM) і серверного планувальника, який мав би ключі провайдера або власний — свідомо не зроблено. Тому функція «може написати», а не «напише в N годин».

## Політика вмісту

Застосунок не додає модерації, класифікаторів чи прихованих системних промптів, що змінюють намір. Повідомлення в чаті надсилаються дослівно; відмови й помилки провайдера показуються як є. Для запитів на зображення діє налаштовувана «Адаптація запиту» (типово «Безпечно»): лише уточнення неоднозначних слів стилю зі збереженням усіх явних атрибутів, а після відмови провайдера — не більше однієї чіткішої, нерозвідвертої спроби з тим самим змістом. Вона нічого не блокує і не призначена для обходу правил провайдера: explicit-вміст і все, що може стосуватися неповнолітніх, не переформульовується й не повторюється. Службові запити (бриф для зображення, опис референсу, сцена персонажа, пам’ять, дослідження) і початковий/адаптований промпт видно в інспекторах відповіді.

## Сумісність з Android

Регулярні вирази на пристрої виконує ICU, а в Robolectric-тестах — JVM. Прапорець `(?U)` працює на JVM, але падає на Android; тест `RegexDumpTest.onlyAndroidCompatibleInlineFlags` і `tools/apk_regex_check.py` (перевіряє готовий APK через ICU4C) не дають цьому повторитися.
