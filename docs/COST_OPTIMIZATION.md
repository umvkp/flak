# API cost optimization (FlaK 3.0, rc.11)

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
| 2 | `user` = `CallCost.sessionKey(chat)` beside `session_id` (a raw `user` wins) — expected effect only, unconfirmed; proactive messages run under the chat's `CallCost`. | `Providers.rawChat`, `ProactiveMessenger` |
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

## Helper model (rc.12)
Settings → Моделі → «Допоміжні завдання» (`ModelSlot.HELPER`, `HelperModels`): memory extraction,
summary and simple classifications (action decision, claim check, search decision, voice decision, Web
learning). Unset = the chat's model (no change). A picked model starts in a check: the chat's model
answers; the same request goes to the candidate in the background (`helper_trial` in usage) and the
decision is compared (action / modality / web lookup / empty-or-not lists; summaries are not judged
automatically). No prompt or reply text is stored. The check stops after 30 comparisons. Only the user
switches the candidate on; if it fails, the chat's model answers. Requests with images (reference
analysis, photo scene briefs) never move. `HelperModelsTest`.

## Regression tests
`CostBenchmarkTest` (≥95% reusable prefix, layout, memories still delivered, `user` = `session_id`,
no decision on a short goodnight), `ChatProtocolTest.perTurnContextStaysBeforeTheLatestMessageExceptOnGenericServers`,
`CharacterIntentDecisionPolicyTest.shortConversationWithoutARecentImageBuysNoDecision`,
`ExtractionCursorTest.onlyTheLastProcessedLinesTravelAndARunWithNothingNewIsNotSent`,
`CharacterVoiceRequestTest.theAutonomousVoiceDecisionReturnsOnlyTheChoiceAndSpeaksTheReplyAsWritten`,
updated `ModelSwitchContextTest`, `CharacterWebTest` (both system turns).
