# Context assembly refactor

**Status (2026-10-16): RC29 `assembleRelease` passes and is installed on Pixel 10; the app starts without a FATAL or Room error in the sampled log. The full test suite and behavior-specific device verification remain open.** This document describes the new source model in `Context.kt`, `Runtime.kt`, and the summary path.

## Context layers

`ContextProvider`s keep each contribution as a `ContextPart` until the final provider boundary. A part carries its kind, budget priority, source (`ContextOrigin`), subject (`ContextSubject` plus an optional name), channel, retrieval namespace, and source record IDs. `ContextAssembler.render` is the only place that turns these parts into prompt text; it emits a short source/subject header before each body. Token estimates use that serialized representation, so provenance labels count against the context budget.

Character context has separate identity/speaker grounding, user description, saved instructions, expression guidance, photo-action truth, canon, profile, current state, and topic-retrieved instructions/profile details. Project and Agent instructions, curated memory, and attached reference roles retain their own source labels. App-tracked visual artifacts, user-confirmed world state, model-inferred state, memories, reference data, and compressed summaries no longer share one implicit authority level.

The budget still preserves required owner context and the most recent eight messages before optional context. Optional parts keep their declared priority; when a short high-priority part is clipped, the final serialized size is checked after clipping. Older history is fitted last. `ContextReport` records per-section token totals and per-part source/subject/channel metadata without storing prompt bodies.

## Speaker and relationship ownership

Raw conversation turns keep their `user` / `assistant` roles. Character context spells out whose first-person words belong to each role, preserves third-person antecedents, and treats ambiguous old records as unresolved. Character summaries use speaker labels and explicit subject tags; ambiguous family references stay unresolved instead of being normalized to the Character or user.

## The summary is an account (7.0.3, CTX-13)

The earlier conversation is summarized in batches of up to 40 turns. For each batch, the summary model writes only what the new turns add. FlaK adds that part after the earlier parts and stores them in order (`IncrementalSummary.parts`, format 5). The earlier summary is sent to the model for reference only. The model is told never to repeat or rewrite it, and to say when a new turn corrects or closes something the earlier parts tell.

When the account is longer than `ACCOUNT_CHARS` (6 000 characters), one request retells its oldest parts shorter. The two newest parts stay as they were written. A condensation is kept only if it is shorter and still at least a fifth of what it condenses; otherwise the parts stay as they are.

Character and room summaries are told as events, in the model's own words, without quoting the lines.

Before 7.0.3, every batch asked the model to rewrite the whole summary, and its answer replaced the stored one. Ksyusha's summary claimed to cover 417 messages but told only the last 20 of them. A character's or room's summary of format 4 or earlier is therefore dropped and told again from the chat's turns. A main, project or agent chat keeps its old text as the account's first part.

Long-term memory records now have a `subject`: `USER`, `OWNER`, `BOTH`, `OTHER`, or `UNKNOWN`. The v27→v28 migration assigns `UNKNOWN` to every existing row. Extraction must cite an exact user-message span, provide a subject, and leave ambiguous references unknown. Consolidation only combines records with the same subject. The Character memory editor and portable Character files retain the subject choice.

## Character voice

Saved character instructions and profile remain the personality source. A separate expression guide asks for direct, varied phrasing and discourages formulaic paired negatives and permission-policy language for personal feelings. Stance records remain private continuity cues, with their kind definitions revised to describe natural reactions rather than rigid output templates.

## Photography boundary

The photographer-language sections (`PHOTO_BEHAVIOR`, `VISUAL_IDENTITY`, `IMAGE_STYLE`, `IMAGE_RULES`) and the image prompt compiler are unchanged. Those sections remain on the image-generation path and are excluded from ordinary chat context. The existing three photo-action truth rules are isolated as a `PHOTOGRAPHY`-channel part; they remain the same operational rules and do not contain image-composition instructions.

## Verification still needed

- Run focused context/memory and migration checks, then the full suite.
- Inspect effective context for a Character, Agent, Project, ordinary chat, short window, and long chat; verify speaker ownership and recent-turn preservation.
- Verify context behavior on device against the original family-reference and natural-voice reports. No provider call was made for this refactor.
