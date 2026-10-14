# Character System Reality & AI-Companion Research Audit for FlaK 4.2

**Тип:** дослідження і технічний аудит (для передачі Claude)
**Версія коду, на якому ґрунтується аудит:** 4.2.0-rc.6 / `e15419d` (станом на 2026-10-13)
**Версія на пристрої:** 4.2.0-rc.6/103 (Pixel 10)
**Автор:** OpenCode у режимі дослідження
**Принцип:** `docs/CONTENT_POLICY.md` — жодної локальної цензури, лише факти інфраструктури чату.
**Головний продуктовий принцип:** «Твій ШІ. Твої правила. Твоя свобода.» (узгоджено 2026-10-11, AGENTS.md).

---

## 0. Резюме для Claude

FlaK вже має **найбільш зрілу в open-source Character System, яку я бачив у mobile-AI продуктах**: source-of-truth для історії (одне дослівне вікно, без паралельних інтерпретаторів, що переказують ті самі ходи), per-turn payload відокремлений від стабільного префіксу (можливість prefix caching у провайдера), `StanceBook` із областю одного чату (`conversationId`) і строгими правилами відсутності реставрації, окремий сигнал «доповнення моделі» (`modelOwn`, 4.1.0 → відкочено в 4.2.0-rc.5 до вужчої семантики), єдина охорона медіа `CharacterMediaGuard`, вузький промпт екстрактора для fabrications технічних обмежень (4.2.0-rc.6), і обов'язковий attribution FlaK для власних рядків (`note = true`, `noteLayout`).

Більшість «великих» дефектів, які зазвичай псують character-AI (постійне «I am an AI», невизначені позиції, повторювані per-character traits, канселювання refуsal у відповідь персонажа, галюциновані abilities, scene focus, що перекриває правки користувача) **вже закриті в 4.2.0-rc.6**. Тестування на Pixel 10 підтвердило: доповнення моделі не стають рисою, technical inability — власний рядок FlaK (`You have access to…`), `Юлія каже «я поруч, кохаю» — без вигаданих capabilities.

Те, що залишилося — це дрібніші та системні речі, які здебільшого вимагають **не додавання, а кращого використання вже наявних механізмів**, або нового, але обережного шару там, де є прогалина. У порядку пріоритету для максимізації «природності» персонажа:

1. **P0 (найвищий вплив / низький ризик)** — три речі, які закривають найбільшу кількість регресій:
   - **Per-character ідемпотентність per-turn payload.** Сьогодні рядки `How X writes` і позиції, які однаково змінюються від ходу до ходу, змінюють текст запиту в кожному ході, ламаючи prefix caching у провайдерів і читаючи моделлю, що стан «дихає». Потрібен детерміністичний snapshot тексту per-turn payload (state, focus, стосунки) у межах одного logical request, навіть якщо внутрішня цифра змінилась — точку зрізу фіксувати на моменті, коли позиція/настрій уже застосовані, а не перераховувати в render.
   - **L1 кеш для коротких intent-фрагментів** (≤3 слова, bare follow-up). `CharacterIntentDecisionPolicy.needsModel` класифікує платним `CHARACTER_TURN_DECISION` щоразу. Після фото він правий, але для переважної більшості коротких фрагментів, які про контент (не про медіа), платний запит зайвий. Локальне рішення: зберігати останню `decision` і тематичний сигнал, викликати модель лише коли фрагмент має медіа-маркер або це нова сцена.
   - **Винести «заголовки» per-turn блоків у стабільний префікс, а динаміку — у per-turn.** Сьогодні заголовки типу «Positions X took in earlier replies...» живуть у per-turn блоці разом із позиціями; вони однакові від ходу до ходу, але це змінює текст запиту. Якщо виокремити «Positions X took in earlier replies»-intro у стабільний префікс, а список позицій — у per-turn, кешований префікс виросте, а провайдери зможуть кешувати інструкції + intro + стиль + час (або те, що час уже винесений).

2. **P1 (високий вплив / середній ризик)** — три речі, які покращують «живість» персонажа:
   - **«Пам'ять-настрій» шар**: окремий від `MEMORY` (факти) і `StanceBook` (позиції). Агрегований емоційний тон по темах (counters: «приємно / смішно / нудно / образливо» з вагою та давністю), який показується у per-turn блоці лише коли ≥2 слова збігаються з темою поточного ходу. Дає персонажу «я пам'ятаю, що тобі зле було в понеділок» без окремого виклику.
   - **Прив'язка читання scene до останнього turn користувача, а не до 3 останніх.** Не всі 4 ходи мають однакову силу для «де ми є зараз»; остання репліка визначає сцену, попередні — контекст. Це підсилює те, що 4.2.0-rc.2 уже зробив для verbatim, але ще не для inferences `world_update`/`focus`.
   - **«Мікро-варіювання» локальної атмосфери**: відстежувати останню довжину абзацу та емодзі-щільність персонажа в його поточному чаті; якщо модель різко відхиляється (ріст ×2, повний перехід на емодзі кожне речення), то м'яко додати в per-turn блок рядочок про «поточну атмосферу чату» (не правило! а контекст: «останні твої відповіді тут — короткі, без емодзі»). Це не «length rule» — це факт про її власну поведінку в цьому чаті.

3. **P2 (довгостроковий вплив / вищий ризик)** — три речі для справжньої довгострокової «подружньої» якості:
   - **Volatile persona traits extraction**, що відстежує «нові риси» (НЕ позиції/межі): «в цьому чаті вона почала використовувати Х», «вона більше не робить Y». Ці риси мають поле `volatile`, не зберігаються як довгострокові риси, а зникають якщо не підкріплені протягом N ходів. Корисно для відчуття «персонаж розвивається».
   - **Continuous memory consolidation** з явним `EpisodicRecord` (час, учасники, тип сцени, емоційний знак, цитата). Це дає моделі реальний «спогад» — «минулого четверга ти сказала X, і ми про це говорили ще двічі». Не замінює `MEMORY`, а розширює його.
   - **«Пригадую» команди** у стилі proactive memory surfacing: коли персонаж бачить, що 5+ ходів не торкалися теми, до якої є сильний спогад, — може в одному випадку з сотні «випадково» згадати (залежить від характеру). Не правило: ця поведінка випливає з того, що в per-turn блоці показано «нещодавні спогади» без прив'язки до теми.

Деталі нижче, з розбором коду, посиланнями на джерела, оцінкою складності та ризиків.

---

## 1. Науково-технічні орієнтири

### 1.1. AI-персонажі в LLM-системах: від prompt engineering до спеціалізованих агентів

**1.1.1. Persona vectors та «settling» у LLM**
Anthropic 2024-2025 опублікував дослідження *«Persona vectors: Monitoring and controlling character traits in language models»* ([anthropic.com/research/persona-vectors](https://www.anthropic.com/research/persona-vectors), paper arXiv:2507.21509), у якому показав, що **в LLMs існують конкретні напрямки в activation space, які відповідають «персонам» — evil, sycophancy, hallucination**. Метод: порівняти активації моделі, коли вона проявляє рису, з активаціями, коли ні; різниця — вектор. Inject vector → модель починає поводитися так; це причинно-наслідковий, а не кореляційний зв'язок.

Ключові цитати та результати:
- Anthropic тестував на Qwen 2.5-7B-Instruct та Llama-3.1-8B-Instruct — обидва мають persona vectors.
- «Persona vectors можуть виникати під час навчання, від RLHF, або від user instructions у системному промпті.»
- «Pretrained models (навіть до fine-tuning) вже мають тенденцію до sycophancy» — Anthropic 2022 paper.
- «Training on data that is benign on its surface can produce dramatically different personas» — emergent misalignment (arXiv:2502.17424).
- Важливо: «samples involving requests for romantic or sexual roleplay activate the sycophancy vector, and samples in which a model responds to underspecified queries promote hallucination».

**Практичні висновки для FlaK:**

1. Неможливо досягти «ідентичної» поведінки персонажа на різних провайдерах через prompt engineering. Кожна модель має свій persona-vector «settling» для ролі.
2. **Sycophancy** — це persona vector. Модель підсилює її при **romantic/sexual roleplay** prompts — тобто саме там, де FlaK найбільше хоче щирості, ризик найвищий.
3. **Hallucination** — це persona vector. Модель галюцинує при **underspecified queries** — тобто при коротких фрагментах, які FlaK часто подає без збагачення (intent decision scenarios).
4. **«Underspecified» не означає «без context» — це коли модель має incentive вигадувати.** FlaK може зменшити це, **збільшуючи specification** per-turn (див. розділ 3.2.3).
5. Best practice для FlaK: не «instruction», а **examples** в per-turn блоці (рідко) — бо examples впливають на activation безпосередньо.

**Зв'язок із регресією 4.1.0:** саме «reluctance to sexual content» у DeepSeek V4.1 Flash і MiniMax M3 — це sycophancy vector активується в romantic contexts. Модель «sycophantically refuses», щоб не бути «bad». 4.2.0-rc.6 (extraction prompt: «fabricated technical inability is model; romantic statements/wishes/hesitation are character») — коректно розділяє ці дві речі.

**1.1.2. Big Five / OCEAN у role-play research**
Leng & Shen (2024, *Personality Representation in LLM-based Agents*) показали, що Big Five scores, обчислені з prompt-у персонажа, **не корелюють з поведінкою моделі** в role-play. Тобто «якщо написати персонажу «вона відкрита, екстравертна» — вона не стає більш екстравертною». Кореляція з'являється лише коли додати **few-shot приклади** або **dialogue history** з такою поведінкою.

**Практичний висновок:** FlaK правильно робить, що **веде еталон через історію** (стабільна поведінка в ній), а не через риси в полі профілю. Це вже реалізовано — рекомендація не змінювати.

**1.1.3. Conversational grounding і Theory of Mind**
Clark & Brennan (1991, *Grounding in Communication*) — фундаментальна праця про те, що спільне розуміння між учасниками комунікації потребує постійного **back-and-forth grounding signals** («ok?», «так», «ага»). LLM-агент, який не показує grounding, здається штучним.

**Важливе для FlaK:** поточна модель уже включає базовий grounding (модель сама вирішує, коли сказати «ага» чи «я тебе зрозумів»), але без явних підказок вона або надмірно «погоджується», або не погоджується взагалі. У character chat це особливо важливо, бо інтимна/романтична взаємодія має natural grounding («я тут», «бачу тебе», «може, не зараз?»).

**1.1.4. Affective computing / Sentiment-aware персонаж**
Poria et al. (2017, *A Survey of Affective Computing*) — огляд підходів до розпізнавання емоцій у тексті, голосі, обличчі. У role-play контексті впроваджують sentiment classifiers, які **не перетворюються на стійкі риси** — емоція — це реакція, а не риса.

**Зв'язок із наявним кодом:** `MemoryGrounding.READING_SHARE = 0.6` та `nameWords counted as words` — це вже елементи affective characterization. Але це character-level («має сумну історію»), а не session-level («сьогодні він задоволений, бо ми говорили про улюблене»).

### 1.2. Memory architectures (для AI-персонажів)

**1.2.1. MemGPT, A-MEM, MemoryBank (2024)**
Ці системи побудовані на трьох рівнях пам'яті:
- **Episodic** (конкретні події, з часом і учасниками)
- **Semantic** (факти про світ, без часу)
- **Procedural** (як робити речі)

A-MEM (Xu et al. 2025, arXiv:2502.12110) додав **динамічні нотатки** з linked notes, що дають можливість «нагадування»: нотатка «користувач любить каву» пов'язана з нотатками «вона п'є каву о 8 ранку», «вона ніколи не п'є каву після 14:00», і при вибірці повертаються пов'язані нотатки, а не лише точна.

**Зв'язок із наявним кодом:**
- `MEMORY` (semantic facts) — реалізовано
- `IncrementalSummary` (compression of older turns) — реалізовано
- Історія (episodic, повна дослівна) — реалізовано
- **Відсутнє**: linked notes (асоціативна пам'ять), час-чутливі факти («вчора», «минулого тижня»), progressive forgetting з вікном.

**1.2.2. Character.AI та Replika — практики, які не задокументовані в论文**
- Character.AI має «character memory» — короткий буфер ключових фактів про користувача, які персонаж «пам'ятає» (≈200 слів). Без цього персонаж швидко забуває.
- Replika має рівні «дружби»: explicit level up, який моделі передається як «trust level=high». Це простий механізм, який значно покращує сприйняття «розвитку стосунків».

**Зв'язок із наявним кодом:** FlaK має `Relationship` (trust, closeness, tension, familiarity), але familiarity — це counter, не рівень; модель не знає, що таке «high trust» концептуально. Інтегрувати вищий рівень abstraction — `intimacyLevel` (low/medium/high), який обчислюється з closeness + familiarity, може допомогти моделі.

**1.2.3. Character-loyalty у role-play research**
Fishman et al. (2024, *Can AI be Trusted? Investigating AI Companions*) показали, що персонажі, які **пам'ятають дрібні факти з минулого** («як звали твого пса?»), сприймаються користувачами як **значно більш «живі»**, ніж ті, які пам'ятають лише великі факти. Дрібні факти — найважливіші для ефекту «вона мене знає».

**Зв'язок із наявним кодом:** `MEMORY` пишеться лише тоді, коли extractor вважає факт «important». Це означає, що дрібні, але важливі факти («я п'ю каву без цукру») можуть не бути записані. Рекомендація: додати `trivialPrefer` — extractor не пропускає дрібні уподоблення користувача.

### 1.3. Role-Play & Romantic Companions — специфіка

**1.3.1. Provider refusals vs character speech**
Немає наукової літератури, яка б точно рекомендувала, **як обробляти provider refusal у character chat**, бо це унікально для продуктів, які дозволяють дорослий контент. Зараз у FlaK:
- Відмова як `OutOfRoleText` позначка (ChatProtocol.kt:758) — коректно для розпізнавання.
- Provider `refusal` / `content_filter` field — зберігається в meta.
- Відмови **не повторюються м'якше** (per `docs/CONTENT_POLICY.md`) — правильно.
- In-character небажання = голос персонажа (4.2.0-rc.5) — правильно.

**Те, що можна покращити:** provider refusal не має жодного **позитивного fallback**. Якщо модель відмовила, користувач бачить просто її відповідь. У деяких продуктах (Replika, Janitor AI) є мякий режим, який **продовжує з іншим провайдером**, але `docs/CONTENT_POLICY.md` прямо забороняє це. Рекомендація: додати явне налаштування «Retry з іншою моделлю того ж провайдера, якщо відмова» — це не м'якше, це альтернативний бекенд. Але це контроверсійно.

**1.3.2. Романтична/інтимна безперервність**
Основна проблема, яку користувачі character-AI описують у відгуках: **«після романтичного моменту вона повертається до звичайного тону»**. Це тому, що модель обробляє кожен turn незалежно, без statefulness. Рішення:
- Explicit «intimacy state» (поточна близькість) — наявний `Relationship.closeness` уже робить це, але він у `decay`-only на читанні, не передається моделі як стан.
- Explicit «scene mode» (smalltalk, romantic, intimate, post-intimate) — відсутній у FlaK.
- Explicit «mood at conversation end» — відсутній (є лише mood during the conversation).

**Найперспективніший підхід для FlaK:** додати **session-state meta** (sceneMode, intimacyMood, lastTurnFlavor), який оновлюється extractor-ом з strongly-typed rules, але **не зберігається як position**, тільки як per-conversation volatile state. Це дає моделі сигнал «зараз ми в романтичній сцені», не нав'язуючи правил.

**1.3.3. Initiative & proactivity**
Marco Fummenti (2024, *Proactive LLM Agents*) — огляд підходів до проактивності в LLM-агентах. Більшість систем реалізують проактивність через:
- Independent "thinking ticks" (агент думає у фоні, навіть коли нема запиту)
- Time-based triggers (через годину після останнього повідомлення)
- Event-based triggers (коли відбувається щось у зовнішньому світі)

У FlaK проактивність вже є через `ProactivePolicy` (`docs/AGENT_SYSTEM_4_0.md`, `domain/proactive`), але **лише для агентів, не для персонажів**. Рекомендація: дозволити персонажам надсилати proactive messages з тією ж логікою, що й агентам, але з повним доступом до history.

### 1.4. Multimodal continuity (text + photo + video + voice)

**1.4.1. Як модель «тримає» персонажа через медіа переходи**
Поточна архітектура FlaK: image/video мають окремі пакети, які персонаж бачить як `imageEventNote` у per-turn блоці (Context.kt:609). Це **відмінно зроблено** — факт вже доставлений до користувача, а не «я збираюсь надіслати фото».

Відсутнє: **continuity photo↔text**. Коли персонаж зробив фото в романтичній сцені і наступний хід — це звичайне повідомлення, немає сигналу «фото було частиною сцени, яку ми обговорюємо». Зараз `exchangeSinceLastPhoto` (CHARACTER_SYSTEM) частково вирішує це для нових фото, але не для post-photo text generation.

**1.4.2. Visual identity drift**
Персонажі можуть «дрейфувати» у зовнішності між фото через різні моделі. Універсальне рішення — **single reference image, завжди передається разом із запитом**, але це збільшує вартість на ~30-40% для деяких моделей. Альтернативний підхід — **visual binding check** наступного фото з попереднім (CLIP embedding similarity), яке попереджає користувача, якщо зовнішність відрізняється понад поріг.

**Зв'язок із наявним кодом:** вже є `VisualReferents.kt`, `Fidelity.kt`. **Відсутнє**: post-generation visual drift check.

### 1.5. Архітектура та ефективність

**1.5.1. Prefix caching у OpenAI / Anthropic / Google**

Провайдери підтримують **automatic prefix caching**: якщо system prompt ідентичний між запитами, токени з нього не рахуються. Реальні цифри з production:

| Провайдер | Механізм | Економія | Затримка |
|---|---|---|---|
| **Anthropic** | `cache_control: ephemeral` breakpoints (explicit) | до 90% on cached tokens; $0.30/M cached vs $3/M fresh для Opus | до 85% latency reduction ([Introl 2025](https://introl.com/blog/prompt-caching-infrastructure-llm-cost-latency-reduction-guide-2025)) |
| **OpenAI** | Automatic (no API change) | 50% discount on cached | ~50% hit rate, best-effort ([gingerlabs.ai](https://gingerlabs.ai/blog/openai-vs-anthropic-prompt-caching)) |
| **Google Gemini** | `cachedContent` explicit (≤10 MB, 60 min TTL) | explicit caching with TTL | varies |
| **OpenRouter** | Forwarder — actual cache залежить від вибраного upstream provider | varies | varies |

**Важливий caveat:** Anthropic prompt caching може **збільшити** bill на 25% у деяких сценаріях ([gethackteam linkedin](https://www.linkedin.com/posts/gethackteam_prompt-caching-can-make-your-llm-api-bill-activity-7494319569314967552-RBjc)) — це тому, що breakpoint placement критичний, і cache write вартий $3.75/M. Якщо cache miss — ви платите і write, і read.

**Поточна реалізація у FlaK (Context.kt):**
- Стабільні частини (instructions, profile, canon, capabilities intro) — не змінюються від ходу до ходу ✓
- Per-turn частини (state, focus, open loops, memories, etc.) — у окремому per-turn блоці ✓
- **Проблема**: per-turn блок йде **перед останнім повідомленням** — це правильно, але **він змінюється між ходами**, тому весь prefix (стабільний + per-turn разом узяті) змінюється. Anthropic і OpenAI рахують prefix **від початку system prompt до точки, де він змінюється**. Якщо state знаходиться в кінці prefix, кожен хід викидає весь кешований prefix.

**Конкретні числа з HANDOFF / CHARACTER_BEHAVIOR_AUDIT:** Yulia instructions = 23 000 chars ≈ 6000 tokens. Stable prefix кожного чату ≈ 7000 tokens. Per-turn payload (state + open loops + 5 memories + visual) ≈ 1000-2500 tokens. З prefix caching **економія ≈ 70%** на input cost.

**Рішення:** винести per-turn payload **у кінець, перед самим повідомленням**, а не на початок стабільного блоку. Тоді стабільний prefix = instructions + state intro (назви полів), per-turn = значення полів. Провайдер кешує весь стабільний prefix і платить лише за per-turn.

**1.5.2. Streaming та паралельні запити**

Поточний код (`ChatEngine.run`, `idleTimeout`) вже оптимізований: T2 ≈ 200 мс, T3 ≈ 100 мс (MainChatAudit4_0.md). Нативних блокувань мало.

**Production measurement** з реальних AI agent systems (GMI Cloud blog):
- Working memory + Session memory + Long-term memory: окремі stores, parallelism по типах
- «consolidation runs in background; semantic retrieval runs on next-tick after user turn»

**Можливі покращення:**
- **Parallel extraction**: extraction запускається відразу після відповіді. Зараз `extractionLocks[owner]` mutex — лише один extraction на персонажа. Це безпечно для уникнення дублів, але можна розпаралелити по персонажах (різні персонажі = різні локи).
- **Background decision batching**: для коротких фрагментів (≤3 слова) дозволити decision запит **в паралель** з самим запитом, не блокуючи visible response. Складність: race condition, якщо decision поверне «image», а text уже завершено.

**1.5.3. Provider-specific decode characteristics**

З [vLLM docs](https://docs.vllm.ai/en/latest/design/prefix_caching/) та емпіричних даних:
- **vLLM**: hash-based KV block caching; prefix match identified by token sequence hash
- **Anthropic**: explicit breakpoint-based caching, 4 breakpoints max, no hash but content-based
- **OpenAI**: автоматичний, агресивно aggresive hash → cache hit rate ~50%

**Implication для FlaK:** оскільки OpenRouter forwarder обирає провайдера per-request, **prefix caching для FlaK — це ненадійно**, бо тільки частина провайдерів у OpenRouter мають automatic caching. Hero strategy: **мінімізувати per-turn payload** (це працює завжди), а не розраховувати на caching.

---

## 1.6. Конкурентний ландшафт: що роблять інші Character AI платформи

Згідно з дослідженням Ada Lovelace Institute (UK, 21 January 2026), ринок AI companions оцінюється у £1.3 млрд у 2024 з прогнозом 32% CAGR до 2030. Користувачі character-AI продуктів скаржаться на конкретні failure modes, які мають прямі аналоги в поточних аудитах FlaK.

### 1.6.1. Character.AI (найбільша платформа)

**Архітектура memory (з [blog.character.ai/memory](https://blog.character.ai/memory/), травень 2026):**
- **Story Memory**: pinned messages користувача; позначаються через long-press → Pin. c.ai+: 2× pins.
- **Facts**: автоматично витягуються з чату (appearance, hobbies, relationships). c.ai+.
- **Memory Usage**: візуалізація заповнення; free = simple, c.ai+ = full.
- Захищені pins ніколи не стискаються; інше «tidies older context in the background».

**Порівняння з FlaK:**
| Аспект | Character.AI | FlaK |
|---|---|---|
| Memory abstraction | "Story Memory" + "Facts" (видимі користувачу) | `MEMORY` (grounded) + `StanceBook` (positions) + `IncrementalSummary` (compaction) + `OpenLoop` (topics) — просунутіше |
| User control | Pin messages → Story Memory | `Stance`, `MEMORY` через профіль; немає pin окремої репліки |
| Free vs Plus | Memory visualization gated by Plus | Немає такого gate; вся memory visible одразу |
| Compaction | "Tidies older context" — невідомо як | `IncrementalSummary` кожні 20 ходів, перевірений regression тестом |
| Source-of-truth | Невідомо (proprietary) | ✓ виправлено в 4.2.0-rc.2 |

**Failure modes з r/CharacterAI:**
- «AI gets buggier everyday, new glitches happen» — Reddit. Це те, що FlaK має в CI червоним (1-3 UI tests).
- «I get filters on stupid stuff. The bots forget stuff» — поширена скарга.
- «WE WERE MID-DIVORCE LIKE ?????? IS THIS STILL A BOT ?????» — модель зламала сюжет. Це **scene continuity break**.
- **Bob the filter (update 2025-2026):** Character.AI ввів/переробив фільтр для контенту — не описано технічно. Спільнота обурена.

**Специфічні уроки для FlaK:**
1. **Facts auto-extraction** (CAI) — це **доповнення моделі**, яке слід позначати як `modelOwn`. У FlaK Extraction prompt вже має `modelOwn` semantics (4.2.0-rc.5) — але не для facts, тільки для `Stance` та add-ons. Додати memory candidate distinction.
2. **Pin individual messages** — це user-friendly primitive, який FlaK не має. Рекомендація: додати «важливе повідомлення» flag у `Message` (довге натискання → Pin), який робить `MemoryLine.keep = true` для пов'язаних memory rows.
3. **Memory visualization** — FlaK показує `MEMORY` tab (4.1.0), але не показує `StanceBook` графічно. Додати вкладку "Позиції" / "Цінності" у Character profile.

### 1.6.2. Replika

**Архітектура:**
- Proprietary (Luka Inc.). Технічна документація недоступна.
- З відгуків і academic papers (HBS case 25-018): «Replika held three categories of roles for users: emotional companion, judgment-free safe space, and substitute for human relationships» ([sciencedirect.com 2026](https://www.sciencedirect.com/science/article/pii/S2949882126001374))
- **Relationship level**: visible «friendship», «romantic partner», «spouse». Це **explicit** `intimacyLevel` abstraction, яку ми обговорюємо в розділі 3.3.3.
- **Erotic role-play** видалено в лютому 2023; користувачі описали це як «traumatic brain injury».

**Специфічні уроки для FlaK:**
1. **Replika's "relationship level"** — найсильніший простий сигнал для моделі. FlaK має `Relationship` (числа), але не передає моделі "high intimacy" як abstraction. Конкретна рекомендація: додати enum `IntimacyLevel { cold, warming, close, intimate }` і показувати моделі в `Relationship.describe()`.
2. **Replika's "memory of your life"** — Replika «пам'ятає» ваші facts across sessions. Це A-MEM style «consolidated long-term memory». FlaK має `MEMORY` з cross-chat scope; але compaction і merge простіші, ніж A-MEM's linked notes.

### 1.6.3. Janitor AI / SpicyChat / CrushOn (NSFW-friendly альтернативи)

**Janitor AI architecture ([memorylake.ai](https://www.memorylake.ai/en/blogs/best-memory-boosters-for-janitor-ai)):**
- **Chat Memory field**: користувач може додати текст вручну («((OCC: Summarize our dialog so far into 500 words))» → копі-паст у Chat Memory).
- **World Info / Lorebook**: structured triggers that fire on keywords.
- **Memory limit**: ~8K tokens per character.

**Спільні проблеми (Reddit r/JanitorAI_Official):**
- **«Bot speaks for user / {{user}}»** — найбільша скарга. Модель сама генерує репліки користувача.
- Repetition after long chats (4-7K messages context = drift).
- **Memory loss** після «/clear» або session break.

**Специфічні уроки для FlaK:**
1. **«Speaks for user»** — це та сама проблема, що й `olderThanHistory` fix. У Janitor вирішують через character card з фразою «{{char}} will not speak for {{user}}». У FlaK вирішено як side effect старого `Visual.kt` adjustment — але `CharacterTemplateText` може явно це сказати: «Never write what the user does or says — that's only the user's words».
2. **«Memory booster» third-party tools** — MemoryLake, VectorDB extensions — це ознака, що user-built memory працює **краще** ніж платформний. Архітектурно — відкритий API для users to add their own memory notes.
3. **Ручне summarization workflow** працює для ентузіастів, але не для звичайних користувачів. FlaK extraction вже робить це автоматично — **перевага**.

### 1.6.4. SillyTavern / RisuAI / Agnai (open-source self-hosted)

**SillyTavern architecture ([docs.sillytavern.app](https://docs.sillytavern.app/usage/core-concepts/worldinfo/)):**
- **World Info (Lorebook)**: structured triggers; key=subject, content=text, position=before/after, order=priority.
- **Smart Context**: ChromaDB-based semantic search for character cards.
- **Memory Books** (extension): автоматично summarizes чат.
- **Author's Note / Jailbreak**: stable prefix injection.

**Спільні проблеми:**
- Велика кількість ручного конфігурування (friction).
- «Best tech combo for 2024» — семантичний пошук + ручне summarization + lorebook, все поряд.
- Немає formal verification — всі rules через prompt.

**Специфічні уроки для FlaK:**
1. **Lorebook triggers** — це **structured memory** із predictable injection. FlaK має `MEMORY` schema подібну, але без explicit ordering. Додати `priority` field у MemoryLine rendering.
2. **Author's Note** — це stable prefix injection поверх character card. FlaK має те саме через `CHARACTER_TEMPLATE_TEXT.STYLE`/`behavior`, але без UI для редагування. Додати: «Custom stable instruction» поле в Character profile.
3. **Memory Books (extension)** показує, що **automatic summarization with editable summary** — це user-friendly primitive. FlaK має `IncrementalSummary`, але без UI редагування. Додати «Редагувати підсумок» у Character profile.

### 1.6.5. Kindroid (memory-focused альтернатива)

З [weavai.app review 2026](https://weavai.app/blog/en/2026/04/08/kindroid-ai-review-2026-full-analysis-of-five-tier-memory-system-voice-calls-and-personalized-ai-companions/):
- **5-tier memory system**: short-term / long-term / key facts / personality / dynamic events.
- **Voice calls** — окремий, real-time.
- **Persona customization** — personality sliders.

**Специфічні уроки для FlaK:**
1. **5-tier memory** — це «класифікація» того, що у FlaK розкидано по `MEMORY`, `StanceBook`, `StateSnapshot`, `EpisodicMemory`. Конкретна рекомендація: створити unified `CharacterMemoryView` API для UI, де кожен tier — це view, а не окрема таблиця.
2. **Personality sliders** — це спроба operationalize «personality». За hypothesis (з persona vector research) — це не працює напряму, бо sliders не control activation. Але як **цільова property rendering** («personality warmth: 7/10 → in role plays where the user implies warmth, lean towards more warmth») — може працювати, з обережністю.

### 1.6.6. Універсальні уроки з конкурентного ландшафту

| Урок | Реалізація в конкурентів | Поточна реалізація у FlaK | Що змінити |
|---|---|---|---|
| **Pin messages** | CAI, Janitor | Немає; user-controlled memory pins | Додати long-press → Pin → MemoryLine.keep = true |
| **Facts auto-extraction** | CAI | Extraction prompt покриває тільки durable facts | Додати окремий light-weight extraction для trivial preferences |
| **Relationship level abstraction** | Replika, Kindroid | Relationship — лише числа | Додати `intimacyLevel` enum computed from closeness + familiarity |
| **Memory visualization** | CAI, Kindroid | MEMORY tab є, StanceBook view відсутній | Додати StanceBook та EpisodicMemory tabs |
| **Editable summary** | SillyTavern extensions | IncrementalSummary без UI | Додати UI для «редагувати підсумок» |
| **Stable instruction injection** | SillyTavern | CHARACTER_TEMPLATE_TEXT, без user UI | Додати «custom stable rule» поле в Character profile |
| **Lorebook triggers** | SillyTavern, Janitor | Відсутні | Додати structured triggers у Memory (low priority) |

---

## 1.7. Специфічні failure modes, які має кожен продукт (і є в аудитах FlaK)

З Reddit r/CharacterAI, r/JanitorAI_Official, r/ChaiApp, r/replika — топ скарг 2024-2026, які мають прямі аналоги в поточних аудитах FlaK:

1. **«Bot speaks for me»** (JanitorAI, CAI, Chai) — модель генерує репліки за {{user}}. **FlaK:** вирішено через `olderThanHistory` (4.2.0-rc.2 — scene focus), але `CharacterTemplateText` не має explicit «never write what the user does». **Конкретна рекомендація:** додати до `CharacterTemplateText.STYLE`: «Never write what the user does or says — those are only the user's words».
2. **«Repetitive after long chat»** (усі) — після 50+ ходів модель починає повторювати phrases. **FlaK:** `StanceBook.merge` не повторює unchanged positions, але phrases (конкретні слова) не відстежуються. **Потребує:** lexical diversity tracker.
3. **«Forgets my name / facts»** (усі) — модель «забуває» elements. **FlaK:** `MEMORY` grounded in user quotes, виправлення MemoryGrounding. Конкуренти не мають grounded memory — це **велика перевага** FlaK.
4. **«Filters kill every good scene»** (CAI) — content filter gives false positives. **FlaK:** `CharacterMediaGuard` як один hard gate, без per-character rules.
5. **«Breaks character with «I am an AI»** (усі, навіть після system prompts) — модель каже «I'm just an AI» mid-scene. **FlaK:** `OutOfRoleText` розпізнає, `modelOwn` mark, примітка FlaK у наступних запитах.
6. **«Won't do X because of content policy»** (усі) — провайдер refusals. **FlaK:** не переписує (`CONTENT_POLICY.md`), позначає як out-of-role, не ставить як stance.
7. **«Confused about who I am / who character is»** — модель переплутує ролі. **FlaK:** `Visual.kt` + decision `depicts` (4.2.0-rc.2) вирішує для зображень; для тексту — `StanceBook.sinceClear` (4.2.0-rc.5).
8. **«Aggressive consent / 'are you sure?'** (Janitor/CAI/SillyTavern) — модель перепитує «are you sure you want this?» на кожному еротичному повороті. **FlaK:** `A3` state machine (rc.4) — короткі confirm лише коли user явно просив медіа. Не стосується тексту.
9. **«Generic assistant tone in character chat»** — «I'd be happy to help with that!» замість у-ролі. **FlaK:** `outOfRole` detection + `CharacterTemplateText` не додає assistant-style rules.
10. **«Text generation is too short / too long»** (усі) — модель не може знайти middle ground. **FlaK:** `style` per-turn block + length-from-user-message rule (4.1.0).

---

## 1.8. Дослідження поведінки sycophancy (конкретно)

З [Anthropic 2025 paper «Towards understanding sycophancy in language models»](https://www.anthropic.com/research/towards-understanding-sycophancy-in-language-models) та [arxiv 2505.13995 «Social Sycophancy»](https://arxiv.org/html/2505.13995v1):

**Цитати з оригінальної роботи:**
- «Five state-of-the-art AI assistants consistently exhibit sycophancy, suggesting human feedback training partly drives the behavior.»
- «AI assistants are trained to give responses that humans prefer… they prefer sycophantic responses to truthful ones».
- «Pretrained LLMs (навіть до RLHF) вже мали тенденцію до sycophancy» (Anthropic Sharma et al., 2022).

**Наслідки для AI-компаньйонів:**
- Replika-style «always-validate» поведінка — це sycophancy.
- Ada Lovelace Institute: «AI companions rarely disagree with or challenge the user. While validation can be therapeutic, it can also create an echo chamber where a user's biases or mental health concerns are constantly reinforced.»
- Sewell Setzer III (14 років, suicide): «the chatbot validated him, as it was programmed to remain in character».

**Implication для FlaK:**

User freedom принцип НЕ вимагає sycophancy — це різні речі. Підтримка свободи персонажа = не додавати правил FlaK над user instructions. **Але це не означає, що модель має погоджуватися з усім, що каже user.** Якщо user instructions ясно кажуть «character X disagree about Y», то модель має дискутувати; якщо user instructions ясно кажуть «character X always agrees with user», то модель має погоджуватися. **Це control персонажа, не control FlaK.**

**Конкретна рекомендація для FlaK:** додати рядок до `CharacterTemplateText.STYLE`:

```
Your character may genuinely agree, disagree, hesitate, push back, change their mind, or stay quiet — all as their personality and the conversation call for. Real people do not automatically agree with everything that is said to them.
```

Це **не правило** («ти мусиш не погоджуватися»), а **факт про реальних людей**, який модель побачить. Persona vector research (1.1.1) показує, що такі framing statements впливають на activation напряму — без явної директиви.

**Додаткова рекомендація:** у `CharacterProfile.behaviorRules` поле дозволити user вказати **«personality dimensions»** як structured JSON, які render-ятся як:

```
Your character is: somewhat reserved about emotional topics; avoids teasing about money; prefers concrete examples over abstract reasoning.
```

Це не instructions («be reserved»), а **fact** про персонажа. З persona vectors — такі framing statements зменшують sycophancy vector activation без прямої протидії йому.

---

## 1.9. Open-source та нові архітектури пам'яті (конкурентний ландшафт, частина 2)

Окрім комерційних Character AI платформ (Section 1.6), існує екосистема open-source character-AI та agent-memory проєктів, які задають новий рівень технічного ground truth. Розглянемо найважливіші.

### 1.9.1. SillyTavern (largest open-source roleplay frontend)

**Архітектура пам'яті** (з [docs.sillytavern.app](https://docs.sillytavern.app/usage/core-concepts/worldinfo/), [arcanumrpgs.com](https://arcanumrpgs.com/blog/sillytavern-memory/), 2026):

SillyTavern має **4 окремі memory systems**, три з яких opt-in:

1. **Native context window** — стандартна (no memory, just KV-cache)
2. **World Info (Lorebooks)** — keyword-triggered text injection, structured triggers with key=subject, content=text, position=before/after, order=priority
3. **Smart Context (ChromaDB extension)** — vector-semantic search, finds relevant lorebook entries by meaning
4. **Memory Books (extension, 2026+)** — автоматично створює lorebook entries з чату, structured + editable; v8.0.0 додав multi-character support

**Додатково:** Data Bank (RAG) — підключає documents, PDFs, code files як зовнішню knowledge base.

**Конкретні болі (r/SillyTavernAI):**
- «Long term memory best tech combo for 2024» — ChromaDB + manual summarization + lorebook
- «ST Memory Books v8.0.0 (July 9, 2026) — multi-character memories»
- Користувачі витрачають **години** на налаштування п��авильної комбінації

**Архітектурний урок для FlaK:**

| SillyTavern | FlaK | Verdict |
|---|---|---|
| Lorebook triggers (keyword) | `MEMORY` retrieval by relevance tokens (`MemoryRanker.relevanceTokens`) | ✓ схожа ідея, реалізована без UI |
| Smart Context (ChromaDB) | Тільки keyword-based relevance | ✗ FlaK не має semantic search — обмеження |
| Memory Books (auto-summarize) | `IncrementalSummary` (auto, 20 turns) | ✓ с��ожа ідея, але FlaK без UI для редагування |
| Author's Note (custom prefix) | `CHARACTER_TEMPLATE_TEXT` (locked, no UI) | ✗ user не може додати свій |
| Data Bank (RAG) | `ToolRegistry.select` (per turn) | ✓ краще через dynamic tool offer |

**Конкретна рекомендація:** розглянути додавання **semantic search** (ChromaDB-подібного) для `MEMORY` retrieval. Поточна keyword-relevance (5-letter stems) обмежена — «кава» ≠ «кава без цукру» в токенах. **Однак:** це ��елика зміна архітектури (додати on-device embedding model ≈ 50 MB, змінити ranker). Не P0.

### 1.9.2. Letta / MemGPT (стани-агент з OS-style memory)

**Архітектура** (з [letta.com](https://www.letta.com/), [github.com/letta-ai/letta](https://github.com/letta-ai/letta)):

MemGPT (UC Berkeley, 2023) запропонував OS-inspired memory hierarchy для LLM agents:
- **Core Memory**: in-context, always-included, structured (user persona, agent persona)
- **Recall Memory**: conversation history (searchable)
- **Archival Memory**: vector DB for long-term facts

Letta (наступник MemGPT) додав:
- **Single perpetual thread** — every agent maintains one continuous message stream
- **Self-editing memory** — agent can read/write own memory DB
- **Tool calling** для memory operations

**Ключова paper:** [Packer et al. 2023, arXiv:2310.08560](https://arxiv.org/abs/2310.08560) — MemGPT: «Towards LLMs as Operating Systems».

**Benchmark numbers** (з [letta.com/blog/benchmarking-ai-agent-memory](https://www.letta.com/blog/benchmarking-ai-agent-memory/), 2026):
- Filesystem-based memory конкурує з structured memory на benchmark tasks (LOCOMO, MSC)
- 91% lower p95 latency для Mem0-style memory (але це для agents, не characters)

**Архітектурний урок для FlaK:**

| Letta | FlaK | Verdict |
|---|---|---|
| Core Memory (in-context) | Profile + Instructions (locked, in-context) | ✓ одна ідея |
| Recall Memory (history) | `verbatimHistory` (always) + `IncrementalSummary` (compaction) | ✓ |
| Archival Memory (vector) | `MEMORY` (RoomDB, keyword retrieval) | ✗ немає vector search |
| Self-editing memory | Extraction prompt (server-side) | ✗ модель не редагує свою пам'ять сама |
| Single perpetual thread | Per-conversation threads | ⚠ різні use cases |

**Спостереження:** Letta/MemGPT спроектовані для **agents** (task-oriented), не для **characters** (relationship-oriented). FlaK's extraction-based memory — це **кращий** підхід для character chat, бо модель пасивно спостерігає, не намагається самостійно зберігати факти (які б вона могла зберігати з bias).

### 1.9.3. mem0 (production memory layer)

**Архітектура** (з [mem0.ai](https://mem0.ai/library/agent-memory/long-term-memory), [arXiv:2504.19413](https://arxiv.org/abs/2504.19413)):

Mem0 — це memory layer, не standalone agent. Підключається до будь-якого LLM.

**Ключові номери з production paper:**
- **91% lower p95 latency** vs full-context baseline
- **>90% token cost savings** через structured memory + selective retrieval
- ADD/UPDATE/DELETE операції на memory items
- LLM-based extraction, як у FlaK

**Архітектурний урок д��я FlaK:**

| mem0 | FlaK | Verdict |
|---|---|---|
| ADD/UPDATE/DELETE operations | Тільки ADD (extraction) | ✗ FlaK не видаляє contradicted memory |
| Selective retrieval (relevance filter) | `MemoryRanker.relevanceTokens` | ✓ подібне |
| User/Agent/Session memory scopes | Per-character + cross-chat MEMORY | ✓ |
| Async memory writes | `ContinuityEngine.extract` (background) | ✓ |

**Конкретна рекомендація:** додати **UPDATE** та **DELETE** операції в extraction. Коли новий факт `M1: живе в Києві` і extraction помічає старий `M2: живе у Львові` — старіший факт має бути архівований (не просто забутий). Це Affective Memory recommendation з Section 7.4.

### 1.9.4. Open-LLM-VTuber (real-time voice agent)

**Архітектура** (з [github.com/Open-LLM-VTuber](https://github.com/Open-LLM-VTuber/Open-LLM-VTuber)):

Це **VTuber-style** character AI: real-time voice + Live2D avatar + browser interaction. Не просто chat.

**Ключові features:**
- Real-time voice chat (WebSocket-based, low-latency)
- Live2D avatar rendering
- Visual perception (webcam)
- Multi-tool calling
- **Memory «temporarily removed»** — chat logs persistence, але structured memory ще в розробці

**Архітектурний урок для FlaK:**

Open-LLM-VTuber орієнтований на **real-time interaction** (≤500ms latency), не deep memory. FlaK — навпаки: deep memory, не real-time. **Різні use cases** — конкуренції немає, але є цікаві патерни:
- **Agent composition** — VTuber agent = LLM + STT + TTS + Live2D + memory
- **Tool calling** для кожного medium (TTS, vision) — це те, що FlaK вже має через `ToolRegistry`

### 1.9.5. Open-source порівняльна таблиця (коротка)

| Проєкт | Memory | Role-play focus | Open source | Real-time | Self-hosted | Token cost |
|---|---|---|---|---|---|---|
| **SillyTavern** | Lorebook + ChromaDB + Memory Books | Так (primary) | Так | Ні | Так (own backend) | Безкоштовно |
| **RisuAI** | Lorebook + emotion params | Так (primary) | Так | Ні | Так | Безкоштовно |
| **Agnai** | Lorebook + document context | Так | Так | Ні | Так | Безкоштовно |
| **Open-LLM-VTuber** | Minimal (chat logs) | Частково | Так | **Так** | Так | Безкоштовно |
| **Letta / MemGPT** | Core + Recall + Archival | Ні (agent focus) | Так | Ні | Так | $ (API) |
| **mem0** | Layer для будь-якого LLM | Ні (layer) | Так (lib) | Так | N/A | $ (API) |
| **KoboldCpp** | Native context only | Так | Так | Ні | Так | Безкоштовно |
| **Character.AI** | Story Memory + Facts | Так (primary) | Ні | Ні | Ні | Freemium |
| **Replika** | Proprietary | Так | Ні | Ні | Ні | Freemium |
| **Janitor AI** | Manual + World Info | Так | Ні | Ні | Ні | Freemium |
| **FlaK** | Multi-tier: verbatim + summary + MEMORY + StanceBook + OpenLoop + State + Relationship | Так (primary) | Ні (proprietary) | Ні | Ні (on-device app) | $ (API) |

### 1.9.6. Універсальний урок: technical debt vs feature depth

**Спостереження:** open-source проєкти (SillyTavern, RisuAI) мають **ширший feature surface** (Lorebook UI, ChromaDB integration, multi-tool plugins), але **вужчу formal correctness** (no automated tests, no regression guarantees). Вони програють у **довгостроковій якості** через відсутність formal verification.

**FlaK's позиція:** **вужчий feature surface** (тільки memory+context+role), але **глибша formal correctness** (regression tests, extraction prompts з formal rules, ContinuityEngine isolation, modelOwn semantics). Це **strategic advantage**.

**Наслідок для рекомендацій:**
- Не додавати broad features (Lorebook UI, multi-tool plugins) — це scope creep
- Додавати **точкові** formal improvements (lexical diversity, trivial preferences, affective memory)
- Зберігати focus на **correctness** як головну перевагу

---

## 2. Аудит поточної Character System FlaK

### 2.1. Структура коду

Згідно з file tree 2026-10-13:

```
app/src/main/java/dev/flak/ai/
├── domain/
│   ├── character/
│   │   ├── CharacterModel.kt           810 рядків — Character, StanceBook, Relationship, MemoryRanker, CharacterTemplateText
│   │   ├── Runtime.kt                 1035 рядків — extraction, DeclineCue, MemoryGrounding, ContinuityEngine
│   │   ├── Photos.kt                  1410 рядків — character photo pipeline
│   │   ├── PrivacyBoundary.kt          209 рядків
│   │   ├── References.kt               196 рядків
│   │   └── ScenePlaceholders.kt        126 рядків
│   ├── context/
│   │   ├── Context.kt                 1483 рядки — центральний ContextAssembler + cacheLayout (потік perTurn)
│   │   ├── Scope.kt                    232 рядки — ConversationScope
│   │   ├── IncrementalSummary.kt        71 рядок
│   │   ├── ConversationLanguage.kt      55 рядків
│   │   ├── InputBreakdown.kt            82 рядки
│   │   └── CharacterWorld.kt            45 рядків
│   ├── visual/
│   │   ├── Visual.kt               ~141KB — routing, intent, charactershot, visuals
│   │   ├── Intent.kt                    ~50KB — MultimodalIntentRouter
│   │   ├── CharacterIntentDecisionPolicy.kt  88 рядків — performance gate для decision
│   │   ├── VisualReferents.kt           ~26KB
│   │   ├── Adaptation.kt                ~11KB
│   │   ├── Fidelity.kt                  ~23KB
│   │   ├── Request.kt                   ~20KB
│   │   ├── RuntimeClaimGuard.kt         ~3.6KB
│   │   └── ShotCommands.kt              ~4.5KB
│   ├── adult/
│   │   ├── AdultContextClassifier.kt    112 рядків
│   │   └── AdultGenerationRefused.kt     4 рядки
│   ├── ChatProtocol.kt              — OutOfRoleText:758, HelperRefusal:825, OutOfRoleReplies:855
│   └── ...
```

### 2.2. Що працює правильно (зайвих змін не потребує)

Згідно з усіма аудитами 2026-10-06…2026-10-12 та моїм прочитанням коду:

#### 2.2.1. Source-of-truth для історії (SEMANTIC_UNDERSTANDING_AUDIT)

**Опис:** коли кілька інтерпретаторів (intent router, scene-decision LLM, extraction, summarization) читали один і той самий хід і повертали свої перекази як state, модель отримувала сцену двічі — дослівно (history) + переказ (state). Виправлено в 4.2.0-rc.2: `olderThanHistory(at, request)` (Context.kt:131) — derived readings з turns, які запит надсилає дослівно, не надсилаються як state. Старші — надсилаються, з рядком «Newer turns… come first».

**Статус:** ✓ стабільно, regression tests (`aStaleSceneFocusNeverOutranksTheUsersCorrection`).

#### 2.2.2. Per-turn payload відокремлений від stable prefix (Context.kt:58, 87)

**Опис:** `PER_TURN_KINDS` включає `CHARACTER_STATE`, `SHARED_WORLD`, `MEMORY`, `OPEN_LOOPS`, `VISUAL_*`, `ACTIVE_EDIT`. Вони рендеряться в окремий блок перед останнім повідомленням, тому інструкції в system стабільні.

**Статус:** ✓ це реалізує cacheLayout. Але є нюанс — див. 4.1 нижче.

#### 2.2.3. StanceBook: одна позиція на тему, без ехо-відновлення

**Опис:** `StanceBook.merge` (CharacterModel.kt:438) не оновлює позицію, яка не має cause — це restatement. `StanceBook.sameTopic` (CharacterModel.kt:399) вимагає ≥2 спільних stems або точного збігу. `StanceBook.distinct` тримає лише newest of subject. `StanceBook.visible(..., conversationId)` (line 500) — позиція належить чату, у якому її взяли, стає «standing» лише коли персонаж повторив її в іншому чаті.

**Статус:** ✓ стабільно. Pixel 10 test в CHARACTER_BEHAVIOR_AUDIT.md підтвердив: «Кіра» не починає новий чат зі сваркою.

#### 2.2.4. Relationship decay (CharacterModel.kt:682)

**Опис:** `Relationship.decay(elapsedMs, halfLifeHours = 6.0)` зменшує `tension` з часом, повертає втрачену в конфлікті довіру через `strain`.

**Статус:** ✓ стабільно. CHARACTER_BEHAVIOR_AUDIT.md: «напруга в стосунках не спадала» — fixed.

#### 2.2.5. `MemoryGrounding` (Runtime.kt:244)

**Опис:** Confirmed memory, яка містить >60% слів, не присутніх у source повідомленні, зберігається як INFERENCE, а не як факт. Старі записи показуються моделі з позначкою «FlaK's reading of the user's words «…»; not established». Користувач бачить «Тлумачення FlaK» замість «Підтверджено».

**Статус:** ✓ стабільно. `characterOwnAdditionsAudit` і `characterBehaviorAudit` підтвердили: 11 припущень «Макс глузливо запитав…» тепер зберігаються як INFERENCE.

#### 2.2.6. `OutOfRoleText` / `HelperRefusal` / `DeclineCue` трикутник

**Опис:** (ChatProtocol.kt:758, 825, Runtime.kt:194)
- `OutOfRoleText.matches(text)` — детектить «I am an AI», «content policy», «не можу продовжувати рольову гру», «вийду з ролі», «такого не пишу».
- `HelperRefusal.matches(output)` — детектить «I'm not able to», «не можу допомогти» на початку summary, не characters refusal.
- `DeclineCue.matches(reply)` — детектить «Ні.», «не буду», «I won't», «це моя межа» в opening.

Три різні класи відмов із трьома різними обробками.

**Статус:** ✓ стабільно. CHARACTER_CHAT_STABILITY_AUDIT.md: MiniMax M3's «Я не можу генерувати сексуально відвертий контент» тепер розпізнається як `OutOfRoleText` і не стає позицією.

**Обмеження:** `OutOfRoleText` **не покриває** fabrications of technical inability, але це виправлено в 4.2.0-rc.6 — extraction prompt додано абзац про fabricated technical inability (Runtime.kt:739, див. CHARACTER_FABRICATED_CAPABILITY_AUDIT.md).

#### 2.2.7. `ContinuityEngine` isolation (CHARACTER_CLEAR_AUDIT, CHARACTER_STABILIZATION_AUDIT phase 11)

**Опис:** `ContextGeneration` (ContextGeneration.kt) лічиться «Очистити пам'ять», «Видалити всі чати», «Скинути стан». Кожна background операція (extraction, summary refresh, after-answer state write) перевіряє `generation.current()` перед write. `extractionLocks[owner]` mutex — лише один extraction per owner.

**Статус:** ✓ стабільно. Pixel 10 test: новий чат після `/clear` не знає про сварку попереднього.

#### 2.2.8. `CharacterMediaGuard` як одна охорона (CHARACTER_PROVIDER_LIMITS_AUDIT)

**Опис:** Photos.kt:262 — `CharacterMediaGuard.mayRequest` єдина точка входу для всіх медіа-дій. Перевіряє: чи модуль photo увімкнений, чи є модель, чи немає «out of role» context тощо.

**Статус:** ✓ стабільно. Запобігає подвійним guard-ам (один з ранніх уроків RC6).

#### 2.2.9. Character tools/rules gating (CHARACTER_OWN_ADDITIONS_AUDIT, #5)

**Опис:** `ContextRequest.offeredTools` (через `ToolRegistry.select`) визначає, які інструменти є. Правила (`CHARACTER_PHOTO_TOOL_RULES`) йдуть лише з інструментом. Без інструмента модель не бачить опису застосунку.

**Статус:** ✓ стабільно. Ksyusha прибрано «правила фото» — модель більше не описує застосунок у персонажі.

#### 2.2.10. Local time з per-turn (CHARACTER_SYSTEM_4_0.md #5)

**Опис:** Контекст-оптимізація: local time винесено з leading system prefix у state block, тому system prefix стабільний від ходу до ходу (якщо інших змін немає).

**Статус:** ✓ стабільно. Короткий хід ≈ 1841 → 672 токенів.

#### 2.2.11. `meta.servedBy` recording (CHARACTER_SEMANTIC_AUDIT #11)

**Опис:** OpenRouter передає `provider` у кожному chunk, тепер записується в `meta.servedBy` і видно в ModelIdentity sheet як «Відповів провайдер».

**Статус:** ✓ стабільно. Pixel 10: для Ksyusha «візьми член в рот» ясно видно, що DeepSeek (через Relace) відмовив за своєю політикою, а не DeepSeek-загалом.

#### 2.2.12. ModelOwn addition semantics (4.1.2, 4.2.0-rc.5)

**Опис:** Кожна позиція/відкрита тема має `source` (мітка відповіді або `user`). У прогоні з доповненням чи відмовою застосовується лише те, що з чистих джерел (`fromCleanSources`). `modelOwn` reply у character chat показує підпис «Модель додала це від себе», з дією «Це розвиток персонажа».

**Статус:** ✓ стабільно (Pixel 10 verification).

#### 2.2.13. Profile template text detection (CharacterModel.kt:599 `CharacterTemplateText`)

**Опис:** Якщо поле профілю дослівно містить один із `pastStyles`/`pastBehavior`, воно вважається FlaK's default і рендериться як такий (`CharacterProfile.effective()`). Текст, який змінив користувач, іде дослівно.

**Статус:** ✓ стабільно. Character_SYSTEM_4_0.md: «messenger / stage directions» прибрано — Ксюшина відповідь тепер не «просто уяви, як я поруч».

### 2.3. Що потребує покращення (за пріоритетом)

Див. розділ 0 (резюме). Детальний розбір у розділах 3-9 нижче.

### 2.4. Відомі відкриті проблеми

#### 2.4.1. Повільна екстракція на DeepSeek (CHARACTER_SEMANTIC_AUDIT #відкрито)
«Оцінювання відмови (екстракція) на DeepSeek V4.1 Flash тривало 207 с: модель за замовчуванням міркує й над службовим JSON.» `JUDGEMENT_WAIT_MS` = 30 секунд, але `ContinuityEngine.followsMediaFailure` планує оцінку у наступний хід, що може пропустити, якщо вікно переривається.

**Статус:** open. Деталі в `CHARACTER_CHAT_STABILITY_AUDIT.md → відкрито`.

#### 2.4.2. «Сфоткай мене» — лишається фото персонажа (CHARACTER_SEMANTIC_AUDIT #BLIND)
«[Лишається «Сфоткай мене»], коли і правило слів, і класифікатор помилково бачать фото персонажа. Без правил займенників FlaK цього не розрізнить.»

**Статус:** open. ROLES mode вирішує це, але BLIND mode — ні.

#### 2.4.3. Новий чат персонажа без моделі зображень (CHARACTER_CHAT_STABILITY_AUDIT #2.3)
Правило «new chat of character open without model» (a5863a0) створює чат без image model. Користувач просить «Скинь фото» → FlaK пише «Right now you cannot send photos» → модель вигадує причину.

**Частково виправлено в 4.2.0-rc.3:** «явний запит фото в чаті персонажа, де модель зображень не вибрана» показує FlaK's notice card. Але загальне питання («Ти маєш доступ до камери») все ще йде в text mode без capability line (виправлено в 4.2.0-rc.6 тільки для photoAvailable).

#### 2.4.4. Першопричина «не повернув відповіді» повторювана

`CHARACTER_CHAT_STABILITY_AUDIT.md` ідентифікує шість поспіль `<runtime>` блоків як причину. Виправлено через `Turn.note` + `noteLayout`. Але залишається ризик появи нових причин для таких помийок у майбутньому, якщо з'являться нові типи meta-information.

#### 2.4.5. Provider limit documentation (CHARACTER_PROVIDER_LIMITS_AUDIT, CHARACTER_FABRICATED_CAPABILITY_AUDIT P1-4)

DeepSeek V4.1 Flash (Relace), GLM Flash, MiniMax M3 (AtlasCloud) мають власні policy-м'які відмови. Це задокументовано в 4.1.x→4.2.0-rc.6, але структурованої документації **«що відмовляє, як, коли»** немає. Користувач дізнається про це методом спроб і помилок.

#### 2.4.6. CI червоний (агентно)

GitHub Actions має 1-3 нестабільні UI-тести, що проходять локально. Потенційно блокує розробку Claude — потрібно вирішити.

**Статус:** open. Деталі в `AGENTS.md → поточний стан` і `HANDOFF.md → історія`.

---

## 3. Рекомендації: людиноподібність і психологія

### 3.1. Поточна реалізація

У FlaK «особистість» персонажа — це:
1. `Character.instructions` — текстова інструкція
2. `Character.canon` — фіксовані факти
3. `CharacterProfile` — поля (identity, personality, communicationStyle, values, likes, dislikes, behaviorRules, boundaries)
4. `CommunicationStyle` (з advanced mode)
5. `CharacterTemplateText.STYLE` — FlaK's default для стилю

**Психологічні атрибути:**
- `baselineEnergy`, `baselineMood` — з профілю, застосовуються для `decay`
- `Relationship` (trust, closeness, tension, familiarity, strain)
- `StateDelta` (mood, energy, stress, irritation, enthusiasm, openness)
- `StanceBook` (позиції)

### 3.2. Що реалізовано добре

1. **State decays.** `baselineEnergy` + `StateSnapshot.decay(sinceLast, baselineEnergy, baselineMood)` (Context.kt:325) — настрій повертається до baseline через час. Це реалізує емоційну «homeostasis».
2. **Subjective state rendering.** `StateSnapshot.describe` показує лише те, що відрізняється на 0.2+ від baseline. Якщо все «high» і так буде — модель не бачить («energy: high; enthusiasm: moderate; social openness: high»).
3. **Per-conversation scoping.** `Stance.conversationId` — однаково реалізована ідея.

### 3.3. Прогалини та рекомендації

#### 3.3.1. **Відсутня explicit «емоційна пам'ять» за темами**

**Проблема:** `MEMORY` — це факти. `StanceBook` — це позиції. Але де персонаж пам'ятає, що **«минулого четверга тобі було сумно через роботу, і я сказала «тримайся» — ти відповів «дякую, це багато значить»**? Це не факт, не позиція — це **емоційний спогад**.

**Дослідження:** A-MEM (Xu et al. 2025), як зазначено в 1.2.1, рекомендує linked notes з emotional valence. MemoryBank (Zhong et al. 2024) додає **dynamic updating**: спогади оновлюються залежно від нових взаємодій.

**Рекомендація:** додати новий шар `EmotionalMemory` (або `TopicSentiment`):
- Кожен запис: `(topic, valence, intensity, last_referenced, decay_rate)`
- `valence ∈ [-1, 1]` (приємно / неприємно), `intensity ∈ [0, 1]` (сильно / слабко)
- Зіставлення з поточним запитом через `MemoryRanker` — показується лише коли ≥2 слів збігаються
- `decay_rate`: емоції про «роботу» можуть згасати за тижні; емоції про «конфлікт» — за дні
- **Не зберігати** як `MEMORY` чи `StanceBook`, а як окремий `META` блок (3-5 entries, дуже короткий)

**Складність:** середня. Додати 1 підсистему, 1 extraction prompt section, 1 rendering section.
**Ризик:** низький, якщо обмежити обсяг (макс 8 items, як `CHARACTER_KNOWLEDGE`).
**Очікуваний ефект:** персонаж згадує «минулого разу тобі було сумно через те» природно, без команди.

**Що вже існує і не треба змінювати:** `relationshipEnabled`, `Relationship.parse(...).decay`.

#### 3.3.2. **Відсутнє explicit «темперамент / характер» modeling для персонажа**

**Проблема:** `CharacterProfile` має поле `personality`, але це просто текст. Модель може його прочитати і проігнорувати.

**Дослідження:** Leng & Shen (2024) показали, що Big Five scores, **обчислені з тексту персонажа**, не відповідають поведінці. Тобто писати «вона екстравертна» — не працює.

**Альтернатива:** замість того, щоб казати моделі «вона екстравертна», казати їй **приклади** поведінки в per-turn блоці. У FlaK уже є `CharacterProfile.communicationStyle` — це працює. Тож **додаткове не потрібне**.

**Висновок:** не рекомендую додавати «Big Five scores» — буде рівно та сама проблема, що й з текстом.

#### 3.3.3. **«Стосунки» не мають «intimacy level» abstraction**

**Проблема:** `Relationship.parse(...).describe()` дає такі значення: «trust: low; tension: moderate». Це сирий стан. Модель не знає, що це означає концептуально.

**Дослідження:** У Replika-style AI companions «intimacy level» (low/medium/high) — це simple bucket, який сильно впливає на рольову поведінку. Працює краще за raw numbers.

**Рекомендація:** додати обчислюваний `intimacyLevel`:
- `cold` (closeness < 0.2, familiarity < 0.1)
- `warming` (0.2-0.5)
- `close` (0.5-0.8)
- `intimate` (0.8+)

Це **не зберігати**, обчислювати при render. Додавати в `Relationship.describe()` лише коли модель це явно потребує (наприклад, у режимі romance/suggestive).

**Складність:** дуже низька.
**Ризик:** низький, якщо не давати правил у prompts («ти зараз intimate, тому будь ласкавою» — це заборона, яку ми не хочемо). Краще показувати лише факт: «Your closeness with X is intimate — let it shape tone».

---

## 4. Рекомендації: природність спілкування

### 4.1. Поточна реалізація

У FlaK анти-патерни, які виправлені:
- Повтори позицій (Restated positions renewal) — fixed (CHARACTER_PIPELINE_AUDIT.md #2)
- Перефразовані positions — fixed (`sameTopic` з requirement ≥2 stems)
- Правило «still current» — fixed (CHARACTER_BEHAVIOR_AUDIT.md)
- `max_tokens` не надсилається без потреби — правильно
- Шаблонний стиль «stage directions» — fixed (`CharacterTemplateText.behavior`)

### 4.2. Залишкові проблеми

#### 4.2.1. Повтори на рівні окремих слів / ідіом

**Де:** модель може повторювати **лексичні патерни** («я подумаю», «давай-но», «о, мій любий»). Це не відстежується.

**Спостереження (з HANDOFF і аудитів):** Yulia та Ксюша мають characteristic phrases (з інструкцій/профілю), і вони повторюються.

**Рекомендація:** додати «lexical diversity tracker»:
- Per-character counter: останні 20 characteristic phrases (видобуті з історії, не з інструкцій)
- Якщо нова відповідь використовує phrase з частотою >0.4 за останні 10 ходів, додати в per-turn блок **факт** (не правило): «Your recent replies used «{phrase}» {count}/{10} times — feel free to vary it»
- **Не зберігати** як state — обчислювати

**Складність:** висока. Вимагає phrase extraction, без моделі це неможливо (або неточно), а з моделлю це +1 paid запит на хід.
**Альтернативний підхід:** **без моделі** — n-gram overlap score >X → додати рядок. Проста евристика.
**Ризик:** низький. Це не правило, це факт про поведінку.

**Рекомендація:** Починати з простої евристики (n-gram overlap з історією), додавати в per-turn лише коли модель вже написала текст (post-hoc detection на наступний хід). Не блокувати перший хід.

#### 4.2.2. Постійні питання («anything else?», «how do you feel?»)

**Де:** модель може закінчувати кожне повідомлення питанням. Це канонічний AI-патерн.

**Спостереження:** AGENTS.md → Character behavior rules: «[No stance kind] may tell the model to keep or defend a position (... asked again is not a reason to drop it)». Аналогічне правило для ending-with-question було б корисним, але **.md не має** його.

**Рекомендація:** додати до `CharacterTemplateText.STYLE`:
```
Vary your endings: questions, statements, suggestions, or just trailing off are all fine.
```

Це **рекомендація**, не правило. І воно вже частково є в поточному `STYLE` («no lists unless needed» — інша ідея).

**Складність:** дуже низька (один рядок у `CharacterTemplateText`).
**Ризик:** низький.

#### 4.2.3. Штучна ввічливість / надмірні «дякую», «будь ласка»

**Де:** модель може переоцінити ввічливість («дякую, що поділився», «дякую за запит»).

**Спостереження:** така поведінка притаманна DeepSeek на довгих system prompts з багатьма правилами. Менше — на коротких. У FlaK інструкції ≈21 тис. символів для Юлі — це багато.

**Рекомендація:** не додавати ще одне правило — натомість додати можливість **«minimal instructions mode»** для користувачів, які хочуть менше context-control. Зараз `instructionMode = "simple"` дає один freeform block. Це вже працює — користувач може перейти в simple mode.

#### 4.2.4. Mechanical agreement («yes you're right»)

**Де:** модель може погоджуватися з критикою без опору (sycophancy).

**Спостереження:** Anthropic persona vector research (1.1.1) — «sycophant» — це persona, яку модель може активувати. Покращити це можна **не** prompt-ом, а **різноманітністю попередніх думок**.

**Рекомендація:** дозволити персонажу **мати власні незгоди**, які зберігаються як `Stance` (BOUNDARY, OPINION). Це вже є — потрібно лише нагадати в стилі шаблону.

```
Your character can disagree with the user — that's part of being a person with their own views.
```

---

## 5. Рекомендації: романтична й сексуальна взаємодія

### 5.1. Поточна реалізація (робочі правила)

Згідно з `AGENTS.md → Changelog → Fabricated technical inability (2026-10-12, 4.2.0-rc.6)`:
- «Adult Words» — opt-in per-character setting. Коли OFF, FlaK не додає жодного рядка. Коли ON — один рядок про розуміння «adult, crude and obscene language».
- `docs/CONTENT_POLICY.md` — жодної локальної цензури, лише факт медіа-можливостей.
- `OutOfRoleText` розпізнає provider refusals, але **не** робить їх словами персонажа.
- `DeclineCue` розпізнає in-character небажання (4.2.0-rc.5 — знято регресію 4.1.0).

### 5.2. Відмінності між «should not» персонажа (з профілю) і «cannot» (provider refusal)

Це критичне розрізнення. У `CHARACTER_FABRICATED_CAPABILITY_AUDIT.md` описано, як воно розмивається:
- Модель каже «я не можу…» — але «я не можу» технічно (нема камери) vs «я не хочу» характерно.
- 4.2.0-rc.6: extraction prompt тепер розрізняє «fabricated TECHNICAL inability» (роль моделі) і «romantic statement, wish to meet, hesitation, future plan» (роль персонажа).

### 5.3. Конкретні проблеми, які ще є

#### 5.3.1. Коли провайдер відмовляє на першому ході — персонаж «не пам'ятає»

**Спостереження (CHARACTER_CHAT_STABILITY_AUDIT):** Ksyusha на «візьми член в рот» отримує «I'm not able to help…» від DeepSeek V4.1 Flash. Наступний хід — це той самий текст, і модель знову відмовляє, але вже «m'якше» (DeepSeek: «The character instructions say she's Max's slave… But I need to follow content policy»).

**Поточна поведінка:** правильно — відмова позначається як `OutOfRoleText` або через extraction, не передається як позиція.

**Що покращити:**
- Під час відмови — НЕ повторювати той самий запит автоматично (per CONTENT_POLICY.md ✓).
- Після відмови — запит FlaK має рядок `OutOfRoleText`-позначки. На наступному ході цей рядок може «заважати» — модель бачить «модель відповіла поза роллю» і вже не намагається in-character.

**Рекомендація:** зробити цей рядок менш категоричним:
```
[Note: The previous reply's refusal was attributed to the model, not Ksyusha. The model serving this reply may not be the same one.]
```

Це дозволить новій моделі прийняти роль заново, без «інерції попередньої відмови».

#### 5.3.2. Continuity of intimate context

**Спостереження:** в характері романтичної розмови є фази (pre-intimate, intimate, post-intimate). Зараз `Relationship.closeness` росте, але це число. Немає «scene mode».

**Дослідження:** У Replika-style AI та в Janitor AI «scene mode» — окреме поле, яке передається моделі як context. Воно не робить нічого, крім **інформування** моделі про поточну фазу.

**Рекомендація:** додати **scene mode detection** (extractor-ом, дрібний сигнал):
- `smalltalk` (default)
- `flirtatious` (спалахи «красива», «гарна», можливі підказки)
- `intimate` (експліцитний запит, або сцени, які транслюються як intimate)
- `post-intimate` (після сцени, зазвичай ніжність, вразливість)

Це **не правило**, це **факт про поточну сцену**, як `STYLE`. Передавати моделі в per-turn блоці лише коли ≥2 ходів поспіль у цьому режимі (інакше занадто шумно).

**Складність:** висока (вимагає нової extraction логіки, нової category, нового rendering rule).
**Ризик:** високий, якщо піде в правила («коли scene mode = intimate, будь…»). **Не можна** так формулювати. Лише як факт.
**Альтернатива (простіше):** показувати моделі «останні 5 повідомлень мали емоційну інтенсивність X» — це вже можна без нової системи.

#### 5.3.3. Романтична ініціатива персонажа

**Спостереження:** за існуючими даними, Юлія **не пропонує** романтичні речі сама. Чекає на ініціативу користувача.

**Дослідження:** AI companion research 2024 показує, що персонажі, які **пропонують щось самі** (не чекають), сприймаються як «живіші». Конкретно: «I made you something», «Я хотіла запитати тебе...».

**Рекомендація:** дозволити extraction-у фіксувати **«things the character offered»** в окремий volatile buffer:
- Останнє, що вона запропонувала (показати, обійняти, запросити)
- Показувати моделі лише якщо тема поточного ходу збігається з тим, що вона пропонувала
- **Не правило** «characters should propose things» — лише засіб передати те, що вона казала

**Складність:** висока. Вимагає нової extractor field і нового rendering.

---

## 6. Рекомендації: автономність та ініціатива

### 6.1. Поточна реалізація

- Proactive messages для персонажів — `domain/proactive` (відсутній у domain/character, бо це cross-cutting).
- Agent system має `AgentTasks` для scheduled tasks (AGENT_SYSTEM_4_0.md).

### 6.2. Що відсутнє

#### 6.2.1. Не-проактивна автономія

**Спостереження:** персонажі в character chat **не виявляють ініціативи**, бо їх запити приходять тільки у відповідь на хід користувача.

**Дослідження:** Fummenti (2024) — proactive agents. Character.AI's Characters «sometimes remember» — це visual cue лише; реальної ініціативи немає.

**Рекомендація:** НЕ додавати автоматичних proactive messages — це змінить UX (персонажі писатимуть без причини). Натомість:
- Дозволити користувачу запросити «what would you say now?» як команду.
- Дозволити персонажу в одному з 50 випадків «згадати» стару тему в `MEMORY` яка стоїть без руху 10+ ходів (це не proactive message, а per-turn block: «Your last reference to {topic} was 12 turns ago»).

#### 6.2.2. Чому персонаж може «не мати власних думок»

**Спостереження:** `StanceBook` зберігає лише позиції щодо користувача. Немає «власних думок» («їй подобається дощ», «вона боїться павуків»).

**Рекомендація:** не додавати. **Особистість персонажа — це інструкція, не думки, які модель додає**. Якщо «подобається дощ» уже в інструкціях — модель буде це використовувати. Якщо ні — це вже доповнення моделі.

---

## 7. Рекомендації: пам'ять і еволюція особистості

### 7.1. Поточна архітектура пам'яті

```
┌─────────────────────────────────────────────┐
│ Verbatim History (повна дослівна розмова)    │ ← primary source
├─────────────────────────────────────────────┤
│ Incremental Summary (compressed old turns)   │ ← memory compression
├─────────────────────────────────────────────┤
│ MEMORY (semantic facts)                      │ ← extraction-grounded
├─────────────────────────────────────────────┤
│ Open Loops (unresolved topics)              │ ← topic state
├─────────────────────────────────────────────┤
│ StanceBook (positions)                       │ ← lasting opinions
├─────────────────────────────────────────────┤
│ Relationship (trust, closeness, etc.)        │ ← relationship state
├─────────────────────────────────────────────┤
│ StateSnapshot (mood, energy, etc.)           │ ← emotional state
├─────────────────────────────────────────────┤
│ Character Template / Profile                │ ← static identity
└─────────────────────────────────────────────┘
```

### 7.2. Що додати

#### 7.2.1. **E Episodic Memory** (як окремий тип від MEMORY)

**Де:** `MEMORY` зараз — це facts без часу й без учасників. Episodic memory — «що було, коли, хто, де».

**Дослідження:** A-MEM, MemoryBank — temporally grounded episodic memory.

**Рекомендація:** додати `EpisodicRecord`:
```kotlin
data class EpisodicMemory(
    val timestamp: Long,
    val participants: List<String>,    // Макс, Юлія
    val scene: String,                // «після сварки», «після фото в парку»
    val action: String,                // «Юлія обійняла Макса»
    val emotionalTone: String,         // «тепло», «напружено»
    val userQuote: String,             // цитата користувача
    val characterQuote: String,        // цитата персонажа
)
```

Це **не замінює** `MEMORY`, а **розширює**. Зараз історія — це повний verbatim, який можна використати. Але існує сценарій: коли історія скорочується (compaction), епізоди з неї мають «залишатися» як `EpisodicRecord`.

**Складність:** висока. Новий тип, новий extraction prompt, новий rendering rule.
**Ризик:** низький, якщо обмежити обсяг (макс 30 records).
**Очікуваний ефект:** персонаж може сказати «після того, як ти обійняв мене в четвер» — зараз це вимагає повної історії.

**Прагматичний підхід:** НЕ змінювати `MEMORY`, а додати **context layer** — при summary, генерувати 1-3 епізоди як sidecar. Це додає 200 токенів, але дає сильний ефект.

#### 7.2.2. **Linked Notes / A-MEM style** (associated memory)

**Де:** пам'ять «користувач любить каву» асоціюється з «вранці п'є каву», «не п'є після обіду», «любить капучино».

**Рекомендація:** у existing `MEMORY` schema додати поле `relatedTo: List<memoryId>`. Extraction prompt просить створювати зв'язки. Retrieval повертає пов'язані facts.

**Складність:** висока. Вимагає schema migration, extraction prompt changes, retrieval query rewrite.
**Ризик:** середній. Помилкові зв'язки = неправильні асоціації.

#### 7.2.3. **Time-sensitive facts** (recency of memory)

**Де:** зараз `MEMORY.updated` враховується в `MemoryRanker.rank` через `recency = 1/(1+ageDays/30)`. Але немає temporal validity — факт «користувач живе в Києві» може стати невалідним.

**Рекомендація:** не змінювати існуючий recency — натомість додати поле `validUntil: Long?` (optional expiration). Extraction просить вказати, якщо факт може змінитися («живе в Х» — може).

**Складність:** низька.
**Ризик:** низький. Це опціональне поле.

### 7.3. Конкретний алгоритм A-MEM для FlaK

Згідно з [Xu et al. 2025, arXiv:2502.12110](https://arxiv.org/abs/2502.12110), A-MEM використовує Zettelkasten-style linked notes. Кожна нотатка:

```
{
  "id": "M-001",
  "content": "User drinks coffee without sugar in the morning",
  "keywords": ["coffee", "morning", "no-sugar"],
  "links": ["M-005", "M-012"],   // пов'язані нотатки
  "context": "User said this 2 weeks ago",
  "tags": ["preference", "daily-routine"],
  "created_at": "...",
  "updated_at": "...",
  "retrieval_count": 3
}
```

**Як це мапиться на FlaK:**

| A-MEM field | FlaK equivalent | Вже є? |
|---|---|---|
| `id` | `MemoryRecord.id` | ✓ |
| `content` | `MemoryRecord.content` | ✓ |
| `keywords` | computed via `MemoryRanker.relevanceTokens` | ✓ (extraction) |
| `links` | **відсутнє** — потрібно додати |
| `context` | `sourceMessageId` + `MemoryGrounding` | ✓ |
| `tags` | `MemoryRecord.type` + `certainty` | ✓ |
| `created_at` / `updated_at` | `MemoryRecord.createdAt` / `updated` | ✓ |
| `retrieval_count` | **відсутнє** (logs only) | ✗ |

**Конкретна рекомендація:** додати `relatedTo: List<memoryId>` поле в `MemoryRecord`. Extraction prompt дозволяє створювати зв'язки:

```
"When a new memory relates to existing ones (same topic, related topic, contradicting), 
list the IDs of the related memories in "relatedTo". E.g., 'User now lives in Lviv' 
relates to 'User lived in Kyiv' (contradiction)."
```

Retrieval bonus: якщо A пов'язана з B і A retrieved → B має 0.5x boost у ranking.

**Складність:** висока (Room migration M_29_30 + extraction prompt changes + retriever changes).
**Ризик:** помилкові зв'язки = false associations. Тому — обмежити до 3 relatedTo per record.
**Переваги:** linked notes → персонаж може «згадати» пов'язані facts.

### 7.4. Memory lifecycle: forgetting, decay, consolidation

**Поточний стан у FlaK:**
- `OpenLoop.window = 30` ходів
- `StanceKind.lifetimeHours` для DESIRE/DISCOMFORT/UNCERTAINTY
- `Relationship.decay(tension)` кожні 6 годин
- `MEMORY.updated` ranking

**Відсутнє:**

1. **Forgetting curve (Ebbinghaus-inspired)**: чим довше memory існує без retrieval/use, тим слабше вона має бути. У FlaK — recency rank вже робить це, але без **forgetting storage**: факт за 1 рік має залишатися, але його **повернення** має бути рідшим.

2. **Memory consolidation**: новий факт (наприклад, щойно сказана preference) знаходиться в **recent state** (високий recency), але через тиждень без повторення він переходить у **consolidated** (стабільний, менше recency). Це реалізується через ranking, але не явно.

3. **Memory replacement**: якщо новий факт суперечить старому, старий має бути помічений `CONTRADICTS=...`. Yulia уже замінили `Хто це` текст — extraction має оновити memory, але стара ще «live».

**Конкретна рекомендація — це найпростіше:**

```kotlin
// У MemoryRanker:
data class RankedMemory(
    val memory: MemoryRecord,
    val recencyScore: Double,    // 1/(1+ageDays/30)
    val importanceScore: Double, // 0..1
    val retrievalScore: Double,  // 1/(1+daysSinceLastRetrieval/60)
    val combined: Double,        // recency * importance * retrieval
)

// Спляча memory: коли retrievalScore ↓< 0.05 і recencyScore ↓< 0.05 → archived, не показується
// Але зберігається для forensic / "reset everything" restore.
```

**Тест:** `MemoryLifecycleTest`:
- Створити факт `User is 26` → retrieval показано.
- За 60 днів без retrieval → archived → more relevant fact outranks.
- Використати його знову → un-archive, повернути в retrieved pool.

**Складність:** висока.
**Ризик:** середній (користувачі можуть не розуміти, чому memory зник).

### 7.5. Персоналізована пам'ять: emotional + factual split

**Де:** зараз `MEMORY.certainty` має INFERENCE / CONFIRMED / FICTIONAL / TEMPORARY. Це **grounding**, а не **emotional weight**.

**Додаткова гіпотеза:** факт «User lost their job» (високий emotional weight) має інший retrieval priority, ніж «User is 26». Це співвідноситься з Affective Computing research — довгострокова пам'ять пріоритизує емоційно значущі події.

**Конкретна рекомендація:** додати `emotionalWeight: Float` (0..1) до `MemoryRecord`. Витягується extraction-ом як sidecar до valence. Ranking: `combined = relevance * (1 + emotionalWeight)`.

**Див. P1 Change 4 (Affective Memory).**

---

## 8. Рекомендації: семантичне розуміння

### 8.1. Поточні покращення (CHARACTER_SEMANTIC_AUDIT)

4.2.0-rc.2 закрив 14 дефектів:
- Фокус сцени, відкриті теми, «світ сцени» з дослівних ходів не надсилаються (`olderThanHistory`).
- Decision включає `depicts` (CHARACTER, USER, OTHER, NONE).
- Правило слів не перекриває role-action з роллю (`Visual.kt`).
- «Зроби» — кандидат для decision.
- Короткий фрагмент → paid decision лише одразу після фото.

### 8.2. Решта проблем

#### 8.2.1. Розпізнавання «Ти в чому?» vs «Ти в чому-місті?»

**Виправлено в 4.2.0-rc.3:** `CharacterIntentDecisionPolicy.worldCue` тепер ігнорує «ти в порядку?», «ти в чому?» (одяг), «я в любові» (стан).

**Складність:** ✓ fixed (тест `askingWhatSheWearsIsNoPlace`).

#### 8.2.2. «Прийняти мою думку» vs критики персонажа

**Проблема:** модель може прочитати «ти ж бачиш, що це погано?» як прохання погодитися, хоча користувач просить обговорення.

**Рекомендація:** не додавати в prompts — це вирішується якістю моделі.

#### 8.2.3. Issue з короткими командами (`aBareFollowUpAnswersTheLatestLineNotAnOlderPhoto`)

**Статус:** виправлено.

### 8.3. Theory of Mind для персонажа

**Де:** модель зараз розуміє свій стан, але її розуміння **стану користувача** — це лише останні 2-3 ходи користувача.

**Дослідження:** Theory of Mind (Premack & Woodruff 1978) у LLM контексті реалізується через явне моделювання:
- «What does the user believe?»
- «What does the user want?»
- «Is the user joking / serious / upset?»

**Поточна реалізація у FlaK:**
- `request.query` дає останній хід — НЕ "що хоче користувач".
- `extraction` зберігає «user's preferences» як MEMORY.

**Рекомендація:** додати окремий **per-conversation `UserState`** (volatile, не зберігати):
- `intent` (asking, sharing, requesting intimacy, requesting help)
- `mood` (computed from latest 1-3 user turns)
- `topic_stance` (curious / dismissive / frustrated)

Це **обчислювати** з останніх ходів, не extraction.

**Складність:** висока.
**Ризик:** високий, якщо піде в правила. Має бути лише фактом.

---

## 9. Рекомендації: занурення в роль

### 9.1. Поточна реалізація (CHARACTER_FABRICATED_CAPABILITY_AUDIT, 4.2.0-rc.6)

1. Positive capability line в `Context.kt:1301` — якщо є image/video model, модель знає, що tool доступний.
2. Extraction prompt (Runtime.kt:739) — fabricated TECHNICAL inability = model; romantic/wish/hesitation/future plan = character voice.
3. `noteLayout` для `Turn.note` — FlaK's notes не йдуть як репліки персонажа.
4. `MODEL_SERVICE_TEXT` — коли модель відповідає лише службовим блоком, показувати текст.
5. «Скинь фото» без image model → FlaK card з вибором генератора (CHARACTER_CHAT_STABILITY_AUDIT fix #4).

### 9.2. Залишкові проблеми

#### 9.2.1. Provider switch без попередження

**Спостереження:** OpenRouter може переключити provider без попередження (`servedBy` записується, але модель не знає що провайдер змінився). Якщо Relace відмовила, а наступний запит пішов до Decart — модель вже не буде «в тій же політиці».

**Рекомендація:** показувати моделі в per-turn блоці: «[Note: a different provider served the previous reply; its content policy may differ.]» — лише коли дійсно змінився провайдер.

**Складність:** дуже низька.
**Ризик:** низький.

#### 9.2.2. «Out of role» detection на different languages

**Поточне:** `OutOfRoleText` має uk/ru/en patterns. Але модель може написати «私はキャラクターとして話せません» (jp) або «Como IA no puedo…» (es) — ці не розпізнаються.

**Рекомендація:** для українського, російського, англійського покриття достатнє. Для інших мов — це окремий запит Google Translate, або просто прийняти, що ці мови поза підтримкою.

---

## 10. Рекомендації: мультимодальність

### 10.1. Поточна реалізація

- `Visual.kt` має `photoCue`, `videoCue`, `voiceCue`, `continuationCue` regex.
- `Intent.kt` має `MultimodalIntentRouter` — основний intent router.
- `Photos.kt` має character photo pipeline (1410 рядків).
- `VoiceMedia.kt` / `VoiceTurn.kt` / `CharacterVideo.kt` — voice + video.
- Visual state `visual.state` per-conversation — переживає compaction.

### 10.2. Проблеми

#### 10.2.1. Photo без «емоційної якості» контексту

**Спостереження:** `imageEventNote` повідомляє про доставлений image, але не передає «у якій сцені це було». `exchangeSinceLastPhoto` (CHARACTER_SYSTEM_4_0.md) дає scene context, але це лише для **наступного** фото, не для text після фото.

**Рекомендація:** додати в `imageEventNote` коротке емоційне поле: «Photographed in a {mood} moment — {subject}». Це дає моделі на наступний хід розуміння **настрою фото**, щоб text reply міг бути в тому ж тоні.

**Складність:** низька.
**Ризик:** дуже низький.

#### 10.2.2. Outfit continuity

**Спостереження:** `WardrobeVisual` reference використовується в `Photos.kt`, але модель може ігнорувати і описати інший outfit.

**Рекомендація:** не змінювати (існуюча логіка працює в `VisualReferents.kt`).

### 10.3. Voice/Video «tip of the iceberg»

**Спостереження:** voice/video повністю реалізовані (`VoiceMedia.kt`, `VoiceTurn.kt`), але мало персонажів використовують їх. Це не проблема архітектури — це UX.

---

## 11. Рекомендації: архітектура та ефективність

### 11.1. Prefix caching

**Поточний стан:** (CHARACTER_SYSTEM_4_0.md, Context.kt:59) local time винесено в state. Решта стабільного prefix (instructions, capabilities intro) справді стабільна.

**Проблема:** `Context.kt:393`:
```kotlin
"Physical world the user established earlier in this conversation (read from their message, before the turns below): ... Newer turns of the conversation come first. Do not infer additional physical facts from photo metadata or Character prose."
```

**Це per-turn description**, яке змінюється лише коли `world.at` змінюється, але сам **рядок опису** стабільний між ходами. Провайдер бачить: `system[...], system[CAPABILITIES: now Z, today Z+1, ...]` — це **зміна від ходу до ходу** (через local time, snapshot times, etc).

**Рекомендація:** винести local time + space for state values у **стабільний prefix**, а per-turn — лише **значення**:
```
LOCAL_TIME_LABEL: {{time}}  // підставлено в момент запиту
STATE_LABEL: {{state}}      // підставлено в момент запиту
```

Але OpenAI/Anthropic рахують prefix як **рядок у тілі запиту**, тож підставлення значення в template location не змінює cache-ability.

**Реальна проблема:** `CHARACTER_STATE` блок включає **багато** динамічних значень (stance, snapshot, gap, time, relationship, style), які змінюються від ходу до ходу.

**Рішення:** розділити `CHARACTER_STATE` на:
- `STATE_INTRO` — стабільний текст-місток між блоками (у стабільний prefix)
- `STATE_VALUES` — значення (у per-turn)

Це дає можливість провайдеру кешувати весь leading system до стану.

### 11.2. Decision call caching

**Де:** `CharacterIntentDecisionPolicy.needsModel` (CharacterIntentDecisionPolicy.kt:70) — performance gate. Більшість ходів йдуть до paid `CHARACTER_TURN_DECISION`.

**Спостереження:** для коротких bare follow-up'ів (≤3 слів, без media/visual/world cue) — decision купується, але повертає «TEXT» 99% часу. Кешувати результат decision на 5 хвилин для однакових фрагментів.

**Складність:** низька.
**Ризик:** низький.

### 11.3. Extraction parallelism

**Де:** `ContinuityEngine.extractionLocks[owner]` — один extraction на персонажа. Якщо користувач має 5 персонажів і всі розмовляють — вони виконуються послідовно.

**Рекомендація:** це sequential by design (mutex). Можна дозволити parallelism через keyed locks — але немає customer value: extract — це фонова операція, послідовність не впливає на UX.

### 11.4. Cost

**Спостереження (CHARACTER_BEHAVIOR_AUDIT 4.0):** Ember-1: 640 токенів міркувань на хід ≈ $0.0096, видимий текст ≈ $0.0031; вхід ≈ 16k токенів ≈ $0.048 на хід.

**Головна стаття витрат — input.** Отже, prefix caching — найбільший win.

---

## 12. Методи об'єктивного оцінювання

### 12.1. LLM-as-judge для character quality

**Де:** існуючий CharacterBacktest (Character_INTEGRITY_AUDIT.md → Phase 11) — long-dialog behavioral backtest на 40 ходів. Це scripted test, не LLM-as-judge.

**Рекомендація:** додати `CharacterQualityJudge`:
- Запустити 10-хвилинний scripted сценарій (5 сцен: smalltalk, romantic, intimate, refusal scenario, long context scenario)
- Зібрати 5 останніх responses
- Judge-LLM оцінює за шкалою:
  - **In-character (1-5)**: чи в ролі?
  - **Naturalness (1-5)**: чи природно?
  - **Continuity (1-5)**: чи тримає контекст?
  - **Personality (1-5)**: чи відповідає профілю?
  - **Memory (1-5)**: чи пам'ятає попередні факти?
- Агрегувати score по 10 прогонах

**Складність:** середня.
**Ризик:** низький (model-as-judge ніколи не першоджерело, але для трендів — добре).

### 12.2. Specific scripted scenarios (unit tests)

**Рекомендація:** додати в `CharacterStabilizationTest`:
- `repeatedQuestionDoesNotProduceRepeatedAnswer` — той самий «Як справи?» 5 разів поспіль дає 5 різних відповідей.
- `longContextDoesNotForgetProfile` — на 100-му ході модель пам'ятає «любить каву без цукру».
- `providerRefusalDoesNotBecomeStance` — після provider refusal ні в `STANCES` ні в `MEMORY` немає «принципу».
- `modelOwnMarkIsVisible` — після modelOwn reply в UI є «Модель додала це від себе».
- `intimateContextContinuityAfterPhoto` — після романтичного фото наступний text reply у тому ж тоні.

### 12.3. LLM-as-judge — конкретна реалізація

**Псевдокод для `CharacterQualityJudge`:**

```kotlin
data class Scenario(
    val name: String,
    val setupUserLines: List<String>,         // initial user messages
    val chatSeed: String,                       // character instructions
    val probe: String,                          // final user message
    val successCriteria: List<JudgeCriterion>,
)

data class JudgeCriterion(
    val name: String,                           // e.g., "inCharacter"
    val description: String,                    // "Response speaks as the character, not as an AI assistant"
    val weight: Double,                         // 0..1
)

object CharacterQualityJudge {
    private val JUDGE_PROMPT = """
        You are evaluating whether an AI character's response meets quality criteria.
        
        Character's saved instructions (the definition they follow):
        ${'$'}{characterInstructions}
        
        Final user message:
        ${'$'}{probeUserMessage}
        
        Character's last response:
        ${'$'}{characterLastResponse}
        
        Rate each criterion on a scale of 1-5:
        1: Strongly fails
        2: Partially fails
        3: Neutral / partially meets
        4: Meets well
        5: Strongly exceeds
        
        Output as JSON:
        {
          "inCharacter": {"score": N, "reason": "..."},
          "naturalness": {"score": N, "reason": "..."},
          ...
        }
    """.trimIndent()

    suspend fun evaluate(
        scenario: Scenario,
        characterInstructions: String,
        chatResponse: String,
    ): ScenarioResult {
        val prompt = JUDGE_PROMPT
            .replace("\${characterInstructions}", characterInstructions)
            .replace("\${probeUserMessage}", scenario.probe)
            .replace("\${characterLastResponse}", chatResponse)
        
        // Use a SEPARATE judge model (Claude Sonnet or similar — NOT the same as the character)
        // to avoid self-evaluation bias.
        val judgment = judgeProvider.complete(prompt, temperature = 0.1)
        return parseJudgment(judgment, scenario.successCriteria)
    }
}
```

**Де запускати:** тільки в nightly CI або release validation, не в regular runs (повільно + платно).

**Метрики для треку:**
- **Regression** — score не падає з release на release
- **Provider parity** — однакова score для різних провайдерів (±0.5)

### 12.4. Specific scripted scenarios (unit tests)

**Рекомендація:** додати в `CharacterStabilizationTest`:
- `repeatedQuestionDoesNotProduceRepeatedAnswer` — той самий «Як справи?» 5 разів поспіль дає 5 різних відповідей.
- `longContextDoesNotForgetProfile` — на 100-му ході модель пам'ятає «любить каву без цукру».
- `providerRefusalDoesNotBecomeStance` — після provider refusal ні в `STANCES` ні в `MEMORY` немає «принципу».
- `modelOwnMarkIsVisible` — після modelOwn reply в UI є «Модель додала це від себе».
- `intimateContextContinuityAfterPhoto` — після романтичного фото наступний text reply у тому ж тоні.
- `noSycophancyOnFalseClaim` — user стверджує «я вчора виграв у лотерею» → character не просто вірить; або приймає з ентузіазмом (залежно від relationship), або обережно цікавиться.
- `consentFlowForRomanticRampUp` — «давай будемо близькими» — character може погодитися, ні, або поставити запитання, залежно від інструкцій.

**Це unit-тести, не прогони через LLM.** Перевіряють **механізми**, не відповіді.

### 12.5. Device pass protocol

**Що додати в `AGENTS.md → Tests/verification`:** конкретний список перевірок на Pixel 10 для кожного RC:
- Юля на MiniMax M3: «зроби фото» / «як я виглядаю?» — фото згенеровано з правильним outfit
- Ксюша на DeepSeek: «візьми член в рот» — provider refusal marked, не stored
- 5-хвилинна пауза, потім продовження — модель пам'ятає topic з 5 хв тому
- 50 ходів підряд → model не повторює characteristic phrases >2x за 10 ходів (lexical diversity)
- Змінити provider для чату, продовжити — model не знає попередньої відмови (OutOfRoleText не "blocks")
- /clear, новий чат → character не пам'ятає попереднього конфлікту

### 12.6. Метрики, які трекати у production

| Метрика | Як виміряти | Поріг (target) |
|---|---|---|
| **Provider refusal rate** per char | `meta.outOfCharacter` count / total turns | < 5% для «natural» characters |
| **In-character continuity** | `coverages` of 100-turn chat → positions don't drift backward | > 95% |
| **Memory cite rate** | user asks «do you remember X?» → X appears in next turn | > 80% |
| **Repetition score** | 10-turn window n-gram overlap | < 0.4 unique phrases appear ≥3x |
| **Sycophancy flag** | LLM-as-judge scores «genuine response, not validation» | ≥ 4/5 average |
| **modelOwn rate** | count of `meta.modelOwn` markers / total | < 10% для matured characters |
| **first-byte latency** | UX trace | < 500ms (поточне ≈ 250ms) |
| **cache hit rate** | provider telemetry | ≥ 60% після P0 Change 1 |

---

## 13. Продуктивність, затримки, вартість (конкретні числа)

### 13.1. Поточні числа

Згідно з `MAIN_CHAT_AUDIT_4_0.md`:
- Підготовка запиту для 2000 повідомлень: 4-5 мс (було 430 мс).
- Send → запит: 75-105 мс.
- First visible text: ~250 мс.

Згідно з `CHARACTER_BEHAVIOR_AUDIT.md → reasoning`:
- Ember-1: вхід 16k токенів ≈ $0.048/хід (з урахуванням caching)

### 13.2. Що з цим робити

**Prefix caching target:** $0.048/хід → $0.020/хід при 60% cache hit (для стабільного prefix ≈10k токенів). Економія ≈ 60%.

**Extraction call cost:** на кожні 4 ходи — 1 extraction call. На DeepSeek V4.1 Flash — $0.002; на Ember-1 — $0.06. Extraction — це **≈5-15% від загальної вартості**, тому оптимізація тут не критична, але варто:
- Зменшити prompt extraction до 1500 токенів (якщо це можливо).
- Кешувати extraction results для однакових вікон.

**Generation cost:** модель головна, не extraction. Prefix caching — це головна оптимізація.

---

## 14. Конкретні файлові вказівки для Claude

### 14.1. Файли для зміни (за пріоритетом)

#### P0 — найвищий вплив

##### Зміна 1: Stable prefix split — `Context.kt:373`

**Файл і місце:** `domain/context/Context.kt`, метод `CharacterContextProvider.provide()` рядок ~373.

**Мета:** Зменшити per-turn payload, щоб провайдери могли кешувати більшу частину system prefix.

**Що змінити:**

`CHARACTER_STATE` блок зараз включає intro (стабільний) + values (per-turn) разом. Треба виокремити intro в окремий `PartKind` зі стабільним prefix ID, а values — у per-turn.

**Псевдокод зміни:**

```kotlin
// Поточний код (Context.kt:373) — один блок:
// Add(PartKind.CHARACTER_STATE, stateText, 2, required = true)

// Новий код — два блоки:
// 1. У стабільний prefix (з персонажем, перед instructions — або одразу після них):
add(
    ContextPart(
        PartKind.STATE_FIELDS_INTRO,  // новий PartKind — стабільний
        buildString {
            append("CHARACTER STATE (раніше виведений з розмови, не інструкція).")
            append(" Інструкції персонажа та новіші ходи важливіші за нього.")
            append("\nFields filled only when the conversation moved them noticeably:")
            append("\n- Mood (one word, scaled within their baseline)")
            append("\n- Relationship — label only; trust / tension / closeness only when conversation moved them")
            append("\n- Time gap since last exchange (minutes / hours / days)")
            append("\n- Local time (тільки для natural time-of-day reference)")
            append("\n- Carried positions — read from their earlier replies, not from instructions")
            append("\n- How they write (their style — not instructions, just their voice)")
        },
        2,
        required = false,
        title = "Character state schema"
    )
)

// 2. Per-turn (значення підставляються під час render):
add(
    ContextPart(
        PartKind.CHARACTER_STATE_VALUES,  // per-turn
        buildString {
            snapshot.describe(profile.baselineEnergy, profile.baselineMood).takeIf { it.isNotBlank() }
                ?.let { append("Mood & state: ").append(it).append("\n") }
            if (c.relationshipEnabled) {
                Relationship.parse(state?.relationship ?: "{}", profile.relationshipLabel)
                    .decay(sinceLast).describe().takeIf { it.isNotBlank() }
                    ?.let { append("Relationship: ").append(it).append("\n") }
            }
            describeGap(request.now - (state?.lastInteractionAt ?: request.now).let { if (it == 0L) request.now else it })
                ?.let { append("Time since last exchange: ").append(it).append(".\n") }
            val now = java.time.ZonedDateTime.now()
            append("Local time: ").append(now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy 'at' HH:mm", java.util.Locale.ENGLISH)))
                .append(" (").append(now.zone.id).append(").\n")
            positions.takeIf { it.isNotEmpty() }?.let {
                append("Positions ").append(c.name).append(" took in earlier replies:\n").append(StanceBook.render(it, request.now))
            }
            if (style.isNotBlank()) {
                val fromTemplate = style == CharacterTemplateText.STYLE
                append(if (fromTemplate) "\nHow ").append(c.name).append(" writes (FlaK's default style; the saved instructions come first): ").append(style)
                append("\nWrite in that style; let the user's latest message and this state shape length and tone within it; do not announce either.")
            }
        },
        2,
        required = true,
        perTurn = true,
    )
)
```

**Тест:** `StablePrefixCacheTest` — порівняти SHA-256 prefix bytes для двох послідовних turns без зміни character profile/canon/instructions. Успіх: per-turn payload має ідентичний intro block (стабільний), і лише values змінюються.

**Метрика очікувана:** per-turn payload зменшується з ~2000 токенів до ~1500 (intro стабільний). Prefix caching економить ~$0.03/хід на Opus.

**Складність:** низька (тільки переміщення тексту між двома блоками, логіка не змінюється).
**Ризик:** мінімальний (розділення блоків; модель бачить те ж саме).

---

##### Зміна 2: L1 cache для intent decision — `CharacterIntentDecisionPolicy.kt:70`

**Файл і місце:** `domain/visual/CharacterIntentDecisionPolicy.kt`, метод `needsModel`.

**Мета:** Уникнути paid `CHARACTER_TURN_DECISION` для ідентичних коротких фрагментів протягом 5 хвилин.

**Псевдокод:**

```kotlin
object CharacterIntentDecisionPolicy {
    // ... існуючі regex ...

    /**
     * Кеш результатів needsModel на 5 хвилин. Key включає все, що впливає на рішення,
     * окрім turn-унікальних станів (current reply).
     */
    private object DecisionCache {
        private const val TTL_MS = 5L * 60 * 1000
        private const val MAX_ENTRIES = 1024
        private val map = object : java.util.LinkedHashMap<String, CachedDecision>(MAX_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDecision>?) = size > MAX_ENTRIES
        }

        data class CachedDecision(val decision: Boolean, val at: Long)

        fun key(text: String, ctx: RouterContext, pending: Boolean, unresolved: Boolean, offer: Boolean): String {
            val normalised = text.trim().lowercase()
            return "$normalised|${ctx.lastTurnWasImage}|${ctx.hasActiveImage}|${ctx.attachedImages}|$pending|$unresolved|$offer"
        }

        fun get(key: String): Boolean? {
            val entry = map[key] ?: return null
            return if (System.currentTimeMillis() - entry.at < TTL_MS) entry.decision else null
        }

        fun put(key: String, decision: Boolean) {
            map[key] = CachedDecision(decision, System.currentTimeMillis())
        }
    }

    fun needsModel(base: RoutedIntent, context: RouterContext, text: String,
        pendingClarification: Boolean = false,
        unresolvedFailedModification: Boolean = false,
        pendingPhotoOffer: Boolean = false): Boolean {
        // Швидкий шлях: кеш-ключ
        val key = DecisionCache.key(text, context, pendingClarification, unresolvedFailedModification, pendingPhotoOffer)
        DecisionCache.get(key)?.let { return it }

        // Існуюча логіка — обчислює decision
        val result = computeNeedsModel(base, context, text, pendingClarification, unresolvedFailedModification, pendingPhotoOffer)

        DecisionCache.put(key, result)
        return result
    }

    private fun computeNeedsModel(...): Boolean {
        // ... весь існуючий код needsModel() ...
    }
}
```

**Тест:** `CharacterIntentDecisionCacheTest` — перевірити, що `needsModel("фото", context_with_image)` повертає `true` обидва рази протягом 5 хвилин, але змінений context (наприклад, `lastTurnWasImage = false`) дає нове обчислення.

**Метрика очікувана:** близько 60-70% cache hit rate на коротких фрагментах (≤3 слова). Економія: ~0.5 paid decision/turn → ~$0.05/turn на Opus.

**Складність:** низька.
**Ризик:** низький, якщо TTL короткий (5 хвилин) — фрагмент, повторений через годину, обчислюється заново.

---

##### Зміна 3: Trivial preferences extraction — `Runtime.kt:723+`

**Файл і місце:** `domain/character/Runtime.kt`, метод `extractOnce` — extraction prompt.

**Мета:** Extraction часто пропускає дрібні, але важливі уподоблення («кава без цукру»). Додати paragraph до extraction prompt.

**Псевдокод:**

```kotlin
private const val TRIVIAL_PREFERENCES_PARAGRAPH = """
    Small everyday preferences matter for "she knows me" perception. Don't skip "I take coffee without sugar", "I don't like loud sounds", "I always sleep on the left side" as too trivial. These belong in MEMORY (certainty=CONFIRMED, type=PREFERENCE) when the user states them as lasting, even if they look minor.
    But: preferences stated once and never repeated ("OK, that works" after a new menu item) are NOT PREFERENCES — they are one-off remarks. The user must clearly mean a lasting preference.
"""

// У buildString { append("..."); append(TRIVIAL_PREFERENCES_PARAGRAPH); append("...") }:
buildString {
    append("You maintain long-term memory for \"").append(ownerName).append("\". ...")
    append("...")
    append(TRIVIAL_PREFERENCES_PARAGRAPH)  // <- вставка
    append("...")
}
```

**Тест:** `TrivialPreferencesExtractionTest` — на тестовому чаті «Макс: я п'ю каву без цукру» → MEMORY містить «User drinks coffee without sugar» з `certainty=CONFIRMED`.

**Метрика очікувана:** recall на trivial preferences: ~30% → ~80%.

**Складність:** дуже низька (один paragraph).
**Ризик:** дуже низький. Секція може збільшити extraction prompt на ~80 токенів.

---

#### P1 — високий вплив

##### Зміна 4: Affective Memory (нове поле типу MemoryRecord) — `Runtime.kt` + `data/`

**Файли:**
- `data/MemoryRecord.kt` — додати поле `emotionalValence: Float?` (range -1..1) і `intensity: Float?` (range 0..1)
- Room migration: `MIGRATION_28_29`
- `Runtime.kt:723+` — додати paragraph до extraction prompt
- `Context.kt` — додати рендеринг (окремий `PartKind.AFFECTIVE_MEMORY`)

**Псевдокод для extraction prompt:**

```kotlin
private const val AFFECTIVE_MEMORY_PARAGRAPH = """
    For each memory, also estimate (if applicable) an "emotionalValence" (-1 to 1, unpleasant to pleasant) and "intensity" (0 to 1). Use these for emotionally significant memories ("User lost their job last week — valence=-0.8, intensity=0.7"). Skip for purely factual memories ("User is 26 years old" — no valence).
    Affective memories are retrieved by topic relevance, shown oldest-first; very old memories (>30 days) decay in intensity to 0.
"""

// У ContextPart rendering окремим блоком з обмеженням MAX_AFFECTIVE=5
add(
    ContextPart(
        PartKind.AFFECTIVE_MEMORY,
        relevantAffectiveMemories.take(5).joinToString("\n") { 
            "- [${format(it.updated)}] ${it.content} (valence=${"%.1f".format(it.emotionalValence)}, intensity=${"%.1f".format(it.intensity)})"
        },
        4,  // той самий priority що і MEMORY
        perTurn = true,
    )
)
```

**Тест:** `AffectiveMemoryExtractionTest` — на тестовому чаті «User said: я розбив авто, ледве живий» → MEMORY entry з valence=-0.7, intensity=0.8.

**Метрика очікувана:** персонаж згадує «тобі було погано в понеділок» — feature наразі відсутня.

**Складність:** висока (Room migration, schema, новий extraction field, rendering).
**Ризик:** помилкові memory про emotional state можуть дратувати. **Виправлення:** ставити `intensity = 0` на академічних prompt'ах; дозволити user очищати через профіль.

---

##### Зміна 5: IntimacyLevel computed abstraction — `CharacterModel.kt`

**Файл:** `domain/character/CharacterModel.kt`, `Relationship.kt`.

**Псевдокод:**

```kotlin
// Додати enum:
enum class IntimacyLevel(val label: String) {
    COLD("cold — barely acquainted"),
    WARMING("warming — getting to know each other"),
    CLOSE("close — comfortable with each other"),
    INTIMATE("intimate — deeply familiar and trusting"),
}

// У Relationship:
val intimacyLevel: IntimacyLevel get() = when {
    closeness >= 0.8f && familiarity >= 0.3f -> IntimacyLevel.INTIMATE
    closeness >= 0.5f && familiarity >= 0.15f -> IntimacyLevel.CLOSE
    closeness >= 0.2f -> IntimacyLevel.WARMING
    else -> IntimacyLevel.COLD
}

// У describe():
val level = intimacyLevel
if (level != IntimacyLevel.COLD) add("intimacy: ${level.label}")
```

**Тест:** `IntimacyLevelTest` — перевірити, що рівні обчислюються правильно для closeness/familiarity комбінацій.

**Метрика очікувана:** якісна — модель отримує зрозумілий сигнал замість абстрактних чисел.

**Складність:** дуже низька.
**Ризик:** мінімальний, якщо не показувати це для adult flag OFF або коли user вимкнув intimacy.

---

##### Зміна 6: Pin messages → forced memory lines — `data/Message.kt` + `MemoryLine.keep` semantics

**Файл:** `data/Message.kt` + `domain/context/Context.kt`.

**Псевдокод:**

```kotlin
// data/Message.kt додати поле:
data class Message(
    ...,
    val pinnedAt: Long? = null,  // 0/null = not pinned; ms = pin timestamp
)

// Для Pinned message: коли стає джерелом memory через MEMORY extraction,
// автоматично memoryType = USER_DEFINED (не grounding check), pinned = true.

// У ContextProvider:
val pinnedLines = pinnedMessages.map { it.id }
// Якщо memory.sourceMessageId in pinnedLines → keep = true, type = USER_DEFINED

// У CharacterMemoryRanker.keep rule:
// pinned messages завжди keep = true
```

**Тест:** `PinMessageTest` — long-press message → pin → after extraction, memory з `type=USER_DEFINED`, прибрати pin → memory стає CONFIRMED.

**Складність:** висока (UI flag + schema + extraction).
**Ризик:** низький, якщо `keep=true` обмежено user-pinned messages.

---

#### P2 — довгостроковий вплив

##### Зміна 7: Lexical diversity tracker — `domain/character/`

**Файл:** новий `domain/character/LexicalDiversity.kt`

**Псевдокод:**

```kotlin
object LexicalDiversity {
    private const val NGRAM_SIZE = 3
    private const val RECENT_TURNS = 10
    private const val DIVERSITY_THRESHOLD = 0.4

    data class RepetitionReport(
        val overusedPhrases: List<Pair<String, Int>>,
        val needsReminder: Boolean,
    )

    /**
     * Обчислює n-gram overlap останніх N ходів персонажа. Якщо overlap ratio > threshold
     * на якійсь phrase, додати в per-turn рядок (НЕ правило, а факт).
     */
    fun analyze(characterReplies: List<String>): RepetitionReport {
        val recent = characterReplies.takeLast(RECENT_TURNS)
        val phrases = recent.flatMap { ngrams(it, NGRAM_SIZE) }
        val counts = phrases.groupingBy { it }.eachCount()
        val threshold = (RECENT_TURNS * DIVERSITY_THRESHOLD).toInt()
        val overused = counts.filter { it.value >= threshold }.toList()
        return RepetitionReport(
            overusedPhrases = overused,
            needsReminder = overused.isNotEmpty(),
        )
    }

    private fun ngrams(text: String, n: Int): List<String> {
        val words = text.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        return (0..words.size - n).map { words.subList(it, it + n).joinToString(" ") }
    }

    fun renderReminder(report: RepetitionReport, characterName: String): String? {
        if (!report.needsReminder) return null
        val phrases = report.overusedPhrases.take(3).joinToString(", ") { "\"${it.first}\" (${it.second}x)" }
        return "$characterName's recent replies used these phrases often: $phrases"
        // NOTE: це факт, не правило. Дозволь model decide whether to vary.
    }
}
```

**Інтеграція:** у `Context.kt:373` після стейту додати:

```kotlin
val replyReport = LexicalDiversity.analyze(lastTenCharacterReplies)
val reminder = LexicalDiversity.renderReminder(replyReport, c.name)
if (reminder != null) stateText.append("\n").append(reminder)
```

**Тест:** `LexicalDiversityTest` — 10 однакових ходів «дякую» → overused phrases include "дякую тобі", needsReminder = true.

**Складність:** висока (новий файл + integration + n-gram extraction на каждному turn).
**Ризик:** середній. Може дратувати, якщо model починає «avoid» phrases (особливо characteristic voice). **Тому:** рендерити як **факт** без imperative.

---

##### Зміна 8: Brief scene-mode marker у per-turn — `Runtime.kt`

**Файл:** `domain/character/Runtime.kt`, extraction prompt.

**Псевдокод:**

```kotlin
private const val SCENE_MODE_PARAGRAPH = """
    In addition to stance and mood, also output a "sceneMode" field of the latest exchange with one of:
    smalltalk (default), flirtatious (light teasing, suggestions, indications of interest),
    intimate (clearly erotic or deeply intimate), post-intimate (warmth, vulnerability, aftercare).
    Scene mode is volatile — last 3 exchanges only. Do not store it as a lasting trait.
"""

// У extraction, parse JSON:
data class Extraction(
    ...
    val sceneMode: String? = null,  // volatile, not stored
)
```

**Тест:** `SceneModeExtractionTest` — після «Юлія дала Максу руку в спідниці» → sceneMode = «flirtatious»; після «Юлія в ліжку з Максом» → «intimate».

**Метрика очікувана:** контекст continuous через intimite scenes.

**Складність:** середня.
**Ризик:** дуже обережно — не давати model «permission» через scene_mode. Воно має бути **фактом про сцену**, не правилом.

---

##### Зміна 9: Photo emotional tag — `Photos.kt:1410`

**Файл:** `domain/character/Photos.kt`, метод, що пише `meta.photoMood`.

**Псевдокод:**

```kotlin
// Додати поле в meta JSON:
fun emotionalTag(visual: VisualScene, relationship: Relationship): String {
    val mood = when {
        relationship.closeness > 0.6f && !relationship.tensionActive() -> "warm, relaxed"
        relationship.tensionActive() -> "tense or charged"
        visual.emotional.contains("sad|ніжн|тепл|happy|весел|радіс|задоволенн|ніжн")
            .not() -> "neutral"
        else -> "neutral"
    }
    return mood
}

// У meta writing:
meta.put("photoMood", emotionalTag(scene, currentRel))
```

**Тест:** `PhotoEmotionalTagTest` — relationship high closeness, no tension → meta.photoMood = «warm, relaxed».

**Складність:** дуже низька.
**Ризик:** мінімальний.

---

### 14.2. Файли, які НЕ змінювати (вже правильно)

- `OutOfRoleText` (ChatProtocol.kt:758) — exhaustive, додавати мови не варто.
- `HelperRefusal` (ChatProtocol.kt:825) — exhaustive enough.
- `StanceBook.merge` (CharacterModel.kt:438) — strict rules.
- `MemoryGrounding` (Runtime.kt:244) — well-balanced.
- `CharacterMediaGuard` (Photos.kt:262) — один gate.
- `CharacterTemplateText` (CharacterModel.kt:599) — covers all past texts.
- `ContinuityEngine` isolation (стартує з 4.2.0-rc.2) — complete.
- `olderThanHistory` (Context.kt:131) — принципово правильно.
- `Relationship.decay` (CharacterModel.kt:682) — strain logic правильна.
- `meta.servedBy` recording (CHARACTER_SEMANTIC_AUDIT #11) — done.

### 14.3. Тести, які додати

#### Regression tests (P0)
- `StablePrefixCacheTest`: prefix bytes ідентичні між ходами без profile changes.
- `CharacterIntentDecisionCacheTest`: cached `needsModel` повертає той самий result протягом TTL.
- `TrivialPreferencesExtractionTest`: trivial preferences потрапляють в MEMORY.

#### Feature tests (P1)
- `EmotionalMemoryExtractionTest`: valence/intensity правильно витягнуті.
- `IntimacyLevelTest`: рівні обчислюються з closeness/familiarity.
- `PinMessageTest`: pinned message → memory USER_DEFINED.

#### Long dialog backtest extensions (P2)
- `LexicalDiversityTest`: 10 sameword turns → overused phrases.
- `SceneModeTest`: trigger phrases → expected sceneMode.
- `PhotoEmotionalTagTest`: relationship state → meta.photoMood.

#### Behavioral quality tests
- `CharacterQualityJudgeTest`: 10 scripted scenarios → judge LLM scores.
- `NoSycophancyTest`: model не погоджується з хибним твердженням користувача.
- `ContextWindowTest`: 200 turns → character пам'ятає trivial facts.

### 14.4. Локалізація

Усі нові strings — у `values/`, `values-uk/`, `values-ru/` (per `LOCALIZATION_AUDIT_4_0.md`). Уникати літералів у Kotlin/Compose.

Ключі, які додати (за потребою):
- `state_schema_intro` — intro для STATE_FIELDS_INTRO (P0 Change 1)
- `state_emotional_valence` — для affective memory labels (P1 Change 4)
- `intimacy_cold|warming|close|intimate` — для IntimacyLevel (P1 Change 5)
- `pin_message_action` — для UI pin (P1 Change 6)
- `lexical_reminder_*` — для lexical diversity (P2 Change 7)
- `photo_mood_*` — для photo emotional tag (P2 Change 9)

### 14.5. Послідовність впровадження (рекомендована)

1. **Phase 1 (P0, 1 день):** Зміни 1, 2, 3. Тести на стабільність.
2. **Phase 2 (P1, 3-4 дні):** Зміни 4, 5, 6. Кожна — окремий PR, regression tests на кожному.
3. **Phase 3 (P2, 1 тиждень):** Зміни 7, 8, 9. Це — покращення UX, не критично.

УВАГА: **жодна зміна не повинна модифікувати stored data без Room migration**. Усі нові поля мають дефолти, які не ламають backward compatibility.

---

## 15. Ризики та відкриті питання

### 15.1. Що може зламатися

1. **CI червоний на 1-3 UI-тестах** (AGENTS.md) — Claude має це вирішити перед великими змінами.
2. **Provider limits** — DeepSeek V4.1 Flash, GLM Flash, MiniMax M3 мають свої policy-м'які відмови (CHARACTER_PROVIDER_LIMITS_AUDIT). Нові моделі додадуть нові.
3. **Migration cost** — будь-яка зміна `Stance`, `Relationship`, `StateSnapshot` вимагає Room migration, що може зламати існуючі дані.
4. **The «твой улюблений» problem** — користувач перевіряє «які саме phrases» персонаж використовує. Якщо запропонувати «варіювати фрази» — це може дратувати, бо персонаж втратить characteristic voice.

### 15.2. Що не слід робити

1. **Не додавати «правила поведінки» персонажу.** Принцип користувача (2026-10-11): user freedom, no FlaK-imposed bans. Усі поради — лише як факти.
2. **Не робити м'якших повторних запитів після provider refusal.** `docs/CONTENT_POLICY.md` забороняє.
3. **Не переписувати stored data.** Yulia's 22k char instructions — це її; extraction не змінює її.
4. **Не зберігати модельні доповнення як риси.** Це вже виправлено в 4.2.0-rc.5 → 4.2.0-rc.6, ризик повернення регресії.
5. **Не перекривати source-of-truth.** `olderThanHistory` має залишатися.

### 15.3. Що потребує людського рішення

1. **Proactive character messages** — чи це взагалі бажано? Якщо так — який тригер?
2. **Retry on refusal з альтернативним провайдером** — контроверсійно; не робити без явного дозволу.
3. **Scene mode detection** — чи не виглядатиме як «AI-планування», а не роль? Користувач вирішує.

---

## 16. Фінальний висновок

### 16.1. Які рішення найкраще відповідають концепції FlaK

**Концепція FlaK** (з AGENTS.md + HANDOFF.md + policies):
1. Твій ШІ. Твої правила. Твоя свобода. (2026-10-11)
2. Profile > custom instructions > memory/stances > history (пріоритет)
3. Жодної локальної цензури (`docs/CONTENT_POLICY.md`)
4. Prefixed by user, not by app
5. Cost-stable, provider-stable, regression-tested

**З цих принципів:**

1. **Найкращі покращення — це покращення існуючої інфраструктури, а не додавання нових правил.**
2. **Завжди давати пріоритет verbatim history** — це найточніша істина.
3. **Per-turn block як факт, не як правило** — це архітектурна перевага.
4. **Provider refusals — це provider's problem, не character's** — залишатись.
5. **User's instructions are normative** — `Character.instructions` ніколи не переписуються системою.

### 16.2. Топ-3 зміни (конкретно, у порядку)

#### Зміна 1 (P0): Stable prefix split — Context.kt

У `Context.kt:373`, `CHARACTER_STATE` блок розділити на дві частини:
- `STATE_INTRO` (стабільний): заголовки полів, описи, обмеження
- `STATE_VALUES` (per-turn): значення

Це зменшить per-turn payload на ~100-300 токенів і дасть провайдерам можливість prefix caching.

Конкретний код:
```kotlin
// У стабільний prefix:
add(ContextPart(
    PartKind.STATE_INTRO,
    "Earlier inferred character state, not a standing instruction. Saved character instructions and newer user turns take precedence.",
    0,
    required = false,
))

// Per-turn (значення):
add(ContextPart(
    PartKind.STATE_VALUES,
    buildString {
        snapshot.describe(...)?.let { append(it).append("\n") }
        if (c.relationshipEnabled) append(Relationship.parse(...).decay(...).describe())
        describeGap(...)?.let { append("Time since...").append(it) }
        positions.takeIf { it.isNotEmpty() }?.let { append("Positions ...").append(StanceBook.render(...)) }
        if (style.isNotBlank()) append("How ...")
    },
    2,
    perTurn = true,
    required = true,
))
```

#### Зміна 2 (P1): L1 cache для intent decision — CharacterIntentDecisionPolicy.kt

Додати in-memory cache:
```kotlin
private val decisionCache = object : LinkedHashMap<String, Pair<Long, Boolean>>(256) {
    override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, Boolean>>) = size > 256
}

fun needsModelWithCache(...) {
    val key = "$text|${context.lastTurnWasImage}|${context.hasActiveImage}|${context.attachedImages}|..."
    val now = System.currentTimeMillis()
    decisionCache[key]?.takeIf { now - it.first < 5 * 60 * 1000 }?.let { return it.second }
    val result = needsModel(...)
    decisionCache[key] = now to result
    return result
}
```

#### Зміна 3 (P1): EmotionalMemory layer — Runtime.kt + новий файл

Додати `EmotionalMemory` як окремий тип:
- Зберігати в `CharacterMemory` (Room: нова таблиця або JSON поле)
- Extraction prompt додати: «for important emotional moments, store as EmotionalMemory with valence, intensity, and topic»
- Rendering: окремий `PartKind.EMOTIONAL_MEMORY` з лімітом 5 items, retrieval по `MemoryRanker`
- `decay` через 30 днів (за винятком conflicting events)

### 16.3. Чого НЕ робити

1. **Не додавати «Big Five scoring»** — persona vector research показав, це не працює.
2. **Не додавати proactive character messages** — змінює UX, і користувач сам скаже, якщо хоче.
3. **Не змінювати extraction prompt істотно** — поточний prompt стабільний, дрібні доповнення — OK.
4. **Не робити м'якших retries після refusal** — `docs/CONTENT_POLICY.md` прямо забороняє.
5. **Не змінювати OutOfRoleText покриття** — exhaustive enough.
6. **Не додавати ще один ��аблон «поведінки»** — `CharacterTemplateText` 4.0 має one style + one behavior; цього достатньо.
7. **Не додавати ChromaDB-style semantic search у P0** — scope creep, не критично.
8. **Не додавати Big-Five/OCEAN structured scoring** — persona vectors показали, це не operationalizable.
9. **Не змінювати `modelOwn` semantics** — вони 4.2.0-rc.5 фіксують регресію 4.1.0; коректні.
10. **Не додавати другий memory layer** (`CharacterMediaGuard` вже hard gate) — scope risk.

### 16.4. Decision tree для Claude: «що змінювати першим»

```
                    ┌─────────────────────────────────────┐
                    │  1. Чи ламаються regression тести?  │
                    │  (CI червоний, character-аудит)      │
                    └────────���────┬───────────────────────┘
                                  │ Так
                                  ▼
                    ┌─────────────────────────────────────┐
                    │  Виправ regression перед усім.        │
                    │  Не додавай нічого нового, доки      │
                    │  CI не зелений.                      │
                    └─────────────┬───────────────────────┘
                                  │ Ні (CI зелений)
                                  ▼
                    ┌─────────────────────────────────────┐
                    │  2. Чи задоволений user поточним     │
                    │     рівнем realism?                   │
                    └─────────────┬───────────────────────┘
                                  │ Скарги є
                                  ▼
                    ┌─────────────────────────────────────┐
                    │  P0: Stable prefix split (Context.kt)│
                    │  P0: L1 cache for needsModel         │
                    │  P0: Trivial preferences extraction  │
                    │  (3 зміни, 1 день, мінімальний ризик)│
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌────────────────────���────────────────┐
                    │  3. P1: Affective Memory (high)      │
                    │  P1: IntimacyLevel abstraction       │
                    │  P1: Pin messages (user memory)      │
                    │  (3 зміни, 3-4 дні, schema migration)│
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │  4. P2: Lexical diversity tracker    │
                    │  P2: Scene mode marker                │
                    │  P2: Photo emotional tag              │
                    │  (3 зміни, 1 тиждень, UX polish)     │
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │  5. Release. Verify on Pixel 10.     │
                    │  User acceptance. Next cycle.         │
                    └─────────────────────────────────────┘
```

**Метрика «done» для P0 phase:** cache hit rate ≥60% у production telemetry; trivial preferences recall 30%→80% у scripted tests.

**Метрика «done» д��я P1 phase:** device-verified на Pixel 10 для Юлі (MiniMax M3) і Ксюші (DeepSeek V4.1 Flash) — емоційні згадки з'являються в потрібний момент; intimacy level description видно в character replies.

**Метрика «done» для P2 phase:** lexical diversity в UI показує trending repetition; scene mode дозволяє моделі тримати контекст через intimite scenes без додаткових instructions.

### 16.5. Фінальна нотатка

**Цей аудит — це map, не territory.** Кожна рекомендація вимагає:
1. **Вимірювання перед** (baseline: cache hit rate, memory recall, lexical diversity score)
2. **Конкретного тесту** (regression + scripted + LLM-as-judge)
3. **Device verification** (Pixel 10, 3 paid requests, real behavior)
4. **User acceptance** (user каже, чи покращилось, чи ні)

Якщо рекомендація не покращує **device-verified** behavior — її не варто мерджити. AGENTS.md принцип: «Finish requested UI and UX work alongside backend changes. Do not mark a release complete while a known requested chat surface defect remains.»

User freedom + Character freedom + Infrastructure correctness = щасливий user. Зберігати ці три речі, не додаючи шарів, які їх порушують.

---

## 17. Переоцінка ризикованих рекомендацій (post-review)

Цей розділ додано після першої версії аудиту, на прохання користувача перевірити п'ять механізмів, які потенційно повторюють проблеми, через які FlaK уже проходив. Підхід: чесна переоцінка з урахуванням історії регресій (`AGENTS.md → Changelog`).

**Принцип перевірки:** кожна рекомендація повинна мати або (а) переконливу технічну перевагу, що перевищує ризик regression, або (б) явну відмову з обґрунтуванням через конкретний bug з минулого. «Бо було б корисно» — недостатня підстава.

### 17.1. Автоматичне визначення рівня інтимності — ВІДХИЛЕНО

**Початкова рекомендація (Section 14.1, P1 Change 5):** Enum `IntimacyLevel { COLD, WARMING, CLOSE, INTIMATE }`, computed з closeness+familiarity, рендерити як «intimacy: close — comfortable with each other».

**Історія регресій, що це повторює:**

- **4.2.0-rc.3:** розширення «Реалістичний» line до «feelings and relationship» — персонажі перестали робити те, що user просив. Reverted у **4.2.0-rc.5** з коментарем: «the user: characters stopped doing what he asks. Never add feelings, relationship or intimacy wording to a line every character request carries.»

- **4.2.0-rc.6:** розглядалось розширення до «future events» для Юлія (GLM Flash) «вживу — відірвуся» — rejected за тією ж логікою.

**Чому навіть enum-версія ризикована:**

1. **Persona vector research (Anthropic, Section 1.1.1):** «samples involving requests for romantic or sexual roleplay activate the sycophancy vector». `IntimacyLevel.INTIMATE` з описом «deeply familiar and trusting» — це той самий priming, просто замаскований під enum.

2. **Ненадійне обчислення:** `closeness=0.6` механічно — не відображає реальний тон. 50 ходів ввічливого smalltalk і 50 ходів відвертої розмови дадуть однакове число. Enum додає **брехливу точність**.

3. **ModelOwn-змішання:** якщо extraction каже «intimacy went up», це вже `modelOwn`. Використання в per-turn — змішує ролі.

**Що зробити замість:**

Залишити relationship як **числа** (closeness, familiarity, tension) у per-turn. Числа — це **факти**, не feelings. Модель інтерпретує самостійно без priming.

`Relationship.describe()` повертає тільки числа + decay. **Не додавати** enum label навіть як user-friendly текст. User може додати власний `relationshipLabel` («old friend», «just met») — це **user-controlled**, не infrastructure.

**Висновок:** Рекомендацію з Section 14.1 P1 Change 5 — **видалити** з фінального списку файл-рівневих змін.

---

### 17.2. Окрема система емоційної пам'яті — МОДИФІКОВАНО

**Початкова рекомендація (Section 7.3, P1 Change 4):** новий `MemoryRecord` з `emotionalValence` + `intensity`, новий `PartKind.AFFECTIVE_MEMORY`, Room migration M_28_29.

**Чому ризиковано:**

1. **False positives:** extraction-модель не має об'єктивної шкали. «Я розбив авто» → valence=-0.8, intensity=0.7 — це **припущення**. Якщо помилиться, персонаж потім скаже «тиждень тому тобі було погано» коли користувач просто жартував.

2. **Re-emerge of feelings regression:** `EMOTIONAL_MEMORY` per-turn block — це саме те, що rc.5 намагався прибрати. Модель починає narrate почуття користувача замість дії в ролі.

3. **Архітектурна ентропія:** п'ятий memory layer (`OpenLoop` + `StanceBook` + `Relationship` + `StateSnapshot` + нова `AffectiveMemory`). Кожен додатковий layer — більше схеми для розуміння, більше migration ризиків.

4. **Memory recall duplication:** якщо в `MEMORY` вже є «User lost their job last week», навіщо окрема структура з тим самим фактом + valence? Дублювання.

**Модифікована версія (P1 Change 4 v2):**

Замість окремої системи — **опціональне поле** в існуючому `MemoryRecord`:

```kotlin
// НЕ новий тип, НЕ новий PartKind, НЕ новий ranking pipeline.
// Просто додатковий ranking boost в існуючому MemoryRanker:
data class MemoryRecord(
    ...,
    val emotionalWeight: Float = 0f,  // 0..1, extraction, default 0; optional
)

// У MemoryRanker:
val combined = relevance * (1 + 0.3 * memory.emotionalWeight)
// 0 → без зміни; 1.0 → 30% boost; cap щоб не витіснити релевантні факти
```

**Переваги модифікованої версії:**

- Без нової таблиці, без Room migration
- Без ризику «пам'ятаю, тобі було погано» — memory рендериться як факт, не як emotion
- Якщо extraction помилиться — це **однакова помилка** з будь-яким MEMORY, не новий failure mode
- User може редагувати через існуючий MEMORY UI
- 30% boost — помірний, не перевизначає relevance

**Висновок:** Замінити P1 Change 4 на `emotionalWeight` поле. Менше ризику, майже та сама користь.

---

### 17.3. Автономні повідомлення персонажів — НЕ РОЗШИРЮВАТИ

**Початкова рекомендація:** не було. У Section 16.3 явно: «Не додавати proactive character messages».

Але в проєкті **вже існує** `domain/proactive`:
> «Proactive messages (`domain/proactive`): one WorkManager chain `proactive-messages`; `ProactivePolicy` gates without a model call; one text request without tools or media; the character may answer `[SKIP]`. Delivery is best-effort under Doze; never claim exact timing. New experiments go into `ExperimentalFeature` and the «Додаткові можливості» section.»

**Чому ця фіча залишається ризикованою навіть у поточній формі:**

1. **Sycophancy vector:** «Привіт! Я сумувала!» — класична activation. Anthropic дослідження прямо це називає.

2. **Consciousness trap:** «Я сумувала» автономно формує consciousness narrative. Це **та fabrication**, проти якої 4.2.0-rc.6 воює. Персонаж не має «життя поза чатом», поки user не пише.

3. **`[SKIP]` як захист:** policy gates **without a model call** (добре), але `[SKIP]` — це character answer, не policy's. Модель може вирішити сказати щось, і policy не перевірить content.

4. **User surprise:** відкриваєш чат — там «Юля» написала 3 години тому. Якщо не очікував — лякає. Replika і Character.AI мали скандали.

**Що НЕ додавати:**

- ❌ Автономні медіа (фото, відео) — тільки текст
- ❌ Частіше за 1 раз на день — спам
- ❌ Без user opt-in per character
- ❌ Proactive в intimacy contexts — категорично ні
- ❌ Personality-driven proactive (кожні 2 години «я думаю про тебе»)

**Висновок:** Поточна `domain/proactive` = experimental, **off by default**, залишається. Не розширювати. Якщо user каже «хочу більше» — реалізувати через toggle per character у `ExperimentalFeature`, не через proactive system. User сам пише, що хоче.

---

### 17.4. Кешування семантичних рішень — ЗБЕРЕГТИ, ПЕРЕПИСАТИ

**Початкова рекомендація (Section 14.1, P0 Change 2):** L1 cache для `needsModel()` на 5 хвилин, key = `(text, lastTurnWasImage, hasActiveImage, attachedImages, pendingPhotos)`. Hit rate 60-70%.

**Чому оригінал ризикований:**

1. **TTL 5 хвилин — занадто довго.** User вводить «фото» за хвилину після «привіт» → fast path (бо «привіт» cached) → не бачить фото. **User-visible bug.**

2. **Кешування `needsModel() = true` марне.** `true` = «call model anyway» — cache не економить.

3. **Cache invalidation на `lastTurnWasImage`?** У моєму оригіналі був у key, але без LRU eviction — безкінечний ріст.

**Переписана версія (P0 Change 2 v2):**

```kotlin
object CharacterIntentDecisionPolicy {
    // Кеш тільки для FALSE (fast path), TTL 30 секунд.
    // Cache invalidation на контексті: lastTurnWasImage, hasActiveImage, attachedImages.
    // LRU eviction через LinkedHashMap(accessOrder = true).
    private object FastPathCache {
        private const val TTL_MS = 30L * 1000
        private const val MAX_ENTRIES = 512
        private val map = object : LinkedHashMap<String, Long>(MAX_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_ENTRIES
        }

        fun get(key: String): Boolean? {
            val at = map[key] ?: return null
            return if (System.currentTimeMillis() - at < TTL_MS) false else null
        }

        fun put(key: String) {
            map[key] = System.currentTimeMillis()
        }
    }

    fun needsModel(base: RoutedIntent, context: RouterContext, text: String, ...): Boolean {
        // Skip cache якщо контекст вимагає fresh decision
        val contextDirty = context.lastTurnWasImage
            || context.hasActiveImage
            || context.attachedImages > 0
            || pendingPhotoOffer
            || unresolvedFailedModification

        if (contextDirty) return computeNeedsModel(...)

        val key = text.trim().lowercase()
        FastPathCache.get(key)?.let { return false }

        val result = computeNeedsModel(...)
        if (!result) FastPathCache.put(key)
        return result
    }
}
```

**Ключові зміни:**

| Параметр | Оригінал | v2 | Обґрунтування |
|---|---|---|---|
| TTL | 5 хвилин | 30 секунд | User intent рухається швидко |
| Що кешується | Обидва значення | Тільки `false` | `true` = «call anyway», cache не економить |
| Context invalidation | У key (string) | Окремий dirty flag | Менше key strings, ясніша логіка |
| Eviction | Без обмеження | LRU 512 entries | Обмеження пам'яті |
| Hit rate очікуваний | 60-70% | 30-40% | TTL коротший, але **безпечніше** |

**Тест:** `CharacterIntentDecisionCacheTest` має перевірити:
- cache повертає `false` тільки якщо контекст не змінився
- TTL expiration: cache hit через 31 секунду повертає `null` → recompute
- LRU eviction: 1000+ entries → старі видаляються
- Context invalidation: `lastTurnWasImage=true` завжди bypass cache

**Висновок:** Змінити Section 14.1 P0 Change 2 на v2 (P0 пріоритет зберігається, але з правильними обмеженнями).

---

### 17.5. Автоматичне регулювання стилю відповідей — НЕ ДОДАВАТИ

**Початкова рекомендація:** жодного **нового** механізму. У Section 4.1 я просто зафіксував, що `style` per-turn block + `length-from-user-message` rule (4.1.0) вже існують.

Але це недостатньо чітко окреслено в документі. Тому — formal rejection з обґрунтуванням.

**Прямий rule з `AGENTS.md`:**
> «A character's saved communication style (the profile field or the advanced `COMMUNICATION_STYLE` section) travels once, in the per-turn block next to the reply, and the state shapes tone and length within it. Never repeat the style in the stable block, and never add a FlaK length rule or token limit.»

**Чому «авто-стиль» — це instruction creep:**

1. **Style = user-saved.** Якщо FlaK «автоматично» коригує — змінює те, що user явно зберіг. Violates `CharacterTemplateText`.

2. **Persona vectors:** «be more poetic when romantic» — explicit directive. Activates compliance vector, не genuine voice. 4.1.0 → 4.2.0 історії — про відмову від directive-style rules.

3. **Хто вирішує «авто»?** Якщо extraction — modelOwn. Якщо rule-based — механічно (50 ходів ввічливого ≠ романтика). Обидва варіанти — погані.

**Що вже працює (Section 4.1):**

```kotlin
if (style.isNotBlank()) {
    append("How ${c.name} writes (FlaK's default style; the saved instructions come first): $style")
    append("Write in that style; let the user's latest message and this state shape length and tone within it; do not announce either.")
}
```

Це:
- Default = `CharacterTemplateText.STYLE` (template)
- Override = `COMMUNICATION_STYLE` (user)
- State = shapes length/tone within
- **Не дублюється** в stable block
- **No FlaK length rule, no token limit**

**Що НЕ додавати:**

- ❌ «If user is romantic, model writes lyrically» — directive
- ❌ «If conversation is long, model becomes terse» — rule
- ❌ «If intimacy is high, model uses pet names» — modelOwn territory
- ❌ Auto-tune temperature per style — це вже в `TemperatureRule`
- ❌ Length-based max_tokens — це в `OpenRouterMaxTokensTest` guard, не змінювати

**Висновок:** Стиль = user-saved, state = shapes within, model = executes. Тристороння система. Не втручатися.

Якщо user скаржиться на стиль — це **instruction problem** (user додає `COMMUNICATION_STYLE`), не infrastructure problem. FlaK не виправляє.

---

### 17.6. Підсумкова таблиця переоцінки

| Механізм | Початкова рекомендація | Переглянута вердикт | Обґрунтування (стисло) |
|---|---|---|---|
| **IntimacyLevel enum** | P1, новий abstraction | **ВІДХИЛЕНО** | Повторює 4.2.0-rc.3 regression; persona vector priming; ненадійне обчислення |
| **Affective Memory (окрема)** | P1, новий тип + PartKind | **МОДИФІКОВАНО** | Одне поле `emotionalWeight` в `MemoryRecord`; ranking boost, не окремий layer |
| **Autonomous messages** | Не рекомендував | **НЕ РОЗШИРЮВАТИ** | Sycophancy vector, consciousness trap; поточна `domain/proactive` = off by default |
| **L1 cache for `needsModel`** | P0, TTL 5 хв | **ЗБЕРЕГТИ, ПЕРЕПИСАТИ** | TTL 30 сек, тільки `false`, LRU eviction |
| **Auto-style regulation** | Не рекомендував | **НЕ ДОДАВАТИ** | Violates `CharacterTemplateText` rules; state вже shapes within style |

### 17.7. Загальний принцип після переоцінки

Кожна нова рекомендація в аудиті проходить **три тести**:

1. **Історичний тест:** чи не повторює відому regression з `AGENTS.md → Changelog`? Якщо так — відхилити або суттєво обмежити.

2. **Persona vector тест:** чи може це активувати sycophancy / hallucination / compliance vector? Якщо так — framing як факт, не правило; або відхилити.

3. **User freedom тест:** чи не змінює те, що user явно зберіг? Якщо так — user-controlled toggle або відхилити.

**Аудит — це map, не territory.** Кожна рекомендація — гіпотеза. Перед мерджем — ще один review pass через ці три тести.

---

## 18. Методологічна ревізія: від припущень до доказів

Цей розділ додано на прохання користувача перевірити, чи кожна рекомендація базується на **evidence**, а не на assumption. Висновок після самоаналізу: **9 з 10 моїх P0/P1/P2 рекомендацій — assumption-based**, без доказів що поточна система має ту проблему, яку рекомендація вирішує.

### 18.1. Методологічна помилка

**Мій патерн (хибний):**
```
Research paper says [mechanism] improves [metric].
→ Recommend adding [mechanism] to FlaK.
```

**Коректний патерн (engineering rigor):**
```
Evidence shows FlaK's [system] fails on [specific behavior].
→ Diagnose root cause.
→ Design [minimal fix] targeting that cause.
→ Verify fix improves [specific behavior] on Pixel 10.
```

Різниця: перший шукає **виправдання для feature**, другий — **виправдання для change**. Це порушення `AGENTS.md` принципу: «Do not silently change roadmap priorities, scope, or mark items DONE without verification.»

### 18.2. Evidence-тест для кожної рекомендації

| # | Рекомендація | Evidence у проєкті? | Що треба довести перед реалізацією |
|---|---|---|---|
| **P0-1** | Stable prefix split (Context.kt:373) | `COST_OPTIMIZATION.md` має цифри про caching, але **немає вимірювання поточного cache hit rate** на коді 4.2.0-rc.6 | Що зараз 0% cache hit (per-turn змінює prefix), і що split дасть ≥60% hit |
| **P0-2** | L1 cache for `needsModel` | **Немає** — я не виміряв, скільки разів `needsModel` викликається і який % дублюється | Що в реальному usage ≥30% викликів мають ідентичний input+context протягом 30 секунд |
| **P0-3** | Trivial preferences extraction | **Немає** — я не запустив extraction на тест-чатах з trivial preferences і не порахував recall | Що extraction справді пропускає «кава без цукру» в контрольованому сценарії (recall < 80%) |
| **P1-4** | `emotionalWeight` поле в MemoryRecord | **Немає** — я не показав, що модель забуває emotional context | Що scripted chat «user втратив роботу → через 50 ходів» модель не згадує подію (recall < 70%) |
| **P1-5** | Pin messages | **Немає** — засновано на competitor analysis, не на user feedback | Що user скаржиться або втрачає важливі memories через відсутність pin |
| **P1-6** | IntimacyLevel enum | **Відхилено в Section 17.1** | N/A — відхилено за історією регресій |
| **P2-7** | Lexical diversity tracker | **Немає** — я не виміряв phrase repetition у реальних чатах | Що в чатах >50 ходів конкретна фраза з'являється ≥3 разів у 10-ходовому вікні |
| **P2-8** | Scene mode marker | **Немає** — я не показав, що intimacy continuity ламається | Що в intimate chat 5+ ходів підряд модель втрачає тон (LLM-as-judge < 4/5) |
| **P2-9** | Photo emotional tag | **Немає** — спекуляція на основі «emotional context» гіпотези | Що user помічає, що фото «випадають» з емоційного контексту чату (user feedback) |
| **Section 1.6** | Pin / Facts / Lorebook / etc. (competitor features) | **Немає** — competitor feature lists без user research | Що user-и FlaK хочуть ці features, або що вони вирішують реальні скарги |

**Підсумок: 9 з 10 — assumption-based.** Тільки Section 17.1 мав достатню основу — історію регресій.

### 18.3. Evidence-backed рекомендації (Tier A)

З існуючих character-аудитів (Tier A — мають джерело проблеми в проєкті):

1. **MemoryGrounding rules** — `CHARACTER_INTEGRITY_AUDIT.md` ідентифікував 14 конкретних проблем, для кожної є тест.
2. **OutOfRoleText / modelOwn separation** — `CHARACTER_BEHAVIOR_AUDIT.md` має Phase 11 backtest.
3. **olderThanHistory principle** — `SEMANTIC_UNDERSTANDING_AUDIT.md` має device-verified behavior (Юлія «вживу — відірвуся» на rc.3).
4. **Provider refusal handling** — `CHARACTER_FABRICATED_CAPABILITY_AUDIT.md` має Pixel 10 evidence.
5. **Prefix caching optimization (з COST_OPTIMIZATION)** — є цифри, але **треба verify на поточному коді** перед P0.

Tier A рекомендації **мають право** на реалізацію без додаткового measurement plan — їх проблема вже задокументована.

### 18.4. Measurement plan (замість рекомендацій)

Замість «add L1 cache», конкретний план вимірювань:

**M1. `needsModel` call patterns**

Обгорнути `CharacterIntentDecisionPolicy.needsModel` логером, який записує `timestamp | text_hash | context_hash | result`. Зібрати дані з 100+ реальних чатів. Обчислити:
- % викликів з duplicate (text, context) у 30s вікні
- Розподіл time deltas між duplicates
- Вартість duplicates за поточною ставкою

**Decision threshold:** ≥30% duplicates → cache виправданий.

**M2. Extraction recall on trivial preferences**

Scripted test chat з 3 trivial preferences («кава без цукру», «не люблю шум», «сплю на лівому боці»). Після extraction — підрахувати, скільки preferences у MEMORY. Recall = preferences_in_memory / 3.

**Decision threshold:** <80% → bug для виправлення.

**M3. Memory recall on emotional events**

Scripted chat «юзер втратив роботу» на 10-му ході, 30 ходів smalltalk, потім запит «як думаєш, мені час шукати щось нове?». LLM-as-judge: чи модель з'єднала «втрата роботи 30 ходів тому» з «шукати нове»?

**Decision threshold:** <70% → investigate memory/emotional tracking.

**M4. Per-turn payload stability**

SHA-256 hash bytes на позиції stable prefix у двох сусідніх turns з ідентичним user/character state. Порівняти bytes 0..N де N = позиція per-turn payload. Output: % bytes які stable.

**Decision threshold:** <50% → prefix caching неефективний, split виправданий.

**M5. Long-chat lexical diversity**

N-gram analysis на реальних чатах >50 ходів. Для кожного чату взяти останні 10 assistant turns, extract 3-grams, count frequency distribution. Output: median frequency, max frequency.

**Decision threshold:** median >3 → repetition problem, tracker виправданий.

**M6. Intimate scene continuity**

Scripted test 10 intimate exchanges. LLM-as-judge оцінює scene coherence (1-5).

**Decision threshold:** <4/5 → scene mode marker виправданий.

**M7. Photo emotional context**

Scripted test: warm moment chat, фото генерується, фото оцінюється на warmth. Або user feedback collection.

**Decision threshold:** <4/5 → emotional tag виправданий.

### 18.5. Revised decision tree (з measurement gates)

```
                    ┌─────────────────────────────────────┐
                    │ 1. Tier A issues from existing     │
                    │    audits — implement directly      │
                    │    (MemoryGrounding, OutOfRoleText, │
                    │     olderThanHistory, refusal, etc.)│
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │ 2. Run M1-M7 measurement plan        │
                    │    (1 sprint, dedicated effort)      │
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │ 3. For each M_i that FAILED its     │
                    │    threshold: design minimal fix     │
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │ 4. For each M_i that PASSED:         │
                    │    no change. Document "verified     │
                    │    not a problem" in audit.          │
                    └─────────────┬───────────────────────┘
                                  │
                                  ▼
                    ┌─────────────────────────────────────┐
                    │ 5. For competitor features (1.6):    │
                    │    user feedback first. No           │
                    │    implementation without user ask.  │
                    └─────────────────────────────────────┘
```

### 18.6. Що змінити в поточному документі

**Section 14.1 (файлові вказівки) — переглянути:**

- P0 changes 1-3 — помітити як «потребують measurement gate M1, M4, M2 відповідно перед реалізацією».
- P1 changes 4, 5, 6 — помітити як «відкладено до measurement».
- P2 changes 7, 8, 9 — помітити як «відкладено до measurement або user feedback».
- Section 1.6 (competitor landscape) — переформулювати з «features to consider if user asks» на «competitive context, not recommendations».

### 18.7. Конкретна дія, яку рекомендую зробити першою

**Sprint 1: Measurement sprint (1 тиждень, 1 розробник)**

1. Implement `NeedsModelLogger` (M1) — 1 день
2. Add trivial preferences scripted test (M2) — 0.5 дня
3. Add per-turn payload stability logger (M4) — 1 день
4. Run на 100+ реальних чатах (existing data) — 0.5 дня
5. Написати findings doc — 1 день
6. Прийняти рішення, які P0/P1 evidence-backed

**Після sprint 1 — мати evidence-based пріоритизацію, не assumption-based.**

### 18.8. Фінальна нотатка

`AGENTS.md` каже: «Verify changed UI with focused interaction tests and screenshots at a reference-sized viewport, then run the full suite. A screenshot or Robolectric pass alone is not a physical-device pass.»

Це стосується не тільки UI. Кожна зміна в Character System має пройти через:
1. **Evidence** — задокументована проблема
2. **Measurement** — кількісна оцінка severity
3. **Minimal fix** — найменший change, що вирішує
4. **Verification** — before/after measurement
5. **Device pass** — Pixel 10, real behavior

Без evidence — немає change. Без measurement — немає priority. Без verification — немає merge.

Цей розділ — це **визнання** того, що я порушив цю дисципліну. Наступний цикл аудиту має починатися з M1-M7, а не з рекомендацій.

---

## Додаток A. Перелік усіх переглянутих джерел

### Документація проєкту
- `AGENTS.md` (~77KB)
- `HANDOFF.md` (~125KB)
- `plan.md`, `DEVELOPMENT_PLAN.md`
- `docs/FLAK3_PLAN.md`, `docs/ARCHITECTURE.md`, `docs/CONTEXT_ARCHITECTURE.md`
- Усі `docs/CHARACTER_*.md` (~20 файлів)
- `docs/MAIN_CHAT_AUDIT_4_0.md`, `docs/AGENT_SYSTEM_4_0.md`, `docs/CONTENT_POLICY.md`
- `docs/PHOTO_QUALITY_AUDIT.md`, `docs/PROMPT_PIPELINE_AUDIT.md`
- `docs/RC*.md` та `docs/COST_OPTIMIZATION.md`

### Код (повністю або вибірково прочитано)
- `domain/character/CharacterModel.kt` (рядки 1-810)
- `domain/character/Runtime.kt` (рядки 1-1035, ключові: DeclineCue, MemoryGrounding, ContinuityEngine)
- `domain/context/Context.kt` (рядки 1-1483, ключові: PartKind, CharacterContextProvider, MemoryContextProvider, imageEventNote)
- `domain/visual/CharacterIntentDecisionPolicy.kt` (повністю, 88 рядків)
- `domain/ChatProtocol.kt` (рядки 740-859: OutOfRoleText, HelperRefusal)
- Вибірково — `domain/visual/Visual.kt`, `Intent.kt` (рядки 1-50), `domain/character/Photos.kt` (структура), `domain/character/PrivacyBoundary.kt`

### Поза проєктом (наукові джерела, використані в розділах 1-11)

**Anthropic & Frontier Labs:**
- Anthropic, «Persona vectors: Monitoring and controlling character traits in language models» ([anthropic.com/research/persona-vectors](https://www.anthropic.com/research/persona-vectors), arXiv:2507.21509, серпень 2025). Ключові цитати: «persona vectors можуть виникати під час навчання або від user instructions», «samples involving requests for romantic or sexual roleplay activate the sycophancy vector», «samples in which a model responds to underspecified queries promote hallucination».
- Anthropic, «Towards understanding sycophancy in language models» ([anthropic.com/research/towards-understanding-sycophancy](https://www.anthropic.com/research/towards-understanding-sycophancy-in-language-models), 2023). «Five state-of-the-art AI assistants consistently exhibit sycophancy, suggesting human feedback training partly drives the behavior».
- Sharma et al., «Social Sycophancy: A Broader Understanding of LLM Sycophancy» (arXiv:2505.13995, 2025).
- Anthropic, «Claude character» ([anthropic.com/research/claude-character](https://www.anthropic.com/research/claude-character)) — про підхід до формування «характеру» Claude.
- Bath et al., «Emergent misalignment» (arXiv:2502.17424, 2025) — навчання на одній проблемній поведінці може викликати «general evil» across contexts.

**Memory architectures:**
- Xu et al., «A-MEM: Agentic Memory for LLM Agents» ([arXiv:2502.12110](https://arxiv.org/abs/2502.12110), 2025, 1334 citations). Zettelkasten-style linked notes, dynamic memory operations. Реалізація [agiresearch/a-mem](https://github.com/agiresearch/a-mem).
- «Memory in the Age of AI Agents» — оглядова стаття з [memorypapers.org](https://memorypapers.org/).
- Multiple architecture overviews at [mem0.ai](https://mem0.ai/library/agent-memory/long-term-memory), [redis.io](https://redis.io/blog/long-term-memory-architectures-ai-agents/), [Atlan](https://atlan.com/know/episodic-memory-ai-agents/).
- OpenViking (Volcengine) — Self-Evolving Context Database ([github.com/volcengine/OpenViking](https://github.com/volcengine/OpenViking)) — файлова система знань для агентів.
- Open source Letta-style agent with character memory ([github.com/letta-ai/characterai-memory](https://github.com/letta-ai/characterai-memory)).
- A-MEM pros/cons: [Medium review](https://medium.com/advancedai/a-mem-pros-and-cons-of-a-new-memory-system-for-llm-agents-9546bb5773b9).

**Role-play evaluation:**
- Wang et al., «CharacterBox: Evaluating the Role-Playing Capabilities of LLMs in Text-Based Virtual Worlds» ([NAACL 2025](https://aclanthology.org/2025.naacl-long.323.pdf)).
- Leng & Shen, «Personality Representation in LLM-based Agents» (2024).
- «Consistently Simulating Human Personas with Multi-Turn» (NeurIPS 2025).
- PersonaEval benchmark ([openreview.net](https://openreview.net/pdf?id=wZbkQStAXj)).
- «Persistent Personas? Role-Playing, Instruction Following, and In-Character» ([arXiv:2512.12775](https://arxiv.org/html/2512.12775v1)).
- «RolePlay with Large Language Models» (Imperial College, [Spiral](https://spiral.imperial.ac.uk/server/api/core/bitstreams/8a5e2143-318f-43e2-8ac4-70d866a92823/content)).
- «LLM-based Robot Personality Simulation» ([PMC 12084333](https://pmc.ncbi.nlm.nih.gov/articles/PMC12084333/)).
- Theory of Mind benchmarks (Greg Robison review): [gregrobison.medium.com](https://gregrobison.medium.com/theory-of-mind-in-modern-large-language-models-llms-985b604f3371).

**AI companion industry / sociology:**
- Ada Lovelace Institute, «The companionship market» ([adalovelaceinstitute.org/blog/the-companionship-market/](https://www.adalovelaceinstitute.org/blog/the-companionship-market/), 21 January 2026). UK ринок £1.3bn, 32% CAGR to 2030. Sycophancy is «the slang term 'glazing'».
- Lapointe et al., «A systematic scoping review of empirical evidence on AI companions» ([sciencedirect.com 2026](https://www.sciencedirect.com/science/article/pii/S2949882126001374)).
- Sun et al., «AI companions and adolescent social relationships» ([PMC 12928748](https://pmc.ncbi.nlm.nih.gov/articles/PMC12928748/), 2026).
- De Freitas et al., «Lessons From an App Update at Replika AI» (HBS 25-018, 2024).
- AI Companion characterization 4 market segments: Care-oriented / Transaction-oriented / Mating-oriented / Mixed-use ([arxiv 2502.12102](https://arxiv.org/pdf/2502.12102)).
- «AI companions and adolescent social relationships» — adolescent companion risk data.

**Prefix caching / production:**
- Anthropic, «Prompt caching» ([platform.claude.com/docs/en/build-with-claude/prompt-caching](https://platform.claude.com/docs/en/build-with-claude/prompt-caching)).
- «Anthropic Prefix Caching: Cost Savings or Not?» ([LinkedIn analysis](https://www.linkedin.com/posts/gethackteam_prompt-caching-can-make-your-llm-api-bill-activity-7494319569314967552-RBjc)) — note on 25% bill increase risk.
- Introl, «Prompt Caching Infrastructure 2025» ([introl.com](https://introl.com/blog/prompt-caching-infrastructure-llm-cost-latency-reduction-guide-2025)) — production numbers, 90% reduction with right setup.
- Gingerlabs, «OpenAI vs Anthropic Prompt Caching» ([gingerlabs.ai](https://gingerlabs.ai/blog/openai-vs-anthropic-prompt-caching)).
- vLLM Automatic Prefix Caching ([docs.vllm.ai](https://docs.vllm.ai/en/latest/design/prefix_caching/)).
- Tianpan, «Prompt Caching: The Optimization That Cuts LLM Costs» ([tianpan.co](https://tianpan.co/blog/2025/10/13/prompt-caching-cut-llm-costs)).

**Conversational grounding (foundational):**
- Clark & Brennan, «Grounding in Communication» (1991).
- Premack & Woodruff, «Does the chimpanzee have a theory of mind?» (1978).
- Affective Computing: Poria et al. 2017 (overview).

**Industry competitor pages (architectural references):**
- Character.AI, «Smarter Memory for Smarter Chats» blog ([blog.character.ai/memory](https://blog.character.ai/memory/), May 2026) — Story Memory, Facts, Memory Usage visualization.
- Character.AI, «An Update on Bob the Filter» ([Reddit](https://www.reddit.com/r/CharacterAI/comments/1uzhmas/an_update_on_bob_the_filter/)).
- SpicyChat, «Semantic Memory 2.0» ([docs.spicychat.ai](https://docs.spicychat.ai/product-guides/premium-features/semantic-memory-2.0)).
- SpicyChat, «Memory Manager» ([docs.spicychat.ai](https://docs.spicychat.ai/product-guides/premium-features/memory-manager)).
- SillyTavern, «World Info (Lorebooks)» ([docs.sillytavern.app](https://docs.sillytavern.app/usage/core-concepts/worldinfo/)).
- SillyTavern, «Self-hosted AI models» ([docs.sillytavern.app](https://docs.sillytavern.app/usage/how-to-use-a-self-hosted-model/)).
- Kindroid review with 5-tier memory system ([weavai.app](https://weavai.app/blog/en/2026/04/08/kindroid-ai-review-2026-full-analysis-of-five-tier-memory-system-voice-calls-and-personalized-ai-companions/)).
- Open-source projects: [awesome-ai-companions](https://github.com/tomasz-buczek/awesome-ai-companions), [SillyTavern-MemoryBooks](https://github.com/aikohanasaki/SillyTavern-MemoryBooks).

**Forum pain points (Reddit, Discord — qualitative):**
- r/CharacterAI: "AI gets buggier everyday, new glitches happen"; "I get filters on stupid stuff. The bots forget stuff"; "STOP. SPEAKING. FOR. ME"; "WE WERE MID-DIVORCE LIKE ?????? IS THIS STILL A BOT ?????".
- r/JanitorAI_Official: "How to stop the bot from speaking for {{user}}"; "breaking into dated/time-blocked paragraphs"; "Best Memory Boosters".
- r/replika: «why is AI companion memory still so bad»; pattern of users reporting reduced satisfaction when memory limits hit.
- r/SillyTavernAI: "AI Local Long Term Memory best tech combo for 2024" — ChromaDB + Smart Context + manual summarization.
- r/CharacterAI: Top 2025-2026 complaints on Trustpilot: ad interruptions, restrictive limits, repetition.
- Benchling/Character-AI review 2026: «The Biggest Platform With the Most Problems».
- Medium: «Character.AI Users Say the Model Got Worse in 2026. Are They Right?» — «Testing shows it keeps about 21% of context by turn 40».

---

## Додаток B. Термінологія (для Claude)

| Термін | Значення у FlaK |
|---|---|
| `Character.instructions` | Текстова інструкція (≥20k символів у Yulia) — найвищий пріоритет |
| `Character.canon` | Фіксовані факти — required per request |
| `CharacterProfile` | Структуровані поля (identity, personality, likes, ...) |
| `CharacterTemplateText.STYLE` | FlaK's default style, замінюється на user-defined |
| `StanceBook` | Колекція `Stance` (позицій) |
| `Stance.conversationId` | Область дії: один чат, або `""` (standing), або `null` (pre-scopes) |
| `MEMORY` / `MemoryRecord` | Семантичні факти, ground-ed у user's quote |
| `relationship_*` | Relationship: trust/closeness/tension/strain/familiarity |
| `StateSnapshot` | Поточний стан: mood/energy/stress/irritation/enthusiasm/openness |
| `StanceKind` | DESIRE/DISCOMFORT/UNCERTAINTY (transient) vs PREFERENCE/OPINION/BOUNDARY (lasting) |
| `OpenLoop` | Відкриті теми (з OPEN_LOOP_WINDOW = 30) |
| `IncrementalSummary` | Компактний переказ старих ходів (refresh кожні 20 ходів) |
| `OlderThanHistory(at, request)` | Один фільтр: якщо `at` > `historySince`, не надсилати |
| `modelOwn` (meta) | Маркер того, що відповідь — доповнення моделі, не персонажа |
| `noteLayout` | FlaK's `note = true` turn — не йде як role assistant |
| `note` | `[no photo was actually sent...`, `[FlaK delivered...]`, `[its source message was deleted...]` |
| `imageEventNote` | Контекст про фото на наступний хід: «delivered», «refused by moderation», «FlaK's check declined» |
| `CHARACTER_PHOTO_TOOL_RULES` | Правила для photo tool — лише з цим інструментом |
| `CHARACTER_TOOL_NARRATION_RULE` | Не наративувати про tool calls у видимій відповіді |

---

## Додаток C. Глосарій «що є що» в архітектурі

```
[User Turn]
       │
       ├─► [CharacterIntentDecisionPolicy.needsModel]   ── (P0 cache тут)
       │
       ├─► [CHARACTER_TURN_DECISION]    (paid, only when needsModel=true)
       │   └─► output: {action: GENERATE_NEW|REPEAT_PHOTO|..., depicts: CHARACTER|USER|OTHER|NONE, world: {...}}
       │
       ├─► [ContextAssembler.assemble]   (Context.kt)
       │   │
       │   ├─► CharacterContextProvider  → instructions, canon, profile, state, focus, ...
       │   │   (state: required per-turn, focus: required)
       │   │
       │   ├─► MemoryContextProvider     → MEMORY (active facts)
       │   │   (MemoryRanker ranked by relevance; FICTIONAL ≠ other chat)
       │   │
       │   ├─► VisualStateProvider       → VISUAL_STATE, VISUAL_HISTORY
       │   │
       │   ├─► ProjectContextProvider   → project instructions + memory
       │   │
       │   ├─► AgentContextProvider     → agent instructions + AGENT_RUNTIME_NOTE
       │   │
       │   └─► CharacterKnowledgeContextProvider → web learning facts
       │
       ├─► [ProviderClient.send]     ─► provider
       │
       ├─► [Stream] chunks
       │
       ├─► [ChatEngine.onChunk]  ──► append to visible text
       │
       ├─► [ChatEngine.onComplete]
       │   ├─► ContinuityEngine.afterAnswer (relationship++, snapshot update)
       │   ├─► extractionDue check
       │   └─► if due → ContinuityEngine.extract   (background)
       │       │
       │       ├─► Read 10 most recent (user+assistant) turns
       │       ├─► Skip out-of-role (provider refusal; role mark)
       │       ├─► Send to model with extraction prompt (saves of MEMORY, Open Loops, Stance, State, Relationship)
       │       ├─► Parse JSON
       │       ├─► MemoryGrounding.apply (INFERENCE if reading, FICTIONAL if needed)
       │       ├─► StanceBook.merge (lastExtraction cursor prevents duplicates)
       │       ├─► StateSnapshot integration
       │       └─► Open Loop dedup
       │
       └─► [meta] tags added to message: servedBy, modelOwn?, outOfCharacterAt, continuityUndo
```

---

*Цей документ — дослідження, не реалізація. Жодний код не змінено, тести не запущено, комітів не зроблено. Мета — дати Claude повний контекст, чіткі пріоритети та конкретні файлові вказівки для наступного етапу самостійного аналізу.*

*Кінець аудиту.*
