# RC8 Pixel 10 verification — 2026-10-04

Target: `dev.flak.ai`, `1.0.0-rc.8`, versionCode 56, Pixel 10 `58051FDCR006GM`.

This is a test candidate. Record the exact signed APK signature, SHA-256, install result, observed UI and any remaining defects before calling it ready. The previous installed build was signed RC7/code 55; preserve application data with an in-place update.

## Signed install and observed results

- `:app:assembleRelease --offline` passed. `FlaK-1.0.0-rc.8-release.apk`: SHA-256 `5f6831300e1273b8b589539b48624d1881945de7881cfe79f87d119ef573bb6e`; signer SHA-256 `ca144524a3e7fc05fc5d2930756103e20f04f39bb4bc137c06dd977fd99cf8a4`; `apksigner verify` passed with v2 signature.
- `adb install -r` succeeded on Pixel 10. Installed package reports versionCode 56/versionName `1.0.0-rc.8`; existing chat and image history remained visible.
- The photo's final prompt is visible in the new inspector. The previous RC7 appearance of a blank prompt is not reproduced in this panel.
- **Device failure:** with the inspector open and untouched, its contents shift vertically by hundreds of pixels repeatedly. A ten-second private device recording is at `/tmp/flak-ui-glitch.mp4`; it contains a personal character prompt and must not be committed or shared. User reports similar animation instability in the model picker. No animation PASS is claimed.
- The inspector exposed an approximately 15,305-character prompt with a 12,645-character visual-design JSON section. Source now builds a smaller visual/request/reference packet, but that edit is newer than the installed APK. Focused `CharacterVideoInputTest` and `CharacterEngineTest` pass; full tests, rebuilt APK and provider-body/device verification remain pending.

## Pending

- Rebuild/sign/install the source after the compact prompt change; capture its final outbound image/video request body and ensure unrelated context is absent.
- Find and fix the shared animation/layout cause in prompt inspector and model picker, then repeat device recording and stress cycles.
- Complete physical smoke of chat, character, composer/IME, Markdown, navigation and themes.
- Google OAuth/Sheets live behavior and full localization audit remain separate open gates.
