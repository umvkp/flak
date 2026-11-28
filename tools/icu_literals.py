#!/usr/bin/env python3
"""Compile-checks every plain Regex("...") literal in the Kotlin sources with ICU4C (Android's
regex engine). Interpolated patterns are covered by RegexDumpTest + icu_regex_check.py."""
import ctypes, re, pathlib, sys
i18n = ctypes.CDLL("libicui18n.so.74")
uopen = i18n.uregex_open_74
uopen.restype = ctypes.c_void_p
uclose = i18n.uregex_close_74
uclose.argtypes = [ctypes.c_void_p]
uclose.restype = None
uopen.argtypes = [ctypes.c_void_p, ctypes.c_int32, ctypes.c_uint32, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int)]
lit = re.compile(r'Regex\(\s*"((?:[^"\\]|\\.)*)"')
bad = total = skipped = 0
for f in pathlib.Path("app/src/main/java").rglob("*.kt"):
    for m in lit.finditer(f.read_text(encoding="utf-8")):
        raw = m.group(1)
        if "$" in raw.replace("\\$", ""):
            skipped += 1
            continue
        pat = re.sub(r'\\(.)', lambda x: {'n': '\n', 't': '\t'}.get(x.group(1), x.group(1)), raw)
        b = pat.encode("utf-16-le")
        err = ctypes.c_int(0)
        rx = uopen(ctypes.create_string_buffer(b, len(b) + 2), len(b) // 2, 0, None, ctypes.byref(err))
        try:
            total += 1
            if err.value > 0:
                bad += 1
                print(f"ICU error {err.value} in {f}: {pat[:100]}")
        finally:
            if rx:
                uclose(rx)
print(f"compiled={total} failed={bad} interpolated_skipped={skipped}")
sys.exit(1 if bad else 0)
