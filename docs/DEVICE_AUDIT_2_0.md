# Device audit (in progress, 2026-10-05) — Pixel 10, build from HEAD

Status: INCOMPLETE — usage limit reached. Not yet audited: character tabs (Зовнішність/Фото/Відео/Стан/Чати/Голос), new character/import, Agents, Deep Research, Settings (all sections), Usage, Connectors, chat menus/tools/attachments/voice, notifications, app lock. 2.0 RC1 NOT built.

- Cold start / restore last chat: PASS
- Drawer (sections, recents, bottom row): PASS
- Search (query, results, open result, Back): PASS (opens chat at bottom, no jump — by design)
- Images: grid PASS; model picker image tab PASS; 18+ badges: none declared in OpenRouter metadata → PASS (absent); params disabled w/o model PASS; Create disabled w/o model PASS
- Images viewer: swipe/counter PASS, metadata PASS, delete dialog cancel PASS, save + notice PASS, share chooser PASS, edit prompt PASS
- Images generate after «Редагувати запит» + model switch: FIXED (hidden unsupported resolution param) — re-verify
- Library: filters PASS, sort toggle PASS, viewer Back PASS, long-press selection mode PASS
- Library video tile opened image viewer (black screen): FIXED (system player) — re-verify
- Library selection a11y: all tiles announced «Вибрано»: FIXED — re-verify
- Library file name shown URL-encoded (%20): source DISPLAY_NAME from provider; original not on device — NOTE (not a FlaK defect, unverifiable)
- Projects list: «1 чатів» plural: FIXED (plurals uk/ru/en) — re-verify
- Library details sheet + open source chat: PASS
- Projects: empty state PASS; create (name/desc/icon/color) PASS; tabs Огляд/Чати/Файли/Агенти/Дослідження PASS; add KB file PASS; project chat KB retrieval (EN) PASS; UK query vs EN file not retrieved: LIMIT (lexical FTS, embeddings optional); edit PASS; archive/unarchive PASS; duplicate PASS; export ZIP PASS; delete (copy+original) PASS
- Project chat context pill showed initial «А» instead of project icon: FIXED — re-verify
- Back from project chat exits app: BY DESIGN (chat is root destination; same for search/library)
- Character chat pill showed initial instead of photo avatar (avatar: prefix): FIXED+VERIFIED; avatar fill Crop: FIXED — re-verify
- Library video → system player: FIXED+VERIFIED
- Images studio generate after edit-prompt+model switch: FIXED+VERIFIED (FLUX.2 Klein, apple)
- Global image model restored to «Не вибрано»
- Empty character chat «Юлія готовий до роботи» (agent phrase, wrong gender): FIXED neutral «%s на зв’язку» — re-verify
