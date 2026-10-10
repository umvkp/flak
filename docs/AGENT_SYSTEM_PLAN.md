# Agent System — autonomous workforce and portable workspace (FlaK 3.0, after rc.13)

Request of 2026-10-10. Part of the current architecture refactoring. No paid API calls without the
user's approval; device audit only after all code and tests.

## What exists (checked in code)
- Agent run loop in `ChatEngine` (model step → tool calls → results → next step), step limit per agent
  (`Agent.maxSteps`, default 12 with tools), `AgentRun` / `AgentRunStep` records.
- Plan: `update_plan` (`AgentProgress`), shown in «Запуски» and carried into the next run.
- Resume: a run stopped at its step limit or interrupted (app closed) is continued with its plan and
  tool steps (`AgentProgress.continuation`).
- Delegation between agents (`delegate_to_agent`, depth 2), scheduled tasks (`AgentTasks`), FlaK usage
  tool (`flak_usage`), runtime note (`AGENT_RUNTIME_NOTE`), privacy boundary, unattended deferral.
- «Запуски» screen: status, steps, tokens, cost, plan, tool steps, stop, open chat.

## Gaps and plan (each: root cause → change → test)
1. **A provider refusal replayed as a character note.** History replaces an out-of-role reply with
   `OUT_OF_ROLE_NOTE` («not the character's words … part of the story») in every scope; in an agent's
   chat a refusal of one model is the agent's own earlier line to the next model. → Agent-worded note:
   that model's response, not a rule of the agent or a decision about the task.
2. **Independent tool calls run one after another.** Several searches / page reads / calculations
   requested in one step wait for each other. → Read-only tools of one step run in parallel; order of
   results kept; anything with side effects or confirmation stays sequential.
3. **Transient tool failures end the step's attempt.** A dropped connection in `web_search` /
   `url_reader` comes back as «Tool failed». → One automatic retry for idempotent read tools on a
   network failure; the model still sees a real failure after that.
4. **A run can stop with its own plan unfinished.** The model may answer while plan steps are still
   pending, with step budget left. → Once per run: FlaK tells it which steps are open; it continues
   them or states why they cannot be done. Runtime note gets the work cycle (plan → do → check → finish
   with a ready result) as facts of the platform, no behaviour limits.
5. **Portable workspace (new).** `AgentWorkspace`: an agent chat as CONTEXT.md, WORK_LOG.md, RESULT.md,
   SOURCES.md, AGENT_WORK.md, workspace.json, artifacts/, attachments/ — copy each part, share
   RESULT.md, export all as ZIP, import a ZIP back into a new chat (agent re-created if missing).
   No credentials; raw parameters with secret-like values are masked.
6. **UI.** Agent chat menu: «Копіювати контекст / роботу / результат», «Експортувати результат»,
   «Експортувати все»; Agents screen: «Імпортувати робочий простір».

## Done criteria
Code + tests per item, full suite green, lint 0, signed APK, Pixel 10 check (no paid calls), docs.
