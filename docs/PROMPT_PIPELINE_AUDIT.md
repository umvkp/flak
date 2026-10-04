# FlaK: instruction sources in provider requests

Code audit, 2026-10-04. Scope: every code-owned instruction layer that can affect a chat reply or a supporting model call. This maps request construction; it is **not** a capture of a live user's request or evidence of a particular model's reason for one reply. No character data or saved persona instructions were edited.

## Main chat request

`ChatEngine.generate` assembles context, serializes turns, chooses enabled tools, and creates `ChatRequest` for each model step (`domain/ChatEngine.kt:1250-1320`). `ContextAssembler` combines all selected `ContextPart`s into **one system turn**, followed by retained history and the current user turn (`domain/context/Context.kt:734-740,796-797`). This means labels saying "not instructions" are still inside the system message. They are guidance to the model, not an API-enforced lower role.

| Source | Location | What can influence behavior |
| --- | --- | --- |
| Saved character instructions | `domain/character/CharacterModel.kt:103-136`; `domain/context/Context.kt:135-174` | Complete saved instruction sections, preceded by FlaK's fixed identity/photo/tool rules and local time. The fixed rules are a separate built-in behavioral layer. |
| Character canon, profile, state, world, open loops, pending photo proposal | `domain/context/Context.kt:177-232` | Canon/profile plus inferred mood/relationship/stances, world facts, unresolved topics, and an imperative to call the photo tool when a pending proposal is accepted. State explicitly directs tone/length. |
| Project and agent instructions and attached files | `domain/context/Context.kt:75-125,724-732` | Saved project/agent instructions and reference-file text. Enabled instruction/canon files are truncated to their shared character cap before token fitting (`:111-125`). |
| Saved chat instructions and default language | `domain/context/Context.kt:700-715` | User-configured chat system text and FlaK's language instruction. |
| Memory, knowledge, summary, visual state | `domain/context/Context.kt:237-291,307-343,653-717` | Retrieved memory, project excerpts, summary, image outcome notes, selected image, and active-edit hints. Several notes contain explicit imperatives even when introduced as historical data. |
| Context ordering and budget | `domain/context/Context.kt:20-48,346-410,734-777` | Required instructions are retained; optional material and older turns may be dropped. Required parts can exceed the nominal budget because they are never trimmed here. `ContextReport` records selected parts/counts, not the full final request. |
| Tool descriptions and schemas | `domain/ToolRegistry.kt:40-105`; `domain/Tools.kt:85-131`; `domain/connectors/GoogleSheetsTools.kt:26-28`; `domain/android/Actions.kt:110-190`; `domain/research/Tools.kt:33-47` | Another model-visible instruction surface. The character photo tool description is especially long and directs when and how to send a photo. Only enabled tool specs are attached to a turn (`domain/ChatEngine.kt:1272-1293`). |
| Extra system turn after blocked autonomous photo | `domain/ChatEngine.kt:22-25,1440-1446` | A later system message instructs the model to answer naturally without mentioning the photo attempt. This is the only direct post-assembly `system` append found in the main step loop. |
| Tool results after a model action | `domain/ChatEngine.kt:450-463,1474-1502,1560-1577`; `domain/character/Photos.kt:760-779,1010-1020`; `domain/android/Actions.kt:394-408` | Error/denial/result text can contain imperatives. It is sent back in tool-result turns and affects the next model step. |

The photo rules above are grounded in actual tool outcomes, but they still constitute hardcoded behavioral instructions. No code-owned rule specifically demands a telephone call was found in the main system context. The device-action `place_call` tool may be offered when enabled; its description is in `domain/android/Actions.kt` and should be considered separately from a character's own relationship instructions.

## Supporting model calls that feed later context or routing

- Incremental conversation summary: `domain/ChatEngine.kt:1800-1822`. A hardcoded user-role prompt makes the summary; that output later re-enters the main system context.
- Character continuity/memory extraction: `domain/character/Runtime.kt:275-311`. Its model-produced state/memory can re-enter future system context.
- Character voice decision: `domain/character/VoiceTurn.kt:82-97`. It decides whether to speak an already finalized reply, not how to write the main reply.
- Runtime truth, character visual routing, reference description, and visual scene briefs: `domain/visual/Visual.kt:250-300,553-579,1300-1390`. These are separate calls; their output may control image routing or image prompts, not an additional hidden main-chat system turn.
- Character photo and generic image prompt compilers: `domain/character/Photos.kt:404-466,1110-1140`; `domain/visual/Visual.kt:1333-1390`. They instruct an image model and may yield metadata read on later turns.
- Research planning/report calls: `domain/research/Engine.kt:123-190,412-430,551-570`; `domain/research/Service.kt:75`. Their results can be shown to the main chat as tool output.

## Provider adapter boundary

`buildChatBody` (`domain/ChatProtocol.kt:91-208`) preserves OpenAI-compatible message roles. For Anthropic it extracts system turns into top-level `system` and serializes the same tool descriptions. It does not add another persona prompt. `mergeParameters` refuses overrides of `messages`, `system`, `tools`, `prompt`, and related reserved keys (`domain/Models.kt:405-431`). The older `contextTurns` helper (`domain/Models.kt:375-403`) can construct a summary system turn, but has no production call site; only protocol tests call it.

## Verification boundary

This audit read source and request-building paths; it did not capture an authenticated live provider payload or reproduce the closed-topic call regression on a device. `requestSummary` diagnostics in `ChatEngine` report counts/types rather than full private prompt text. A final-request trace should be implemented as an opt-in, local-only developer view with redaction before using it to attribute a particular reply to any one source. Do not log raw user conversations, reference files, API keys, or base64 attachments by default.
