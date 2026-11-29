# Changelog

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
