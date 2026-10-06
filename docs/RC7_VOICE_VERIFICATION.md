# FlaK 2.0.0-rc.7: the character stays itself with capabilities on (2026-10-06)

## Problem

With Assistant mode, Web and Web learning on, characters sounded like an AI assistant. On Pixel 10, RC6 with the character's own model (ERNIE 4.5 VL) showed all of these:
- generic «як щастя? сподіваюся, ти в безпеці»;
- a therapeutic monologue about fatigue;
- «З радістю допоможу… ось що мені вдалося знайти:».

On another model, the character brought up topics nobody had asked about. With everything off, the same character on the same model was natural.

## Causes

1. **The `## Capabilities` block was a second persona layer.** Besides the tools, it told the character:
   - how to help and how much effort to put in;
   - «stay yourself, do not switch to a neutral tone»;
   - how closeness shapes motivation and manner;
   - for Web learning, «you may search a little beyond the question».

   It also listed tools to models that cannot call them.
2. **The OpenRouter `web` plugin searched every message for a model without tool calling.** «Привіт, кохана 🙂 Як ти там?» found a poem with that title, and the character retold it in a neutral voice («радий(а)», «ви»).
3. **The knowledge header and the plugin `search_prompt` talked about «who you are» and the relationship.**

## Fix (source)

- **`CharacterCapabilities.render` states facts only:**
  - what this request really offers (`Options.toolsAvailable`);
  - when to use it (the user asks to find, check, compare or calculate, or gives a task);
  - that sending and actions go only through a tool, after the user confirms in the app.
  - The single motivation line covers tasks only: «do it thoroughly and get it right: it is for them». Who the character is, its feelings and its manner come only from its own instructions, profile, state and memories.
- **Character on OpenRouter with a model without tool calling:** search runs only on a turn that asks for something to be found or checked (`WebAccess.asksForWeb`). Small talk gets neither search nor a capability block, so there ON = OFF.
- **The knowledge header and `CHARACTER_WEB_PROMPT` are neutral.**
- **Web learning** rejects in code:
  - first- and second-person facts;
  - facts about loving or missing someone;
  - facts that name the character.

## Regression tests (992/992)

- `CharacterWebTest.onIsTheSameCharacterPlusCapabilitiesAndKnowledgeOnEveryModelType` runs three model types: OpenAI-compatible with local search, OpenRouter with tools, OpenRouter without tools. In each:
  - ON removes or rewrites nothing;
  - ON adds only the capability block and, when the topic matches, the knowledge block with provenance;
  - the added text contains no voice, tone, personality, feelings or relationship steering.
- `aCharacterModelWithoutToolCallingSearchesOnlyWhenAskedTo`: the three Pixel 10 small-talk lines go without search; a request to find something goes with search.
- `webLearningNeverCreatesFactsAboutThePersonaFeelingsOrRelationship`.
- `AssistantModeBehaviourTest` and `WebLearningTest` updated to the new texts.

## Pixel 10 check

**Setup.** The test ran on a copy of the character, «Юлія (тест)», imported from the character's own export with memory. The real character's memory and state were not touched. Each model got a new chat with the same 4 lines:
1. greeting;
2. «втомився»;
3. a task to find the films on in Kyiv cinemas this weekend and recommend one;
4. thanks.

The next line was sent only after the previous turn was committed (`CHARACTER_STATE_UPDATED`). The first runs had overlapping turns and are not counted.

| Model | RC6, all on | RC7, all on | All off (control) |
| --- | --- | --- | --- |
| ERNIE 4.5 VL (no tools) | Assistant voice: generic questions, therapeutic advice, «з радістю допоможу… ось що мені вдалося знайти» | In role, feminine forms; the task is done with search in her own voice | In role |
| DeepSeek V4.1 Flash (tools) | In role | In role; the task is done with search («це ж для нас») | In role, same manner |
| Trinity Large Thinking (tools, reasoning) | Brought up «кіно-плани» before being asked; one empty response | Feminine forms, but greeting and «втомився» generic | Equally generic, with a masculine «я радий», and it made up a cinema listing without search: a trait of the model, not of FlaK |

**Cleanup:** «Юлія (тест)» and all its chats were deleted after the check.

**Build:** RC7 APK SHA-256 `1b56aa7f2d767bd9bee12ba991a2f55961263a0fcfacffd5fe36a87ca7e804b3`, GriM v2, installed over data.
