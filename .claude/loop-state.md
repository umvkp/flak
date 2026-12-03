# Loop state — FlaK: Dasha AG / natural chat / Seedream realism / JSON import

Iteration: 2 / 10
Budget: Photo: 7/15 | Text: 18/30

## Environment
- Local Mac: NO ./gradlew, no Android build, no emulator (user rule). Compile + unit tests only via GitHub Actions (`gh workflow run ci.yml --ref <branch>`).
- Live API tests: local Python against OpenRouter (key file ~/.config/flak/openrouter-test.key or openrouter.key; never printed/committed).
- Handoff (/Users/grim/flak-handoff: backups, refs, dasha_ag.json) is read-only and never enters git.
- Baseline main CI (46934059009): 3009 tests, 2 unrelated flaky failures (ResearchAcceptanceTest, SessionConcurrencyTest).
- Backups: one provider OpenRouter; text deepseek/deepseek-v4.1-flash; image bytedance-seed/seedream-5-0-pro (3:4, 2K).

## Root causes (audit iteration 1+2)
- T4: aim/legend read only from profile.hiddenGoal/legend; Dasha keeps them as prose («Прихована мета» paragraph in instructions, canon, profile.goals) → GoalSetup.aim()==null, no CHARACTER_AIM, no goal planner. profile.goals is a background section, sent only on topic match.
- T1/T3: ~2k tokens of English policy prose before the reply; STYLE allowed «longer…»; dialogueExamples far from the reply; aimSection's 600-char influence manual; Reminder «what it means to you… how you feel»; IntimacyClock 45-min norm.
- T2: 250–400-word instruction-sheet prompt, >12 «no/never» phrases, skin tone only from the face crop (body drifts), Seedream 4.x at 4K, freckles in negative_prompt.

## Completed (code; CI pending)
- T4: importer reads keyed aliases (prev. commit) + headed prose paragraphs «Прихована мета»/«Легенда» from instructions (moved out of instructions, keyed fields win). Test in HiddenGoalTest.
- T1/T3: Texting voice part last per turn (prev. commit); aimSection technique list → one line.

## Next
- T2: compact 4-slot Seedream renderer (25–40 words), 2K, no negative_prompt for Seedream.
- Capture test for the exact character request (placeholder character) → local live harness with Dasha.

## Failed Hypotheses
- (none yet)

## Scores (gate: every criterion ≥ 8, no Auto-Fail)
- Dialog: naturalness –, no-AI-clichés –, memory/legend/aim –, emotions/desire –
- Photo: skin/pores –, camera/light –, hair/background –, context –

## Live run 1 (UK, 18 text + 7 photo; run deleted after download)
- Import: aim extracted from prose and in request; legend absent — the secret held the original file (no «Легенда»).
- Dialog: naturalness 8, no clichés 8, memory 8, bot 9, intimacy/emotion 6 (braking, no «!!!»), length 7 (2 paragraphs, up to 50 words).
- Photos (Seedream 5 Pro, old compact caption): skin 8–9, camera/light 8–9 (night-walk arm artifact 7), hair/bg 9, context 8–9.
- Fixes after: texting voice — loud, impatient want in intimacy; play-along with «imagine»/role-play; selfie arm just outside the frame.
