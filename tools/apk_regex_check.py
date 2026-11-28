#!/usr/bin/env python3
"""Reads every string constant from the APK's dex files and compiles those that look like
inline-flag regexes with ICU4C (Android's regex engine). Catches patterns that compile on the
JVM (Robolectric) but crash on a device. Usage: tools/apk_regex_check.py app-release.apk"""
import ctypes, struct, sys, zipfile

def uleb(b, i):
    r = s = 0
    while True:
        x = b[i]; i += 1
        r |= (x & 0x7F) << s; s += 7
        if x < 0x80: return r, i

def mutf8(b, i):
    out = []
    while b[i] != 0:
        c = b[i]
        if c < 0x80: out.append(c); i += 1
        elif c & 0xE0 == 0xC0: out.append(((c & 0x1F) << 6) | (b[i+1] & 0x3F)); i += 2
        else: out.append(((c & 0x0F) << 12) | ((b[i+1] & 0x3F) << 6) | (b[i+2] & 0x3F)); i += 3
    return "".join(map(chr, out)).encode("utf-16", "surrogatepass").decode("utf-16", "replace") if any(0xD800 <= u <= 0xDFFF for u in out) else "".join(map(chr, out))

def strings(dex):
    size, off = struct.unpack_from("<II", dex, 0x38)
    for k in range(size):
        (data,) = struct.unpack_from("<I", dex, off + 4 * k)
        _, i = uleb(dex, data)
        yield mutf8(dex, i)

i18n = ctypes.CDLL("libicui18n.so.74")
uopen = i18n.uregex_open_74
uopen.restype = ctypes.c_void_p
uopen.argtypes = [ctypes.c_void_p, ctypes.c_int32, ctypes.c_uint32, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int)]
uclose = i18n.uregex_close_74
uclose.argtypes = [ctypes.c_void_p]
apk = zipfile.ZipFile(sys.argv[1])
checked = bad = 0
for name in apk.namelist():
    if not (name.startswith("classes") and name.endswith(".dex")): continue
    for s in strings(apk.read(name)):
        if not s.startswith("(?"): continue
        checked += 1
        b = s.encode("utf-16-le", "surrogatepass"); err = ctypes.c_int(0)
        rx = uopen(ctypes.create_string_buffer(b, len(b) + 2), len(b) // 2, 0, None, ctypes.byref(err))
        if err.value > 0: bad += 1; print(f"ICU error {err.value}: {s[:120]}")
        elif rx: uclose(rx)
print(f"regex-like constants checked={checked} failing_on_android={bad}")
sys.exit(1 if bad else 0)
