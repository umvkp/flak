# FlaK working rules

- Finish requested UI and UX work alongside backend changes. Do not mark a release complete while a known requested chat surface defect remains.
- For chat presentation, use the user-provided ChatGPT mobile screenshots as the visual geometry and interaction reference across states. Keep FlaK branding, provider and model selection, storage, generation, attachments and other existing capabilities.
- Keep the chat document and composer responsive. Assistant text is an unbubbled document; user text is a right-aligned bubble. Use stable message IDs, preserve selection while scrolling, and stop automatic following when the user scrolls up.
- Fenced code uses one rounded surface, a fixed header with language and raw-code copy, and one horizontal body viewport. Syntax tokens may affect foreground color or weight only. Inline code has its own renderer.
- Wide Markdown tables use one horizontal viewport. Do not substitute plain Markdown text or a second card.
- Verify changed UI with focused interaction tests and screenshots at a reference-sized viewport, then run the full suite. A screenshot or Robolectric pass alone is not a physical-device pass.
- Increment `version.properties` for every distributable RC. Sign release APKs with the established external GriM key; never present the debug fallback as a distributable build. Keep signing files and secrets out of source archives.
