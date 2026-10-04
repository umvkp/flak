# Chat/image defect pass — staged handoff (2026-10-04)

The user's full ten-block, ordered defect request is preserved in `docs/CHAT_IMAGE_DEFECTS_REQUEST.md`. Read it before changing code. No live paid image call is authorized for this pass. Finish one block before beginning the next; do not infer root causes from symptoms. The separate report for each block must distinguish local tests from device results.

## Current progress

1. **IME/focus — source change and local regression test complete; device verification open.** `Shell.kt` had a root `pointerInput`/`detectTapGestures` handler that cleared focus on any empty-space tap. The handler was removed while route-change/drawer focus handling and the system IME path remain. `AppUiTest.emptyChatTapKeepsComposerFocusAndDraft` passes: a tap on blank left margin retains the draft and focused composer. Intentional system Back/IME hide behavior and Pixel 10 behavior still need a physical check. The signed RC10 APK currently installed was built *before* this last `Shell.kt` edit.
2. **In-input mode chips — TODO.** First verify a pre-existing outside-input selector for Image and Deep Research; if absent, mark BLOCKED. Preserve draft/focus/keyboard/height when switching.
3. **Stuck progress vs slow preparation — TODO, UNMEASURED.** The user observed “Завантажую референси...” for 114+ seconds. Instrument preparation and request-body write completion separately. Inspect duplicate assembly/read/encoding/payload and state lifetime; do not assume provider or network delay. No paid image call.
4. **Request state — TODO.** Distinguish pre-submit (one safe retry), confirmed provider failure (no automatic retry), and ambiguous transport/cancel after possible transmission (no automatic paid retry). Keep one authoritative state, timer and request id.
5. **Model selection — TODO.** Verify selected Seedream model survives transport/ambiguous/provider failure; do not add a second store.
6. **Photo continuation — TODO.** Use the existing pending-photo state. RC10 already has `PHOTO_OFFER` accept/modify/reject/unrelated regression tests, but this new request additionally requires failed-attempt continuation, “ще раз/повтори” examples, mode exit and no-pending negative cases. Inspect the existing path before editing.
7. **Internal prompt leak — TODO.** Device report says `Subject:/Appearance:` image payload appeared as a normal character message. Trace persistence/render boundary; do not suppress actual provider-returned text or patch the UI with a string filter.
8. **Transient scene state — TODO.** Device report says an explicit new outfit inherited old clothing. Test outfit/scene/pose A→B and retry at the assembled outbound payload; preserve references for identity, not old wardrobe.
9. **Context size — TODO.** Preserve the compact media envelope; only current request, relevant identity/appearance, selected references, and scene/style stated in the current request. No full chat or memory dump.
10. **Tests/build — TODO after preceding blocks.** Targeted regressions, unit tests for changed files and debug build. Physical device bugs remain open until checked on device. No live paid image provider call.

## Release boundary and evidence

- Base before the current source changes: `e223366` on `codex/ui-refactor-rc18`. See `docs/RC10_VERIFICATION.md` for signed RC10/code58, tests and Pixel 10 smoke of the *pre-IME-empty-tap* build.
- The new empty-tap source change is covered by a focused local test; the final full JVM result is recorded in `docs/RC10_VERIFICATION.md` once it completes.
- No timing, speedup or provider behavior has been measured for block 3. Do not claim that reference preparation caused the 114-second wait.
- Avoid modifying existing character/persona instructions or user data. Do not uninstall/clear app data. Source archives and Git must not contain signing credentials, private screenshots or screen recordings.
