# Changelog

## [10.1.0] - 2026-12-31

- Upgrade `PoseEngine` with 30+ anatomically grounded, context-aware candid pose variants (`PoseMood`, `PoseOption`, `inferMood`, `varyPhrase`) using gravity-led posture and functional hand anchors, wired into `Visual.kt`.
- Refine `PhotoPromptAssembler` and `PhotoRealismProfile`: replace glossy skin wording with organic unretouched tone variation (keeping `ORIGINAL_SKIN` pinned to the Dec 12 baseline), add slightly off-center handheld framing to `SEEDREAM_CAMERA`, inject live positive expression into Seedream's subject clause, add lived-in fabric creases/folds for clothed shots, and raise the posture cap from 24 to 30 words.
- Tighten `CHARACTER_SCENE_BRIEF` (`Visual.kt`) with candid lifestyle naturalness guidance (weight shift, hand anchors, connected visible arms, lived-in matte fabrics, whole-face micro-expressions).
- Extend `PhotoCheck` to detect concrete missing/amputated/vanishing limbs (preserving occluded/cropped exceptions) and trigger at most one auto-retry in `Photos.kt` for `plastic` skin, `soft` detail, or `scene <= 4`.
- Fix backup-reported behavior & photo issues: add anti-lecture rule and slightly livelier playful spark in `CharacterModel.textingVoice` and `StateTurn.voice`, mark established couples as familiar in `Relationship.describe()`, clarify in `StateTurn.PROMPT` and `Runtime` that playful partner teasing or photo critique is not conflict/`RUPTURE`, catch hobby/activity loops repeating 4+ times after stale user mentions in `RepeatedWords`, route pure photo criticism to `TEXT_RESPONSE` in `Visual.kt`, anchor the second arm even when the first is in `heldObjects` (`AnatomyConsistency`), strip unrequested phones from `PORTRAIT` `heldObjects` and deduplicate pose filler (`PhotoPromptAssembler`, `Photos.kt`), align head naturally on bent-forward rear shots (`NeckReach`), and prefer `Saved visual background` home outfits indoors (`Visual.kt`).

## [10.0.0] - 2026-12-30

- Improve character naturalness: catch 3-letter drink words (`чай`, `tea`, `mug`, `cup`) and rotating domestic filler props (drinks/mugs/cozy clichés) in `RepeatedWords` without pink-elephant echoes, add associative topic clusters in `MemoryRanker`, detect sycophantic openers in `ConversationRhythm`, preserve first-person emotional parentheticals in `StageDirections`, strengthen anti-AI-reveal wording in `Context`, remove HR/boilerplate tail from `CharacterModel.textingVoice`, and apply gentle `0.15` frequency/presence penalty defaults on character chats.
- Remove visual AI giveaways in Character chat UI: show the character name above bubbles via `LocalCharacterBubbleName`, use a natural `Message…` composer placeholder, and soften `fail_empty_body`.
- Redesign `WhatsNewDialog` and `ReleaseNoteBody` with app icon, section labels, structured item cards, and collapsible cards for previous releases.
- Promote `version.properties` to `10.0.0` (`STABLE`, `VERSION_CODE=399`) to disable release diagnostics/logcat, exclude `DebugProbesKt.bin` and `kotlin-tooling-metadata.json` from packaging, and sanitize `RELEASE_NOTES*.md` for colleague distribution.

## [10.0.0-beta.10]

- Strip standalone parenthetical stage-direction lines `(...)` and orphaned play-script `—`/`–` dialogue dashes in `StageDirections`, and expand Ukrainian/Russian/English physical-action detection while preserving inline spoken asides.
- Update `CharacterModel.textingVoice` (and `Context.kt`) to forbid parenthetical stage directions and play-script dashes unless `story` mode or the saved style explicitly asks for actions.
- Retry once with thinking disabled (`reasoningEffort = "none"` / Venice `disable_thinking = true`) when a turn finishes with `reasoning=true` and zero visible output (`Empty response`).

## [10.0.0-beta.9]

- Restore the exact 9-to-4 blind-test winning `SEEDREAM_SKIN` (`83df79de`, without synthetic sheen/under-eye creases) paired with `SEEDREAM_CAMERA` (`phone sensor noise, subtle iPhone JPEG grain`).
- Bind `IDENTITY_PRIMARY_FACE` / `IDENTITY_FACE` with `REFERENCE_BINDING_BODY_ONLY` (hair colour, skin tone, build) when `faceInFrame == false` so Image 1 is never orphaned on rear-view shots.
- Strip raw calendar dates (e.g. `Wednesday, 23 December 2026`) from `scene.time` in Seedream captions while keeping time-of-day phrases.
- Pass `scene.physical` into `PoseEngine.vary(...)` and skip overrides when physical seat/contact cues are present (fixes standing + chair contradictions).
- Require non-empty `location`, time-of-day `time`, readable ambient light for dim indoor scenes, and natural relaxed eyes in `CHARACTER_SCENE_BRIEF`.

## [10.0.0-beta.8]

- Restore authentic unretouched skin (`CORE_SKIN`) and real phone sensor/JPEG grain as the default Seedream profile; move legacy smooth skin to `PhotoExperiment.Variant.ORIGINAL`.
- Remove contradictory smoothing, undertone and duplicate hair cues from `PhotoPromptAssembler` and restore `PhotoRealismProfile.NATURAL_STYLE` for labelled layouts.
- Replace hardcoded mannequin `SELFIE_POSE` with natural close-up front-camera perspective cues keeping the phone completely outside the frame.
- Fix first-try rear-view/buttocks framing in `NeckReach`, `PhotoPromptAssembler`, `BodyFrame` and `Visual` while preserving private bedroom/bathroom outfits.
- Expand `PoseEngine` everyday-action and medium-frame protection and warm up `CharacterMoment.photoDirection()` for affectionate/playful moods.
- Keep casual chat replies concise via `CharacterModel.textingVoice` reminders and a two-reply wall-of-text brake in `ConversationRhythm`.

## [10.0.0-beta.7]

- Preserve supported 2K references up to 12 MiB without unnecessary transcoding. Keep opaque PNG references lossless after resizing.
- Verify reference pixels in the outgoing request and generated pixels on disk and in the gallery with a local mock provider.

## [10.0.0-beta.6]

- Recover native face pixels from large references when the crop fits 2048 px. Isolate crops by source path and file version.
- Respect the primary face regardless of attachment order. Preserve portrait framing, expression and identity together under prompt limits.

## [10.0.0-beta.5]

- Preserve requested front-camera selfie angles and keep the gripping hand outside the frame.
- Prioritise eyes and fine hair over background sharpness in close face portraits.

## [10.0.0-beta.4]

- Render a character reply as a single message, including older replies saved in short-message mode.

- Use the source dimensions for double-tap zoom and avoid upscaling the decoded bitmap.
- Reduce conflicting skin colour and smoothing cues when a face reference is present. Keep fine hair detail and the reference undertone.

## [10.0.0-beta.3]

- Restore the winning Seedream skin description. Keep the original optics as a blind evaluation variant.
- Rank eligible faces by native resolution and local detail. Separate style from face references.
- Record local colour and detail metrics and check for unwanted colour casts and soft focus when review is enabled.

## [10.0.0-beta.2]

### Characters and photos
- Detect repeated question endings and sustained mismatches in reply length within a recent conversation.
- Preserve the previous scene on camera-only requests and skip automatic pose variation for angle changes.
- Recognise Ukrainian inflections such as «у футболці» and discard duplicate T-shirts in a scene brief for a single requested shirt.
- Ground domestic scenes in the current activity, available light and physical contact with furniture.
- Let rear views hide the face and share an explicit turn with the shoulders.
- Keep unknown framing unverified, ignore invalid quality scores and protect face identity when comparing retries.

## [10.0.0-beta.1]

### Characters
- Prioritize relevant older facts when processing corrections and retain the original language match in retrieval. Recall at most one older shared moment in its own conversation.
- Pace familiarity and relationship growth separately. Preserve outstanding trust loss across multiple updates and resolve conflicts within their original conversation.
- Use dated appointments and recurring hours when considering automatic messages. Anchor saved intentions to their recording date.
- Account for elapsed time, overnight shifts, withdrawal of consent and gradual reconciliation. Share the current state across chat, proactive messages and photo direction.
- Add optional routines, contacts, dated plans, familiar places, clothing, short reply bubbles and state analysis settings.
- Use recent open plans for occasional follow-ups within the same chat when automatic memory is enabled.

### Photos
- Use transient expression cues for natural photos and preserve explicit scene choices. Remove gender and attraction assumptions from photo direction.
- Check a retry against its own prompt, compare identity and scene quality, and surface incomplete assessments in the inspector.
- Add a four-frame continuity scenario and separate the two skin prompt variants for evaluation.

## [9.6.2]

### Fixed & Changed
- Photo realism (skin & quality): promoted the A/B-proven unretouched `CORE_SKIN` wording (real fine pores, faint tonal variation, slight natural sheen on nose and cheeks, subtle under-eye creases) to `SEEDREAM_SKIN` / `SEEDREAM_SKIN_FRECKLED`; kept Venice `NEW_PHOTO_CANVAS` requests inside Seedream's compact phone-photo mode with the correct face reference index; capped Seedream `HIGH` quality mode at `2K` to avoid 4K oversmoothing.
- Photo poses: replaced twisted/awkward `PoseEngine` defaults (`LYING`, `CURLED_UP`, `PERCHED`), removed `bathroom` from `PERCHED`, skipped varying when `composition` already names a pose, excluded wide/floor/kneeling poses on tight upper-body crops, extended `NeckReach` to `bent over / arched back` rear poses, and removed hardcoded over-shoulder/twisted pose hints from `buildPhotoIntentContext`.
- Intimacy pace: wired `StateEngine.phase` into `IntimacyClock.line`, explicitly stated in early phases (`FLIRT`/`WARMUP`/`INTIMATE`/`PLATEAU`) and `AFTERGLOW`/`REFRACTORY` that premature or immediate repeat orgasm is not physically possible, updated `StateEngine.facts` (and `StateEngineSpec` to match) and `CharacterTemplateText.FEELING` to keep attraction building over real minutes instead of seconds.
- Tests: updated `CharacterAudit950Test`, `PhotoExperimentTest`, `PhonePhotoCaptionTest`, and `AliveCharacterBehaviorTest`; added guards for Venice canvas compact mode, Seedream `HIGH` → `2K`, pose/crop compatibility, bent-over `NeckReach`, and early-intimacy/afterglow pace facts.

## [9.6.1]

### Fixed & Changed
- Stage 4 (a new user's path): a failure card for a refused key, an empty balance or a denied model (401/402/403) has «Перевірити ключ», opening Settings → Providers (PhotoActions.openKeys, failureNeedsKey); a provider's refusal of a reply ends with «Перефразуйте повідомлення або оберіть іншу модель», a provider's own timeout suggests another model; the explanation shows up to three lines.
- Chat: «Промпт ⌄» (the prompt inspector) under photos and videos is off by default — ExperimentalFeature.PHOTO_PROMPT («Промпт під фото» in Settings → «Розробник», every build, kept in a backup).
- Tests: NewUserFailureCardUiTest; TimeoutSourceTest and AppUiTest follow the new text and the switch; ContextIsolationTest reads its own turn's request by a mark (a late request of an earlier test made it flaky).

## [9.6.0]

### Fixed & Changed
- Photo: SceneCarry — the previous photo goes beside her clean face references only for an edit, a pick, the same shot or another angle, and never a photo itself made from an earlier one (RR-18, no copy of a copy). QualityCore (RFC 5.3.1) — Seedream's approved skin/camera text is lifted out before a length budget and goes back word for word; the labelled layout keeps its approved short skin form for 1 500-character editors (IMG-133). An explicit «так само / повтори позу / інший ракурс» still carries the shot. SCR-13: Settings image defaults apply to plain chat images (ImageParams.withUserDefaults); a shape the request names stays.
- Character: PC-01 «match the heat» removed from the texting voice; PC-02 the AROUSED line claims «збуджена» only when the State Engine's phase is intimate, otherwise it keeps the register; State Engine facts in Russian, gendered.
- Regression registry: RR-01 and RR-05 guarded by QualityCore/Pose Engine tests, RR-07/08 by the State Engine invariants and PromptConflictsTest, RR-16 by a per-model time slice in the image eval (EvalTimeGuard); RR-18 added. No OPEN rows.
- Names of several words or with digits: RoomTurns, Mentions, Intent, VisualReferents, MediaAuthorization, QualityChecker, AdultWordsSection.
- Tests: AlternativeFlowTest and ResearchAcceptanceTest no longer race; KON-12 has its own guard.

## [9.5.6]

### Fixed & Changed
- Photo: NeckReach — a face-down pose seen from behind loses «over her shoulder / eyes at the lens» in framing, posture and expression; her face rests sideways on her arms (the owner's 2026-12-17 bath photo). Pose Engine never gives TURNED, never LYING_FRONT to a selfie, keeps the pose when the composition is a rear/mirror/phone view; SITTING and STANDING words lose «sideways, leg crossed» and «hips angled».
- State Engine: `letdown` signal — a cancelled visit or a promise broken hurts her (0.4; 0.2 with an apology), facts say the arrangement fell through; the first line after a pause gets the user's pre-pause promise lines with their times; cancellation words gate the state read.
- Repeated words: a dangling «ти мій» / «я твоя» is flagged on its first appearance.
- Prompt inspector: the copy button sits under the final prompt's text.

## [9.5.5]

### Fixed & Changed
- State Engine (review of behaviour evals 49854766706, 49973655397, 50017153515): left alone in the night window she falls asleep 60 min after the last message and wakes after ≥ 5 h once the night is over (INV-S13); with no stored state she starts at the chat's previous message; an unread message still wakes her; tenderness raises arousal only in a flirt going on (INV-S14); the state read also fires on nakedness/undressing/sex cues and 😏😘😈🔥💋🥵.
- Behaviour eval judge reads the whole chat, this run's earlier turns and the whole reply; E04 rubric and E02 text reworded. Eval 50057185064: E11 woken at 03:05 asleep → sleepy, E12 rested (sleep pressure 0.18), no stray arousal; judge off 4.48 vs on 4.46.

## [9.5.4]

### Fixed & Changed
- Refactor stage 3.3–3.4: the State Engine (domain/character/state) is on in the app (owner's choice of 2026-12-17; behaviour evals 49973655397 and 50017153515: judge 4.29 → 4.36, an unrepaired quarrel next morning 3.3 → 4.3, no added latency): her state is computed by code from real time — sleep, a hurt up to 4 days or closed by a repair, intimacy pace, tiredness by time of day — and the prompt gets its facts. Signals come from the existing AdultMoment service call, asked only when a turn may move her state (StateTurn.worthAsking), so an ordinary turn stays one paid request.
- The engine reads the phone's time zone on every use; facts in the masculine for a male character.
- Behaviour eval scenarios E12–E14 span hours (an unrepaired quarrel, woken at night, tired late in the evening).

## [9.5.3]

### Fixed & Changed
- Refactor stage 3.0: each timeout card names the wait that ran out (TimeoutSource STREAM_SILENT / PREPARATION / SCENE_BRIEF), uk/en/ru texts.
- Refactor stage 3.1: the late answer check gives up after 8 s instead of holding the reply up to 45 s; an answer that stops midway keeps its text with a STREAM_STOPPED card.
- Refactor stage 3.2: Pose Engine (domain/photo/PoseEngine.kt) varies a posture whose family repeats one of the chat's last three photos; mirror/phone/back-view shots, others in frame and pose-naming actions keep their pose. The current Seedream caption and skin text won the owner's blind A/B and stay unchanged.
- Refactor stage 2: regression registry, executable specifications, behaviour and photo evals (test-only).

## [9.5.2]

### Fixed & Changed
- After a pause of hours the first reply may touch her own hours in passing, never a report (CHR-42, TIME-U2, the owner's choice of 2026-12-10); no extra model call.
- The first reply of a new chat gets the same line (no stock opener such as «just woke up, was thinking about you» at 16:20); a scene stored without a time (updated 0, older versions) counts as older than any pause or clear, so existing chats drop last night's «asleep».
- IMG-175: at night and before dawn the photo brief is told a window in frame shows the real view outside, never a black pane (owner's request; frozen daytime fingerprint unchanged).
- A stopped research run requeues every source still marked as being read (ResearchAcceptanceTest flake).
- Image eval: the slow qwen model is dropped and a failed run prints a safe failure summary (PR #26).

## [9.5.1]

### Fixed & Changed
- Fixed the findings of the 9.5.0 audit (phases 0-4): backup/restore and data safety (DAT, Z1), chat input, voice, engine, network and protocol (CVM, ENG, NET, Z2), character continuity, time and psychology (KON, PSY, RTE-03..05), background agents, research and device actions (BGA, Z5), settings and screens (SCR, UIR), context assembly (Z4), routing (RTE-06/07/12).
- Photo pipeline fixes under the owner's photo-freeze permission of 2026-12-08, one commit each: RTE-09, RTE-10, Z3-07, PHO-01..16; video references chosen by the photo rules (Z3-04, the owner's decision of 2026-12-10).
- «Що нового» in the app's language (RELEASE_NOTES.en.md, RELEASE_NOTES.ru.md) with every skipped version (ARC-01..03); docs/BEHAVIOR_CONTRACTS.md generated from tests and main code by scripts/behavior_contracts.py (ARC-07).

## [9.5.0]

### Fixed & Changed
- Fixed media routing, world sync, and transition tracking: bare `«ще»` / `«а ще)»` after a delivered photo and `«ок»` after first-person photo promises route to image generation (`Visual.kt`, `CharacterIntentDecisionPolicy.kt`); evasive deferral excuses (`CharacterWorld.isEvasivePhotoExcuse`) no longer mutate `CharacterWorld` in `Runtime.recordTurnTransitions`; reverse home arrivals (`«додому повернулась»`) are recognized; `VisualScene.movedFrom` filters generic scene adjectives/furniture and normalizes `couch`↔`sofa` / `café`↔`cafe`; added deterministic `reconcilePrivateClothingAndPublicPlace` guard preventing inherited underwear/lingerie in public places (`Photos.kt`); and skipped `reconcileCorrection` on image turns before delivery (`ChatEngine.kt`).
- Hardened «Альтернатива» and generator-switch continuity: `INTIMATE_TRIGGER`/`LINGERIE_OR_INTIMATE_GARMENT` now cover `lingerie`/`briefs`/`bralette`/`bra`/`underwear` across every prompt line, removed conflicting «never tamer» phrasing while preserving `AlternativeFlowTest` contracts, treated body/angle asks after refusal (`«попу покажи»`) as new frames rather than `bareRepeatAttempt`, and preserved `AFTER_REFUSAL` softened scenes when switching generators (`Visual.kt`, `ChatEngine.kt`).
- Added relational warmth & «перчинка», rear-view fitted styling, 30-minute wardrobe window, and quality-preserving `PhotoPromptAssembler` tuning: preserved all `PhonePhotoCaptionTest` skin/lighting/lens realism anchors while trimming filler in `SEEDREAM_SKIN`/`SEEDREAM_CAMERA`, widened caps (`place` 14, `around` 10, `posture` 24, `expression` 20) and `HANGING_WORD` phrase-boundary cuts, passed positive relational/mood intent into `compileScene` without leaking conflict states (`MediaRecoveryTest`), selected fitted everyday clothing for rear-view asks without undress/lingerie words, exempted `emotional` from `"for him"` stripping, and narrowed automatic `FLEXIBLE -> KEEP` wardrobe lock to a 30-minute continuous moment (`OutfitContinuity.MOMENT_WINDOW_MS`).
- Refactored character context & grounding (`Context.kt`, `CharacterModel.kt`, `RepeatedWords.kt`): extracted `resolveRecentPhotoScene`, `buildCharacterWorldPart`, and `resolveDeliveredOutfit` (eliminating false `outfit: none / undressed` on clothed photos and duplicate outfit nagging in `SHARED_WORLD`), added a non-stalling escape clause to `CharacterTemplateText.CONTINUITY`, and added stalling wardrobe-change motif detection in `RepeatedWords`.

## [9.4.0]

### Fixed
- Synchronized character reply reality with delivered photos and time of day: `ContextAssembler` syncs fresh photo location and clothing into `SHARED_WORLD`, clears stale activity on place changes, respects newer `reconcileCorrection` scene overrides, and grounds `imageEventNote` and `CharacterTemplateText.CONTINUITY` against photo denial, false photo claims («Ось, дивись»), post-photo scolding, and daytime goodnight greetings; added a hard execution-boundary gate blocking unrequested `create_file` calls in `CharacterChat` (`FileTools.explicitlyRequested`) and suppressed casual/emotional `web_search` invocations on tool-capable character models.
- Prevented character scene briefs (`Visual.compileScene`) from escalating partial/clothed requests into unrequested nudity (`"without sweater"` keeps an inner layer, `"in underwear/lingerie"` requests a full bra + panties set, lower-body asks frame at least three-quarter/full-body), scoped the winter sweater rule strictly to outdoors/commute, and kept unlocated lingerie/underwear scenes in private home rooms.
- Hardened «Альтернатива» and `IMG-05` enforcement: updated `SceneShown` to parse Seedream compact captions and `Framing:`, added `INTIMATE_TRIGGER`/`STILL_TRIGGERING` + translated-prompt English checks and automatic single corrective retries in `suggestAlternative`, and blocked un-reworked bare retries (`"Повтори"`) on the same refusing generator even across minor brief wording jitter.
- Fixed wardrobe fidelity and try-on references (`ExplicitAttributes` post-noun colors with `"біля"` negative lookahead, preserved `mesh`/`lace`/`silk` modifiers, added `panties`/`bra` terms, prevented `SameThing.covers` from stripping bare-arms boilerplate to wipe richer brief clothing, dropped prior delivered shots on `OUTFIT`/`POSE` try-on attachments, and isolated studio/store reference backgrounds), fixed `CharacterWorld` `"стоїш"` stop-word and tightened past-location reminder anchors, fixed `Intent` negation on past-photo verbs, pre-dawn morning lighting in `dayPartLightGuidance`, 3+ hour gap truncation in `exchangeSinceLastPhoto` & `SAME_SHOT`, and favorite-outfit `PREFERENCE` memory extraction.
- Preserved non-`VisualScene` snapshot metadata (`subject`, `photoType`, `style`, `aspect_ratio`) in `VisualEngine.selectReferent` while refreshing `updated`, and refined `AlternativeText.looksTranslatedPrompt` multiline Cyrillic prompt-header detection (`суб'єкт:`, `кадрування:`, `одяг:`, etc.) with a 140-character headerless prose threshold.

## [9.3.30]

### Fixed
- Prevented character scene briefs (`Visual.compileScene`) from inventing unrequested undress or lowered clothing on rear-view / body asks (`"покажи попу"`, `"ззаду"`) when no undress was requested; updated `VisualEngine.suggestAlternative` in-place undress rewrites to replace explicit undress/lowered-garment phrasing across every prompt line in English; added a 30-minute TTL (`MediaLedger.REFUSED_TTL_MS`) on `CONTENT_POLICY` refusals so later fresh requests do not replay stale blocked prompts as `RETRY_FAILED`.
- Fixed character location and past-photo continuity across chat turns (`CharacterWorld.extractUserLocationCorrection` with Cyrillic boundaries and anchored `"була"`/`"была"` reminders, `ContextAssembler` overriding stale `characterLocation` cleanly with `recentPhotoLocation` even after user-location updates, and `Intent`/`Visual`/`ChatEngine` guards keeping past-tense photo reminders in text mode), and strengthened post-reconciliation `REPAIR` / `stress` / `irritation` / `resolved_loops` handling in `ContinuityEngine`.
- Added real time-of-day cues (`dayPartForChat`) to character chat context and `ProactiveMessenger`, and added inline history timestamp/day-part markers (`historyTimeNote`) for 45+ minute pauses and day-part transitions in both main history and `tail` while keeping `HISTORY_GAP_MS` contracts intact.

## [9.3.29]

### Fixed
- Forced `VisualEngine.suggestAlternative` in-place refusal rewrites to stay strictly in English so retry prompts are never translated into Ukrainian or Russian before being sent to image providers.
- Added active partner care in deeds to `Relationship.roleGuidance` for couples, and added compact grammatical gender (`female`/`male`) and speaker-tracking (`you vs user`) grounding to `CharacterTemplateText.textingVoice` while keeping prefix cache share above `CostBenchmarkTest` thresholds.

## [9.3.28]

### Fixed
- Seasonal sunrise/sunset lighting guidance in `Visual.dayPartLightGuidance` with inline user time-of-day override, preservation of explicit shot continuations (`keepsTheShot`) across 3+ hour gaps (clearing stale clothing only), and time-bounded `LumaDao.turnsBetween` replacing the 200-row cap.
- Reference role classification (`Fidelity.ReferenceModes`): tightened outfit demonstrative matching so pose/hair/room references are not misclassified as outfit-only, supported `"поза була така як..."`, and restored `ReferenceRole.FULL` for non-character chats.
- Character runtime & UI polish: removed false-positive `agreementCue` roots and split user vs reply agreement triggers (`Runtime.extractionDue`), narrowed parenthetical stage-direction stripping and preserved code/list indentation when unchanged (`StageDirections`), parsed `"unchanged"` mood to empty string instead of `"calm"` (`StateSnapshot.parse`), and added snackbar notices in `ImagesViewModel.sendToChat` for duplicate/max draft attachments.

## [9.3.27]

### Fixed
- Time-of-day lighting alignment in character photos: added explicit `dayPartLightGuidance` in `Visual.compileScene`, forwarded `scene.time` in Seedream compact captions (`PhotoPromptAssembler`), and prevented attached try-on outfit (`"Вдягни цю"`, `"Оця ... цю хочу"`, `"Отака як на фото"`) and pose-copy references from inheriting white studio backgrounds, daytime/morning lighting, or `[evening, night]` avoid tokens into evening/night photos.
- Selfie physical framing & anatomy: bounded front-camera selfies to realistic arm's-length framing (shoulders/chest down to at most stomach/waist, routing full-body/reclining/rear asks to `MIRROR`/`FULL_BODY`/`PORTRAIT`), restored observational photographer wording and `PoseWords.inCameraWords` (avoiding shower trigger refusals), added full-body/3-4/unposed-tousled variety and `recentPhotoShots`, enforced two-arm placement, and reset downstream `continueScene` flags on 3+ hour gaps (`OutfitContinuity.gapEnded`).
- Memory & character chat: shortened `ContinuityEngine.extractionDue` lag on promises/agreements (`agreementCue` at 1 turn) and strengthened `open_loops` agreement/plan capture; removed intrusive "boundary" framing and `"unchanged"` mood noise while preserving model-independence contracts; gated proactive `create_file`.
- Stability & Seedream 5 Pro / 5.5 improvements: added `ParamSpec.Toggle` `seed` support on repeated shots, `seedream-5` explicit negative support on generic and character paths, fixed `Owners.deleteCharacter`/`deleteAgent` race/path traversal (`Z2-01`), `ChatViewModel` retry/continue cleanup, `ProactiveMessenger` detached chat guard, Mermaid empty-node crash (`Z6-01`), Composer duplicate attachment crash (`Z6-02`), `IdentitySet` ref priority (`Z3-03`), and Unicode stage-direction stripping (`Z3-06`).

## [9.3.26]

### Fixed
- Seedream photos with a face reference open with «Exact same person from the reference photo, preserving identical facial features, proportions, hair, and skin tone»; the saved look's face, eye and hair-colour words no longer compete with it, and the reference goes as her head with its hair (no longer a forehead-to-chin crop).
- Seedream skin: clean healthy freckle-free skin with fine natural pores, subtle peach fuzz, soft natural sheen on cheekbones, crisp individual eyebrow and hair strands, one skin tone across face, neck and body, sharp high-resolution photography (freckles only when her saved look has them).
- Seedream mirror selfies say she is alone with only her own reflection (a reference-bound mirror shot came as two of her).
- Seedream camera: ambient indoor or natural daylight over face, body and background, slightly imperfect casual framing, 26mm smartphone wide lens, deep depth of field, a clear sharp everyday background, slight JPEG grain.
- Character replies are only first-person spoken words: no *actions* in asterisks, italics or brackets and no third-person narration; the finished reply drops actions in asterisks.

## [9.3.25]

### Fixed
- Character import reads the hidden aim and cover story from top-level keys, aliases (`hidden_goal`, `secretAim`, `coverStory`, `backstory`…), a string profile, a ```json fence, and from headed «Прихована мета» / «Легенда» paragraphs of the instructions; sections without a mode import as advanced.
- Character replies read like real messenger texts: a compact per-turn texting voice is the last text before the reply, the aim section is one line shorter, intimacy is no longer damped by a 45-minute norm, desire shows live, and «imagine…», role-play and sexting are played along with instead of answered with distance talk.
- Seedream photos get a compact 4-slot caption (shot and subject, light and background, one skin tone face to body with visible pores and hair, iPhone camera look) with nothing negative and no `negative_prompt`; what the brief and the request ask stays whole, edits keep the labelled layout, Seedream 4.x renders at 2K, and a new frame is said as another angle and pose.
- Short photo asks route in Ukrainian, English and Russian («покажи себе», «ще дай», «хочу ещё», "send another one", «зроби інакше» → a new frame), while look-alikes about coffee, ideas, advice, texts, mockups or «imagine I'm…» stay talk.

## [9.3.24]

### Fixed
- Added cross-scene facial expression diversity (`recentPhotoExpressions` up to 3 distinct prior expressions across snapshots, reset on `/clear`), varied mouth/gaze/brow/tilt directions, and replaced the negation-blind fallback with positive `DEFAULT_CANDID_EXPRESSION_FALLBACK`.
- Enforced eye-level camera framing for adult characters unless a high angle is requested, and grounded visible hands on real surfaces, lap, clothing, or held objects rather than hovering in mid-air.
- Added `profile.secretGoal` fallback when parsing `CharacterProfile.hiddenGoal` from `.flak-character.json` while preserving `schemaVersion = 1` and backward compatibility with legacy files.

## [9.3.23]

### Fixed
- Made character chat behavior more natural and human: removed the emoji-frequency reminder that leaked meta self-corrections into replies, added 3-turn repetitive phrase detection with silent-application instructions, rewrote default style/feeling prompts against AI clichés and sycophancy, and tightened couple role guidance.
- Unlocked dynamic, non-cloned facial expressions in character photos: decoupled expression, gaze, head tilt, and pose from face reference legends, moved `Expression:` to the top of the assembled prompt with an anti-clone fallback, removed forced lens-stare wording from selfie framing, lowered continuous face-strength lock from `0.85` to `0.70`, and strengthened expression diversity in visual briefs.
- Improved cross-generator photographic realism across Seedream, FLUX, Gemini, GPT-Image, and Venice: replaced smoothing beauty-filter adjectives with candid 28mm everyday snapshot optics, raw ambient lighting, mild ISO sensor noise, unretouched fine-pore/sheen skin texture, deduplicated selfie framing lines, and fixed multi-item negation stripping for FLUX models.

## [9.3.22]

### Fixed
- Improved character photo skin naturalness and depth: removed overly harsh micro-texture and crisp oversharpening that artificially aged faces without a reference, replacing them with age-matched living skin, clean focus on eyes, and gentle background depth falloff.
- Improved face-reference likeness by stripping `eyes`, `skin`, and facial `features` alongside `hair` and `face` when a face reference is in frame, while prioritizing explicit adult age from the character profile.
- Prevented realistic characters from confirming or embellishing unestablished shared past events inferred solely from an earlier plan or time gap, and marked such replies as `model_additions` in memory extraction.

## [9.3.21]

### Fixed
- Preserved character scene continuity (location, activity, clothing) in active text chats and after photo delivery, added exact elapsed time since the previous reply alongside local time, and updated scene state immediately on transition cues.
- Moved character likes, dislikes, and goals into a topical background profile section that is retrieved only when relevant and suppressed as a whole item on repetition.

### Changed
- Cached prepared photo reference JPEGs and face scores by content hash, scoped duplicate-photo checks to the active character, and parallelized preflight checks without altering photo quality.

## [9.3.20]

### Fixed
- Preserved structured coroutine cancellation (`CancellationException`) across chat streaming, tool execution, background workers, research engine, and agent screens.
- Logged previously swallowed exceptions in background and chat orchestration paths instead of silently ignoring them.

### Added
- Added GitHub Actions Android emulator smoke and instrumented test workflow (`emulator.yml`).

## [9.3.19]

### Fixed
- Routed video generation requests reliably in main chat during cold start before initial conversation state loads.
- Moved image bounds prewarming out of message stream combine with bounded caching per conversation.
- Stopped creating empty `pendingReplyMsg` placeholders when a streaming turn has no `replyId`.
- Restored CI Lint daemon heap configuration, release notes heading, and behavior contracts registry.
