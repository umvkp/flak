Fix confirmed FlaK chat/image defects. No new features, no visual redesign, no unrelated refactor, no live paid image call.

Device reproductions are valid evidence even if unit tests pass. Never invent a root cause. If you cannot name the owning function, do not patch that block: mark it UNCONFIRMED. If a required existing control or state does not exist, mark that block BLOCKED and do not invent a replacement.

Work in order. Finish a block before starting the next. Do not mix IME edits with image-request edits unless a test shows they share a call site.

1. IME / FOCUS

Empty-space tap in chat must not dismiss the keyboard and must not clear composer focus. Intentional dismiss must still work: system back, IME hide key, and an existing explicit dismiss control. Do not add a new dismiss gesture.

Keyboard movement comes only from the existing system IME/WindowInsets path. Remove a second inset consumer, a manual IME offset, or a focus-clear on empty tap only where that code fights the system insets or steals focus. Do not rewrite chat, message, scroll, or drawer animations. Touch an animation only to delete a second owner of the same inset/focus transition, or a workaround that restarts on recomposition.

2. IN-INPUT MODE CHIPS

Remove Image and Deep Research chips/buttons rendered inside the text input only if an existing control outside the input already selects those modes. If it does not, BLOCKED. Do not add a control and do not redesign the composer.

Switching Normal ↔ Image ↔ Deep Research keeps draft, focus, keyboard, and composer height. No leftover chip, no duplicate control, no layout jump. Placeholder may change for the active mode.

3. STUCK PROGRESS VS SLOW PREPARATION

These are separate. Do not assume the bottleneck is reference preparation.

The device showed "Завантажую референси..." for 114+ seconds. First check whether that label stays on screen after request bytes have been written. It is legal only before write-finished. After write-finished the label must say the provider is working.

Separately inspect preparation for confirmed waste only:
- the same context assembled twice
- the same DB/file read repeated for one request
- a reference decoded or encoded more than once
- duplicated payload bytes
- recomposition starting preparation
- a failed request leaving preparation running
- a confirmed useless sequential copy

Optimize only waste you can point to. Do not lower reference quality, enlarge context, raise timeouts, or blame network/provider without a timestamp. Stages that need a paid call stay UNMEASURED. Timings in the report come only from a local instrumentation run.

4. REQUEST STATE

Observed transport failures, not assumed to share a cause with block 3:
- SocketException: Software caused connection abort
- TRANSPORT_ERROR
- Remote request status unknown

One authoritative request state. Forbidden pairs: error+loading, cancelled+running job, completed+active timer, stale request id, recomposition starting or cancelling network work.

Classes:
- PRE-SUBMIT: failed before any request-body byte could reach the network. Automatic retry once, same selected model, new local attempt id.
- CONFIRMED PROVIDER FAILURE: explicit terminal provider response. No automatic retry.
- AMBIGUOUS: transmission started, may have started, or is unknown, and no terminal provider response arrived. Those three observed errors are AMBIGUOUS unless a response proves otherwise. Never automatically retry a paid generation.

Always cancel local work and timers on user cancel. Cancel before transmission is possible ends as cancelled. Cancel after transmission has started or become uncertain is AMBIGUOUS, not a confirmed remote cancel and not a safe retry. Keep any provider/request id already received. Manual retry is a new deliberate attempt with the same selected model.

5. MODEL SELECTION

A transport, ambiguous, or provider failure must not clear or replace the selected image provider/model. Fix the existing cleanup/resolver path. Do not add a second selection store.

Required: Seedream selected → failed image request → later photo request → the same Seedream id resolves and is used.

6. PHOTO CONTINUATION

Use the existing pending-photo state. If that state does not exist, BLOCKED. Do not add a classifier and do not decide this with an exact phrase list.

While pending-photo is set, a short confirmation continues that image request. "так", "давай", "скидай", "ще раз", "повтори" are examples, not the matcher. Clear the flag on success, on a non-photo user turn, and on mode exit. The same short reply without a pending flag must not start image generation.

A failed attempt must not force the next valid photo request into TEXT_RESPONSE, drop the image model, hand it to another regeneration path, reuse the old request id, or fail before HTTP because of leftover attempt state.

7. INTERNAL PROMPT LEAK

Confirmed on device: assembled image context ("Subject: ... / Appearance: ...") was shown and stored as a normal character message.

The string built as the internal image payload must never be written as an assistant/character message, persisted as normal chat, returned as TEXT_RESPONSE, or used as the failure/cancel fallback. Fix the persist/render boundary. Do not filter the string in UI.

Do not suppress text that the provider actually returned. That is a different path.

8. TRANSIENT SCENE STATE

Confirmed on device: a new image request inherited previous clothing after the user explicitly requested different clothing.

Outfit, pose, scene/location, composition, and temporary accessories are transient. They must not be written into persistent identity/appearance/memory, and a new request must not append the previous image prompt.

Precedence for the provider payload:
1. current explicit user instruction
2. scene/style only if present in the current instruction
3. persistent identity/appearance
4. previous image context only as identity continuity, never as clothing/pose/scene

If the current instruction names an outfit, pose, or scene, do not also send the previous one. Do not regex-strip clothing words. A reference image may still be attached for identity; it must not be described as requiring the old outfit. Do not drop the reference to fake the fix.

Required: outfit A then explicit outfit B → payload asks for B and does not also require A. Same for scene and pose. Retry keeps the current request. A later request does not inherit the old transient state.

9. CONTEXT SIZE

Keep the current compact image context. Do not restore history/memory dumping and do not grow the payload to work around generation. Send only the current image instruction, relevant identity/appearance, selected references, and scene/style from the current instruction. No scene line if the current instruction has none.

10. TESTS AND BUILD

Add a regression only where a harness for that layer already exists:
- empty tap does not clear composer focus
- mode switch keeps draft and focus, and renders no in-input chip
- Seedream id survives transport failure
- pending confirmation continues; the same reply without pending does not
- assembled image payload is not persisted as a chat message
- pre-submit retries once; ambiguous does not
- cancel before transmission stops local work; cancel after transmission is ambiguous
- one request encodes a reference once
- outfit/scene A then explicit B does not keep A in the assembled payload

Run the targeted tests, the unit tests for files you changed, then a debug build. Fix regressions from this pass before stopping. Do not call a live image provider. A local PASS does not close a device bug.

REPORT ONLY:
1. ROOT CAUSE per block: owner function/file, or UNCONFIRMED/BLOCKED
2. FIXES
3. FILES CHANGED
4. LOCAL TIMINGS or UNMEASURED
5. TESTS with exact PASS/FAIL/SKIPPED
6. BUILD result
7. DEVICE VERIFICATION REQUIRED for every device-observed bug not run on device
8. UNRESOLVED
Do not claim a cause, speedup, device pass, or provider result without evidence.