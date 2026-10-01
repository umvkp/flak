# RC-16 stability and optimization audit

2026-10-01. Scope: current Android application source (108 Kotlin production files), build configuration, test results and Pixel 10 trace. This is an evidence-based pass over the project, not a claim that every class was rewritten or every provider/device condition is certified.

| Area | Audit finding | RC-16 action / boundary |
| --- | --- | --- |
| Character response latency | Device trace: `RESOLVE_IMAGE_INTENT` 10.2 s, actual context assembly ~0.3 s, provider response ~2.4 s. The optional classifier ran before clearly ordinary text. | A small policy at the existing router skips that extra model call for obvious conversation. Ambiguous short image follow-ups and world changes keep semantic routing; timeout remains bounded. No change to Character canon or image compiler. |
| Text network / cost | `ProviderClient.chat` allowed OkHttp `retryOnConnectionFailure(true)` for text, without recording whether a POST started. The engine also had a separate reconnect/fallback path. | Internal replay disabled. `requestHeadersStart` marks the uncertainty boundary. Only a proven pre-send transport failure can take bounded engine retry/fallback. A post-send disconnect cannot silently issue another potentially billable POST. |
| Image network / cost | RC-15 already persists request state and blocks re-POST after uncertain acceptance. | Kept existing image recovery and stored request payload; no parallel retry system or new provider. |
| Turn persistence / STOP | Terminal message and job writes use Room `withTransaction`; `CANCEL_REQUESTED` is durable before coroutine/Call cancellation. | Preserved. New network guard has separate regression coverage. Physical STOP and process survival still require device evidence for RC-16. |
| UI lifecycle | UI `StateFlow` subscriptions use `collectAsStateWithLifecycle`; generation engine uses an application-scoped coroutine, with background FGS and bounded WakeLock on the existing RC-15 path. | Preserved state ownership. Background/screen-lock/network transitions need a physical test; Android may still deny FGS or kill the process. |
| Visual/theme | GenerationCanvas already reads runtime theme tokens; reduced motion and phase ownership have existing tests. | No speculative redesign. Animation smoothness and contrast are device acceptance items. |
| Build compatibility | AGP 8.13.2 emits a warning for compileSdk 37; the existing project builds with it. | No untested toolchain upgrade in the release branch. Revisit when a compatible AGP is available. |

The refactor is intentionally limited to measured latency and a concrete duplicate-request risk. Splitting every large source file or changing all coroutine owners in one release would introduce migration and cancellation risk without a measured failure. Future work should be driven by traces and regressions, especially Character Voice playback, long image STOP, background network switching and device animation frames.
