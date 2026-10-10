# API cost optimization (FlaK 3.0, rc.11–rc.13)

Continues the rc.8–rc.10 cost audit (accounting fixed there). Rule: the user's instructions, the
character's personality, memory and capabilities are not shortened or rewritten; models are not
replaced; no new limits. Verified without paid API calls (mock server, Robolectric). Real cache
savings stay **unconfirmed** until the provider reports `cached_tokens` on two close turns.

## Facts the work starts from
- Yulia's ordinary message (Pixel 10, 2026-10-09/10): 16,022 input tokens, $0.0556, `cached_tokens` 0
  (cold: 2.5 h since the previous turn). Composition: user's instructions 58%, profile 12%, history
  ~14%, photo tool schemas 7%, FlaK lines/state/language ~9% (`docs/CHAT_UI_STABILIZATION.md` §0).
- Ember-1 = `fireworks/ember-1` on OpenRouter: $3/M input, $0.30/M cache read, $15/M output.
- Fireworks caching (docs.fireworks.ai/guides/prompt-caching): automatic, **exact prefix only**,
  per replica; the same replica is reached by the `user` field / `x-session-affinity`; a timestamp
  in the system prompt invalidates everything after it. OpenRouter (openrouter.ai/docs/features/prompt-caching):
  `session_id` keeps one provider (sticky 10 min); reports `prompt_tokens_details.cached_tokens`.
- Historically 164 of 408 Ember-1 requests had cached tokens (up to 17.4k); a hit could only cover
  the instructions and profile.

## Causes of overspending found in the code
1. **The cacheable prefix ended at the local time.** One system message: instructions → profile →
   *current state with the local time to the minute, mood, gap, positions* → capabilities → memories
   / open topics → then the history. Every turn changed the prompt right after the profile, so the
   whole history (and everything after the state) was billed at the full price even on a cache hit.
2. **No replica affinity key.** `session_id` only pins the provider; Fireworks keeps its cache per
   replica and documents `user` / `x-session-affinity` as the affinity key. Whether OpenRouter forwards
   `user` to Fireworks is **not confirmed**, and affinity alone does not guarantee a hit.
3. **Paid action decision on short chat lines.** `hasActiveImage` is true for the chat's whole life
   once a photo was delivered, so every line of ≤6 words without final punctuation (or ≤3 words)
   bought a `CHARACTER_TURN_DECISION` (~$0.007 on Ember-1): «Добраніч, Юлю», «Сумую», «Цілую».
4. **Memory extraction re-sent processed lines.** A cue phrase («я люблю», «запам'ятай», …) makes
   every turn due; the whole 10-line window went out again, mostly «[already processed]», up to
   1,500 characters each; a run with nothing new was still sent.
5. **Autonomous voice decision echoed the reply.** It asked the model to return the whole reply as
   `"spoken"` (paid again at the output price) and dropped the voice on any whitespace change.
6. Minor: the photo tool description repeated the false-claim rule already in the system prompt;
   proactive messages had no chat session key.

Checked and found fine: one reply request per text turn; truth check only on suspicious prose;
decision not called for questions (router `DIRECT` 0.8 is final); retries only before any byte
(no double charge); no `max_tokens` added; summary once per 20 messages, its history start fixed
between compactions (Yulia's chat uses `SUMMARY_PLUS_RECENT`); multi-step tool turns share the prefix.

## Changes
| # | Change | Where |
|---|---|---|
| 1 | Parts that change every turn (`PER_TURN_KINDS`: state + time, positions, memories, open topics, visual state, pending proposal, retrieved knowledge) are one system turn right before the latest message; fixed parts lead. Content identical. Generic OpenAI-compatible servers get it back at the end of the first system message; Anthropic joins it into `system`. | `ContextPart.perTurn`, `Turn.perTurn`, `cacheLayout`, `ContextAssembler` |
| 2 | (rc.11) `user` beside `session_id`; both removed in rc.13 (see «Cache measurement»). Proactive messages run under the chat's `CallCost`. | `Providers.rawChat`, `ProactiveMessenger` |
| 3 | Short fragments go to the action decision only while an image is in the recent turns (`RouterContext.imageInRecentTurns`); «побачити / подивитися / глянути / виглядаєш / покажись / see / look» always do. | `CharacterIntentDecisionPolicy`, `VisualEngine.routerContext` |
| 4 | Extraction: no request without a new line; processed lines only as the last two before the new ones, cut to 400 chars. | `ContinuityEngine.extractOnce` |
| 5 | Voice decision returns only `{"modality":…}`; the finalized reply is spoken. | `CharacterVoiceTurn` |
| 6 | Shorter duplicate in the photo tool description (the guarded sentence kept). | `ToolRegistry` |

## Measurements (mock server, `CostBenchmarkTest`, Yulia-sized character, 6 turns)
Tokens are FlaK's estimate (chars/3); real Ukrainian is ~1.6× more tokens, the ratios hold.
"Reusable" = longest common prefix with the previous request of the chat (tools first, then messages).

| | Before (`9c0caaa`) | After |
|---|---|---|
| Requests for 6 messages | 9 | 8 (no decision on «Добраніч, Юлю») |
| Main request input | 9,791–10,064 | 9,794–10,067 (same content) |
| Reusable prefix | 85% | 97% |
| Avg ordinary turn, no cache hit | $0.0350 | $0.0336 |
| Avg ordinary turn, with prefix-cache hit | $0.0121 | $0.0075 |
| Extraction input per cue turn | ~1,850–1,920 | ~1,685 |

Scaled to Yulia's real 16,022-token request (Ember-1 prices, ~150 output tokens):
- no cache hit: ≈$0.050 + output — unchanged by design (nothing of the persona was cut);
- with a cache hit: before ≈ 13.6k cached + 2.4k full ≈ **$0.014**, after ≈ 15.5k cached + 0.5k full ≈ **$0.009**;
- helpers: −1 decision (~$0.007) on each short line in a chat with an old photo; extraction
  −12% input on cue turns (more with long replies); voice decision no longer pays the reply twice.

## Needs the real API (not done: paid)
- Cache hits with `session_id` + `user` and the new layout: two Yulia messages < 10 min apart,
  read `cached_tokens` in «Деталі відповіді» (≈$0.10 on Ember-1; ≈$0.01 on DeepSeek V4.1 Flash,
  which also caches automatically).
- Whether OpenRouter forwards `user` to Fireworks (only visible as a higher hit rate).
- Helper output/reasoning tokens per purpose on Ember-1 («Використання» → «За призначенням»).

## Main context: duplication analysis (rc.12, nothing changed)
Yulia's own text: instructions 21,970 chars (≈9,300 tokens; 42 «=====» lines = 2,100 chars), profile
4,307 (≈1,850), canon 527. Analysis given to the user privately (not in the repository: personal
character text). Findings: ≈80% of the profile and ≈90% of the canon restate the instructions; inside
the instructions ≈1,150 tokens repeat the same rule (family/obedience, «no artificial conflict» ×5, the
photo rules in §13 and §18, anti-AI/style/support overlaps, memory discipline). Self-standing parts
(causal model, dreams, intimacy nuances, small human traits, dilemmas, calibration examples, banned
patterns, anti-manipulation rules) stay. Possible saving with the user's consent: 1–2% (headings instead
of «=====»), 8–10% (merge repeats inside the instructions), 17–19% (plus profile and canon reduced to
their own details). The profile fields are also read by memory extraction, Web learning and state
baselines, so the instructions are the safer side to merge.

## Helper model (rc.12) — removed in rc.13
rc.12 added `HelperModels` (Settings → Моделі → «Допоміжні завдання»): a second model for extraction,
summary and classifications, checked by shadow requests to the candidate (`helper_trial`). Removed in
rc.13 at the user's request: it paid twice during the check, moved work away from the model the user
chose, and the saving depended on one provider's prices. Every helper request again runs once on the
chat's own model; savings come from not sending a request (rule in AGENTS.md).

## Universal request savings (rc.13, every provider)
Each cause was read in the code, fixed at the source and measured on the mock server
(`ApiCostGatesTest` prints `COST_GATES …`; Ember-1-sized numbers are estimates).

| Cause | Before | After | Where |
|---|---|---|---|
| Continuation words («ще, давай, тепер, інший, try») and place cues («я в…», «ти в…») bought a `CHARACTER_TURN_DECISION` (~2–2.5k input) with no photo anywhere | 6/6 ordinary lines | 0/6; «Я біля дверей», «Покажись», «Хочу тебе побачити» still decided | `CharacterIntentDecisionPolicy` |
| `WEB_LOOKUP` classification on every turn of a character chat whose model cannot call tools | every turn | only a lookup word, a question, «розкажи / хто такий / tell me», or > 6 words | `WebAccess.mayAskForWeb` |
| Project knowledge FTS matched one-letter words: up to 8 chunks (≤ 6,000 chars) on «Ок, дякую» | 8 chunks | 0; a real question still gets its file | `KnowledgeTerms` |
| «я люблю тебе / I love you» made memory extraction due every turn | every such turn | regular cadence (1 of 5 in the test) | `extractionDue` |
| A memory whose source message is in the same request said it twice | repeated | left out after the budget; pinned / user-defined stay | `withoutEchoedMemories` |
| The last 3 earlier user photos were re-sent as base64 on every later turn | every turn | within 6 messages or when the turn refers to an image | `ContextAssembler` |
| The same attached reference photo was described again on a retry / «ще таке» | each request | once per app run per model | `VisualEngine.describeReference` |
| Bare «скинь фото» paid a scene brief because any character reply existed | 1 | 0 (described scenes keep it) | `VisualEngine` |
| Truth check on any «я створила / I saved…» sentence | checked | only when the reply or the user's turn names a photo/video | `RuntimeClaimGuard` |
| Self-contained image request in a chat with uploads paid an upload-reference decision | 1 | 0 (first person, pointer or shared caption word keep it) | `UploadCue` |

Not changed (checked fine): summary cadence, extraction cursor, Web learning (only with web evidence,
≤10/day), one decision per turn reused for web lookup, image retry replays the frozen prompt,
«Альтернатива» only on tap, mentions bounded, scheduled tasks idempotent.
Open (not fixed, would change behaviour): the autonomous voice decision is one call per reply while
autonomous voice is on; proactive looks that end in [SKIP] are not capped; Retry repeats the routing
decision; agent tool results stay full-size across steps (cached prefix on caching providers).

## Cache measurement on Pixel 10 (rc.13)
Data: the device's own Usage rows (backups of 2026-10-10 00:28 and 10:05, numbers only).
- 2026-10-08/09 (rc.≤7, no `session_id`): Ember-1 chat requests with cache reads on 79 of 152 and 85 of
  255 rows; hits were sporadic (consecutive turns 0.4 min apart often 0) but often almost the whole
  prompt (17,459 of 19,732) — consistent with Fireworks caching per replica.
- From 2026-10-10 00:00 (rc.8–rc.13, `session_id` sent from `d3fb7b2`; rc.11–12 also `user`): about 50
  Ember-1 requests, many 6–20 s apart, **0 cached tokens**; the two rc.13 turns 4 min apart were billed
  exactly at the full price ($0.05358, $0.050019). DeepSeek kept caching (120,960 cached in one 6-step
  agent turn), and the rc.11 layout change made no difference before/after.
- OpenRouter documents `session_id` only as its sticky-provider key (a session affinity key is passed
  to Z.AI only); Ember-1 has one endpoint (Fireworks), so provider choice is not the cause. Fireworks
  documents per-replica caching steered by `user` / `x-session-affinity` and cache isolation keys; what
  OpenRouter forwards is not documented.
- Decision (rc.13): FlaK sends no routing key of its own. OpenRouter's default key (first system
  message + first other message) is stable since rc.11, and without `session_id` OpenRouter makes a
  conversation sticky after a cache hit. Whether the hits come back is **not measured yet**: needs two
  approved Ember-1 turns a few minutes apart.

## Usage accounting (rc.13)
`UsageReport` aggregates the `Usage` rows for the Usage screen and for agents (`flak_usage`):
provider, model, purpose, chat, character. `reported_cost_usd` is what the provider billed;
`estimated_cost_usd` is FlaK's catalog-price estimate (uncached input, cached input at
`input_cache_read`, output) for requests with no reported cost. They are never one number.

## Cost of one message (Character System brief, section 6)
What a request records (`Usage` row, raw JSON): provider `prompt_tokens`/`completion_tokens`, cached
and reasoning tokens, provider `cost`, purpose (`kind`), latency/TTFT, `flak_requests` (a reply's
steps are summed into one row) and `flak_turn` (the reply). The reply's `meta.context.input` holds
FlaK's estimate of its input per context category (`InputBreakdown`, the budget's own chars/3
estimator; categories add up to what `TokenBudget` fitted, plus turn notes and tool definitions).

Gaps closed: an image Retry ran without a `CallCost` (picture row filed under the image id, no
chat, helper requests unrecorded); a proactive message's request was a `chat` row without a reply
(now `proactive`, stamped with the message it became); an agent run started by `delegate_to_agent`
was counted only in the agent's own chat (now also `flak_root_turn` = the outermost reply, any
depth); a turn's knowledge query embedding was not recorded (`embedding`). Shown in «Деталі
відповіді» («Вартість ходу» incl. «Делеговані агенти», «Куди пішли вхідні токени» with shares) and
on «Використання» (average per message); `flak_usage` returns `per_message`.

Still unrecorded (no tokens/cost in the response or no chat): speech (TTS) and video jobs, research
runs (own rows, kind `research`, not tied to a message), file-indexing embeddings.

Typical split, mock Yulia-sized character, first turn (`TurnCostAttributionTest`, estimate):

| Part | ≈ tokens | Share |
|---|---|---|
| Instructions (user's custom instructions + language rule) | 3,519 | 53% |
| Tool definitions (`generate_character_image` + `generate_image`) | 1,165 | 18% |
| History (earlier turns in the window) | 1,200 | 18% |
| Profile | 495 | 8% |
| State and positions | 161 | 2% |
| Canon | 23 | <1% |
| This message | 16 | <1% |

Rule: work done for a reply in another chat carries that reply as `CallCost.rootTurnId`
(`ChatSettings.delegatedFor`); every usage row is stamped through `UsageMath.attribute`.

## Regression tests
`CostBenchmarkTest` (≥95% reusable prefix, layout, memories still delivered, `user` = `session_id`,
no decision on a short goodnight), `ChatProtocolTest.perTurnContextStaysBeforeTheLatestMessageExceptOnGenericServers`,
`CharacterIntentDecisionPolicyTest.shortConversationWithoutARecentImageBuysNoDecision`,
`ExtractionCursorTest.onlyTheLastProcessedLinesTravelAndARunWithNothingNewIsNotSent`,
`CharacterVoiceRequestTest.theAutonomousVoiceDecisionReturnsOnlyTheChoiceAndSpeaksTheReplyAsWritten`,
updated `ModelSwitchContextTest`, `CharacterWebTest` (both system turns). rc.13: `ApiCostGatesTest`, `AgentUsageToolTest`, `UsageBreakdownUiTest`, `AgentCostLayoutTest`, `ChatProtocolTest.shortStatementsNeverBuyALookupClassification`, `CostBenchmarkTest.aMemoryWhoseSourceTravelsVerbatimIsNotRepeated`, `ReferenceFidelityTest.theSameAttachedPhotoIsDescribedOnce`. Section 6: `TurnCostAttributionTest`, `TurnCostSheetUiTest`, `ImageRoutingTest.aRetriedPictureIsCountedForTheReplyItRepairs`, `ProactiveMessagingTest.theRequestBehindAProactiveMessageIsCountedForThatMessage`, `UsageBreakdownUiTest` (per message).
