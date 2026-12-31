# Frozen: the character photo pipeline

The text, the parameters and the face references FlaK sends for a character's photo were approved by the owner on a real phone.
They change only with the owner's explicit permission for that specific change. This applies to every person and every AI agent.

This file is public: record the decision and its scope, never private conversation text.

## What is frozen

Paths are under `app/src/main/java/dev/flak/ai/domain/`.

| What | Where |
| --- | --- |
| The scene brief (`CHARACTER_SCENE_BRIEF`) and the cleaning of its answer (`PoseWords`) | `visual/Visual.kt` |
| The «Alternative» rewrite after a refusal | `visual/Visual.kt`, `visual/Adaptation.kt` |
| The generator prompt, skin, light and camera wording | `photo/` |
| Scene values, parameters and the photo's shape | `character/Photos.kt` |
| What the user's words fix in a frame | `visual/Fidelity.kt`, `visual/TurnConstraints.kt`, `visual/RequestedStyle.kt` |
| Whose words belong to the character's scene | `visual/Speakers.kt` |
| The face crop and the choice of references | `character/IdentityImage.kt`, `character/References.kt` |

Routing, storage, retries and video may change in the same files while the tests below stay green.

## What guards it

- `MediaRecoveryTest#frozenPhotoPipelineSendsExactlyTheApprovedText` compares the exact text with `FROZEN_PHOTO_FINGERPRINT`.
- `PhotoFreezeTest` pins the face crop and the photo's shape, and checks that the current fingerprint is recorded below.

A green fingerprint covers three scenes only. A change in the files above needs permission even when the fingerprint stays the same.

## How to change it

1. Get the owner's permission for the specific change and name it by its ID.
2. Make one change per commit, so each can be reverted alone.
3. Compare photos of the same scenes, generators and references before and after. Revert the change if any scene is worse.
4. Update the fingerprint and add a row below in the same commit.

A failing fingerprint is never fixed by copying the new value without permission.

## Approved states

| Date | Version | Fingerprint | Scope |
| --- | --- | --- | --- |
| 2026-12-06 | 9.5.0 | `5339abfa4fa16ca1cce94317ed953752c53e5ceba1258fcbc0a8e2fcfc699ddd` | The state the 9.5.0 audit started from |
| 2026-12-22 | 10.0.0-beta.8 | `9eb3fe73e02464979b1011df21ecde50182401d3d10ef2913f190d51a98d04ad` | Restored authentic unretouched skin and phone sensor grain, close-up front-camera selfie perspective without hardcoded pose, first-try buttocks rear framing and everyday-action pose protection |
| 2026-12-23 | 10.0.0-beta.9 | `bb9d3520870be5adc8365ffdecf161b98f8842a5e2eefec195eb746512946768` | Restored 9:4 winning Seedream skin (`83df79de`) with phone sensor grain, bound hidden-face body references, stripped calendar dates from scene time, respected physical contact in pose engine, required room name and readable ambient light |
| 2026-12-31 | 10.1.0 | `33fe8a7546e1272f533c07dc2d9eee140dd2bd8b747e7228e700f92f72f18bb8` | Candid lifestyle photo upgrades: organic skin tone variation without gloss, casual off-center handheld optics, live expression in reference binding and caption, lived-in fabric folds at bends, 30+ grounded pose variants with functional hand anchors, living human naturalness brief guidance, indoor profile wardrobe priority, pose deduplication, unrequested phone removal, bent-forward rear neck alignment, missing-arm detection and one quality QC retry |

## Permitted changes with the same fingerprint

| Date | ID | Owner's words | Change |
| --- | --- | --- | --- |
| 2026-12-10 | IMG-175 | «на фото у вікні просто темрява а має бути зовнішній світ якийсь» | At night and before dawn the brief is told that a window in frame shows the real view outside (lit windows across, streetlights, city lights, a faint reflection), never a black pane. Daytime text unchanged. |
| 2026-12-21 | PHOTO-BETA3 | «поверни той варіант який я вибрав у сліпому тестуванні» | Seedream compact skin and freckle text restored from 83df79de. Local verification only. The original camera wording remains available in the original evaluation arm. |
| 2026-12-21 | PHOTO-BETA3-DETAIL | «особливу увагу приділи схожості з референсами, чіткості і кольорам» | Use face detail in automatic ranking, identify style-only inputs separately, remove forced grain and presumed warm lamps, request faithful colour. Existing crop geometry retained. |
