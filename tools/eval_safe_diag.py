#!/usr/bin/env python3
"""Safe failure lines of a Gradle log for public CI logs of the paid evals: task, test and exception names only, never a URL, a key or a
prompt. Usage: python3 tools/eval_safe_diag.py <gradle.log> [prefix]"""
import re
import sys

TASK_FAIL = re.compile(r"^(> Task [:\w.-]+ FAILED)\b")
FAILURE_HDR = re.compile(r"^(FAILURE:\s+[A-Za-z0-9 ,._-]+?)(?:\s+https?://\S+)?$")
WHAT_WENT = re.compile(r"^(\* What went wrong:)\s*$")
SAFE_WWG = re.compile(
    r"^(> (?:Execution failed for task '[^']+'|There were failing tests|No tests found for given includes|Process '[^']+' finished with non-zero exit value \d+|A failure occurred while executing [A-Za-z0-9_.$]+|Compilation error))"
)
BUILD_FAILED = re.compile(r"^(BUILD FAILED(?:\s+in\s+[0-9a-zA-Z ]+)?)$")
TEST_FAILED = re.compile(r"^([A-Za-z0-9_.$]+ > [A-Za-z0-9_$.()\[\] ]+ FAILED)\s*$")
EXC_TYPE = re.compile(
    r"^\s*(Caused by:\s+)?((?:[a-z][a-z0-9_]*\.)+[A-Z][A-Za-z0-9_$]*(?:Error|Exception|Throwable))\b(.*)$"
)
AT_LOC = re.compile(r"at\s+(?:[A-Za-z0-9_$.]+\.)?([A-Za-z0-9_]+\.(?:kt|java):\d+)")
KT_ERR = re.compile(r"^e:\s+(?:file://)?(?:.*/)?([A-Za-z0-9_]+\.(?:kt|java):\d+(?::\d+)?)")
BLOCKED = re.compile(
    r"(https?://|bearer\b|sk-|openrouter|venice|password|eval_archive|api_key|authorization)",
    re.IGNORECASE,
)

emitted = []
in_wwg = False

with open(sys.argv[1], "r", encoding="utf-8", errors="replace") as f:
    for raw in f:
        line = raw.rstrip("\r\n")
        stripped = line.strip()
        cand = None
        if in_wwg:
            in_wwg = False
            m = SAFE_WWG.match(stripped)
            if m:
                cand = m.group(1)
        if cand is None:
            if m := TASK_FAIL.match(stripped):
                cand = m.group(1)
            elif m := FAILURE_HDR.match(stripped):
                cand = m.group(1).strip()
            elif m := WHAT_WENT.match(stripped):
                cand = m.group(1)
                in_wwg = True
            elif m := BUILD_FAILED.match(stripped):
                cand = m.group(1)
            elif m := TEST_FAILED.match(stripped):
                cand = m.group(1)
            elif m := EXC_TYPE.match(line):
                prefix = "Caused by: " if m.group(1) else ""
                loc_m = AT_LOC.search(m.group(3))
                loc = f" at {loc_m.group(1)}" if loc_m else ""
                cand = f"{prefix}{m.group(2)}{loc}"
            elif m := KT_ERR.match(stripped):
                cand = f"kotlin_error {m.group(1)}"
        if not cand or BLOCKED.search(cand):
            continue
        cand = cand[:160]
        if emitted and emitted[-1] == cand:
            continue
        emitted.append(cand)
        if len(emitted) >= 40:
            break

for item in emitted:
    print(f"[eval] diag: {item}")
