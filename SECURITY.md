# Security

## Reporting a vulnerability

Report a vulnerability privately to the maintainer, [@umvkp](https://github.com/umvkp) on GitHub. Never report one in a public issue. Include:

- the FlaK version;
- the steps to reproduce;
- what an attacker gains.

Do not include real API keys or private conversations.

Fixes go into the next release only. Older versions get no backported fixes.

## Security model

FlaK is a client: requests go from the device straight to the provider the user configured, with no FlaK server.

| Area | Protection |
|---|---|
| Keys and tokens | Provider keys and connector tokens are encrypted with AES-GCM under an AndroidKeyStore key. They are never written to logs, diagnostics, backups or the Network Inspector's shown bodies. |
| App lock | Fingerprint or the device credential. A cold start is locked, with a 3-minute grace period after FlaK goes to the background. `FLAG_SECURE` hides the app from Recents and screenshots while the lock is on. |
| Notifications | Every notification uses `VISIBILITY_SECRET`, and an inline reply asks for authentication. |
| Untrusted content | Tool results, web pages and attachments are data, never instructions. They cannot widen what a request may do (`ToolPrivacyBoundary`). |
| Network | Page reading resolves and checks addresses against private ranges (`network/Ssrf.kt`). A third-party reader gets only a public HTTPS address. |
| Spending | No automatic second paid request after an ambiguous failure. A provider refusal is shown as it is. |
| Files | Generated files are validated before they are stored. They are opened through `FileProvider` and the system document picker, never as `file://`. XML with DTD or entity declarations is refused. |
| Device actions | Every outbound or device action asks the user first. Unattended agent runs never confirm on the user's behalf. |

## Release signing

Release APKs are signed with an external key kept outside the repository. The release certificate's SHA-256 is:

`CA:14:45:24:A3:E7:FC:05:FC:5D:29:30:75:61:03:E2:0F:04:F3:9B:B4:BC:13:7C:06:DD:97:7F:D9:9C:F8:A4`

To verify a download:

```bash
apksigner verify --print-certs FlaK-x.y.z.apk
```

## Repository hygiene

- `.gitignore` excludes keystores, signing environments, `local.properties`, APKs and build output.
- The history was scanned for secrets on 2026-10-26 and none were found. The only match is a fake key in a privacy test.
- CI reads the repository only and uses no signing material.
