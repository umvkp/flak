# Перевірка FlaK 0.3.0 (історичний знімок)

Source `2.0.0-rc.12`/72 (`074e180`): 1099/1099 JVM/Robolectric, device-аудит відкладено (`HANDOFF.md`). Остання перевірка на пристрої — `2.0.0-rc.10`/code 70, наведена в `docs/CHARACTER_PIPELINE_AUDIT.md`, `docs/RC8_LENGTH_VERIFICATION.md`, `docs/RC7_VOICE_VERIFICATION.md`, `docs/RC4_VERIFICATION.md`, `docs/VISUAL_AUDIT_2_0.md` і `docs/RC2_0_1_VERIFICATION.md`. Нижчі 16/20 тестів і debug APK належать виключно версії 0.3.0.

Фактично виконано Gradle-команду:

```sh
./gradlew test assembleDebug lintDebug connectedDebugAndroidTest
```

Результат останнього прогону: **BUILD SUCCESSFUL**, 19 секунд. Повний лог надано поряд з APK у `verification/gradle-build.log`.

| Перевірка | Результат |
|---|---|
| JVM unit tests, debug | 16 пройшли, 0 failures/errors |
| JVM unit tests, release | ті самі 16 пройшли, 0 failures/errors |
| Android instrumentation | 20 пройшли, 0 failures/errors |
| assembleDebug | installable APK створено |
| lintDebug | 0 errors, 24 warnings |
| apksigner verify | підпис APK перевірено, v2, 1 signer |
| aapt manifest | dev.flak.ai, FlaK 0.3.0, min 29, compile/target 37 |
| adb install -r | Success |
| Activity launch | dev.flak.ai/.MainActivity запущено |
| Візуальна перевірка | головний екран light/dark, drawer, settings |

Емулятор: Android 17 / API 37 ARM64, Google APIs 16 KB pages, 1080×2400. Назва локального AVD `Luma_API37` — технічна назва середовища, не назва застосунку. Фізичний Pixel 10 не підключався.

## Що перевіряють тести

JVM: SSE parsing, багаторядкові дані, model normalization, capabilities, context strategy, normalized errors, literal prompt/parameters, secret redaction, research state transitions, deterministic FakeProvider.

Android: навігація до налаштувань і provider editor; створення проєкту; Room cascade/FTS isolation; Keystore roundtrip і ciphertext; реальна міграція schema 1→4; мережевий provider adapter із test interceptors — SSE, auth, redaction, Anthropic tool fragments, dynamic catalogs та images schema; ChatEngine image-only message; багатокроковий агент із реальним локальним calculator tool, другим model call та збереженням відповіді в Room.

Це 36 різних тестів; unit-набір повторюється для двох build variants. Загалом це 52 виконання тестів, а не 52 унікальні тести.

Додано перевірки повного копіювання project graph без дублювання usage, видалення проєкту/FTS без пошкодження сусіднього, переносимості ZIP media references, атомарного збереження image draft та UI-сценарій вкладок/дублювання/підтвердження видалення.

Для 0.3.0 додано backup roundtrip із переназначенням ID та шляхів медіа, перевірку відхилення ZIP path traversal та rollback некоректної структури даних.

Мережеві API-тести не зверталися до платних AI-сервісів. Без користувацьких ключів не перевірено live chat/images/research end-to-end. Публічні OpenRouter catalogs були доступні при попередній перевірці; це не замінює авторизованої генерації.

Lint warnings включають нові версії залежностей, API-specific manifest attributes, monochrome launcher variant і KTX рекомендації. Вони не приховані; повний список надано в `verification/lint.txt`. Наявність successful build не є доказом відсутності всіх runtime defects, privacy/security vulnerabilities або досягнення 120 FPS.

## Скриншоти

- `screenshots/light.png`
- `screenshots/dark.png`
- `screenshots/menu.png`
- `screenshots/settings.png`

Окремо дивіться `STATUS.md` — відкриті обмеження реалізації та потрібні перевірки перед production.
