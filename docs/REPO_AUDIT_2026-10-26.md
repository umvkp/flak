# Аудит репозиторію 2026-10-26

Запит користувача: аудит Git і GitHub, безпечне впорядкування та професійне оформлення. Обмеження користувача: перед змінами — перевірена резервна копія, усі зміни в окремій гілці й worktree, без видалень, без переписування історії й без злиття без його підтвердження.

## 0. Резервна копія (до будь-яких змін)

Копія лежить у `/Users/grim/Desktop/FLAK-GIT/backups/git-2026-10-26-repo-audit/`:

| Файл | Що містить |
|---|---|
| `flak-all.bundle` | Усі посилання (refs) |
| `dot-git.tar` | Увесь `.git` разом зі stash |
| `refs.txt` | SHA усіх refs |
| `worktrees/*.patch`, `*.untracked.tar` | Незакомічені зміни й нові файли кожного з 6 worktree |
| `stash__N_.patch` | 4 stash |
| `SHA256SUMS` | Контрольні суми, 25 файлів |

Як перевірено:
- `git bundle verify` повідомив, що бандл цілий;
- дзеркальний клон із бандла пройшов `fsck --full` без помилок, і його refs збігаються з `refs.txt`;
- копія `.git` пройшла `fsck` і містить 4 stash;
- патчі накладаються чисто;
- суми SHA-256 збігаються.

Стан до змін:

| Гілка | SHA |
|---|---|
| `main` = `origin/main` | `133c97a8` |
| `claude/flak-context-recovery-64b3a4` (8.1.7, не опубліковано) | `a6ef9aab` |

## 1. Знайдені проблеми

| # | Проблема | Рівень |
|---|---|---|
| 1 | GitHub Actions не запускається з ~2026-10-13: «recent account payments have failed or your spending limit needs to be increased». Кожен запуск падає за 3–4 с | Високий (перевірок у хмарі немає) |
| 2 | У CI не було тригера `pull_request`: PR з гілки не на `claude/**` не перевірявся | Середній |
| 3 | Не було `.gitattributes`. Усі файли LF, крім `gradlew.bat` (CRLF), але це ніде не закріплено | Низький |
| 4 | `.gitignore` не закривав `.claude/worktrees/`, `*.keystore`/`*.p12`, `signing.env`, `.env`, `*.apk`/`*.aab`, дампи | Середній |
| 5 | README був журналом станів релізів, а не описом проєкту. Не було CONTRIBUTING, SECURITY, покажчика документації, шаблонів issue/PR, Dependabot | Середній |
| 6 | Віддалений `previous-origin` (`velme-arch/flak`) більше не існує, його refs застаріли | Низький |
| 7 | Гілки, повністю злиті в `main` (0 комітів попереду): `claude/flak-context-restoration-18460b`, `claude/flak-development-continuation-cdcb48` (upstream зник), `claude/flak-stability-photo-errors-9d5f14`, `codex/context-pipeline-rc29`, `codex/context-pipeline-refactor` | Низький |
| 8 | 4 старі stash: `chatgpt-chat-wip-a81c17-2026-10-16`, `rc5-actions-test`, `rc5-actions-fix`, `local-wip-before-helper` | Низький |
| 9 | Коміт 8.1.7 (`a6ef9aab`) і тег `photo-frozen-8.1.7` лише локальні | Середній (ризик втрати) |
| 10 | `v8.1.3` — легкий тег, усі інші анотовані | Інформаційно (історичні теги не змінюються) |
| 11 | Ліцензії немає | Рішення власника |
| 12 | GitHub: опис «Flak app», немає topics. Branch protection і rulesets недоступні на тарифі (HTTP 403 «Upgrade to GitHub Pro»). Dependabot alerts вимкнені | Середній |
| 13 | У `ci.yml` фільтр тестів підставлявся просто в shell-скрипт (`${{ … }}`) | Низький (лише workflow_dispatch) |

Що перевірено й гаразд:
- 810 відстежуваних файлів, ~21.7 МБ. Немає APK, збірок, кешів чи баз даних.
- Найбільший blob — `luma_launcher_art.png`, 1.26 МБ.
- 51 тег і 19 GitHub Releases відповідають один одному (`v3.0.0-rc.7` … `v8.1.6`). Latest — `v8.1.6` з `FlaK-8.1.6.apk`.
- PR #1 злитий, #2 закритий.

## 2. Безпека

Сканування дерева файлів і всієї історії (значення не друкувалися):
- **Секретів не знайдено.** Єдиний збіг `sk-or-v1-…` — навмисно фальшивий ключ у `app/src/test/java/dev/flak/ai/PrivacyBoundaryTest.kt:98`.
- Немає keystore/jks/p12/pem, `signing.env`, `.db`, URL з паролями чи значень `storePassword`.
- Підпис виконується лише зовнішнім ключем (`app/build.gradle.kts` читає змінні оточення). CI підпису не має.

Ризики:
- **Без CI немає незалежної перевірки** (п. 1).
- **Без branch protection** ніщо технічно не заважає push у `main`.
- **Dependabot alerts вимкнені.**

## 3. Що виправлено (гілка `chore/repo-hygiene`)

| Коміт | Зміна |
|---|---|
| `chore(build): ignore agent worktrees, signing material and build dumps` | Розширено `.gitignore`. Жоден відстежуваний файл під нові шаблони не потрапляє |
| `chore: add .gitattributes and .editorconfig` | LF для тексту, binary для медіа, `.bat` байт у байт. `git add --renormalize .` не змінює жодного файлу |
| `ci: check pull requests, commit titles and dependency updates` | Див. нижче |
| `chore: add issue and pull request templates` | Шаблони bug/feature, PR-чекліст за правилами проєкту |
| `chore: point the security contact link at SECURITY.md` | Посилання для повідомлень про вразливості |
| `docs: rewrite README, add CONTRIBUTING, SECURITY and a docs index` | Новий README. Старий журнал перенесено в `docs/history/README_STATE_LOG.md` без змін тексту, посилання виправлено. Покажчик `docs/README.md` описує всі 81 документи |

Зміни в CI (`ci: check pull requests, …`):
- `ci.yml` тепер запускається на `pull_request` до `main` і має `permissions: contents: read`.
- Фільтр тестів передається через `env`.
- Новий `pr-checks.yml` перевіряє:
  - заголовки нових комітів за Conventional Commits (`tools/check_commit_titles.sh`);
  - внутрішні посилання документації (`tools/check_md_links.py`).
- `dependabot.yml`: Gradle і Actions раз на місяць, не більше 3 PR.

Код FlaK, підпис, версія, `AGENTS.md`, `CHANGELOG.md`, `DEVELOPMENT_PLAN.md` і `RELEASE_NOTES.md` не змінювалися.

## 4. Файли видалені або переміщені

- Видалено: нічого.
- Переміщено: лише старий `README.md` → `docs/history/README_STATE_LOG.md`. Текст той самий, у посиланнях додано `../../`.
- `plan.md`, `HANDOFF.md`, `opencode.jsonc` лишилися на місці: на них посилаються документи й робочі правила.

## 5. Потребує підтвердження власника

Нічого з цього не виконано:

1. Оплата або ліміт GitHub Actions — без цього CI не працює.
2. Видалення злитих гілок із п. 7. Worktree з незакоміченою роботою (`codex/context-pipeline-refactor` у корені, `codex/context-pipeline-rc29`) лишаються в будь-якому разі.
3. Видалення віддаленого `previous-origin`.
4. Видалення 4 старих stash. Вони збережені в резервній копії.
5. Push коміту 8.1.7 і тегу `photo-frozen-8.1.7`.
6. Увімкнення Dependabot alerts і secret scanning (якщо тариф дозволяє); опис і topics репозиторію; ліцензія.
7. Перегляд і злиття цього PR.

## 6. Повторний аудит 2026-10-27

Мета: звести PR #3 (впорядкування) і PR #4 (8.1.7–8.1.9) так, щоб їх можна було злити без конфліктів. Їхнє поєднання перевірено тестами, а README й індекс документації оновлено до 8.1.9.

### Резервна копія

Копія лежить у `/Users/grim/Desktop/FLAK-GIT/backups/git-2026-10-27-repo-audit/`:

| Файл | Що містить |
|---|---|
| `flak-all.bundle` | Усі посилання; `git bundle verify` повідомив, що бандл цілий |
| `dot-git.tar` | Увесь `.git` разом зі stash |
| `refs.txt` | 71 ref |
| `stash.txt` | 4 stash |
| `worktrees/*.tar` | Робочі файли 6 інших worktree, без `.git`, `build` і кешів |
| `SHA256SUMS`, `worktrees/SHA256SUMS` | Контрольні суми; усі збігаються |

Стан до змін:

| Гілка | SHA |
|---|---|
| `main` = `origin/main` | `133c97a8` |
| PR #4 `claude/flak-context-recovery-64b3a4` | `805189fe` |
| PR #3 `chore/repo-hygiene` | `07620255` |

### Що знайдено

Git:
- усі 51 тег є на `origin`, і неопублікованих комітів немає;
- `git fsck --no-dangling` пройшов без помилок;
- лишаються 4 старі stash: `chatgpt-chat-wip-a81c17`, `rc5-actions-test`, `rc5-actions-fix`, `local-wip-before-helper`;
- віддаленого репозиторію `previous-origin` (`velme-arch/flak`) більше не існує;
- 5 локальних гілок уже злиті в `main`:
  - `claude/flak-context-restoration-18460b`;
  - `claude/flak-development-continuation-cdcb48` (її upstream зник);
  - `claude/flak-stability-photo-errors-9d5f14`;
  - `codex/context-pipeline-rc29`;
  - `codex/context-pipeline-refactor`.

Безпека:
- у всій історії є лише один рядок, схожий на ключ: навмисно фальшивий ключ у `app/src/test/java/dev/flak/ai/PrivacyBoundaryTest.kt:98`;
- у жодному коміті немає keystore, `.env`, баз даних, APK чи `local.properties`;
- найбільший blob — `luma_launcher_art.png`, 1.26 MB.

GitHub:
- GitHub Actions падає за 3–4 с через білінг акаунта;
- захист гілок недоступний на поточному тарифі (403, «Upgrade to GitHub Pro»);
- Dependabot alerts і secret scanning вимкнені;
- 8.1.7–8.1.9 не мають релізів, тому Latest лишається v8.1.6;
- `v8.1.3` — легкий (lightweight) тег. Він історичний, тож його не змінювали.

### Що зроблено

| Коміт | Зміна |
|---|---|
| `19cdaa7f` (PR #4) | Перевірка 8.1.9 на Pixel 10 записана в `AGENTS.md` і `DEVELOPMENT_PLAN.md` |
| `3a0cf29b` | PR #4 злито в гілку PR #3 комітом злиття, без переписування історії |
| `5d27fb11` | `tools/check_md_links.py` перевіряє всі 93 сторінки Markdown, крім тестових фікстур; 0 битих посилань |
| `12383ce1` | README й `docs/README.md` описують 8.1.9: метадані файлів, картки файлів, таблиці XLSX, стан версій. Додано знімок налаштувань метаданих |
| `e503087d` | У `CONTRIBUTING.md` описано правила версій, тегів і шаблон нотаток до релізу |

Через `gh` також встановлено опис репозиторію і topics: `ai-chat`, `android`, `android-app`, `byok`, `jetpack-compose`, `kotlin`, `llm`, `openrouter`.

### Перевірка

Гілка 8.1.9 (`19cdaa7f`):
- `testDebugUnitTest`: 2308 тестів, 0 падінь, 3 пропущені;
- `lintDebug`: 0 помилок, 95 попереджень;
- `assembleDebug`: збірка пройшла.

Поєднання PR #3 і PR #4 (`e503087d`), окремий тимчасовий worktree:
- ті самі завдання: 2308 тестів, 0 падінь, 3 пропущені; lint — 0 помилок, 95 попереджень; збірка пройшла;
- порівняно з `origin/main` нічого не видалено й не перейменовано;
- поверх PR #4 гілка PR #3 змінює лише файли репозиторію: документацію, CI, шаблони й конфіги. Коду застосунку вона не торкається.

### Порядок злиття

`main` ⊂ PR #4 ⊂ PR #3. Обидва PR зливаються fast-forward.

1. Спершу злити PR #4.
2. Потім злити PR #3. Після цього його diff і перевірка назв комітів покривають лише коміти впорядкування.

### Потребує підтвердження власника

1. Злиття PR #4 і PR #3.
2. GitHub Release v8.1.9. До нього ввійдуть 8.1.7 і 8.1.8.
3. Видалення 5 злитих гілок, 4 stash і віддаленого `previous-origin`. Усе це збережено в резервній копії.
4. Білінг GitHub Actions.
5. Dependabot alerts і secret scanning.
6. Ліцензія.
