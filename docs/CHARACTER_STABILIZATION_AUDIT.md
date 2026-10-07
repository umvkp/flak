# Character Stabilization Audit (2026-10-07)

Source and JVM/Robolectric tests only. Nothing here was checked on Pixel 10. Checks that need the device are marked **DEVICE-ONLY**.

Every finding is worked the same way: reproduce → root cause → failing regression test → minimal fix → PASS. Existing memory, state and chats stay as they are; no data is migrated or cleared.

## 0. Baseline
- Branch `claude/laughing-mendel-j7bwnn`, from RC10 `d528a2c` plus the post-RC10 commits below.
- Last full suite before the audit (`5265af1`): 1063 tests. 1059 pass together; two `AppUiTest` cases pass when run separately; `ImageSpeedBenchmarkTest` is the 4-core container timing benchmark.

## Closed before the audit
| # | Problem | Commit | Regression tests |
| --- | --- | --- | --- |
| P1 | A refused photo became the character's «principle»: the moderation note asked to hide the source (`1e2d195`), and extraction never saw the failed media turn. | `5265af1` | `PolicyContaminationTest` (3) |
| P2 | FlaK's own check was shown as «Provider content policy» and triggered a moderation correction. | `3c5fc3c` | `FailureSourceTest`, `ReferenceFidelityTest` (3) |
| P3 | A pet name («Малюк, …», «моя дівчинка», "baby") made an explicitly adult character a possible minor, and FlaK refused the photo itself (`2adadd8`). | `42ae93c` | `MinorSignalTest` (3), `ReferenceFidelityTest` (2) |

### P3 in detail
- **Root cause.** `Signals.of(userText, canon, description, profile, visualIdentity)` looked for minor words in the user's message and the canon joined together. The character photo pipeline also checked `Signals.of(latestUserText)` alone, without the canon. An address to the character was read as a statement of her age.
- **Fix.**
  - `Signals.forCharacter(request, canonical)` takes the age from the character's canonical data.
  - An address (a vocative between punctuation, after a possessive, or quoted as a name) is set aside only when that data states an adult age.
  - Every other minor cue still counts: a school, a child, «з малюком», a minor's age anywhere. Ages stated without a unit («you're 15», «тобі 16») are now recognised too.
  - An undefined age keeps the cautious reading.
- **Call sites.** Photo (`Visual.kt`, `Photos.kt`) and video (`ChatEngine.kt`).
- **Tests.**
  - Adult character with a pet name → not a minor.
  - Explicit or credible minor context → minor.
  - Undefined age → cautious, as before.
  - Pipeline: the photo reaches the provider with Adult Words ON and OFF; with an undefined age FlaK's check stops it, attributed to FlaK.

## Phases
