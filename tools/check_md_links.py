#!/usr/bin/env python3
"""Checks that relative links and images in the curated Markdown entry points point at files that exist.

Run from the repository root: python3 -I tools/check_md_links.py [file.md ...]
Without arguments it checks the entry points below. Web links and anchors within a page are not fetched.
"""
import pathlib
import re
import sys

ENTRY_POINTS = [
    "README.md",
    "CONTRIBUTING.md",
    "SECURITY.md",
    "docs/README.md",
    ".github/pull_request_template.md",
]

LINK = re.compile(r"!?\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)|<img[^>]+src=\"([^\"]+)\"")
FENCE = re.compile(r"^\s*(```|~~~)")


def targets(text):
    inside = False
    for line in text.splitlines():
        if FENCE.match(line):
            inside = not inside
            continue
        if inside:
            continue
        line = re.sub(r"`[^`]*`", "", line)
        for match in LINK.finditer(line):
            yield match.group(1) or match.group(2)


def main(paths):
    root = pathlib.Path.cwd()
    missing = []
    for name in paths:
        page = root / name
        if not page.is_file():
            missing.append(f"{name}: the page itself is missing")
            continue
        for target in targets(page.read_text(encoding="utf-8")):
            if re.match(r"^[a-z][a-z0-9+.-]*:", target) or target.startswith("#"):
                continue
            path = target.split("#", 1)[0]
            if not path:
                continue
            resolved = (page.parent / path).resolve()
            if not resolved.exists():
                missing.append(f"{name}: {target}")
    for line in missing:
        print(f"::error::Broken link {line}")
    print(f"Checked {len(paths)} pages, {len(missing)} broken links.")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:] or ENTRY_POINTS))
