# Веб-пошук і читання сторінок (4.2.0-rc.11)

Налаштування → **Веб-пошук**. Пошуковик і читання сторінок однакові для чатів (коли шукає сам FlaK), агентів і Deep Research.

## Пошуковики

| Сервіс | Запит | Авторизація | Результати | Ключ |
|---|---|---|---|---|
| DuckDuckGo | HTML-пошук FlaK (як раніше) | — | — | без ключа |
| Tavily | `POST https://api.tavily.com/search` `{query, max_results}` | `Authorization: Bearer` | `results[].title/url/content` | app.tavily.com |
| Serper (Google) | `POST https://google.serper.dev/search` `{q, num}` | `X-API-KEY` | `organic[].title/link/snippet/date` | serper.dev |
| Brave Search | `GET https://api.search.brave.com/res/v1/web/search?q=&count=` | `X-Subscription-Token` | `web.results[].title/url/description` | api-dashboard.search.brave.com |
| Firecrawl | `POST https://api.firecrawl.dev/v2/search` `{query, limit, sources:[{type:"web"}]}` | `Authorization: Bearer` | `data.web[].url/title/description` | firecrawl.dev |
| TinyFish | `GET https://api.search.tinyfish.ai?query=&language=` (пошук безкоштовний) | `X-API-Key` | `results[].title/url/snippet/date` | agent.tinyfish.ai |
| Bright Data | `POST https://api.brightdata.com/request` `{zone, url: google…&brd_json=1, format:"raw"}` | `Authorization: Bearer` + зона SERP API | `organic[].title/link/description` | brightdata.com/cp/zones |
| NetNut | `GET https://serp-api.netnut.io/search?q=&num=&hl=` | Basic (логін:пароль) | `organic[].title/link/description` | netnut.io |
| Custom | `POST <адреса>` `{query, max_results}` | `Authorization: Bearer` | як Tavily | — |

## Читання сторінок (`url_reader`)

| Сервіс | Запит | Відповідь |
|---|---|---|
| Власне читання FlaK (типово) | пряме завантаження з SSRF-захистом, PDF/DOCX/XLSX | — |
| Firecrawl | `POST https://api.firecrawl.dev/v2/scrape` `{url, formats:["markdown"]}` | `data.markdown` |
| Tabstack (Mozilla) | `POST https://api.tabstack.ai/v1/extract/markdown` `{url, metadata:true}` | `content`, `metadata.title` |
| TinyFish | `POST https://api.fetch.tinyfish.ai` `{urls:[url], format:"markdown"}` | `results[0].text` |

Сторонньому сервісу передається лише публічна HTTPS-адреса (`PublicUrl`): `localhost`, `.local`, приватні IP — ні. Текст ріжеться на частини по 16 000 символів, як у власного читання (`offset`, `next_offset`).

## Де шукати в чатах

- **Власний пошук провайдера** (типово, як до rc.11): моделі OpenRouter шукають через OpenRouter.
- **Вибраний пошуковик**: модель, що вміє викликати інструменти, отримує `web_search` і `url_reader` FlaK замість пошуку OpenRouter (`WebAccess.resolve(preferLocal)`). Модель без інструментів лишається на пошуку провайдера.

## Ключі

Кожен сервіс має свій секрет у зашифрованому сховищі (`web.<сервіс>`). Ключ, який до rc.11 був один для Tavily, Brave, Serper і Custom (`search`), і далі працює для них, доки не збережено власний. Бракує ключа — це помилка налаштування з назвою сервісу, без тихого переходу на DuckDuckGo. Ключ ніколи не потрапляє в текст помилки. Кнопка «Перевірити з'єднання» робить один невеликий пошук; запиту до моделі вона не робить.

Код: `domain/web/WebServices.kt`, `domain/web/PublicUrl.kt`, `LocalTools` (`web_search`, `url_reader`), `research/Search.kt`. Тести: `WebServicesTest` (13), `WebSearchChoiceTest` (3), `WebSearchSettingsUiTest`.

## Звірка з документацією сервісів (2026-10-14)

Живих запитів із ключами не було ні в rc.11, ні тепер (ключів сервісів у розробника немає; «Перевірити з'єднання» в налаштуваннях робить один такий запит). Формати звірено з офіційною документацією:

| Сервіс | Стан |
|---|---|
| Firecrawl (пошук і читання) | збігається: `POST /v2/search` `{query, limit, sources}` → `data.web[].url/title/description` |
| TinyFish (пошук) | збігається: `GET api.search.tinyfish.ai?query=` + `X-API-Key` → `results[].title/url/snippet` (дати в загальному пошуку немає) |
| TinyFish (читання) | збігається: `POST api.fetch.tinyfish.ai` `{urls, format}` → `results[].text`, `final_url`; помилки — `errors[].error` |
| Tabstack | збігається: `POST /v1/extract/markdown` `{url, metadata}` + Bearer → `content` |
| Bright Data | запит збігається з quickstart (`/request`, `zone`, Google URL з `brd_json=1`, `format: raw`); форма відповіді в документації подвійна (`organic[]` з `link/title/description` або `results[]` з `type`) — читаються обидві |
| NetNut | запит збігається (`/search?q=`, Basic); приклад відповіді закритий (GitBook), за описом обгорнутий у `data` — читаються `organic` на верхньому рівні й у `data` |
| Tavily, Serper, Brave | без змін з rc.11 (усталені API) |

Відповідь SERP-сервісу без результатів у жодному відомому місці — помилка з назвою сервісу й ключами відповіді (без секрету), а не тихе «нічого не знайдено»; порожній список результатів — «нічого не знайдено» (`WebServicesTest.serpAnswersAreReadWhereverTheServiceDocumentsThem`, `anAnswerInAnUnknownShapeIsAnErrorNotNothingFound`).

