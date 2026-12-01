# Changelog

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
