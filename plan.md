# FlaK — поточна черга та перевірений стан (2026-10-05)

Канонічні пріоритети всього проєкту — `DEVELOPMENT_PLAN.md`. Цей файл веде поточний релізний чекліст. Гілка `codex/ui-refactor-rc18`, HEAD `1be333d` («Stabilize character photo pipeline and optimize context»). `version.properties`: `1.0.0-rc.10` / code 58 — **не змінено**; нового підписаного APK ще немає. Встановлений на Pixel 10 підписаний RC10/code58 **передує всій поточній source-роботі** (порожній тап, 10-блоковий defect pass, стабілізація photo pipeline, оптимізація контексту). Докази RC10 — `docs/RC10_VERIFICATION.md`; поточний source-стан — `docs/CURRENT_AUDIT.md`.

## RC12 — аудит контексту (2026-10-05)

RC12 (`1.0.0-rc.12`/code 60, 2026-10-05): глобальний аудит контексту (`a26509d`). Типовою стала compaction (`SUMMARY_PLUS_RECENT`) без розриву між summary й сирою історією та з оновленням раз на 20 ходів; summary видаленої історії відкидається; зупинені відповіді й службові блоки не підсумовуються; відео стали runtime-фактами в історії; спогади датовані й упорядковані; відповідь після поточного запиту не ставиться перед ним. 896/896 тестів (`ContextPipelineTest` перевіряє тіло запиту mock-провайдера). Підписаний APK SHA-256 `204762950ca5e1542c758414dc73f6087b0b1114dbdb5422e6e935ab386b81d3` (з `5234984`, GriM v2, mapping поруч у `/Users/grim/Desktop/FLAK-GIT/releases/FlaK-1.0.0-rc.12/`), встановлено `adb install -r`. Pixel 10: summary з'являється з 2-го ходу, у сталому стані 0 відкинутих повідомлень, персонаж знає про надіслане відео, новий чат не бачить історії/summary іншого. Архітектура — `docs/CONTEXT_ARCHITECTURE.md`, докази — `docs/RC12_VERIFICATION.md`.

## RC11 — зібрано й перевірено на Pixel 10 (2026-10-05)

Підписаний `1.0.0-rc.11`/code 59 з `dbdfd13` (GriM v2), APK SHA-256 `9dce8b31ba98c1aeb08631400606f08146e08f5625fe8525ec7f5b3ea7b3fbf2`, встановлено `adb install -r` без очищення даних; 882/882 тестів. Результати, три device-фікси й відкриті пункти — `docs/RC11_VERIFICATION.md`.

## Source-стан перед RC11 — umvkp/flak (2026-10-05)

гілка `claude/laughing-mendel-j7bwnn` у `umvkp/flak` ([PR #1](https://github.com/umvkp/flak/pull/1)) поверх `origin/main` `509f555`: виправлено `imagePhase` race у Stop/Cancel (і для retry), `ChatEngine.run` розбито на фази (65 430 → 2 628 байт), тривалість відео йде параметром `duration`, retry медіа працює після зміни генератора, службові факти FlaK про медіа не потрапляють у мову персонажа, додано відео для персонажів (профіль «Відео», Room v22). Повний JVM/Robolectric прогін: 880 тестів, 877 PASS (1 таймінговий бенчмарк контейнера, 2 нестабільні UI-тести, що проходять окремо). `version.properties` — `1.0.0-rc.10`/code 58; нового підписаного APK немає. Деталі — `docs/CURRENT_AUDIT.md`.

## Перевірений source-стан на `1be333d` (локально, без device/live)

- Повний JVM/Robolectric прогін: **857 тестів, 0 failures/errors/skips**; `:app:assembleDebug` PASS. Коміт `1be333d` містить усі зміни; робоче дерево чисте.
- Порожній тап у чаті не скидає фокус композера (`Shell.kt`, `AppUiTest.emptyChatTapKeepsComposerFocusAndDraft`).
- 10-блоковий defect pass виконано локально (блоки 1–10; детальний статус кожного блоку — `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`): mode chips прибрано на користь Tools sheet; таймінги підготовки знято локально (затримка провайдера не вимірювалась — платно); request state (один pre-submit retry, ротація request id, чесна класифікація Stop після надсилання); вибір генератора переживає збої; photo continuation (mode exit гасить офер, вікно закривається); межа витоку промпта перевірена regression-тестом; transient outfit A→B у payload; компактний outbound-контекст перевірено без змін.
- Стабілізація character photo pipeline (`CharacterPipelineStabilizationTest`, 12 сценаріїв): описовий запит фото більше не падає ReferentNotFound до провайдера; policy-hold (`not_sent`) — це рішення, яке модель бачить у tool result, а не EmptyResponse; автономне фото не трактує текст розмови як image reference; fieldSource резолвиться scoring-ом; transport-ліміти → `ReferenceTransportFailed`; новий `ErrorKind.PhotoPolicyHold`/`FailureCategory.PHOTO_POLICY` з чесною причиною і без поради «спробуйте ще раз»; `PhotoOfferConsent` — обмежений fallback згоди, тільки коли semantic decision недоступна.
- Оптимізація контексту персонажа: media-секції (PHOTO_BEHAVIOR/VISUAL_IDENTITY/IMAGE_STYLE/IMAGE_RULES) більше не входять у chat-контекст (photo pipeline читає їх з entity); core-секції завжди, довгі ситуативні — за релевантністю до ходу; «Local time» перенесено в state-частину (стабільний префікс системного промпта → можливий provider prefix caching). Замір на тестовому персонажі: короткий хід **≈1841 → 672 токени (−64%)**. Телеметрія: `ContextReport.sections` (внесок по категоріях) + `historyTokens`; події `PHOTO_OFFER_STORED/CONSUMED/REJECTED/EXPIRED`, `AUTONOMOUS_PHOTO_HELD`.

## Наступна черга (по порядку)

- [ ] Device-верифікація на Pixel 10 `58051FDCR006GM` усієї поточної source-роботи: порожній тап/Back/IME, request state і Stop після надсилання, photo offer → згода → фото, автономне фото, картка PHOTO_POLICY, довгий/короткий контекст. Пристрій був заблокований (keyguard) під час останньої спроби — розблокувати вручну.
- [ ] Після device-верифікації: підняти RC/code у `version.properties`, зібрати підписаний APK зовнішнім GriM V2 ключем, перевірити cert/SHA і встановити `adb install -r` без очищення даних. Не видавати старий RC10 APK за відповідний поточному source.
- [ ] Live-перевірки (окремо, з дозволу): provider-generated photo offer → acceptance, поведінка моделі на закритій темі, реальний ефект prefix caching (usage-метрики провайдера).
- [ ] Повний аудит локалізації (нижче) — відкритий.
- [ ] Google Drive/Docs/Sheets picker: вибір файлу досі лише закриває екран; пошук Drive не екранує апостроф. Потрібна безпечна дія вибору в контексті активного чату. Живий Google OAuth не перевірено.

## Повний аудит локалізації — відкрито

Перевірити весь застосунок на видимі тексти Kotlin/Compose поза ресурсами Android. Охопити всі екрани, діалоги, панелі, меню, сповіщення, помилки, підказки, кнопки, початкове налаштування та системні повідомлення. Зберегти однакові ключі в `values/`, `values-uk/`, `values-ru/` з правильними plurals і форматними аргументами. System має брати мову пристрою; ручний вибір — одразу перемикати весь UI. Не перекладати бренди, назви моделей, технічні ID та вміст користувача/ШІ. Початковий аудит 2026-10-03 знайшов 272 прямих шаблони UI-літералів; `settings_general_about_hint` локалізовано, загальний аудит залишається відкритим.

## Історія релізів

Детальні чеклісти й докази минулих релізів — `docs/RC6_VERIFICATION.md` … `docs/RC10_VERIFICATION.md`, `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md` та історичні розділи `HANDOFF.md`. Коротко: RC10/code58 підписано й встановлено на Pixel 10 поверх RC9 (photo offer, закриті теми, порядок історії, IME→sheet, компактний notice); RC9 — компактні media-пакети й фікс осциляції панелей; RC8 — тестовий кандидат поверх RC7; RC7 — video через OpenRouter, модельні підписи, стабілізація композера.
