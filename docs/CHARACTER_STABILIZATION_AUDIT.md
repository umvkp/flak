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

### Method
The code was swept by four read-only reviewers, one per phase group:
- identity, state, stances and relationship, with contradictions, deduplication and decay;
- memory, summary and extraction;
- context injection, token budget and repetition or feedback loops;
- concurrency and isolation, Web, tools and media.

Each finding below was reproduced by a test that failed before its fix. The tests are in `CharacterStabilizationTest` unless another class is named.

### Phase 3: state, stances and relationships
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| S1 | A boundary vanished when a new position touched two subjects («sending nude beach photos» vs «beach photos» / «nude photos strangers»). | `sameTopic` is not transitive; `distinct` kept only the newest of a matching pair, whatever its kind. | A boundary is set aside only for another boundary. | `aBoundaryIsNeverDroppedThroughATopicThatTouchesTwoSubjects` |
| S2 | With 12 boundaries every new preference was dropped, and a 13th boundary evicted the oldest one. | Sorted boundaries first, then cut with `take(MAX)`. | Boundaries are never evicted by bookkeeping. Other positions fill the remaining slots, at least `MIN_OTHER` (4). | `aFullBookNeverEvictsABoundaryAndStillTakesNewPositions` |
| S3 | A relationship label edited in the profile never took effect. | The stored label (written on every turn) won over the profile's. | The profile's label wins; the stored one only fills in when the profile has none. | `theProfilesRelationshipLabelWinsOverTheStoredOne` |
| S6 | One emotional message raised closeness or tension on every extraction while it stayed in the window. | The window overlaps from run to run, and nothing told the extraction what it had already applied. | Lines before the cursor are marked `[already processed]`. With no new line, no state, relationship, position or topic change is applied. The cursor is written by the extraction itself. | `anExchangeAlreadyExtractedIsNotAppliedAgain` |

### Phase 4: memory and summary
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| M1 | «User is 26» was dropped as a duplicate of «User is 25», so the old fact stayed current. | Tokens skip words shorter than 3 characters, so the numbers never counted. | Facts with different numbers are never duplicates. | `aChangedNumberIsAnUpdateNotADuplicate` |
| M3 | A consolidated memory was dated «now» and outranked newer facts («later-recorded is current»). | The merged record took the default timestamps. | It takes the earliest `created` and the latest `updated` of its sources. | `aConsolidatedMemoryKeepsTheDateOfItsSources` |
| M5 | A memory the user disabled came back as a new active one. | Deduplication compared only against active memories. | Disabled memories also count as known. | `aMemoryTheUserDisabledIsNotLearnedAgain` |
| M6 | A quote such as «a» passed as the user-message source of any fact. | There was no minimum length for the quote. | A quote needs at least 6 letters or digits. | `aTrivialQuoteIsNotASource` |
| M7 | Deleting a message kept its content in the summary. | Only a deleted last-covered message was noticed. | Deleting any covered message drops the summary, which is then rebuilt (`ChatEngine.forgetSummaryCovering`, called from `ChatViewModel.delete`). | `deletingAMessageTheSummaryCoversDropsTheSummary` |

### Phase 5: extraction
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| M2 | A turn with many tool calls was never extracted. | The window counted tool rows, so the user's turn fell out of it. | The window is user and assistant messages only. | `toolRowsNeverPushTheUsersTurnOutOfTheExtractionWindow` |
| M4 | Overlapping extractions stored the same memory and topic twice and applied the same state change twice. | Each answer starts an extraction; memories were read before the slow provider call. Also, the cursor was written on a stale copy of the chat settings, so a memory switch changed meanwhile was lost. | One extraction per owner at a time (mutex). The cursor is written on the chat's current settings. | `overlappingExtractionsStoreOneMemoryAndOneTopic` |
| S4 | Two wordings of one open topic from the same extraction were both stored. | Deduplication compared only against stored topics. | It also compares against topics accepted from the same extraction. | `twoWordingsOfOneOpenTopicInOneExtractionAreOneTopic` |
| S5 / C2 | Topics 21–30 were shown in the context but could never be resolved. | The context loaded 30 topics, the extraction 20. | One window for both (`OPEN_LOOP_WINDOW` = 30). | `anOpenTopicTheContextCanShowCanAlsoBeResolved` |

### Phase 6: context injection and ranking
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| C4 | Last turn's injected memories always outranked the rest, which never surfaced. | Ranking recency used `lastUsed`, which is set on every injection. | Recency comes from the fact's own `updated`. | `beingInjectedLastTurnNeverDecidesTheRanking` |
| C1 | A deleted chat's open topics stayed and were shown in the character's other chats. | `OpenLoop` has no foreign key to `Conversation`. | Deleting a chat, and «Видалити всі чати», remove that chat's topics. The character's own topics stay. | `deletingAllChatsRemovesTheirOpenTopicsButKeepsTheCharacters` |

Not changed:
- Open topics of a character are still shared between that character's chats, like its memory and state.
- `Relationship` still has no time decay, by design (`CharacterModel.kt`).

### Phase 10: Web, tools and media
Tests are in `CharacterMediaStabilizationTest`, except X4a. Each one was checked by reverting only its fix: the test then fails.

| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| X1 | The character's own photo during ordinary talk replayed the user's earlier blocked request, past the photo limits. | Any image call with `userAction=false` consumed the pending retry offer, and the offer's snapshot replaced the model's own arguments. | Only a turn the router judged as accepting the offer (`acceptPendingProposal`) takes it. | `aSpontaneousPhotoNeverReplaysTheUsersBlockedRequest` |
| X2 | A retry offer outlived its turn. In temporary chats, and after a failed or stopped turn, a later «давай» replayed the blocked request. | Expiry ran only after a completed turn of a regular chat. | The offer is live only for the very next user turn, however that turn ended (`VisualEngine.pendingProposal`). | `aBlockedPhotoOfferLivesForTheNextUserTurnOnly` |
| X4a | The character's video started even when its reply failed. | The reply catches its own failures and completes as a job; only cancellation was checked. | Only a committed (Completed) reply starts the video. | `CharacterVideoTest.aFailedReplyNeverStartsTheCharactersVideo` |
| X5 | A photo in a temporary chat held back photos in the character's other chats («sent recently», «no new visual information»). | Photo decisions read the character's photos from every chat. | Photos of other temporary chats never count. | `aTemporaryChatsPhotoNeverHoldsBackAPhotoInAnotherChat` |

### Phase 7: repetition and feedback loops (Retry)
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| C3 | After Retry, the replaced reply's mood, tension, positions and topics still shaped the next replies. | Extraction applied them, and nothing took them back when the reply was deleted. | Extraction keeps what it changed on the reply (`continuityUndo`). Retry, and deleting a reply, restore the state as it was, remove the topics the reply opened and reopen the ones it closed (`ContinuityEngine.forgetReplies`). This happens only when nothing changed the state since. User facts stay. | `retryTakesBackTheStatePositionsAndTopicsOfTheReplacedReply` |
| R1 | A reply deleted (Retry) while its extraction ran came back into the chat. | The out-of-role mark saved a copy of the reply with an upsert. Found while fixing C3. | The metadata update never creates a message (`LumaDao.messageMeta`). | `CharacterStabilizationTest.aReplyDeletedDuringExtractionIsNeverRecreated` |

### Phase 6: token budget
| # | Finding | Root cause | Fix | Test |
| --- | --- | --- | --- | --- |
| C5 | With a summary, turns after it were dropped for memories, file excerpts or open topics, so they were in neither the summary nor the request. | The budget fitted optional parts before the older turns, whatever the strategy. | With a summary, every turn here outranks retrieved parts (memory, knowledge, open topics), which can be retrieved again next turn. Without a summary the documented order stays. | `unsummarizedTurnsOutrankRetrievedMemoriesWhenThereIsASummary` |

### Open, not changed in this audit
- **X4b.** A character's own video, rendering for up to 30 minutes, is cancelled when the user sends the next message.
  - Cause: the video and the chat's turns share one job registry per conversation, so `sendChat` stops it as «the previous request».
  - Fixing it changes what the chat shows as running (Stop button, progress) and how Stop works, so it is a design change rather than a minimal fix.
  - Proposal: register the character's own video under its own key, and keep Stop of the reply separate. **DEVICE-ONLY** check after the change.
- **Concurrency of `afterAnswer` and `saveScene`.** Both read and rewrite `CharacterState` outside the extraction lock. The window is two DAO calls; no reproduction was found.
