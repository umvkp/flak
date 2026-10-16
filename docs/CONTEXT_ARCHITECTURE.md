# Context assembly refactor

**Status (2026-10-16): RC29 `assembleRelease` passes and is installed on Pixel 10; the app starts without a FATAL or Room error in the sampled log. The full test suite and behavior-specific device verification remain open.** This document describes the new source model in `Context.kt`, `Runtime.kt`, and the summary path.

## Context layers

`ContextProvider`s keep each contribution as a `ContextPart` until the final provider boundary. A part carries its kind, budget priority, source (`ContextOrigin`), subject (`ContextSubject` plus an optional name), channel, retrieval namespace, and source record IDs. `ContextAssembler.render` is the only place that turns these parts into prompt text; it emits a short source/subject header before each body. Token estimates use that serialized representation, so provenance labels count against the context budget.

Character context has separate identity/speaker grounding, user description, saved instructions, expression guidance, photo-action truth, canon, profile, current state, and topic-retrieved instructions/profile details. Project and Agent instructions, curated memory, and attached reference roles retain their own source labels. App-tracked visual artifacts, user-confirmed world state, model-inferred state, memories, reference data, and compressed summaries no longer share one implicit authority level.

The budget still preserves required owner context and the most recent eight messages before optional context. Optional parts keep their declared priority; when a short high-priority part is clipped, the final serialized size is checked after clipping. Older history is fitted last. `ContextReport` records per-section token totals and per-part source/subject/channel metadata without storing prompt bodies.

## Speaker and relationship ownership

Raw conversation turns keep their `user` / `assistant` roles. Character context spells out whose first-person words belong to each role, preserves third-person antecedents, and treats ambiguous old records as unresolved. Character summaries use speaker labels and explicit subject tags; ambiguous family references stay unresolved instead of being normalized to the Character or user.

Long-term memory records now have a `subject`: `USER`, `OWNER`, `BOTH`, `OTHER`, or `UNKNOWN`. The v27→v28 migration assigns `UNKNOWN` to every existing row. Extraction must cite an exact user-message span, provide a subject, and leave ambiguous references unknown. Consolidation only combines records with the same subject. The Character memory editor and portable Character files retain the subject choice.

## Character voice

Saved character instructions and profile remain the personality source. A separate expression guide asks for direct, varied phrasing and discourages formulaic paired negatives and permission-policy language for personal feelings. Stance records remain private continuity cues, with their kind definitions revised to describe natural reactions rather than rigid output templates.

## Photography boundary

The photographer-language sections (`PHOTO_BEHAVIOR`, `VISUAL_IDENTITY`, `IMAGE_STYLE`, `IMAGE_RULES`) and the image prompt compiler are unchanged. Those sections remain on the image-generation path and are excluded from ordinary chat context. The existing three photo-action truth rules are isolated as a `PHOTOGRAPHY`-channel part; they remain the same operational rules and do not contain image-composition instructions.

## Verification still needed

- Run focused context/memory and migration checks, then the full suite.
- Inspect effective context for a Character, Agent, Project, ordinary chat, short window, and long chat; verify speaker ownership and recent-turn preservation.
- Verify context behavior on device against the original family-reference and natural-voice reports. No provider call was made for this refactor.
