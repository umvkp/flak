# Contributing to FlaK

This page covers how a change gets into `main`.

## Branches and pull requests

- `main` is the only long-lived branch.
- Work on a branch named `type/short-name`, such as `fix/table-scroll` or `chore/repo-hygiene`.
- Open a pull request to `main` and fill in its template.

## Commit messages

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/), with an English title:

```
type(scope): summary in the imperative, at most 100 characters
```

Types: `feat`, `fix`, `refactor`, `perf`, `docs`, `test`, `build`, `ci`, `chore`, `security`.

## Making a change

1. Reproduce the defect.
2. Write a behaviour test that fails because of it.
3. Make the smallest change that fixes the cause.
4. Keep every visible string in resources (`values`, `values-uk`, `values-ru`).

## Checks

Run them with JDK 21:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

## Releases

1. Every version bump MUST update `version.properties` (version and code), `RELEASE_NOTES.md`, and `CHANGELOG.md` together in the same change (enforced by `ProductFeaturesTest.everyReleaseHasNotesAndAChangelogEntryForItsVersion`).
2. Release APKs are signed only with the maintainer's external key.
3. Releases are tagged `vX.Y.Z` and published as GitHub Releases with the APK.

## Secrets

Never commit keys, tokens, keystores, `signing.env`, `local.properties`, device backups or personal data. Security problems go to [SECURITY.md](SECURITY.md).
