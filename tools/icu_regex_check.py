#!/usr/bin/env python3
"""Replays app/build/regex-dump.jsonl (written by RegexDumpTest on the JVM) through ICU4C —
the engine behind java.util.regex on Android — and reports patterns that fail to compile on
Android or match differently from the JVM. Usage: python3 tools/icu_regex_check.py [dump]"""
import ctypes, json, sys

i18n = ctypes.CDLL("libicui18n.so.74")
ver = "_74"
uopen = getattr(i18n, "uregex_open" + ver)
uopen.restype = ctypes.c_void_p
uopen.argtypes = [ctypes.c_void_p, ctypes.c_int32, ctypes.c_uint32, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int)]
usettext = getattr(i18n, "uregex_setText" + ver)
usettext.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int32, ctypes.POINTER(ctypes.c_int)]
ufind = getattr(i18n, "uregex_find" + ver)
ufind.restype = ctypes.c_int8
ufind.argtypes = [ctypes.c_void_p, ctypes.c_int32, ctypes.POINTER(ctypes.c_int)]
uclose = getattr(i18n, "uregex_close" + ver)
uclose.argtypes = [ctypes.c_void_p]

def u16(s):
    b = s.encode("utf-16-le")
    return ctypes.create_string_buffer(b, len(b) + 2), len(b) // 2

path = sys.argv[1] if len(sys.argv) > 1 else "app/build/regex-dump.jsonl"
compile_errors, mismatches, checked = {}, [], 0
for line in open(path, encoding="utf-8"):
    row = json.loads(line)
    pat, text = row["pattern"], row["text"]
    pbuf, plen = u16(pat)
    err = ctypes.c_int(0)
    rx = uopen(pbuf, plen, 0, None, ctypes.byref(err))
    if err.value > 0 or not rx:
        compile_errors[row["owner"]] = (err.value, pat[:80])
        continue
    tbuf, tlen = u16(text)
    usettext(rx, tbuf, tlen, ctypes.byref(err))
    found = bool(ufind(rx, 0, ctypes.byref(err)))
    uclose(rx)
    checked += 1
    if found != row["match"]:
        mismatches.append((row["owner"], text, row["match"], found))

for owner, (code, pat) in compile_errors.items():
    print(f"COMPILE ERROR {owner}: ICU error {code} :: {pat}")
for m in mismatches:
    print(f"MISMATCH {m[0]} on {m[1]!r}: JVM={m[2]} ICU={m[3]}")
print(f"checked={checked} compile_errors={len(compile_errors)} mismatches={len(mismatches)}")
sys.exit(1 if compile_errors or mismatches else 0)
