# Заморожено: фото персонажів (з 2026-10-15, 5.0.0-rc.9)

Користувач, 2026-10-15: «результат супер … зафіксувати ці зміни і код вдалого результату від змін будь-яким ШІ до мого
особого дозволу». Це правило діє для **кожного** агента й людини: Claude, Codex/ChatGPT, будь-якого іншого ШІ.

## Що заморожено

Усе, що визначає текст, який FlaK надсилає помічнику сцени й генератору зображень для фото персонажа:

| Що | Де |
|---|---|
| Інструкція брифу сцени (`CHARACTER_SCENE_BRIEF`: Rules, Capture/Shot/Wardrobe semantics, JSON-схема, Language, Composition, person, People and point of view, легенда мовців) | `app/src/main/java/dev/flak/ai/domain/visual/Visual.kt` → `compileScene` |
| Запит «Альтернатива» після відмови генератора | `Visual.kt` → `suggestAlternative` |
| Складання промпту фото (Subject, Composition, Scene continuity, Capture, Who is in the photo, Point of view, обличчя/Expression, Style) | `app/src/main/java/dev/flak/ai/domain/character/Photos.kt` → `characterPhotoInput`, `PhotoCast` |
| Еталон обличчя, що йде генератору | `app/src/main/java/dev/flak/ai/domain/character/IdentityImage.kt` |
| Чиї слова належать до її сцени | `app/src/main/java/dev/flak/ai/domain/visual/Speakers.kt` |
| Зліпок і контрактні тести | `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` (`FROZEN_PHOTO_FINGERPRINT`), IMG-20…IMG-27 |

## Як це захищено

1. **Тест-зліпок.** `frozenPhotoPipelineSendsExactlyTheApprovedText` проганяє три сцени користувача (ванна після душу, «хочу
   бачити всю попу», «2 розмір… покажи») і порівнює SHA-256 точного тексту трьох брифів і трьох промптів генератора з
   `FROZEN_PHOTO_FINGERPRINT`. Будь-яка зміна цього тексту ламає повний набір тестів.
2. **Правило в `AGENTS.md`** («Frozen: character photo pipeline»), яке читають Claude і Codex.
3. **Git-теги** `photo-frozen-5.0.0-rc.9`, `photo-frozen-5.0.0-rc.15`, `photo-frozen-5.0.0-rc.17` (поточний) — точки відкату.
4. **Окремі бекапи** коду й APK: `/Users/grim/Desktop/FLAK-GIT/releases/PHOTO-FROZEN-5.0.0-rc.9/`, `…/PHOTO-FROZEN-5.0.0-rc.15/`
   (файли, патч, git bundle, SHA-256).

## Як змінювати

- Лише після **явного дозволу користувача в чаті на саме цю зміну**. Загальне «працюй далі», «виправ основний чат» чи
  дозвіл на інший блок — не дозвіл.
- Тест-зліпок, що впав, **ніколи** не «лагодять» копіюванням нового хешу. Спершу відкотити зміну або отримати дозвіл.
- Із дозволом: змінити код, отримати новий хеш із повідомлення тесту, оновити `FROZEN_PHOTO_FINGERPRINT`, цей файл
  (історія нижче), тег і бекап.
- Робота в інших частинах тих самих файлів (маршрутизація, відео, основний чат) дозволена, якщо зліпок і контракти
  IMG-20…IMG-27 лишаються зеленими.

## Історія

| Дата | Версія | Хеш | Дозвіл |
|---|---|---|---|
| 2026-10-15 | 5.0.0-rc.9 | `b1f208e8619acc72ffa614b543c5596b18089153712e7c086d80ea283907abbd` | заморожено на прохання користувача |
| 2026-10-15 | 5.0.0-rc.15 | `e9e77c1d03577a308c235e22ca9dceaf4f163a845cefa9c52ab77974f564a482` | користувач: «виправ при потребі даю дозвіл але обережно щоб не зламати фото» — лише речення CHANGE у Wardrobe semantics: названа одна річ чи частина змінює тільки її, решта одягу лишається (rc.12 12:24 «nothing — bare, the t-shirt no longer worn» на «голу попку»). Тег `photo-frozen-5.0.0-rc.15`. |
| 2026-10-15 | 5.0.0-rc.17 | `3a868f2d68de6441ac8b13c05f9da25540c0886a6b01d4837dcc7f2acff5114d` | користувач: «Настанова «мовою фотографа» можливо щось потрібно додати але обережно!» — до рядка Language додано: казати, що бачить камера, а не показ/оголення для когось («presenting», «showing … for him», «exposed», «nudity», «filling the frame», стегна, поставлені для об'єктива). Порівняння всіх 4.5-запитів 14–15.10: шість відмов говорили «показ», пропущені — «видно». Тег `photo-frozen-5.0.0-rc.17`. |
