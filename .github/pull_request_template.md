## What and why

<!-- What changes, which defect or request it answers (e.g. MD-09, IMG-76), and why this is the cause, not a symptom. -->

## Roadmap block

<!-- Which DEVELOPMENT_PLAN.md block this belongs to. -->

## Checks

- [ ] A failing behaviour test was written first (`docs/BEHAVIOR_CONTRACTS.md`)
- [ ] Focused tests, then the full suite: `./gradlew :app:testDebugUnitTest`
- [ ] Lint has no errors: `./gradlew :app:lintDebug`
- [ ] Changed UI checked with a screenshot at a reference-sized viewport
- [ ] Visible strings are in `values`, `values-uk` and `values-ru`
- [ ] The frozen photo pipeline is untouched, or the user's permission is recorded in `docs/PHOTO_FREEZE.md`
- [ ] No keys, tokens, signing files or personal data in the diff

## Device

<!-- Pixel 10 check, or why it was not done. A screenshot or a Robolectric pass is not a device pass. -->
