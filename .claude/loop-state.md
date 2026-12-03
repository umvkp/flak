# Loop state — FlaK: Dasha / natural chat / Seedream realism / JSON import

Iteration: 1 / 10
Budget: Photo: 0/15 | Text: 0/30

## Environment
- Pixel backup (`Download`) and reference photos (`проекти/1`): NOT reachable (no computer/phone attached). User chose: work from repo (branch = 9.3.24).
- Network: personal env `flak` (openrouter.ai, dl.google.com). OpenRouter key: NOT available in this session — user must add it in env `flak` → Network secrets (host openrouter.ai, Bearer). Paid tests blocked until then.
- Android SDK installed at /opt/android-sdk (platform 37.0 symlinked as android-37) for unit tests.

## Completed & Verified (unit level, offline)
- T4 import: aliases/top-level/string profile/code fence/sections→advanced; HiddenGoalTest (4 shapes + Dasha file) → aim + cover story reach the request.
- T1/T3: per-turn last "Texting voice" part; STYLE/WILL rewritten (old → past*); Reminder shorter; IntimacyClock = bare fact; FEELING keeps its contract clauses.
- T2: phone-look caption [Shot+Subject][Light+Context][Skin&Hair][Camera look], ~43–46 words, head-noun-preserving slot trimming; face ref = face structure only, one skin tone with body.
- Dasha JSON: docs/characters/dasha.flak-character.json (6 dialogue examples, hiddenGoal, legend, canon).

## Open Issues
- P0 T4: hidden aim / legend not imported from user JSON (root cause audit in progress)
- P0 T1: long "sheet" replies, AI clichés
- P0 T2: artificial-looking Seedream photos
- P1 T3: genuine emotion / desire expression
- P1 T4: Dasha character JSON

## Iteration 1 — AUDIT findings (subagents)
- T4 root cause: Owners.importCharacter read only profile.hiddenGoal/secretGoal/legend; top-level keys, aliases (hidden_goal, coverStory…), profile-as-string, ```json fences, sections without instructionMode were silently dropped.
- T1/T3 root cause: style block not last (2–4k chars EN policy after it); STYLE invites "longer… one flowing message"; Reminder "what it means to you… how you feel" → therapy talk; IntimacyClock "45 min… gently say you need more time" + WILL/FEELING "warming gradually / soft not yet" damp desire; dialogueExamples far from reply.
- T2 root cause: prompt = spec sheet (Subject:/Capture:/Style:/Skin:), no device prior, selfie framing said 3×, nearbyObjects/hair dropped, "skin tone" copied from face crop → face/body mismatch, 4K on Seedream 4.x.

## PLAN (iteration 1)
1. T4: normalize import (aliases, top-level, string profile, code fence, sections→advanced, hand-written w/o format) + tests (import → context contains aim & cover). [code done, tests pending]
2. T1/T3: new last per-turn part "Texting voice" (compact, + character's dialogueExamples as tone/length model); rewrite STYLE/WILL/FEELING (old → past*); shorter Reminder; IntimacyClock → bare fact.
3. T2: render() opens with 4-slot caption [Shot+Subject] [Light+Context/Background] [Skin&Hair] [Camera look], 25–40 words; keep only needed short lines (references, others, continuity, requested change, avoid); add nearbyObjects/hair; face ref = face structure only; Seedream 4.x 2K.
4. Dasha JSON at docs/characters/dasha.flak-character.json.
5. TEST: unit tests; live dialog + Seedream via OpenRouter (BLOCKED: key).

## Failed Hypotheses
- Plain word-cap truncation of caption slots ("standing in front", "in a slightly steamy home", "wrapped around") — loses head nouns → replaced by phrase-cut + modifier drop + room phrase.

## Scores (EVALUATE gate: every criterion ≥ 8, no Auto-Fail)
- Dialog: naturalness –, no-AI-clichés –, context/memory/legend/aim –, emotions/desire –
- Photo: skin/pores –, camera/light –, hair/background –, context –
