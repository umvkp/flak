# FlaK 1.0.0-rc.10 / code 58 — verification (2026-10-04)

Source branch: `codex/ui-refactor-rc18`. The signed APK `app/build/outputs/apk/release/FlaK-1.0.0-rc.10-release.apk` was built with the established external GriM v2 key. APK SHA-256: `50c23f82bf137c368698f5296bb85b7def13c7431a31214fb8038311c94c86b1`. `apksigner` verified one V2 signer with certificate SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`; `aapt` reported `1.0.0-rc.10` / code 58. It was installed on Pixel 10 `58051FDCR006GM` with `adb install -r`, without clearing data. A later source-only empty-tap/focus edit is **not in that APK**; a new signed build is needed before shipping that edit.

## Changes and causes

- **Photo offer:** a character photo tool call held by the spontaneous-photo policy previously left no executable context for the next «Давай / Так / Скидай». A one-turn `PHOTO_OFFER` records the offered type/scene. The next turn is classified as accept, modify, reject or unrelated; accept/modify runs one user-authorized image request. A modified outfit/scene is merged into the actual snapshot and outbound prompt. It is not a generic retry of a failed image.
- **Closed topics:** all inferred open loops and high-importance unpinned memories were placed into the high-priority context on unrelated turns. Loops and unpinned memories now require topical relevance; explicitly pinned memories remain available. Saved character instructions are unchanged. Character phone/contact tools remain opt-in; the default final provider request does not advertise call tools.
- **Current-turn ordering:** `recentHistory` sorted by wall-clock timestamp, letting a historical row with a future timestamp outrank the newly submitted user turn. Model context now follows database insertion order and uses the last `/clear` row by insertion order, without deleting or changing stored messages.
- **Chat panel with keyboard:** the message list no longer re-scrolls on every viewport measurement. Opening the final-prompt panel waits for the IME to report closed after focus is cleared, then starts the sheet transition; no fixed delay is used.
- **Saved-image notice:** success/info without details uses one compact row and auto-dismisses after about two seconds. The action remains inline and readable.
- **Delivered image reference:** «це саме фото, але…» resolves to the delivered image and keeps the requested edit delta; see the earlier Pixel 10 evidence in `docs/RC9_VERIFICATION.md`.

## Automated verification

- Focused `VisualEngineTest` and `ContextIsolationTest`: pass on the photo-offer and final-request cases.
- `CharacterSuiteTest.test1_memorySurvivesLongConversationAndRestart` and the closed-topic final-request test: pass after changing model-context ordering.
- Full JVM/Robolectric suite before the later empty-tap edit: **825/825**, 0 failures/errors/skips. A focused empty-tap/focus test passes on the later source; see the final source-test count below.
- `assembleRelease` including `lintVitalRelease`: PASS on the pre-empty-tap source. Signature/version/hash are recorded above.

## Pixel 10 verification

- On the signed interim RC9 build containing the UI fixes, image-viewer «Зберегти» showed one compact «Зображення збережено» row with «Відкрити» and dismissed after about two seconds. The image did not move.
- The final-prompt panel was opened and closed 20 times from the chat with IME, with screen recording. Each cycle reached the expected open/closed state; no stuck sheet, repeated entrance or idle oscillation was observed. The chat naturally reflows while the keyboard itself closes. The final screenshot shows intact image, prompt row and composer. This interim build does not yet contain the final memory-ordering fix.
- RC10 launched and retained the earlier Юлія chat and generated photos. A new global chat showed its own welcome screen without the Юлія chip; navigation back to Юлія restored the photo/history. Settings opened without the character chip and toolbar Back returned to chat. Image viewer Save displayed a compact readable one-row notice with an inline Open action. With the keyboard open, tapping the image prompt opened the final-prompt sheet after the IME closed; the full text was visible. A one-off blank frame appeared after a rapid settings Back/menu interaction, but controlled returns and several fast repetitions did not reproduce it; root cause unconfirmed.
- Live provider-generated pending photo offer/acceptance and closed-topic model behavior were **not** verified. No paid generation was made for this smoke.

## Post-APK source edit

- The follow-up staged request removed the shell-wide empty-space tap focus clearer and added `AppUiTest.emptyChatTapKeepsComposerFocusAndDraft`. The focused test passes. Physical empty-tap/system-Back/IME-hide verification and a matching signed APK are open. Further stages, including the reported 114-second “Завантажую референси...” wait, are listed in `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md` and are unmeasured.
- Final full JVM/Robolectric count after this source edit: **826/826**, 0 failures/errors/skips. The focused empty-tap test also passed by itself. The installed APK still predates this edit.

## Subsequent source work (not in any APK)

After the empty-tap edit, two more source passes landed on the same branch (HEAD `1be333d`, 2026-10-05):

1. **Ten-block chat/image defect pass** — per-block status in `docs/CHAT_IMAGE_DEFECTS_HANDOFF.md`; all blocks done locally, device verification open.
2. **Character photo pipeline stabilization + context optimization** — descriptive photo requests no longer fail with ReferentNotFound before any provider call; a policy hold (`not_sent`) reaches the model as a decision instead of an EmptyResponse failure; autonomous photos do not treat conversational text as an image reference; transport limits are `ReferenceTransportFailed`; a new `ErrorKind.PhotoPolicyHold`/`FailureCategory.PHOTO_POLICY` shows the real cause without retry advice; a bounded `PhotoOfferConsent` fallback covers semantic-decision outages; media sections are excluded from chat context, long situational sections are retrieved by relevance, and the system prefix is now stable across turns (short turn measured ≈1841 → 672 tokens). Telemetry: `ContextReport.sections`/`historyTokens`, `PHOTO_OFFER_*` and `AUTONOMOUS_PHOTO_HELD` events.

Full suite after all of this: **857/857**, 0 failures/errors/skips; `assembleDebug` PASS. None of it is device- or live-verified; the installed RC10 APK predates all of it. Current state: `docs/CURRENT_AUDIT.md`.

Screen recordings and screenshots contain private character content and remain outside Git. They are not included in source archives.
