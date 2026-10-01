# Поточний аудит FlaK RC-16 — 2026-10-01

Це стан **поточного source**, а не заднім числом змінені результати старих APK. Історичні розділи `TASKS.md`, `CHANGELOG.md` і `RELEASE_NOTES.md` описують тодішні збірки. `version.properties` є джерелом версії. Pixel 10 підключений через ADB; RC-15 встановлено з оновленням поверх наявної версії. Для RC-16 жоден старий device PASS не переноситься автоматично.

| Вимога | Source / перевірка | Статус |
| --- | --- | --- |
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

## Верифікація

Поточний повний JVM/Robolectric suite: **711/711 PASS**, 0 failures/errors/skips. `lintDebug`: 0 errors, 65 warnings, 2 hints. Signed `assembleRelease` PASS. `apksigner` підтвердив V2 GriM cert SHA-256 `e6b51b05623d36ea0f26ad578c33cf7b9274b426b33624ce85c52c7cf4314f7b`; `aapt` підтвердив `dev.flak.ai`, `0.9.0-rc.16`, code 42. `adb install -r` поверх RC-15 успішний, Android бачить code 42; при спробі інтерактивного RC-16 smoke Pixel 10 був заблокований біометрією. Попередній Character text smoke — один фактичний RC-15 прогін на Pixel 10; він не підтверджує інші мережеві або візуальні сценарії.
