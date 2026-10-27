# Contributing to FlaK

FlaK has one maintainer, and AI coding agents work on it under the rules in [AGENTS.md](AGENTS.md). This page covers how a change gets into `main`.

## Before you start

- Find the roadmap block the work belongs to in [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md). Do not change priorities or mark anything done without verification.
- Read [docs/BEHAVIOR_CONTRACTS.md](docs/BEHAVIOR_CONTRACTS.md). It is the regression barrier.
- The character photo pipeline is frozen ([docs/PHOTO_FREEZE.md](docs/PHOTO_FREEZE.md)). Change it only with the maintainer's explicit permission for that specific change. `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` pins its text. If that test fails, revert your change or ask; never copy the new hash into the test.

## Branches and pull requests

- `main` is the only long-lived branch. Never commit to it directly.
- Work on a branch named `type/short-name`, such as `fix/table-scroll` or `chore/repo-hygiene`.
- Open a pull request to `main` and fill in its template. The maintainer reviews and merges it; nothing is merged automatically.
- Do not rewrite published history, force-push shared branches or move existing tags.

## Commit messages

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/), with an English title:

```
type(scope): summary in the imperative, at most 100 characters

Why the change is needed and what it changes. Reference defect ids
(MD-09, IMG-76) where they exist.
```

| Type | For |
|---|---|
| `feat` | a new capability |
| `fix` | a defect fix |
| `refactor` | a code change with no behaviour change |
| `perf` | a speed or memory improvement |
| `docs` | documentation only |
| `test` | tests only |
| `build` | Gradle, dependencies, versioning |
| `ci` | GitHub Actions |
| `chore` | repository upkeep |
| `security` | a security fix or hardening |

Scopes:

- `chat`
- `agents`
- `characters`
- `memory`
- `files`
- `ui`
- `api`
- `security`
- `build`

A breaking change adds `!` (`feat(api)!: …`).

The PR check validates the titles of new commits only. History before 2026-10-26 is not renamed.

## Making a change

1. Reproduce the defect.
2. Write a behaviour test that fails because of it.
3. Trace who reads the input, who decides, who writes state and who reads that state next.
4. Make the smallest change that fixes the cause. Do not add a guard on top of an existing mechanism.
5. Check positive, negative and adjacent scenarios.

Keep every visible string in resources, in `values`, `values-uk` and `values-ru`. Do not reformat code you are not changing.

## Checks

Run them with JDK 21:

```bash
./gradlew :app:testDebugUnitTest   # focused with --tests during work, the whole suite before a PR
./gradlew :app:lintDebug           # no errors; check app/build/reports/lint-results-debug.xml
```

For a UI change, add a screenshot at a reference-sized viewport (`:app:recordRoborazziDebug`). A screenshot or a Robolectric pass is not a device pass: say whether the change was checked on a physical device.

## Releases

1. Every distributable build increments `version.properties` (version and code).
2. Release APKs are signed only with the maintainer's external key. A debug-signed build is never distributed.
3. Releases are tagged `vX.Y.Z` and published as GitHub Releases with the APK.
4. Changes go into [CHANGELOG.md](CHANGELOG.md), and the in-app notes into [RELEASE_NOTES.md](RELEASE_NOTES.md).

### Versions

- The version is `MAJOR.MINOR.PATCH`, and a candidate adds `-rc.N`.
- `version.properties` holds the version and a version code that only ever increases.
- One version has one tag and one GitHub Release.
- When versions that were never released go out together, the release takes the newest version. It lists the older ones under «Також у цьому релізі (X.Y.Z)».

### Tags

- A release tag is annotated (`git tag -a vX.Y.Z`) on the commit the APK was built from.
- A tag is never moved or deleted.
- `photo-frozen-*` tags mark approved states of the frozen photo pipeline ([docs/PHOTO_FREEZE.md](docs/PHOTO_FREEZE.md)).

### Release notes

The GitHub Release body is written in Ukrainian, for the person installing the app:

```markdown
## Нове
- What the user can now do.

## Виправлено
- What used to go wrong and now works.

## Відомі проблеми
- What is still wrong or not yet checked on a device; «Немає» if nothing.

APK SHA-256: `…` (підпис GriM v2, `ca144524…f8a4`).
```

A release is published only after the maintainer approves it.

## Secrets

Never commit keys, tokens, keystores, `signing.env`, `local.properties`, device backups or personal data. `.gitignore` covers the usual files; check `git diff --cached` before committing. Security problems go to [SECURITY.md](SECURITY.md).
