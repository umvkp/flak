# FlaK context architecture (audited 2026-10-05, RC12; continuity revised 2026-10-16, CTX-01…03)

> **2026-10-16 (CTX-01…03).** One reader of the summary (`ConversationSummaries`) for every path; no count bound on turns the summary does not cover (only the token budget); the memory extraction reads from its cursor in batches; a character's other chats are told as `EARLIER_CHATS`. The sections below are updated where they changed.

This page describes how FlaK builds the request a text model receives. It is based on the code at `a26509d` and on the tests in `ContextPipelineTest`, which read the request body the mock provider actually receives. Device results are in `docs/RC12_VERIFICATION.md`.

## Flow of one text turn

1. **Entry.** Send, Retry, Edit, Continue and notification replies all save a `user` message first, then call `ChatEngine.generate`. Retry deletes everything after the last user message and sets `regenerate`. Edit deletes from the edited message onward and saves the new text as a new message.
2. **Routing.** `ChatEngine` decides between a text turn and an image or video turn. Media turns build their own minimal request (`characterVideoInput` and the character image compiler); they never receive the chat transcript.
3. **Compaction** (`ChatEngine.summarize`, strategy `SUMMARY_PLUS_RECENT`, the default). This step returns the stored summary and the id of the last message it covers, read through `ConversationSummaries` — the same reader the assembler uses itself when a caller passes no summary (the proactive look, the request preview).
4. **Assembly** (`ContextAssembler.assemble`). It resolves the scope (`ConversationResolver`), selects history, collects context parts from the providers, fits everything into the token budget and renders one `system` turn.
5. **Serialization** (`turnsJson`, then `ProviderClient`). The layout is `[system, …history…, current user turn]`. For Anthropic, all `system` messages are moved to the top-level `system` field.
6. **Reply.** The streamed text passes through `HiddenBlocks.split` before it is shown or stored. Service channels such as `<runtime>` and `<internal_state>` never become visible or durable text.

## What goes into `system`, in order (`PartKind`)

| Part | Source | Can be dropped by the budget? |
| --- | --- | --- |
| Character instructions / project instructions / agent instructions | Owner entity (`CharacterContextProvider`, `ProjectContextProvider`, `AgentContextProvider`) | Never |
| Default response language | Language of the user's latest messages (`ConversationLanguage`); the app language (uk/ru, otherwise English) only as fallback | Never |
| Chat instructions | Chat settings | Never |
| Character canon, core profile, current state, user-established world | Character entity, `CharacterState`, `VisualState.world` | Never |
| Character capabilities (`## Capabilities`, since 2.0.0-rc.4; facts only since rc.7) | `CharacterCapabilities.render` from this turn's `WebAccess`, Assistant mode and whether the request offers tools. It states what is available, when to use it and that outbound actions need confirmation; never voice, tone, personality, feelings or relationship. Absent when nothing is available, so ON = OFF | Never |
| Relevant character sections | Long situational sections chosen by how well they match this turn | Yes |
| Visual state / image history / active edit | Successful images only; resolved only for an explicit reference | Partly (a resolved referent is required) |
| Open loops, pending photo proposal | Character runtime, only when relevant to this turn (since rc.8: two shared words, or half of a short topic) | Yes |
| Project memory, memories, project knowledge | `MemoryContextProvider` (owner namespace), `KnowledgeContextProvider` (own project only) | Yes |
| Knowledge learned from the web (since 2.0.0-rc.4) | `CharacterKnowledgeContextProvider`: only with Web learning on, only facts matching this turn, with date, source and confidence, at most 8 | Yes, first |
| Earlier conversation summary | Compaction | Yes, but it outranks memory and knowledge |
| Character / agent reference files | Grouped by role: instructions and canon/memory are required, knowledge can be dropped | By role |

Media and photo instruction sections of a character never enter a text turn. The image pipeline reads them from the character entity.

## History selection

- The source is `dao.recentHistory`: insertion order (`rowid`), only rows after the last `/clear`. Wall-clock timestamps are never used for ordering.
- Included roles are `user` and `assistant` only. Tool records (`role=tool`) and failed or stopped text replies are excluded.
- Each assistant turn is sent as its visible text (`HiddenBlocks.visible`). Media turns are sent as FlaK's own facts inside `<runtime>…</runtime>`:
  - photo delivered, failed, stopped or blocked by moderation (`imageEventNote`);
  - video delivered, failed, stopped or still generating (`videoEventNote`, added in this audit).
- The dialogue ends on the request being answered. Anything stored after it (a concurrent media message) is not moved in front of it.
- Images are re-sent only for the current turn and the last 3 earlier image turns, and only to a vision model. If the current turn has an image and the model has no vision, the turn fails; the image is never converted to text.
- Documents attached to a user turn travel with that turn, at most 200 000 characters each.

## Long chats: compaction

Default strategy: **`SUMMARY_PLUS_RECENT`** with window `N = contextLimit` (40 by default). An explicit choice of `LAST_N_MESSAGES`, `TOKEN_WINDOW` or `FULL` in Settings → Чат is respected.

- The summary state (`summaryState.<conversationId>`) stores the summary text, the cursor (`rowid`), and the first and last message ids it covers.
- **No gap, no duplicate.** Every turn after the summary's last covered message is sent verbatim, even while a newer summary is still being written. A covered turn is never sent again.
- **Cost.** A refresh starts only when the unsummarized tail is at least `COMPACTION_BATCH` (20) messages longer than the window. It runs in the background, off the answer's critical path, with the chat's current text model. It folds everything up to the window into the summary, in rounds of at most 40 messages and at most 5 rounds per refresh. The rest catches up on the next refresh.
- **No count bound on unsummarized turns (CTX-01).** Every turn after the summary's cursor — all of them while there is no summary — is sent verbatim; only the model's token budget leaves one out, oldest first, and the report counts it (`droppedMessages`) and says where the older context came from (`summarySource`: none / stored / legacy / given, `summaryThroughMessageId`). Before, at most `N - 1 + 2 × COMPACTION_BATCH` were sent, and while the summary lagged (refused by the summary model, failed, not written yet) older turns were in neither form.
- **Edits.** If the summary's last covered message was deleted (edit, retry, delete), the summary is discarded and rebuilt from the surviving turns. The state also stores `coveredCount`: how many eligible turns up to the cursor were read to build it. When fewer exist now — any covered turn deleted by any path, or a `/clear`, even while a refresh was running — the summary is discarded at read time and before a refresh extends it. States from older versions (no count) keep the earlier checks.
- **Deleted chats** leave no summary keys: removed on delete and «Видалити всі чати», and pruned for every missing chat at app start.
- **Summarizer input.** It receives user turns, visible assistant prose and short markers for photos and failed images. It does not receive stopped or failed reply text, or service blocks. Character chats use a dedicated prompt that keeps user facts separate from model-authored prose.

## Token budget (`TokenBudget.fit`)

- Budget = model context window (32 000 when unknown) minus reserved output.
- Order of inclusion:
  1. required parts;
  2. the current request;
  3. up to the last 4 turns, newest first;
  4. optional parts in priority order (a part of priority 2 or lower may be truncated);
  5. older turns into whatever budget remains.
- **Budget-aware since the post-RC12 change.**
  - The current request's text is always sent whole.
  - An attached file that does not fit is reduced by `DocumentExcerpt.select`: it keeps the opening passage and the passages that share the most terms with the retrieval query, in original order, under a header that marks the text as an excerpt.
  - The excerpt may take at most ¾ of the room left for the current request and ½ for an earlier turn, so one large file cannot crowd out the recent turns and the summary. If even a minimal excerpt does not fit, the file is replaced by a one-line note.
  - An earlier turn that still does not fit loses its images. If it does not fit even then, it is dropped together with everything older; the four most recent turns are no longer forced in.
  - «Контекст запиту» reports "N attached file(s) shortened to fit".
- Estimate: `characters / 3` per text, plus 800 per image.

## Memory

- Namespaces: `CHARACTER:<id>` (shared by all chats of that character), `AGENT:<id>`, and `ORDINARY_CHAT_MEMORY`, which is off by default and covers ordinary chats only. Project chats use project memory. Memory can be switched off per chat.
- Retrieval: memories related to the retrieval query plus pinned memories, ranked by overlap, importance and recency (top 8). Inactive or consolidated records are never used.
- **Retrieval query (`retrievalQuery`, post-RC12).**
  - A self-contained request is used as is.
  - A short or referential follow-up ("а чому?", "ще", "зроби так само", "а потім?", "давай", "and then?", "про це") is one with fewer than 3 content terms, or one that matches a follow-up cue. For it, the previous user request and the reply it follows are added, at most 400 characters each, and service blocks are stripped.
  - The query drives memory and project-file retrieval and the selection of excerpts from attachments.
  - Character sections and open loops still match the current request only, as in RC12.
  - The query itself is never sent to the model.
- Rendering (changed in this audit): selected memories are listed oldest first, each with the date it was recorded, under the rule that when two memories conflict, the later one is current. Newer statements in the conversation outrank all memories.
- Extraction runs after the answer, in the background. Character memories must quote a user message; character prose is not a source.
- **Extraction window (CTX-02).** It reads from its cursor (`lastExtraction`): the unread messages oldest first, at most 24 per run, with the two processed lines before them as context; the cursor moves to what was read and the next run continues. Before, it read the last 10 whatever the cursor said, and a stretch longer than that between two runs was never read.

## Isolation

- Each chat has its own history and its own summary key. Chats of the same character share canon, memory, state and stances.
- **Earlier chats (CTX-03, 2026-10-16).** A character chat is told the character's three most recent other chats with the user, oldest first, in one `EARLIER_CHATS` part: each chat's title and date, its summary when it has one, and its last six lines. It is their shared past, never this chat's turns; optional, fitted after this chat's own older turns. Not with memory off, not in or from an incognito chat, nothing said before «Очистити пам'ять» (`memoryClearedAt`), nothing of a deleted chat. (Until 2026-10-16 another chat's history and summary were never shared.)
- Other characters, agents and projects contribute nothing. Every provider re-checks the scope type; knowledge is filtered to the chat's own project. Covered by `ContextIsolationTest` and `ContextPipelineTest.chatsAndCharactersNeverSeeEachOthersHistoryOrSummary`.

## Model and provider switch

- The context does not depend on the model. The same history and summary continue after a switch (`ContextPipelineTest.aModelSwitchKeepsTheSameCompactedContext`, `ModelSwitchContextTest`).
- The budget and image eligibility follow the new model's catalog entry.

## Service-only runtime facts

- FlaK's facts about past media turns travel only as `<runtime>` blocks inside the model's own history. If the model writes such a block back, `HiddenBlocks.split` removes it before the reply is displayed or saved (`ContextPipelineTest.videoTurnsAreRuntimeFactsInHistoryAndNeverSpokenBack`). The summarizer never receives service blocks.

## Telemetry

Every answer stores a `ContextReport`. The UI shows it under Більше дій → Деталі відповіді → «Контекст запиту»: the parts with their token estimates, the number of history messages and the number left out, tokens against the budget, memory ids and namespace, and the turn id.

## Fixed in this audit (`a26509d`)

1. The default window (last 40 messages) silently dropped all older turns, with no summary. Compaction is now the default.
2. Compaction left a gap: turns between the summary cursor and the window reached the model in neither form, and a paid summary request ran on every turn.
3. A summary of deleted history kept being sent after an edit or retry.
4. Stopped or failed reply text and service blocks were summarized as facts.
5. Videos were invisible in the model's history.
6. Conflicting memories had no order or dates.
7. A reply stored after the current request was moved in front of it.

## Known limits (not changed)

- Since the post-RC12 change, only the current request's text can exceed the budget, for example a single message longer than the window. Everything else is fitted.
- Character sections and open loops are retrieved by the current request only.
- Excerpts are chosen by term overlap with the query, not by embeddings.
- There is no explicit replacement of a memory. A contradicting new fact is a separate record; the dated, ordered rendering tells the model which one is current.
- Character state (mood, relationship, stances) belongs to the character, so it is shared by all of that character's chats by design.
- Stances (2.0.0-rc.10) follow the same rules for every character:
  - extraction sees the character's saved canon and profile;
  - a reply out of role, including reluctance in the character's voice against that profile, gives no stance;
  - a restatement with no cause neither renews nor changes a position;
  - momentary kinds fade.
- Профіль → Стан → «Позиції» shows the positions and clears only them. After a clear, replies written before it never give a position again (`stancesClearedAt`, source after RC10). See `docs/CHARACTER_PIPELINE_AUDIT.md`.
- A model can still invent past events against the instructions. On the device, ERNIE 4.5 VL did so in an empty chat. That is model behavior, not context leakage.
