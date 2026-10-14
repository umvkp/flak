# Character/media rc.27 — continuation of Claude's worktree

2026-10-14. Base `3936717` (rc.26); worktree `flak-repo-sync-context-29bab2`, branch
`claude/flak-development-continuation-cdcb48`. Roadmap blocks 4/5/7/12. No persona rewrite or architecture restart.

## Preserved work and evidence

Claude's 22 changed files and three untracked files were read before editing. His archived first attempt and the old stash
were left intact. The last previous run was 68/68 focused tests, not a full green suite. The reset first attempt's results
do not validate this diff.

The continuation reproduced five failures in seven focused tests (Alternative, photo/video offers and the original
«давай, спробуй іншим» phrase). A separate new video-consent test also failed before video routing was implemented.
The original phrase was never replaced with «ну добре, спробуй ще раз» in this continuation.

## Causes, boundaries and tests

| Area | Confirmed cause / change | Regression evidence |
|---|---|---|
| Alternative | UI used the dialogue line; confirmation called `sendImage`, recompiling it as a new turn. Prefer the failed `providerPayload.prompt`; a confirmed edit repairs that card with its own generator/references/parameters. Legacy failures without a payload retain the old new-request path. | `AlternativeFlowTest`, `ImageRoutingTest.anEditedAlternativeKeepsTheFailedGeneratorsReferencesAndParameters` |
| Replay | Only button Retry checked whether the frozen payload belonged to its target. Claude's shared `ReplaySnapshot` now applies to textual retries too, preserving original request words and typed scene. Exact replay requires NOT_SENT and the same provider/model. | `ImageRoutingTest`, `ReplaySnapshotTest`, `ChatRetryTest` |
| Original phrase | The shared mock recognized only «спробуй ще раз» and answered TEXT for «давай, спробуй іншим». Restored the phrase; scripted the semantic dependency independently of the router, checking that it receives a live proposal. Full HTTP execution checks a single new request and lineage. This proves application plumbing, not live-model interpretation. | `CharacterSuiteTest.aBlockedPhotoProposalIsAcceptedThroughOrdinaryConversationWithExactlyOneRetryAndCorrectLineage` |
| Initiative/consent | The old engine executed unsolicited photo/video tools. The user's IMG-10 contract now makes initiative an offer, not a generation. Accepted photos still use the existing image route; video consent gets GENERATE_VIDEO in the existing decision and uses the existing video pipeline, one row/job, no photo substitution. | `MediaConsentTest`, `CharacterVideoTest`, `CharacterVisualIsolationTest.aBareConsentTakesHerPhotoOfferAndNothingElse` |
| Consumed offers | Searching only text replies skipped delivered images and resurrected an earlier offer. Resolve only the immediately preceding completed offer; a result, failure or newer turn supersedes it. | Repeat «Давай» after the delivered photo in `CharacterVisualIsolationTest` |
| General permission | Discretion wording plus a verb, visual topic or recent image was itself image authorization. A named photo remains direct; bare contextual permission is interpreted semantically, never bought on that phrase alone. | `VisualRouterTest.aGeneralPermissionToActIsNoPhotoRequest` (also failed after an image), positive selfie/send cases retained |
| Scene/status | Claude's diff carries whose place the user established and describes the failed photo, distinguishing UNKNOWN from an actual refusal. Reference names appear in failure details, not diagnostics logs containing private files. | `ImageRoutingTest`, `MediaConsentTest`, existing scene/isolation/privacy tests |

No new classifier, helper model or parallel decision stage was introduced. Video consent reuses the existing action decision.
The existing truth checker also validates prose after a held offer (at most one check there); ordinary text without a media
tool keeps its previous cost gate. Alternative is still user
initiated and sends no image until confirmation. The character's saved instructions, relationships and profile are untouched.

## Explicit changes to historical tests

IMG-10 changed by the user on 2026-10-14 supersedes tests expecting an unsolicited photo or video to reach a provider.
Their original conversational inputs remain and now assert no generation, a real offer/not-sent outcome, no fabricated
provider error and no leaked planning. Explicit-request empty-response/moderation tests keep the provider-error taxonomy.
The independent-video-job cancellation test keeps its X4b invariant using an explicitly requested video. A scene-excuse
test first establishes a real requested-photo failure, then retains its original conversational/tool-prose sequence.
These are intentional contract changes, not claims that unsolicited delivery still works.

## Verification status

- Focused checks completed, including 48/48 routing/Alternative/localization/registry cases and the final 15/15
  held-prose/truth/UI cases. `AlternativeDialogTest` captures a native-graphics editable-prompt screenshot at 411dp width
  (`app/build/outputs/rc27-alternative.png`); this is not a physical-device result.
- One final full JVM/Robolectric run: **1781/1781 PASS**, zero failures/errors/skips (3m02s).
- `lintDebug`: **0 errors**, 102 warnings and 2 hints (1m14s). Existing warnings are not claimed resolved.
- Pixel 10 final audit: pending in this document (this pass finalized code and JVM/lint only).
- No live provider or moderation-policy compatibility claim is made from mock HTTP responses.

## Final device protocol (authorized by the user)

Pixel 10, 1080×2424 at 420dpi (about 411dp wide). User authorized at most three conversational messages and one photo,
including their normal helper calls; no paid audio or video. Use a temporary character chat, not the user's ongoing chat.
Check FlaK foreground ownership before every input; stop if the user switches apps.

1. Verify GriM v2 certificate, version and hash; install the signed build in place without clearing data.
2. General permission in a wardrobe scene must stay text; ask for a concrete photo offer without sending it;
   then accept that specific offer with a bare consent. At most one live photo.
3. Inspect the result, final prompt/reference information, UI and crash log. Automated HTTP tests cover refused-prompt
   Alternative, retry/generator changes and video consent; do not deliberately buy a moderation refusal for this audit.
4. Record the actual outcome and cost. A live model declining the scenario is not a successful media-path check.
