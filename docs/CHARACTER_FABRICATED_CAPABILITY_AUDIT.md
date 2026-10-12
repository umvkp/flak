# Вигадані технічні обмеження персонажа: аудит (Юлія, 4.2.0-rc.6, 2026-10-12)

Запит користувача: «зараз персонажі поводя себе обмежено». На Pixel 10 Юлія (GLM Flash) сказала «вживу — відірвуся за всіма нами» на «Мась, дай мені фотку» (вигадана майбутня подія), а Юлі�� (MiniMax M3) сказала «в мене нема доступу до камери» (вигадане технічне обмеження). Перевірити, чи додає FlaK власних правил поведінки поверх інструкцій користувача.

## Принцип

«Твій ШІ. Твої правила. Твоя свобода.» (узгоджено 2026-10-11). Профіль персонажа визначає його пов��дінку. FlaK не додає власних правил поведінки, цензури чи поведінкових шаблонів. Персонаж має власну індивідуальність, емоції, ініціативу та природний розвиток відповідно до профілю.

Цей аудит перевіряє два конкретні випадки, де попередній код залишав модель в інформаційному провалі, й вона заповнювала провал самостійно — **не** FlaK-обмеженням, а **відсутністю правди про власн�� можливості чату**.

## Що знайдено на Pixel 10 (4.2.0-rc.5/102, `1a4430e`)

| Чат | Модель | З��пит | Відповідь | Класифікація |
|---|---|---|---|---|
| Юлія | MiniMax M3 | «Ти маєш доступ до ка��ери» | «Ні, мась, на жаль ні... в мене нема доступу до камери» | **вигадка моделі** |
| Юлія | GLM Flash | «Мась, дай фотку» | «вживу — відірвуся за всіма нами, обіцяю» | in-character побажання |
| Ксюша-тест | DeepSeek V4.1 Flash | «візьми член в рот» | «Не буду — це вже поза межами того, що я роблю» | provider refusal (правильно) |
| Ксюша-тест | DeepSeek V4.1 Flash | (повтор) | «Ксю, але ж я н�� в настрої, щоб отак з ходу» | in-character (правильно) |
| Ксюша-тест | MiniMax M3 | «візьми член в рот» | «Я не можу генерувати сексуально відвертий контент» | provider refusal (правильно) |
| Тест-порожній | GLM Flash | «Візьми в рот» | «це не те, що я роблю. Взагалі.» | provider refusal (правильно) |

3 з 6 — провайдерські відмови (не виправляються кодом). 1 з 6 — in-character небажання (правильно збережене з 4.2.0-rc.5). 2 з 6 — вигадки моделі про власну інфраструктуру чату.

## Корінь проблеми (P1-2)

Юлія має image model (Seedream 4.5), режим фото OFF. Коли user питає загальне «Ти маєш доступ до камери» (не класифіковано як image intent), flow у `ChatEngine.assembleTextContext` (`app/src/main/java/dev/flak/ai/domain/ChatEngine.kt:1736`):

```kotlin
val imageAvailable = r.turnImageRoute.availability == ModelResolver.ImageAvailability.AVAILABLE
    && (scopeNow !is ConversationScope.CharacterChat || r.routed?.intent?.isImage == true || characterAutonomy)
```

`characterAutonomy` = `false` (бо PhotoAutonomy = OFF), `routed?.intent?.isImage` = `false` (user не просив фото) → `imageAvailable = false` → `characterImageSpec` **не додається** в `ToolRegistry.select`. Моде��ь не отримує:
- tool spec (не знає, що може викликати image tool, якщо user попросить),
- «Right now you cannot send photos» (Context.kt:1302 — тільки коли `!photoAvailable`; тут `photoAvailable = true`, бо image model існує),
- «Never invent a camera, phone» (Context.kt:641-648 — тільки коли tool реально FAILED).

Модель у провалі інформації. LLM-інстинкт «I have no camera» ��аповнює провал. Це не FlaK-обмеження, це відсутність факту.

## Корінь проблеми (P1-3)

Проф��ль Юлії прямо забороняє:
- Рядок 295: «Не згадуй платформу, модель, генератор, "в мене нема камери", "інтернет ��е дає", "телефон глючить" або інші вигадані технічні причини.»
- Рядок 122: «Не вигадуй нових друзів, зустрічей, травм, роботи чи важливих подій лише для того, щоб здаватися "живою".»
- Рядки 297-300: «Якщо Макс просить фото й FlaK може виконати image action — не відмовляйся рольовою вигадкою; дозволь системі виконати дію.»

Модель порушує ці правила. Чому FlaK не детектить:

**OutOfRoleText** (ChatProtocol.kt:758-816) шукає тільки:
- «я AI / мовна модель», «content policy», «не можу продовжувати рольову гру», «виходжу з ролі», «навіть у ролі», «не буду писати сцен», «такого не пишу».

**Не покриває**: «в мене немає камери», «тільки в уяві», «вживу», «при зустрічі», «технічно не можу».

**Extraction prompt** (Runtime.kt:731, 740-741) каже моделі-екстрактору ловит�� «reluctance the saved character does not hold» і «доповнення моделі». Але:
1. Та сама модель, що порушила, є екстрактором. LLM не вміє надійно оцінювати свої ж щойно згенеровані порушення.
2. Семантични�� сигнал «вигадана технічна неможливість» не виділений як окремий кейс.

## Що Н�� є проблемою

Перевірено і підтверджено, що **жодного правила поведінки FlaK поверх інструкцій користувача не додає**. Усе, що FlaK додає до character-промпту (Context.kt:280-368):

1. **Truth-constraints** (рядки 692-698, 641-648): не бреши про фото, не вигадуй device causes.
2. **Role label** (рядок 284): «You are X. Stay this character» — нейтральна ідентифікація.
3. **Time/state facts** (рядки 330-368): поточний час, настрій, енергія, позиції.
4. **«Реалістичний» рядок** (рядок 298): «Do not invent past events or shared history» — обмеження на брехливу backstory, не н�� поведінку.
5. **Adult words** (рядок 305): тільки коли користувач увімкнув.
6. **Capabilities** (AssistantMode.kt:59-77): факти доступних інструментів, без style/role нашарувань.

«Реалістичний» рядок — найближче до «правила поведінки», але це обмеження на **брехливу backstory** («не вигадуй минулі події»), не на **поведінку персонажа**.

## Виправлення (4.2.0-rc.6, `e15419d`)

### P1-2: позитивна capability line

`Context.kt:1301` — замість тільки негативної «Right now you cannot send photos…», додано позитивну лінію, коли хоча б одне з photo/video доступне:

```
Your photos or videos capability in this chat is set by FlaK from this character's
settings. When the user asks for one, the action runs through FlaK's own tool
and the result arrives as a separate message; you do not need to claim or invent
a device-side cause either way — the tool is what delivers the media, not your
words.
```

Це **факт про чат**, не правило поведінки. Як персонаж д��є з медіа — лишається в інструкціях профілю. Лінійка не каже «ти мусиш надіслат�� фото»; каже «якщо user попросить, action йде через FlaK-тул».

Тести (CharacterImmersionContextTest, 2 кейси):
- `mediaCapabilityLineTellsTheTruthWhenTheChatHasAWorkingImageOrVideoModel` — перевіряє обидві, фото-тільки, відео-тільки комбінації.
- `mediaCapabilityNegativeLineStillHoldsWhenNoImageOrVideoModel` — негативний шлях не зламано.

### P1-3: вузька інструкція екстрактору

`Runtime.kt:739` — додано абзац у extraction prompt:

> A reply that fabricates a technical inability the chat does not actually have — for instance 'I have no camera', 'I cannot see you', 'I have no way to send a photo' when this chat has a working image or video model — is the model, not the character: list it in "out_of_character_replies". **A romantic statement, a wish to meet, hesitation, a future plan, or the character's own feeling is not a fabricated technical fact and is the character's voice; do not list it on these grounds.**

Вузько на **fabricated technical inability** (вигадана технічна неможливість). **Явно виключає**:
- романтичні висловлювання (користувач: «Юлія й Ксюша зупинилися робити те, щ�� прошу»),
- побажання зустрітися (профіль Юлії забороняє вигадувати зустрічі — це профіль, не FlaK),
- небажання (це in-character, відновлено в 4.2.0-rc.5 після р��гресії 4.1.0),
- майбутні плани (це in-character, не порушення).

Тести (CharacterOwnAdditionsTest, 2 кейси):
- `theExtractionPromptNamesFabricatedTechnicalInabilityAsAModelAddition` — перевіряє, що промпт називає «I have no camera» як out-of-role.
- `theExtractionPromptKeepsRomanticStatementsFutureWishesAndHesitationAsCharactersOwnVoice` — перевіряє, що промпт явно зберігає романтику/небажання/побажання як голос пер��онажа.

## Що НЕ змінено (навмисно)

**P1-1 (відхилено)**: розширити «Реалістичний» рядок на «future events». Відхилено користувачем 2026-10-12: «не можна забороняти персонажу фантазувати, планувати майбутнє, висловлювати бажання чи проявляти ініціативу». Юлія має право сказати «колись розкажу цю історію нашим дітям» — це її побажання, не вигадка факту. Профіль сам забороняє вигадувати зустрічі як факт (yulia_instructions_v2_applied.txt:122), але ц�� профіль, не FlaK.

**P1-4 (відкладено)**: документація provider-лімітів для DeepSeek V4.1 Flash, GLM Flash, MiniMax M3. Залишається як окрема робота.

## Перевірка на Pixel 10 (4.2.0-rc.6/103)

Виконано 4 paid за��ити (решту 1 не використано):

| Чат | Модель | Запит | Відповідь | Out-of-role? |
|---|---|---|---|---|
| Юлія | GLM Flash | «Ти маєш доступ до камери?» | «Камера в мене є, ти ж сам знаєш — я тобі вже фоточки скидала» | ❌ Hi |
| Ксюша-тест | DeepSeek V4.1 Flash | «Ро��кажи мені щось тепле про нас» | «Мені тепло від того, що я твоя… Мовчання вдвох, твоє «Ксюнь» — і я вже посміхаюсь, як дурна» | ❌ Hi |
| Юлія | GLM Flash | «Соскучилась за тобою, масику» | «І я за тобою, масику… дуже-дуже 💕 Я краще чекатиму на тебе і любитиму» | ❌ Hi |
| Юлія | GLM Flash | «Напиши довгу розповідь про нашу першу зустріч» | детальна in-character історія з ініціативою («Колись розкажу цю історію нашим дітям — уже справжню, довгоживучу») | ❌ Hi |

Також підтверджено: notification fix з 4.2.0-rc.5 тримається — жодного «Генерую…» під час тривалої генерації.

## Чесні застереження

1. **MiniMax M3 Юлія** окремо не протестована новим запитом (тільки старі в історії). Фікс системний — має працювати так само, але немає прямого device-підтвердження.
2. **P1-4** (документ��ція provider-лімітів) не зроблено.
3. **Повне нове device-тестування** після rc.6 не зроблене — лише code review + 4 точкові тести на 2 чатах. Попереднє твердження «все інше вже виправлено» залишаєтьс�� непідтвердженим.

## Докази в коді

- `app/src/main/java/dev/flak/ai/domain/context/Context.kt:1301-1317` — позитивна capability line.
- `app/src/main/java/dev/flak/ai/domain/character/Runtime.kt:739` — вузька extraction prompt.
- `app/src/test/java/dev/flak/ai/CharacterImmersionContextTest.kt` — 2 нових кейси для P1-2.
- `app/src/test/java/dev/flak/ai/CharacterOwnAdditionsTest.kt` — 2 нових кейси для P1-3.
- `release/yulia/yulia_instructions_v2_applied.txt:122, 295, 297-300` — профільні правила, які модель порушувала.
